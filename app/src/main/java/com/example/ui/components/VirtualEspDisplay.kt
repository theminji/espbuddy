package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import com.example.ui.theme.M3EMotion
import com.example.ui.theme.PreviewMatrixBg
import com.example.ui.theme.PreviewMatrixInk
import com.example.ui.theme.PreviewOledBg
import com.example.ui.theme.PreviewOledInk
import com.example.ui.theme.PreviewTftBg
import com.example.ui.theme.PreviewTftInk
import com.example.ui.theme.SignalAmberDark
import com.example.ui.theme.SignalGreenDark
import com.example.ui.theme.StatusErrorDark

/**
 * Material 3 Expressive hardware bezel preview displaying the exact wrapped lines,
 * emotion tag, and live audio waveform delivered to the ESP32 display.
 */
@Composable
fun EspOutputPreview(
    frame: EspDisplayFrame,
    displayStyle: DisplayStyle,
    audioLevel: Float,
    modifier: Modifier = Modifier
) {
    val targetBg = when (displayStyle) {
        DisplayStyle.OLED_128X64 -> PreviewOledBg
        DisplayStyle.TFT_240X240 -> PreviewTftBg
        DisplayStyle.LED_MATRIX -> PreviewMatrixBg
    }
    val screenBg by animateColorAsState(
        targetValue = targetBg,
        animationSpec = M3EMotion.effectsSpring(),
        label = "esp_screen_bg"
    )
    val screenInk by animateColorAsState(
        targetValue = when {
            frame.emotion == RobotEmotion.ERROR -> StatusErrorDark
            displayStyle == DisplayStyle.OLED_128X64 -> PreviewOledInk
            displayStyle == DisplayStyle.TFT_240X240 -> PreviewTftInk
            else -> PreviewMatrixInk
        },
        animationSpec = M3EMotion.effectsSpring(),
        label = "esp_screen_ink"
    )
    val statusColor by animateColorAsState(
        targetValue = when {
            frame.listening -> SignalAmberDark
            frame.speaking -> SignalGreenDark
            frame.emotion == RobotEmotion.ERROR -> StatusErrorDark
            else -> screenInk.copy(alpha = 0.55f)
        },
        animationSpec = M3EMotion.effectsSpring(),
        label = "esp_status_color"
    )
    val smoothLevel by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = M3EMotion.spatialSpring(),
        label = "esp_audio_level"
    )

    val bezelContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh

    Surface(
        shape = RoundedCornerShape(30.dp),
        color = bezelContainerColor,
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "ESP32 text output preview" }
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Pill metadata row sitting in the expressive outer bezel
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .clip(PillShape)
                        .background(screenBg.copy(alpha = 0.9f))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(ScallopBadgeShape(lobes = 6, depthFraction = 0.14f))
                            .background(statusColor)
                    )
                    Text(
                        text = "${displayStyle.resolution}  •  ${frame.emotion.tag.uppercase()}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = screenInk.copy(alpha = 0.92f)
                    )
                }

                Text(
                    text = "${frame.sampleRate / 1000}kHz  •  ${frame.source}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(PillShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }

            // Recessed hardware display glass
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(screenBg)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val lines = frame.lines.ifEmpty { listOf("READY") }
                    lines.take(displayStyle.maxRows).forEach { line ->
                        Text(
                            text = line,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.Medium,
                            color = screenInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Rounded expressive waveform visualizer bars
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                ) {
                    val bars = frame.waveform.ifEmpty { List(24) { 0.10f } }
                    val active = frame.speaking || frame.listening
                    val slot = size.width / bars.size
                    val barWidth = (slot * 0.62f).coerceAtLeast(3f)
                    bars.forEachIndexed { index, raw ->
                        val amp = if (active) {
                            (raw * 0.55f + smoothLevel * 0.72f).coerceIn(0.16f, 1f)
                        } else {
                            (raw * 0.38f).coerceIn(0.12f, 0.36f)
                        }
                        val h = size.height * amp
                        drawRoundRect(
                            color = if (active) statusColor else screenInk.copy(alpha = 0.22f),
                            topLeft = Offset(
                                x = index * slot + (slot - barWidth) / 2f,
                                y = (size.height - h) / 2f
                            ),
                            size = Size(barWidth, h),
                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                        )
                    }
                }
            }
        }
    }
}
