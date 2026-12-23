package com.parthmule.transcriber.ui

import android.media.MediaPlayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val POSITION_UPDATE_MS = 200L

/** Playback place and speed, kept by the screen so they outlive the player itself. */
class PlaybackMemory(var positionMs: Int = 0, speed: Float = 1f) {
    var speed by mutableFloatStateOf(speed)

    companion object {
        val Saver = listSaver<PlaybackMemory, Any>(
            save = { listOf(it.positionMs, it.speed) },
            restore = { PlaybackMemory(it[0] as Int, it[1] as Float) },
        )
    }
}

/** The parts of a media player that [AudioPlayerController] uses. */
internal interface AudioEngine {
    val positionMs: Int
    fun start(): Boolean
    fun pause()
    fun seekTo(positionMs: Int)

    /** Starts a paused player, so this must only be called during playback. */
    fun setSpeed(speed: Float)
    fun release()
}

/** Playback of one recording, shared by the player card and the timestamps. Main thread only. */
internal class AudioPlayerController(private val memory: PlaybackMemory) {
    var isPlaying by mutableStateOf(false)
        private set
    var isPrepared by mutableStateOf(false)
        private set
    var durationMs by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val speed: Float get() = memory.speed

    private val position = MutableStateFlow(memory.positionMs)

    /** Changes several times a second during playback, so read it as low in the UI as possible. */
    val currentPositionMs: StateFlow<Int> = position.asStateFlow()

    private var engine: AudioEngine? = null
    private var playWhenPrepared = false

    fun attach(engine: AudioEngine) {
        this.engine = engine
    }

    fun onPrepared(durationMs: Int) {
        this.durationMs = durationMs.coerceAtLeast(0)
        isPrepared = true
        error = null
        if (memory.positionMs > 0) seekTo(memory.positionMs)
        if (playWhenPrepared) play()
        playWhenPrepared = false
    }

    fun onCompleted() {
        isPlaying = false
        setPosition(durationMs)
    }

    fun onFailed(message: String) {
        isPlaying = false
        isPrepared = false
        error = message
    }

    fun playFrom(ms: Int) {
        if (error != null) return
        if (!isPrepared) {
            setPosition(ms.coerceAtLeast(0))
            playWhenPrepared = true
            return
        }
        seekTo(ms)
        if (!isPlaying) play()
    }

    fun seekTo(ms: Int) {
        if (!isPrepared) return
        val target = ms.coerceIn(0, if (durationMs > 0) durationMs else Int.MAX_VALUE)
        engine?.seekTo(target)
        setPosition(target)
        applySpeed()
    }

    fun togglePlayback() {
        if (!isPrepared) return
        if (isPlaying) {
            engine?.pause()
            isPlaying = false
            return
        }
        if (durationMs > 0 && position.value >= durationMs) seekTo(0)
        play()
    }

    fun cycleSpeed() {
        memory.speed = nextPlaybackSpeed(memory.speed)
        applySpeed()
    }

    /** Reads the position from the player. Called regularly during playback. */
    fun tick() {
        if (isPlaying) engine?.let { setPosition(it.positionMs) }
    }

    fun release() {
        isPlaying = false
        isPrepared = false
        engine?.release()
        engine = null
    }

    private fun play() {
        isPlaying = engine?.start() == true
        applySpeed()
    }

    private fun applySpeed() {
        if (isPlaying) engine?.setSpeed(memory.speed)
    }

    private fun setPosition(ms: Int) {
        memory.positionMs = ms
        position.value = ms
    }
}

private class MediaPlayerEngine(private val player: MediaPlayer) : AudioEngine {
    private var lastPositionMs = 0

    override val positionMs: Int
        get() {
            lastPositionMs = runCatching { player.currentPosition }.getOrDefault(lastPositionMs)
            return lastPositionMs
        }

    override fun start(): Boolean = runCatching { player.start() }.isSuccess

    override fun pause() {
        runCatching { player.pause() }
    }

    override fun seekTo(positionMs: Int) {
        lastPositionMs = positionMs
        runCatching { player.seekTo(positionMs) }
    }

    override fun setSpeed(speed: Float) {
        // Some Samsung and HONOR devices reject a new PlaybackParams, so the player's own is reused.
        runCatching {
            player.playbackParams = player.playbackParams.apply {
                this.speed = speed
                pitch = 1.0f
            }
        }
    }

    override fun release() {
        runCatching { if (player.isPlaying) player.stop() }
        runCatching { player.release() }
    }
}

/** A player for [audioFile] that is released when it leaves the composition. */
@Composable
internal fun rememberAudioPlayer(audioFile: File, memory: PlaybackMemory): AudioPlayerController {
    val controller = remember(audioFile.absolutePath, memory) { AudioPlayerController(memory) }

    DisposableEffect(controller) {
        val player = MediaPlayer()
        controller.attach(MediaPlayerEngine(player))
        player.setOnPreparedListener { controller.onPrepared(it.duration) }
        player.setOnCompletionListener { controller.onCompleted() }
        player.setOnErrorListener { _, _, _ ->
            controller.onFailed("Unable to play this audio file.")
            true
        }
        runCatching {
            player.setDataSource(audioFile.absolutePath)
            player.prepareAsync()
        }.onFailure { controller.onFailed("Unable to open this audio file.") }
        onDispose { controller.release() }
    }

    LaunchedEffect(controller, controller.isPlaying) {
        while (controller.isPlaying) {
            controller.tick()
            delay(POSITION_UPDATE_MS)
        }
    }
    return controller
}
