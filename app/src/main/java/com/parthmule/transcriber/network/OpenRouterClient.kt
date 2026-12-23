package com.parthmule.transcriber.network

import android.util.Log
import com.parthmule.transcriber.data.CuratedSttModels
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody

interface TranscriptionApi {
    suspend fun checkKey(apiKey: String): KeyStatus
    suspend fun listAvailableModels(apiKey: String): List<String>
    suspend fun transcribeChunk(
        apiKey: String,
        audioFile: File,
        mimeType: String,
        model: String,
        language: String? = null,
    ): ChunkTranscriptionResult
}

/**
 * OpenRouter Speech-to-Text client using multipart uploads with explicit ZDR routing
 * (`provider={"zdr":true,"data_collection":"deny"}`).
 */
class OpenRouterClient(
    baseUrl: String = DEFAULT_BASE_URL,
    httpClient: OkHttpClient = defaultHttpClient(),
) : TranscriptionApi {

    private val normalizedBaseUrl = baseUrl.trimEnd('/') + "/"
    private val http = OpenRouterHttp(httpClient)

    override suspend fun checkKey(apiKey: String): KeyStatus {
        val request = Request.Builder()
            .url(normalizedBaseUrl + "key")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()

        val (bodyText, _) = http.execute(request)
        val root = http.parseObject(bodyText)
        val data = root["data"] as? JsonObject ?: throw OpenRouterException.ProviderFailure(200)
        val dataPolicy = data["data_policy"] as? JsonObject
        val zdrRequired = dataPolicy?.get("zdr_required") as? JsonObject

        return KeyStatus(
            label = data.stringOrNull("label"),
            limitRemaining = data.doubleOrNull("limit_remaining"),
            usage = data.doubleOrNull("usage"),
            zdrEnforcedForOpenAi = zdrRequired?.booleanOrNull("openai"),
        )
    }

    override suspend fun listAvailableModels(apiKey: String): List<String> {
        val url = (normalizedBaseUrl + "models/user").toHttpUrl()
            .newBuilder()
            .addQueryParameter("output_modalities", "transcription")
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()

        val (bodyText, _) = http.execute(request)
        val root = http.parseObject(bodyText)
        val data = root["data"] as? JsonArray ?: throw OpenRouterException.ProviderFailure(200)
        val availableIds = data
            .mapNotNull { (it as? JsonObject)?.stringOrNull("id") }
            .toSet()

        return CuratedSttModels.ALL
            .map { it.id }
            .filter { it in availableIds }
    }

    override suspend fun transcribeChunk(
        apiKey: String,
        audioFile: File,
        mimeType: String,
        model: String,
        language: String?,
    ): ChunkTranscriptionResult {
        if (model !in CuratedSttModels.IDS) {
            throw OpenRouterException.InvalidRequest()
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                name = "file",
                filename = audioFile.name,
                body = audioFile.asRequestBody(mimeType.toMediaType()),
            )
            .addFormDataPart("model", model)
            .addFormDataPart("provider", ZDR_PROVIDER_PREFERENCES)
            .addFormDataPart("temperature", "0")
            .apply {
                if (!language.isNullOrBlank()) {
                    addFormDataPart("language", language)
                }
            }
            .build()

        val request = Request.Builder()
            .url(normalizedBaseUrl + "audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(multipart)
            .build()

        val startMs = System.currentTimeMillis()
        val (bodyText, generationId) = try {
            http.execute(request)
        } catch (e: OpenRouterException) {
            runCatching {
                Log.w(
                    TAG,
                    "transcribe err status=${e.statusCode} type=${e.javaClass.simpleName} retryAfter=${e.retryAfterSeconds} elapsedMs=${System.currentTimeMillis() - startMs}",
                )
            }
            throw e
        }
        val root = http.parseObject(bodyText)
        val text = root.stringOrNull("text") ?: throw OpenRouterException.ProviderFailure(200)
        val rawUsage = root["usage"] as? JsonObject
        val usage = rawUsage?.let {
            TranscriptionUsage(
                seconds = it.doubleOrNull("seconds"),
                cost = it.doubleOrNull("cost"),
            )
        }
        runCatching {
            Log.d(
                TAG,
                "transcribe ok seconds=${usage?.seconds} cost=${usage?.cost} genId=$generationId elapsedMs=${System.currentTimeMillis() - startMs}",
            )
        }

        return ChunkTranscriptionResult(
            text = text,
            usage = usage,
            generationId = generationId,
        )
    }

    companion object {
        private const val TAG = "OpenRouterClient"
        const val DEFAULT_BASE_URL = "https://openrouter.ai/api/v1/"
        const val ZDR_PROVIDER_PREFERENCES = """{"zdr":true,"data_collection":"deny","sort":"price"}"""

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(75, TimeUnit.SECONDS)
            .writeTimeout(75, TimeUnit.SECONDS)
            // A redirect could send private audio to another server.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
