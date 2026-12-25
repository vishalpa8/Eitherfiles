package app.aetherfiles.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.theme.AetherTheme

/**
 * Minimal geometric Aether Files mark: two precision-aligned layered file planes with a
 * subtle warm corner index mark. Legible down to 20dp and at launcher-icon scale.
 */
@Composable
fun AetherBrandMark(
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    primaryColor: Color = AetherTheme.palette.accent,
    secondaryColor: Color = AetherTheme.palette.warmAccent,
    surfaceColor: Color = AetherTheme.palette.surfaceElevated,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        // Rounded container backdrop
        drawRoundRect(
            color = primaryColor,
            topLeft = Offset.Zero,
            size = Size(w, h),
            cornerRadius = CornerRadius(w * 0.28f, h * 0.28f),
        )

        // Back layered sheet
        drawRoundRect(
            color = surfaceColor.copy(alpha = 0.35f),
            topLeft = Offset(w * 0.24f, h * 0.18f),
            size = Size(w * 0.56f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.10f, h * 0.10f),
        )

        // Front precision sheet with folded top-right index bevel
        val sheetPath = Path().apply {
            val left = w * 0.20f
            val top = h * 0.28f
            val right = w * 0.74f
            val bottom = h * 0.82f
            val bevel = w * 0.16f
            moveTo(left, top)
            lineTo(right - bevel, top)
            lineTo(right, top + bevel)
            lineTo(right, bottom)
            lineTo(left, bottom)
            close()
        }
        drawPath(path = sheetPath, color = surfaceColor)

        // Warm ochre accent fold triangle
        val foldPath = Path().apply {
            val right = w * 0.74f
            val top = h * 0.28f
            val bevel = w * 0.16f
            moveTo(right - bevel, top)
            lineTo(right, top + bevel)
            lineTo(right - bevel, top + bevel)
            close()
        }
        drawPath(path = foldPath, color = secondaryColor)

        // Precision path lines inside front sheet
        val stroke = Stroke(width = w * 0.055f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(
            color = primaryColor,
            start = Offset(w * 0.31f, h * 0.56f),
            end = Offset(w * 0.62f, h * 0.56f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = primaryColor.copy(alpha = 0.72f),
            start = Offset(w * 0.31f, h * 0.69f),
            end = Offset(w * 0.52f, h * 0.69f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
    }
}
