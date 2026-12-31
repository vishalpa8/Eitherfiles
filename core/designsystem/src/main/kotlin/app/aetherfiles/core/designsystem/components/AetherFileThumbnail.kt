package app.aetherfiles.core.designsystem.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.exifinterface.media.ExifInterface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.annotation.RequiresApi
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.net.toUri
import app.aetherfiles.core.designsystem.theme.AetherSizes
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [entry]'s picture; [filePath] is its path on this device, or null when it has none. */
@Composable
fun AetherFileThumbnail(
    entry: FileEntry,
    filePath: String?,
    modifier: Modifier = Modifier,
    size: Dp = AetherSizes.Thumbnail,
) {
    val mediaUri = entry.reference.id
    if (filePath == null && !entry.isDirectory && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        mediaUri.startsWith("content://media/") &&
        (entry.category == FileCategory.IMAGES || entry.category == FileCategory.VIDEOS)
    ) {
        MediaUriThumbnail(entry, mediaUri, modifier, size)
        return
    }
    AetherFileThumbnail(
        filePath = filePath,
        category = entry.category,
        isDirectory = entry.isDirectory,
        isPdf = entry.extension.equals("pdf", ignoreCase = true),
        modifier = modifier,
        size = size,
        lastModifiedEpochMs = entry.lastModifiedEpochMs,
        fileSizeBytes = entry.sizeBytes,
    )
}

/**
 * Shows a real preview for local images, videos and PDFs, loaded off the main thread and cached.
 * Falls back to [AetherFileIconBadge] for everything else or while loading.
 *
 * Pass [lastModifiedEpochMs] (and [fileSizeBytes]) when known: a cached preview whose metadata
 * matches is shown without touching the disk; otherwise the file is stat-ed once to detect edits.
 */
@Composable
fun AetherFileThumbnail(
    filePath: String?,
    category: FileCategory,
    isDirectory: Boolean,
    isPdf: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = AetherSizes.Thumbnail,
    lastModifiedEpochMs: Long = 0L,
    fileSizeBytes: Long = -1L,
) {
    val canPreview = !isDirectory && filePath != null &&
        (category == FileCategory.IMAGES || category == FileCategory.VIDEOS || isPdf)
    val targetPx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
    val cacheKey = if (canPreview) ThumbnailCache.key(filePath, targetPx) else null
    val cached = cacheKey?.let(ThumbnailCache::get)
    val isFresh = cached != null &&
        lastModifiedEpochMs > 0L &&
        cached.lastModified == lastModifiedEpochMs &&
        (fileSizeBytes < 0L || cached.fileSize == fileSizeBytes)

    val bitmap by produceState(initialValue = cached?.bitmap, cacheKey, lastModifiedEpochMs, fileSizeBytes) {
        value = cached?.bitmap
        if (cacheKey == null || filePath == null || isFresh) return@produceState
        value = withContext(thumbnailDispatcher) {
            val signal = CancellationSignal()
            val handle = currentCoroutineContext().job.invokeOnCompletion {
                if (it is CancellationException) signal.cancel()
            }
            try {
                loadThumbnail(File(filePath), cacheKey, targetPx, isPdf, category == FileCategory.VIDEOS, signal)
            } finally {
                handle.dispose()
            }
        }
    }

    val loaded = bitmap
    if (loaded != null && !loaded.isRecycled) {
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

/** Media-library items have no path to read, so their preview comes from the system's own thumbnailer. */
@RequiresApi(Build.VERSION_CODES.Q)
@Composable
private fun MediaUriThumbnail(entry: FileEntry, uri: String, modifier: Modifier, size: Dp) {
    val context = LocalContext.current
    val targetPx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
    val cacheKey = ThumbnailCache.key(uri, targetPx)
    val cached = ThumbnailCache.get(cacheKey)?.takeIf { it.lastModified == entry.lastModifiedEpochMs }
    val bitmap by produceState(initialValue = cached?.bitmap, cacheKey, entry.lastModifiedEpochMs) {
        if (cached != null) return@produceState
        value = withContext(thumbnailDispatcher) {
            val signal = CancellationSignal()
            val handle = currentCoroutineContext().job.invokeOnCompletion {
                if (it is CancellationException) signal.cancel()
            }
            try {
                val loaded = runCatching {
                    context.contentResolver.loadThumbnail(uri.toUri(), Size(targetPx, targetPx), signal)
                }.getOrNull()
                if (!signal.isCanceled) {
                    ThumbnailCache.put(cacheKey, CachedThumbnail(loaded, entry.lastModifiedEpochMs, entry.sizeBytes))
                }
                loaded
            } finally {
                handle.dispose()
            }
        }
    }
    val loaded = bitmap
    if (loaded != null && !loaded.isRecycled) {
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
            category = entry.category,
            isDirectory = false,
            modifier = modifier,
            size = size,
        )
    }
}

/** Largest preview already cached for [filePath], for showing something instantly while a full decode runs. */
fun peekCachedThumbnail(filePath: String, lastModifiedEpochMs: Long = 0L): Bitmap? =
    ThumbnailCache.largestFor(filePath, lastModifiedEpochMs)

/** Called from Application.onTrimMemory() to free thumbnail memory under memory pressure. */
fun trimThumbnailCache(evictAll: Boolean) {
    ThumbnailCache.trim(evictAll)
}

class DecodedImage(val bitmap: Bitmap, val sourceWidth: Int, val sourceHeight: Int)

/**
 * Decodes [file] downsampled so its longest side fits [targetPx], or with [cover] so its shortest side
 * just covers [targetPx]. Pixels are software-allocated. Returns null if the image can't be decoded.
 */
fun decodeBoundedImage(file: File, targetPx: Int, cover: Boolean = false): DecodedImage? = try {
    if (targetPx <= 0) {
        null
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        var sourceWidth = 0
        var sourceHeight = 0
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            sourceWidth = info.size.width
            sourceHeight = info.size.height
            if (sourceWidth <= 0 || sourceHeight <= 0) return@decodeBitmap
            val longest = max(sourceWidth, sourceHeight)
            val edge = if (cover) min(sourceWidth, sourceHeight) else longest
            if (edge > targetPx || longest > targetPx * MAX_COVER_ASPECT) {
                // Covering by the short side alone would decode a panorama almost at full size.
                val scale = min(targetPx.toFloat() / edge, targetPx.toFloat() * MAX_COVER_ASPECT / longest)
                decoder.setTargetSize(
                    (sourceWidth * scale).roundToInt().coerceAtLeast(1),
                    (sourceHeight * scale).roundToInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        if (sourceWidth <= 0 || sourceHeight <= 0) null else DecodedImage(bitmap, sourceWidth, sourceHeight)
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) {
            null
        } else {
            var sample = 1
            if (cover) {
                while (min(w, h) / (sample * 2) >= targetPx) sample *= 2
                while (max(w, h) / sample > targetPx * MAX_COVER_ASPECT) sample *= 2
            } else {
                while (max(w, h) / sample > targetPx) sample *= 2
            }
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.let { raw ->
                    // BitmapFactory ignores the camera's orientation tag (ImageDecoder applies it), so
                    // portrait photos would show sideways on Android 8.
                    val orientation = exifOrientation(file)
                    val sideways = orientation in SIDEWAYS_ORIENTATIONS
                    DecodedImage(oriented(raw, orientation), if (sideways) h else w, if (sideways) w else h)
                }
        }
    }
} catch (_: OutOfMemoryError) {
    null
} catch (_: Exception) {
    null
}

private val SIDEWAYS_ORIENTATIONS = setOf(
    ExifInterface.ORIENTATION_ROTATE_90,
    ExifInterface.ORIENTATION_ROTATE_270,
    ExifInterface.ORIENTATION_TRANSPOSE,
    ExifInterface.ORIENTATION_TRANSVERSE,
)

private fun exifOrientation(file: File): Int = runCatching {
    ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
}.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

private fun oriented(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> matrix.apply { postRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> matrix.apply { postRotate(270f); postScale(-1f, 1f) }
        else -> return bitmap
    }
    val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (turned !== bitmap) bitmap.recycle()
    return turned
}

private val thumbnailDispatcher = Dispatchers.IO.limitedParallelism(4)

/** A preview's long side may be at most this many times its target size, whatever the source's shape. */
private const val MAX_COVER_ASPECT = 8
private const val RECENT_WRITE_GRACE_MS = 5_000L

private class CachedThumbnail(val bitmap: Bitmap?, val lastModified: Long, val fileSize: Long)

private object ThumbnailCache {
    private const val NEGATIVE_ENTRY_BYTES = 128

    private val cache = object : LruCache<String, CachedThumbnail>(
        (Runtime.getRuntime().maxMemory() / 8).coerceIn(4L * 1024 * 1024, Int.MAX_VALUE.toLong()).toInt(),
    ) {
        override fun sizeOf(key: String, value: CachedThumbnail): Int =
            value.bitmap?.allocationByteCount ?: NEGATIVE_ENTRY_BYTES
    }

    fun key(path: String, px: Int): String = "$px|$path"

    fun get(key: String): CachedThumbnail? = cache.get(key)

    fun put(key: String, value: CachedThumbnail) {
        cache.put(key, value)
    }

    fun trim(evictAll: Boolean) {
        if (evictAll) {
            cache.evictAll()
        } else {
            cache.trimToSize(cache.maxSize() / 2)
        }
    }

    fun largestFor(path: String, expectedMtime: Long): Bitmap? {
        if (cache.size() == 0) return null
        return cache.snapshot().entries
            .filter {
                it.key.substringAfter('|') == path &&
                    (expectedMtime <= 0L || it.value.lastModified == expectedMtime)
            }
            .mapNotNull { it.value.bitmap?.takeUnless(Bitmap::isRecycled) }
            .maxByOrNull { it.width * it.height }
    }
}

private fun loadThumbnail(
    file: File,
    cacheKey: String,
    targetPx: Int,
    isPdf: Boolean,
    isVideo: Boolean,
    signal: CancellationSignal,
): Bitmap? {
    val lastModified = file.lastModified()
    val fileSize = file.length()
    if (lastModified == 0L || !file.isFile) return null
    ThumbnailCache.get(cacheKey)
        ?.takeIf { it.lastModified == lastModified && it.fileSize == fileSize }
        ?.let { return it.bitmap?.takeUnless(Bitmap::isRecycled) }
    val bitmap = try {
        when {
            isPdf -> renderPdfFirstPage(file, targetPx)
            isVideo -> decodeVideoFrame(file, targetPx)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ThumbnailUtils.createImageThumbnail(file, Size(targetPx, targetPx), signal)
            else -> decodeBoundedImage(file, targetPx, cover = true)?.bitmap
        }
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: Exception) {
        null
    }
    if (!signal.isCanceled) {
        // Avoid negative-caching brand-new files that may still be flushing to disk.
        val isBrandNew = kotlin.math.abs(System.currentTimeMillis() - lastModified) < RECENT_WRITE_GRACE_MS
        if (bitmap != null || !isBrandNew) {
            ThumbnailCache.put(cacheKey, CachedThumbnail(bitmap, lastModified, fileSize))
        }
    }
    return bitmap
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
                val scale = min(
                    targetPx.toFloat() / min(page.width, page.height).coerceAtLeast(1),
                    targetPx.toFloat() * MAX_COVER_ASPECT / max(page.width, page.height).coerceAtLeast(1),
                )
                val width = (page.width * scale).roundToInt().coerceAtLeast(1)
                val height = (page.height * scale).roundToInt().coerceAtLeast(1)
                val bitmap = createBitmap(width, height)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return bitmap
            }
        }
    }
}

private fun scaleToFit(source: Bitmap, targetPx: Int): Bitmap {
    val shortest = min(source.width, source.height)
    if (shortest <= targetPx * 2) return source
    val scale = targetPx * 2f / shortest
    val scaled = source.scale(
        (source.width * scale).roundToInt().coerceAtLeast(1),
        (source.height * scale).roundToInt().coerceAtLeast(1),
    )
    if (scaled !== source) {
        source.recycle()
    }
    return scaled
}
