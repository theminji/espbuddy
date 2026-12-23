package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.DisplayStyle
import com.example.data.EspDisplayFrame
import com.example.data.RobotEmotion
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.PreviewMatrixBg
import com.example.ui.theme.PreviewMatrixInk
import com.example.ui.theme.PreviewOledBg
import com.example.ui.theme.PreviewTftBg
import com.example.ui.theme.PreviewTftInk
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.StatusError
import com.example.ui.theme.TextPrimary

/**
 * Clean, minimal text-only readout showing the exact wrapped lines, emotion tag,
 * and audio level that the ESP32 display receives over the local HTTP API.
 */
@Composable
fun EspOutputPreview(
    frame: EspDisplayFrame,
    displayStyle: DisplayStyle,
    audioLevel: Float,
    modifier: Modifier = Modifier
) {
    val screenBg = when (displayStyle) {
        DisplayStyle.OLED_128X64 -> PreviewOledBg
        DisplayStyle.TFT_240X240 -> PreviewTftBg
        DisplayStyle.LED_MATRIX -> PreviewMatrixBg
    }
    val screenInk = when {
        frame.emotion == RobotEmotion.ERROR -> StatusError
        displayStyle == DisplayStyle.OLED_128X64 -> TextPrimary
        displayStyle == DisplayStyle.TFT_240X240 -> PreviewTftInk
        else -> PreviewMatrixInk
    }
    val statusColor = when {
        frame.listening -> SignalAmber
        frame.speaking -> SignalGreen
        frame.emotion == RobotEmotion.ERROR -> StatusError
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(screenBg)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            .semantics { contentDescription = "ESP32 text output preview" }
    ) {
        // Metadata header row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = "${displayStyle.resolution}  •  ${frame.emotion.tag.uppercase()}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "${frame.sampleRate / 1000}kHz  •  ${frame.source}",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Exact wrapped ESP32 display lines
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            val lines = frame.lines.ifEmpty { listOf("READY") }
            lines.take(displayStyle.maxRows).forEach { line ->
                Text(
                    text = line,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    color = screenInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Minimal audio level meter (only highlights when speaking/listening)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp)
                .padding(horizontal = 14.dp, vertical = 4.dp)
        ) {
            val bars = frame.waveform.ifEmpty { List(24) { 0.08f } }
            val active = frame.speaking || frame.listening
            val slot = size.width / bars.size
            val barWidth = (slot * 0.55f).coerceAtLeast(2f)
            bars.forEachIndexed { index, raw ->
                val amp = if (active) {
                    (raw * 0.5f + audioLevel * 0.65f).coerceIn(0.12f, 1f)
                } else {
                    (raw * 0.35f).coerceIn(0.08f, 0.35f)
                }
                val h = size.height * amp
                drawRoundRect(
                    color = if (active) statusColor.copy(alpha = 0.85f) else screenInk.copy(alpha = 0.16f),
                    topLeft = Offset(index * slot, (size.height - h) / 2f),
                    size = Size(barWidth, h),
                    cornerRadius = CornerRadius(1.5f, 1.5f)
                )
            }
        }
    }
}
