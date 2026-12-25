package app.aetherfiles.core.designsystem.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.model.FileCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Shows a real preview for local images, videos and PDFs, loaded off the main thread and cached.
 * Falls back to [AetherFileIconBadge] for everything else or while loading.
 */
@Composable
fun AetherFileThumbnail(
    filePath: String?,
    category: FileCategory,
    isDirectory: Boolean,
    isPdf: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
) {
    val canPreview = !isDirectory && filePath != null &&
        (category == FileCategory.IMAGES || category == FileCategory.VIDEOS || isPdf)
    val targetPx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)

    val bitmap by produceState<Bitmap?>(
        initialValue = if (canPreview) ThumbnailCache.get(filePath!!, targetPx) else null,
        filePath,
        targetPx,
        canPreview,
    ) {
        if (!canPreview || value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val file = File(filePath!!)
                if (!file.isFile) return@runCatching null
                when {
                    isPdf -> renderPdfFirstPage(file, targetPx)
                    category == FileCategory.VIDEOS -> decodeVideoFrame(file, targetPx)
                    else -> decodeImage(file, targetPx)
                }
            }.getOrNull()?.also { ThumbnailCache.put(filePath!!, targetPx, it) }
        }
    }

    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(size * 0.28f)),
        )
    } else {
        AetherFileIconBadge(
            category = category,
            isDirectory = isDirectory,
            modifier = modifier,
            size = size,
        )
    }
}

private object ThumbnailCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(path: String, px: Int): Bitmap? = cache.get("$px|$path")

    fun put(path: String, px: Int, bitmap: Bitmap) {
        cache.put("$px|$path", bitmap)
    }
}

private fun decodeImage(file: File, targetPx: Int): Bitmap? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val source = ImageDecoder.createSource(file)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val scale = max(1, minOf(info.size.width, info.size.height) / targetPx)
            decoder.setTargetSize(
                (info.size.width / scale).coerceAtLeast(1),
                (info.size.height / scale).coerceAtLeast(1),
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetPx) sample *= 2
    return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}

private fun decodeVideoFrame(file: File, targetPx: Int): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetPx * 2, targetPx * 2)
        } else {
            retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
        frame?.let { scaleToFit(it, targetPx) }
    } finally {
        runCatching { retriever.release() }
    }
}

private fun renderPdfFirstPage(file: File, targetPx: Int): Bitmap? {
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        PdfRenderer(pfd).use { renderer ->
            if (renderer.pageCount == 0) return null
            renderer.openPage(0).use { page ->
                val scale = targetPx.toFloat() * 2f / max(page.width, page.height).coerceAtLeast(1)
                val width = (page.width * scale).toInt().coerceAtLeast(1)
                val height = (page.height * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return bitmap
            }
        }
    }
}

private fun scaleToFit(source: Bitmap, targetPx: Int): Bitmap {
    val shortest = minOf(source.width, source.height)
    if (shortest <= targetPx * 2) return source
    val scale = targetPx * 2f / shortest
    return Bitmap.createScaledBitmap(
        source,
        (source.width * scale).toInt().coerceAtLeast(1),
        (source.height * scale).toInt().coerceAtLeast(1),
        true,
    )
}
