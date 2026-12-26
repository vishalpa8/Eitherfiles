package app.aetherfiles.feature.transfers.nearby

import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.aetherfiles.core.model.runSuspendCatching
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallClient
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.tasks.await
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface ScanResult {
    data class Code(val value: String) : ScanResult
    data object Closed : ScanResult
    data class Failed(val message: String) : ScanResult
}

private val isScanning = AtomicBoolean(false)

/**
 * Google's code scanner: no camera permission and no camera code in the app. Play services
 * downloads it the first time, so the scan waits for that.
 */
internal suspend fun scanCode(activity: ComponentActivity): ScanResult {
    if (!isScanning.compareAndSet(false, true)) return ScanResult.Closed
    return try {
        val scanner = GmsBarcodeScanning.getClient(
            activity,
            GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
        )
        val modules = ModuleInstall.getClient(activity)
        prepareScanner(activity, modules, scanner)
        scan(activity, modules, scanner, retry = true)?.let(ScanResult::Code) ?: ScanResult.Closed
    } catch (e: CancellationException) {
        if (!currentCoroutineContext().isActive) throw e
        ScanResult.Closed
    } catch (e: ScannerNotReady) {
        ScanResult.Failed(e.message.orEmpty())
    } catch (e: Exception) {
        Log.w(TAG, "The code scanner didn't start", e)
        ScanResult.Failed("The code scanner didn't start. Try again, or tap the phones instead.")
    } finally {
        isScanning.set(false)
    }
}

/**
 * On some phones (notably Android 15-17 predictive back), Play services' scanner reports going
 * back as `RESULT_CANCELED` with no extras, which `play-services-code-scanner` turns into
 * `MlKitException(INTERNAL)`. Once the scanner screen has opened, that counts as going back so we
 * never auto-reopen the camera a second time. Only a genuine startup/module failure repairs and
 * retries once.
 */
private suspend fun scan(
    activity: ComponentActivity,
    modules: ModuleInstallClient,
    scanner: GmsBarcodeScanner,
    retry: Boolean,
): String? {
    val started = SystemClock.elapsedRealtime()
    var opened = false
    return try {
        scanUntilClosed(activity, scanner) { opened = true }
    } catch (e: MlKitException) {
        if (e.errorCode == MlKitException.CODE_SCANNER_CANCELLED) return null
        if (opened && (e.errorCode == MlKitException.INTERNAL || SystemClock.elapsedRealtime() - started >= SCANNER_SHOWN_MS)) {
            return null
        }
        val repairable = !opened ||
            e.errorCode == MlKitException.CODE_SCANNER_UNAVAILABLE ||
            e.errorCode == MlKitException.CODE_SCANNER_PIPELINE_INITIALIZATION_ERROR
        if (!retry || !repairable) throw e
        prepareScanner(activity, modules, scanner)
        delay(1_000)
        scan(activity, modules, scanner, retry = false)
    }
}

/**
 * The scanner is its own screen: this app pauses while it shows and resumes when it closes, and the
 * answer follows within moments. On some phones it closes without ever answering, so no answer
 * shortly after the app is back counts as going back rather than leaving the screen waiting.
 */
private suspend fun scanUntilClosed(
    activity: ComponentActivity,
    scanner: GmsBarcodeScanner,
    onOpened: () -> Unit,
): String? = coroutineScope {
    val back = CompletableDeferred<Unit>()
    val watcher = object : DefaultLifecycleObserver {
        var paused = false

        override fun onPause(owner: LifecycleOwner) {
            paused = true
            onOpened()
        }

        override fun onResume(owner: LifecycleOwner) {
            if (paused) back.complete(Unit)
        }
    }
    activity.lifecycle.addObserver(watcher)
    try {
        val answer = async {
            try {
                scanner.startScan().await().rawValue
            } catch (e: CancellationException) {
                // Play services cancels the Task on CODE_SCANNER_CANCELLED; only rethrow if our scope was cancelled.
                if (!currentCoroutineContext().isActive) throw e
                null
            }
        }
        val silent = async {
            back.await()
            delay(SCANNER_ANSWER_GRACE_MS)
        }
        select {
            answer.onAwait {
                silent.cancel()
                it
            }
            silent.onAwait {
                answer.cancel()
                null
            }
        }
    } finally {
        activity.lifecycle.removeObserver(watcher)
    }
}

/**
 * Always asks Play services to install the scanner: when it's already there this returns at once,
 * and it repairs a scanner Play services wrongly reports as ready.
 */
private suspend fun prepareScanner(
    activity: ComponentActivity,
    modules: ModuleInstallClient,
    scanner: GmsBarcodeScanner,
) {
    val response = runSuspendCatching {
        modules.installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build()).await()
    }.getOrNull() ?: return
    if (response.areModulesAlreadyInstalled()) return
    Toast.makeText(activity.applicationContext, "Getting the code scanner ready…", Toast.LENGTH_SHORT).show()
    repeat(120) {
        if (modules.areModulesAvailable(scanner).await().areModulesAvailable()) return
        delay(500)
    }
    throw ScannerNotReady()
}

private class ScannerNotReady : Exception("The code scanner is still downloading. Try again in a moment.")

private const val TAG = "CodeScanner"

/** Longer than the scanner takes to open and fail; shorter than anyone takes to go back. */
private const val SCANNER_SHOWN_MS = 1_500L

/** How long the scanner may take to answer once the app is back in front. */
private const val SCANNER_ANSWER_GRACE_MS = 300L
