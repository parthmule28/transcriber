package com.parthmule.transcriber.storage

import java.io.File
import java.io.InputStream

/** Copies shared or picked audio into the app. Returns null, leaving no file behind, if that fails. */
internal fun copyImportedAudio(destination: File, openInput: () -> InputStream?): File? {
    return try {
        destination.parentFile?.mkdirs()
        val input = openInput() ?: return null
        input.use { src -> destination.outputStream().use { dst -> src.copyTo(dst) } }
        destination.takeIf { it.length() > 0L } ?: run {
            destination.delete()
            null
        }
    } catch (_: Exception) {
        destination.delete()
        null
    }
}
