package app.aetherfiles.feature.viewer

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.exifinterface.media.ExifInterface
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherSystemBarsHidden
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.components.decodeBoundedImage
import app.aetherfiles.core.designsystem.components.peekCachedThumbnail
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_DECODE_SIDE_PX = 2048
internal const val CHROME_AUTO_HIDE_MS = 3_000L

private data class LoadedImage(
    val bitmap: Bitmap?,
    val width: Int,
    val height: Int,
)

@Composable
fun ImageViewerScreen(
    entry: FileEntry,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AetherTheme.palette
    var showExif by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    // A rotation brings the whole image back, fitted and centred.
    LaunchedEffect(containerSize) {
        scale = 1f
        offset = Offset.Zero
    }

    val preview = remember(entry.reference.id) { peekCachedThumbnail(entry.reference.id) }
    val loaded by produceState<LoadedImage?>(initialValue = null, entry.reference.id) {
        value = withContext(Dispatchers.IO) { loadImage(File(entry.reference.id)) }
    }
    var exifRows by remember(entry.reference.id) { mutableStateOf<List<Pair<String, String>>?>(null) }
    LaunchedEffect(showExif, entry.reference.id) {
        if (showExif && exifRows == null) {
            exifRows = withContext(Dispatchers.IO) { readExifRows(File(entry.reference.id)) }
        }
    }

    var chromeVisible by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(chromeVisible, showExif) {
        if (chromeVisible && !showExif) {
            delay(CHROME_AUTO_HIDE_MS)
            chromeVisible = false
        }
    }
    AetherSystemBarsHidden(hidden = !chromeVisible)

    val failed = loaded != null && loaded?.bitmap == null
    Box(modifier = modifier.fillMaxSize().background(if (failed) palette.canvas else Color.Black)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { containerSize = it },
            contentAlignment = Alignment.Center,
        ) {
            val img = loaded
            val shown = if (img != null) img.bitmap else preview
            when {
                shown != null -> {
                    Image(
                        bitmap = shown.asImageBitmap(),
                        contentDescription = entry.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onTap = { chromeVisible = !chromeVisible },
                                    onDoubleTap = {
                                        if (scale > 1.05f) {
                                            scale = 1f
                                            offset = Offset.Zero
                                        } else {
                                            scale = 2.5f
                                        }
                                    },
                                )
                            }
                            .pointerInput(containerSize) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                    scale = nextScale
                                    if (nextScale > 1f) {
                                        val maxX = (containerSize.width * (nextScale - 1f)) / 2f
                                        val maxY = (containerSize.height * (nextScale - 1f)) / 2f
                                        offset = Offset(
                                            x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                                            y = (offset.y + pan.y).coerceIn(-maxY, maxY),
                                        )
                                    } else {
                                        offset = Offset.Zero
                                    }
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
                img != null -> {
                    AetherErrorState(title = "Couldn't load image", message = "This image format may not be supported.")
                }
            }
        }
        AnimatedVisibility(
            visible = chromeVisible || failed,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            val info = loaded
            AetherTopBar(
                title = entry.name,
                subtitle = if (info != null && info.width > 0 && info.height > 0) {
                    "${info.width} × ${info.height} · ${FileFormatters.formatBytes(entry.sizeBytes)}"
                } else {
                    FileFormatters.formatBytes(entry.sizeBytes)
                },
                onBack = onBack,
                actions = { AetherIconButton(Icons.Outlined.Info, "Image info", { showExif = true }) },
                modifier = Modifier
                    .background(palette.surfacePrimary)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            )
        }
    }

    val info = loaded
    if (showExif && info != null) {
        val rows = buildList {
            add("Size" to FileFormatters.formatBytes(entry.sizeBytes))
            if (info.width > 0 && info.height > 0) add("Resolution" to "${info.width} × ${info.height}")
            add("Modified" to FileFormatters.formatTimestamp(entry.lastModifiedEpochMs, includeTime = true))
            addAll(exifRows.orEmpty())
        }
        AetherDialog(
            onDismissRequest = { showExif = false },
            title = { Text("Image Info", color = palette.inkPrimary) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                ) {
                    rows.forEach { (label, value) ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AetherSpacing.md)) {
                            Text(label, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                            Text(
                                value,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkPrimary,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            },
            confirmButton = { AetherCancelButton(onClick = { showExif = false }, label = "Close") },
            asBottomSheet = true,
        )
    }
}

private fun loadImage(file: File): LoadedImage {
    val decoded = try {
        decodeBoundedImage(file, MAX_DECODE_SIDE_PX)
    } catch (_: OutOfMemoryError) {
        runCatching { decodeBoundedImage(file, MAX_DECODE_SIDE_PX / 2) }.getOrNull()
    }
    return LoadedImage(bitmap = decoded?.bitmap, width = decoded?.sourceWidth ?: 0, height = decoded?.sourceHeight ?: 0)
}

private fun readExifRows(file: File): List<Pair<String, String>> {
    val rows = mutableListOf<Pair<String, String>>()
    runCatching {
        val exif = ExifInterface(file.absolutePath)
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
    return rows
}
