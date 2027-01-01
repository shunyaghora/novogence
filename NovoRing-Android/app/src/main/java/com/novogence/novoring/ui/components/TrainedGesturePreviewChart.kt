package com.novogence.novoring.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novogence.novoring.gesture.AccelPoint3D
import com.novogence.novoring.ui.theme.NovoBlueLight
import com.novogence.novoring.ui.theme.NovoPurpleLight
import com.novogence.novoring.ui.theme.NovoTealLight
import kotlin.math.abs

/**
 * Compact 3-axis accelerometer trajectory preview for a recorded or saved trained gesture.
 */
@Composable
fun TrainedGesturePreviewChart(
    samples: List<AccelPoint3D>,
    modifier: Modifier = Modifier,
    height: Dp = 84.dp,
    showLegend: Boolean = true,
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height),
            ) {
                val w = size.width
                val h = size.height
                val midY = h / 2f
                val maxVal = samples.maxOfOrNull { p ->
                    maxOf(abs(p.x), abs(p.y), abs(p.z))
                }?.coerceAtLeast(1.5f) ?: 2.0f

                fun yFor(g: Float): Float = midY - (g / maxVal).coerceIn(-1f, 1f) * (h * 0.44f)

                drawLine(gridColor, Offset(0f, midY), Offset(w, midY), strokeWidth = 1.2f)
                drawLine(gridColor.copy(alpha = 0.4f), Offset(0f, yFor(1f)), Offset(w, yFor(1f)), strokeWidth = 1f)
                drawLine(gridColor.copy(alpha = 0.4f), Offset(0f, yFor(-1f)), Offset(w, yFor(-1f)), strokeWidth = 1f)

                if (samples.size < 2) return@Canvas

                val stepX = w / (samples.size - 1).coerceAtLeast(1)
                fun drawSeries(color: Color, selector: (AccelPoint3D) -> Float) {
                    val path = Path()
                    samples.forEachIndexed { idx, p ->
                        val x = idx * stepX
                        val y = yFor(selector(p))
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color = color, style = Stroke(width = 2.6f))
                }

                drawSeries(NovoBlueLight) { it.x }
                drawSeries(NovoTealLight) { it.y }
                drawSeries(NovoPurpleLight) { it.z }
            }

            if (samples.size < 2) {
                Text(
                    text = "Waiting for samples…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (showLegend) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                PreviewLegendDot("X", NovoBlueLight)
                PreviewLegendDot("Y", NovoTealLight)
                PreviewLegendDot("Z", NovoPurpleLight)
            }
        }
    }
}

@Composable
private fun PreviewLegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(modifier = Modifier.size(7.dp)) {
            drawCircle(color = color, radius = 3.dp.toPx())
        }
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
