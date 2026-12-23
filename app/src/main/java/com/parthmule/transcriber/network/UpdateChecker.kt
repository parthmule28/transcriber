package com.parthmule.transcriber.network

import com.parthmule.transcriber.data.ApiKeyStore
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** A published release; [version] has no leading `v`. */
data class Release(
    val version: String,
    val downloadUrl: String,
    val notesPreview: String? = null,
)

sealed interface UpdateCheckResult {
    data class Available(val release: Release) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object Failed : UpdateCheckResult
}

object SemVer {
    private class Version(val core: List<Int>, val isPreRelease: Boolean)

    /**
     * Compares major/minor/patch numerically; a pre-release sorts before its final release.
     * Malformed versions compare as equal so they never trigger an update prompt.
     */
    fun compare(current: String, latest: String): Int {
        val a = parse(current) ?: return 0
        val b = parse(latest) ?: return 0
        for (i in 0 until CORE_PARTS) {
            val order = a.core[i].compareTo(b.core[i])
            if (order != 0) return order
        }
        return b.isPreRelease.compareTo(a.isPreRelease)
    }

    fun isValid(version: String): Boolean = parse(version) != null

    private fun parse(raw: String): Version? {
        val version = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        val parts = version.substringBefore('-').split('.')
        if (parts.size > CORE_PARTS) return null
        val numbers = parts.map { part ->
            part.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull() ?: return null
        }
        return Version(
            core = numbers + List(CORE_PARTS - numbers.size) { 0 },
            isPreRelease = '-' in version,
        )
    }

    private const val CORE_PARTS = 3
}

/**
 * Looks up the latest GitHub release anonymously. It has its own HTTP client and never
 * receives the OpenRouter key.
 */
class UpdateChecker(
    baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private val latestReleaseUrl = baseUrl.trimEnd('/') + "/repos/parthmule28/transcriber/releases/latest"

    /** Returns the latest release, or null if it could not be fetched or understood. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(latestReleaseUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Transcriber-Android")
            .build()
        fetchBody(request)?.let(::parseRelease)
    }

    /**
     * Checks now and updates the cache in [store]. The attempt is recorded before the request,
     * so failures are throttled too, and a failure keeps the last cached release.
     */
    suspend fun refresh(store: ApiKeyStore, installedVersion: String, nowMillis: Long): UpdateCheckResult {
        store.recordUpdateCheckAttempt(nowMillis)
        val release = check() ?: return UpdateCheckResult.Failed
        store.cacheLatestRelease(release)
        return if (SemVer.compare(installedVersion, release.version) < 0) {
            UpdateCheckResult.Available(release)
        } else {
            UpdateCheckResult.UpToDate
        }
    }

    private suspend fun fetchBody(request: Request): String? =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val body = response.use { res ->
                        try {
                            if (res.isSuccessful) res.body?.string() else null
                        } catch (_: IOException) {
                            null
                        }
                    }
                    continuation.resume(body)
                }
            })
        }

    private fun parseRelease(body: String): Release? {
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null

        val version = root.string("tag_name")?.trim()?.removePrefix("v")?.takeIf(SemVer::isValid) ?: return null
        val apkUrl = (root["assets"] as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>()
            .firstOrNull { it.string("name").orEmpty().endsWith(".apk", ignoreCase = true) }
            ?.string("browser_download_url")
        val downloadUrl = listOfNotNull(apkUrl, root.string("html_url")).firstOrNull(::isTrustedUrl) ?: return null

        return Release(version, downloadUrl, previewNotes(root.string("body")))
    }

    private fun previewNotes(notes: String?): String? {
        val trimmed = notes?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.length <= MAX_NOTES_CHARS) trimmed else trimmed.take(MAX_NOTES_CHARS).trimEnd() + "…"
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        const val DEFAULT_BASE_URL = "https://api.github.com"
        private const val MAX_NOTES_CHARS = 300

        /** Only HTTPS github.com links may be handed to the browser. */
        fun isTrustedUrl(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            return parsed.isHttps && parsed.host == "github.com"
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}
