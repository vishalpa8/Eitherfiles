package app.aetherfiles.feature.transfers.nearby

import android.app.Activity
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * Google's code scanner: no camera permission and no camera code in the app. Play
 * services downloads it the first time; asking for the install first makes the scan
 * wait for that instead of failing.
 */
internal suspend fun scanCode(activity: Activity): String? {
    val scanner = GmsBarcodeScanning.getClient(
        activity,
        GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
    )
    return try {
        runCatching {
            ModuleInstall.getClient(activity).installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build()).await()
        }
        scanner.startScan().await().rawValue
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Closed without a code, or the scanner couldn't open; the person can try again or tap.
        null
    }
}
