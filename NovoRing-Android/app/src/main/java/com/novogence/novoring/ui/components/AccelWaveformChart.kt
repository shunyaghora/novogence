package com.novogence.novoring.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.novogence.novoring.gesture.ProcessedSample
import com.novogence.novoring.ui.theme.NovoBlueLight
import com.novogence.novoring.ui.theme.NovoPurpleLight
import com.novogence.novoring.ui.theme.NovoTealLight

/**
 * Live 3-axis linear acceleration waveform plot with threshold reference lines.
 */
@Composable
fun AccelWaveformChart(
    samples: List<ProcessedSample>,
    thresholdG: Float,
    modifier: Modifier = Modifier,
    rangeG: Float = 3.0f,
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val thresholdColor = MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
    val magColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp),
            ) {
                val w = size.width
                val h = size.height
                val midY = h / 2f
                val maxG = maxOf(rangeG, thresholdG * 1.4f, 1.5f)
                fun yFor(g: Float): Float = (midY - (g / maxG).coerceIn(-1f, 1f) * (h * 0.45f))

                // Baseline and subtle grid lines.
                drawLine(gridColor, Offset(0f, midY), Offset(w, midY), strokeWidth = 1.5f)
                drawLine(gridColor.copy(alpha = 0.45f), Offset(0f, yFor(maxG * 0.5f)), Offset(w, yFor(maxG * 0.5f)), strokeWidth = 1f)
                drawLine(gridColor.copy(alpha = 0.45f), Offset(0f, yFor(-maxG * 0.5f)), Offset(w, yFor(-maxG * 0.5f)), strokeWidth = 1f)

                // ±threshold dashed guides.
                val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                drawLine(
                    color = thresholdColor,
                    start = Offset(0f, yFor(thresholdG)),
                    end = Offset(w, yFor(thresholdG)),
                    strokeWidth = 2f,
                    pathEffect = dash,
                )
                drawLine(
                    color = thresholdColor,
                    start = Offset(0f, yFor(-thresholdG)),
                    end = Offset(w, yFor(-thresholdG)),
                    strokeWidth = 2f,
                    pathEffect = dash,
                )

                if (samples.size < 2) return@Canvas

                val stepX = w / (samples.size - 1).coerceAtLeast(1)
                fun drawSeries(color: Color, strokeWidth: Float, selector: (ProcessedSample) -> Float) {
                    val path = Path()
                    samples.forEachIndexed { idx, s ->
                        val x = idx * stepX
                        val y = yFor(selector(s))
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color = color, style = Stroke(width = strokeWidth))
                }

                drawSeries(magColor, 2.0f) { it.linearMagnitudeG }
                drawSeries(NovoBlueLight, 3.0f) { it.linearXG }
                drawSeries(NovoTealLight, 3.0f) { it.linearYG }
                drawSeries(NovoPurpleLight, 3.0f) { it.linearZG }
            }

            if (samples.size < 2) {
                Text(
                    text = "Connect a ring or enable Phone IMU Simulator to plot live motion",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            LegendItem("X (H)", NovoBlueLight)
            LegendItem("Y (V)", NovoTealLight)
            LegendItem("Z (Tap)", NovoPurpleLight)
            LegendItem("|a|", magColor)
            LegendItem("Thr ±%.1fg".format(thresholdG), thresholdColor)
        }
    }
}

@Composable
private fun LegendItem(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(modifier = Modifier.size(8.dp)) {
            drawCircle(color = color, radius = 3.5.dp.toPx())
        }
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
