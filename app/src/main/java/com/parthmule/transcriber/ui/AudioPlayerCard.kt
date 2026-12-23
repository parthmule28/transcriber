package com.parthmule.transcriber.ui

import android.media.MediaPlayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.delay

@Composable
fun AudioPlayerCard(
    audioFile: File,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var mediaPlayer by remember(audioFile.absolutePath) { mutableStateOf<MediaPlayer?>(null) }
    var isPrepared by remember(audioFile.absolutePath) { mutableStateOf(false) }
    var isPlaying by remember(audioFile.absolutePath) { mutableStateOf(false) }
    var durationMs by remember(audioFile.absolutePath) { mutableIntStateOf(0) }
    var positionMs by remember(audioFile.absolutePath) { mutableIntStateOf(0) }
    var isSeeking by remember(audioFile.absolutePath) { mutableStateOf(false) }
    var seekDraftMs by remember(audioFile.absolutePath) { mutableIntStateOf(0) }
    var loadError by remember(audioFile.absolutePath) { mutableStateOf<String?>(null) }

    DisposableEffect(audioFile.absolutePath) {
        val player = MediaPlayer()
        mediaPlayer = player
        player.setOnPreparedListener { mp ->
            durationMs = mp.duration.coerceAtLeast(0)
            isPrepared = true
            loadError = null
        }
        player.setOnCompletionListener {
            isPlaying = false
            positionMs = durationMs
        }
        player.setOnErrorListener { _, _, _ ->
            isPlaying = false
            isPrepared = false
            loadError = "Unable to play this audio file."
            true
        }
        runCatching {
            player.setDataSource(audioFile.absolutePath)
            player.prepareAsync()
        }.onFailure {
            isPrepared = false
            loadError = "Unable to open this audio file."
        }

        onDispose {
            runCatching {
                if (player.isPlaying) player.stop()
            }
            runCatching { player.release() }
            mediaPlayer = null
        }
    }

    LaunchedEffect(isPlaying, isSeeking, mediaPlayer) {
        val player = mediaPlayer ?: return@LaunchedEffect
        while (isPlaying) {
            if (!isSeeking) {
                positionMs = runCatching { player.currentPosition }.getOrDefault(positionMs)
            }
            delay(200L)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (loadError != null) {
                Text(
                    text = loadError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalIconButton(
                        enabled = isPrepared,
                        onClick = {
                            val player = mediaPlayer ?: return@FilledTonalIconButton
                            if (isPlaying) {
                                runCatching { player.pause() }
                                isPlaying = false
                            } else {
                                if (durationMs > 0 && positionMs >= durationMs) {
                                    runCatching { player.seekTo(0) }
                                    positionMs = 0
                                }
                                runCatching {
                                    player.start()
                                    isPlaying = true
                                }
                            }
                        },
                    ) {
                        if (isPlaying) {
                            PauseBarsIcon(
                                color = colors.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Play",
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        val shownMs = if (isSeeking) seekDraftMs else positionMs
                        val maxMs = durationMs.coerceAtLeast(1)
                        Slider(
                            value = shownMs.coerceIn(0, maxMs).toFloat(),
                            onValueChange = { value ->
                                isSeeking = true
                                seekDraftMs = value.toInt()
                            },
                            onValueChangeFinished = {
                                val target = seekDraftMs
                                mediaPlayer?.let { runCatching { it.seekTo(target) } }
                                positionMs = target
                                isSeeking = false
                            },
                            valueRange = 0f..maxMs.toFloat(),
                            enabled = isPrepared && durationMs > 0,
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
                    }
                }
            }
        }
    }
}

@Composable
private fun PauseBarsIcon(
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
