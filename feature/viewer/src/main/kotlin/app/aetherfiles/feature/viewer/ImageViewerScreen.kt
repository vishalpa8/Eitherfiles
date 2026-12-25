package app.aetherfiles.feature.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private data class LoadedImage(
    val bitmap: Bitmap?,
    val width: Int,
    val height: Int,
    val exifRows: List<Pair<String, String>>,
)

@Composable
fun ImageViewerScreen(
    entry: FileEntry,
    onBack: () -> Unit,
    onOpenExternal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AetherTheme.palette
    var showExif by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    BackHandler { onBack() }

    val loaded by produceState<LoadedImage?>(initialValue = null, entry.reference.id) {
        value = withContext(Dispatchers.IO) { loadImageAndExif(File(entry.reference.id), entry) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        topBar = {
            Surface(color = palette.surfacePrimary) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AetherSpacing.xs, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.inkPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val info = loaded
                        val sub = if (info != null && info.width > 0 && info.height > 0) {
                            "${info.width} × ${info.height} · ${FileFormatters.formatBytes(entry.sizeBytes)}"
                        } else {
                            FileFormatters.formatBytes(entry.sizeBytes)
                        }
                        Text(text = sub, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                    }
                    IconButton(onClick = { showExif = true }) {
                        Icon(Icons.Outlined.Info, "Image info & EXIF", tint = palette.inkPrimary)
                    }
                    IconButton(onClick = onOpenExternal) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open with…", tint = palette.inkPrimary)
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(palette.canvas),
            contentAlignment = Alignment.Center,
        ) {
            when (val img = loaded) {
                null -> AetherLoadingState("Loading image…")
                else -> if (img.bitmap == null) {
                    AetherErrorState(title = "Couldn't load image", message = "This image format may not be supported.")
                } else {
                    Image(
                        bitmap = img.bitmap.asImageBitmap(),
                        contentDescription = entry.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                    scale = nextScale
                                    offset = if (nextScale > 1f) offset + pan else Offset.Zero
                                }
                            }
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                    )
                }
            }
        }
    }

    if (showExif && loaded != null) {
        AlertDialog(
            onDismissRequest = { showExif = false },
            containerColor = palette.surfaceElevated,
            title = { Text("Image Info", color = palette.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    loaded?.exifRows.orEmpty().forEach { (label, value) ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(label, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                            Spacer(modifier = Modifier.height(1.dp))
                            Text(value, style = MaterialTheme.typography.bodySmall, color = palette.inkPrimary)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showExif = false }) {
                    Text("Close", color = palette.accent)
                }
            },
        )
    }
}

private fun loadImageAndExif(file: File, entry: FileEntry): LoadedImage {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val origW = bounds.outWidth
    val origH = bounds.outHeight

    val bitmap = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(file)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxSide = 2048
                val w = info.size.width
                val h = info.size.height
                if (w > maxSide || h > maxSide) {
                    val ratio = maxSide.toFloat() / maxOf(w, h).toFloat()
                    decoder.setTargetSize((w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1))
                }
            }
        } else {
            var sample = 1
            while (origW / sample > 2048 || origH / sample > 2048) sample *= 2
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }.getOrNull()

    val rows = mutableListOf<Pair<String, String>>()
    rows += "Size" to FileFormatters.formatBytes(entry.sizeBytes)
    if (origW > 0 && origH > 0) rows += "Resolution" to "$origW × $origH"
    rows += "Modified" to FileFormatters.formatTimestamp(entry.lastModifiedEpochMs, includeTime = true)

    runCatching {
        val exif = ExifInterface(file)
        exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { rows += "Taken" to it }
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
        val camera = listOf(make, model).filter { it.isNotEmpty() }.distinct().joinToString(" ")
        if (camera.isNotEmpty()) rows += "Camera" to camera
        val fNum = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" }
        val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" }
        val focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0)
            .takeIf { it > 0 }?.let { "${"%.1f".format(it)} mm" }
        val exposure = listOfNotNull(fNum, focal, iso).joinToString(" · ")
        if (exposure.isNotEmpty()) rows += "Settings" to exposure
        val latLong = exif.latLong
        if (latLong != null) {
            rows += "Location" to "${"%.4f".format(latLong[0])}, ${"%.4f".format(latLong[1])}"
        }
    }

    return LoadedImage(bitmap = bitmap, width = origW, height = origH, exifRows = rows)
}
