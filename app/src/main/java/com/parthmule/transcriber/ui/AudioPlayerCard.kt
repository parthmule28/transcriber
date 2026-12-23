package com.parthmule.transcriber.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun AudioPlayerCard(
    player: AudioPlayerController,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val positionMs by player.currentPositionMs.collectAsStateWithLifecycle()
    val durationMs = player.durationMs
    var isSeeking by remember(player) { mutableStateOf(false) }
    var seekDraftMs by remember(player) { mutableIntStateOf(0) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val error = player.error
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            } else {
                val shownMs = if (isSeeking) seekDraftMs else positionMs
                val maxMs = durationMs.coerceAtLeast(1)
                val canSeek = player.isPrepared && durationMs > 0
                Slider(
                    value = shownMs.coerceIn(0, maxMs).toFloat(),
                    onValueChange = { value ->
                        isSeeking = true
                        seekDraftMs = value.toInt()
                    },
                    onValueChangeFinished = {
                        player.seekTo(seekDraftMs)
                        isSeeking = false
                    },
                    valueRange = 0f..maxMs.toFloat(),
                    enabled = canSeek,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = formatDuration(shownMs / 1000.0),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = formatDuration(durationMs / 1000.0),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TextButton(
                            onClick = { player.seekTo(skipTarget(positionMs, durationMs, -SKIP_MS)) },
                            enabled = canSeek,
                            modifier = Modifier.semantics { contentDescription = "Skip back 10 seconds" },
                        ) {
                            Text("-10s")
                        }
                        FilledTonalIconButton(enabled = player.isPrepared, onClick = player::togglePlayback) {
                            if (player.isPlaying) {
                                PauseBarsIcon(
                                    color = colors.onSecondaryContainer,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .semantics { contentDescription = "Pause" },
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "Play",
                                )
                            }
                        }
                        TextButton(
                            onClick = { player.seekTo(skipTarget(positionMs, durationMs, SKIP_MS)) },
                            enabled = canSeek,
                            modifier = Modifier.semantics { contentDescription = "Skip forward 10 seconds" },
                        ) {
                            Text("+10s")
                        }
                    }
                    FilledTonalButton(
                        onClick = player::cycleSpeed,
                        enabled = player.isPrepared,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.semantics {
                            contentDescription = "Playback speed ${formatPlaybackSpeed(player.speed)}"
                        },
                    ) {
                        Text(formatPlaybackSpeed(player.speed))
                    }
                }
            }
        }
    }
}

@Composable
internal fun PauseBarsIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val barWidth = size.width * 0.28f
        val gap = size.width * 0.24f
        val leftX = (size.width - (barWidth * 2f + gap)) / 2f
        val topY = size.height * 0.14f
        val barHeight = size.height * 0.72f
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
        drawRoundRect(
            color = color,
            topLeft = Offset(leftX, topY),
            size = Size(barWidth, barHeight),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(leftX + barWidth + gap, topY),
            size = Size(barWidth, barHeight),
            cornerRadius = radius,
        )
    }
}
