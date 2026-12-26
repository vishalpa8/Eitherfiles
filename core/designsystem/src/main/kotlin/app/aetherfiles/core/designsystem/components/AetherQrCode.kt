package app.aetherfiles.core.designsystem.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.theme.AetherTheme
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A QR code for [text], always dark on white so every scanner reads it. It is drawn one
 * pixel per module and scaled without smoothing, so it stays sharp at any size.
 */
@Composable
fun AetherQrCode(text: String, contentDescription: String?, modifier: Modifier = Modifier) {
    val palette = AetherTheme.palette
    val painter by produceState<BitmapPainter?>(initialValue = null, key1 = text) {
        value = withContext(Dispatchers.Default) {
            qrBitmap(text)?.let { BitmapPainter(it.asImageBitmap(), filterQuality = FilterQuality.None) }
        }
    }
    Surface(modifier = modifier.aspectRatio(1f), shape = RoundedCornerShape(16.dp), color = Color.White) {
        val current = painter
        if (current != null) {
            Image(
                painter = current,
                contentDescription = contentDescription,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    color = palette.accent,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

private fun qrBitmap(text: String): Bitmap? {
    if (text.isEmpty() || text.length > MAX_QR_CHARS) return null
    return runCatching {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0)
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        val width = matrix.width
        val height = matrix.height
        if (width <= 0 || height <= 0) return null
        val pixels = IntArray(width * height) { i ->
            if (matrix.get(i % width, i / width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }.getOrNull()
}

private const val MAX_QR_CHARS = 2_953
