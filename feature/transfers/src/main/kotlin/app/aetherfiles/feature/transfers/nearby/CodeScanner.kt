package app.aetherfiles.feature.transfers.nearby

import android.os.SystemClock
import android.util.Log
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
import kotlinx.coroutines.delay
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
        prepareScanner(modules, scanner)
        scan(activity, modules, scanner, retry = true)?.let(ScanResult::Code) ?: ScanResult.Closed
    } catch (e: CancellationException) {
        throw e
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
 * On some phones the scanner reports going back as an error instead of a cancel, so an error once
 * the camera has been showing counts as going back. Only an error straight away means it couldn't
 * open; then it's repaired and tried once more.
 */
private suspend fun scan(
    activity: ComponentActivity,
    modules: ModuleInstallClient,
    scanner: GmsBarcodeScanner,
    retry: Boolean,
): String? {
    val started = SystemClock.elapsedRealtime()
    return try {
        scanUntilClosed(activity, scanner)
    } catch (e: MlKitException) {
        if (e.errorCode == MlKitException.CODE_SCANNER_CANCELLED) return null
        if (SystemClock.elapsedRealtime() - started >= SCANNER_SHOWN_MS) return null
        if (!retry) throw e
        prepareScanner(modules, scanner)
        delay(1_000)
        scan(activity, modules, scanner, retry = false)
    }
}

/**
 * The scanner is its own screen: this app pauses while it shows and resumes when it closes, and the
 * answer follows within moments. On some phones it closes without ever answering, so no answer
 * shortly after the app is back counts as going back rather than leaving the screen waiting.
 */
private suspend fun scanUntilClosed(activity: ComponentActivity, scanner: GmsBarcodeScanner): String? = coroutineScope {
    val back = CompletableDeferred<Unit>()
    val watcher = object : DefaultLifecycleObserver {
        var paused = false

        override fun onPause(owner: LifecycleOwner) {
            paused = true
        }

        override fun onResume(owner: LifecycleOwner) {
            if (paused) back.complete(Unit)
        }
    }
    activity.lifecycle.addObserver(watcher)
    try {
        val answer = async { scanner.startScan().await().rawValue }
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
private suspend fun prepareScanner(modules: ModuleInstallClient, scanner: GmsBarcodeScanner) {
    val response = runSuspendCatching {
        modules.installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build()).await()
    }.getOrNull() ?: return
    if (response.areModulesAlreadyInstalled()) return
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
private const val SCANNER_ANSWER_GRACE_MS = 1_500L
