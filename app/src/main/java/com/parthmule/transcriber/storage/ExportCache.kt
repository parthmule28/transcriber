package com.parthmule.transcriber.storage

import java.io.File

/**
 * Temporary files handed to other apps through FileProvider. Old exports are removed so
 * readable transcript copies do not pile up.
 */
class ExportCache(private val dir: File) {
    fun write(fileName: String, content: String, nowMillis: Long): File {
        dir.mkdirs()
        dir.listFiles()?.forEach { file ->
            if (nowMillis - file.lastModified() > MAX_AGE_MILLIS) file.delete()
        }
        return File(dir, fileName).apply { writeText(content, Charsets.UTF_8) }
    }

    fun clear() {
        dir.deleteRecursively()
    }

    private companion object {
        const val MAX_AGE_MILLIS = 60 * 60 * 1000L
    }
}
