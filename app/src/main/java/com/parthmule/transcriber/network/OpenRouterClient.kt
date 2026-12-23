package com.parthmule.transcriber.network

import android.util.Log
import com.parthmule.transcriber.data.CuratedSttModels
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response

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
    private val httpClient: OkHttpClient = defaultHttpClient(),
) : TranscriptionApi {

    private val normalizedBaseUrl = baseUrl.trimEnd('/') + "/"
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun checkKey(apiKey: String): KeyStatus {
        val request = Request.Builder()
            .url(normalizedBaseUrl + "key")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()

        val (bodyText, _) = executeRequest(request)
        val root = parseObject(bodyText)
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

        val (bodyText, _) = executeRequest(request)
        val root = parseObject(bodyText)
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
            executeRequest(request)
        } catch (e: OpenRouterException) {
            runCatching {
                Log.w(
                    TAG,
                    "transcribe err status=${e.statusCode} type=${e.javaClass.simpleName} retryAfter=${e.retryAfterSeconds} elapsedMs=${System.currentTimeMillis() - startMs}",
                )
            }
            throw e
        }
        val root = parseObject(bodyText)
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

    private suspend fun executeRequest(request: Request): Pair<String, String?> =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }

            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isCancelled) return
                    runCatching { Log.w(TAG, "http io failure io=${e.javaClass.simpleName}") }
                    val mapped = if (e is SocketTimeoutException) {
                        OpenRouterException.Timeout(statusCode = null)
                    } else {
                        OpenRouterException.NetworkFailure()
                    }
                    continuation.resumeWithException(mapped)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val bodyText = try {
                            res.body?.string().orEmpty()
                        } catch (_: IOException) {
                            continuation.resumeWithException(OpenRouterException.NetworkFailure())
                            return
                        }

                        if (!res.isSuccessful) {
                            val retryAfter = res.header("Retry-After")?.trim()?.toDoubleOrNull()
                                ?.takeIf { it.isFinite() && it >= 0.0 }
                            continuation.resumeWithException(
                                mapHttpError(res.code, bodyText, retryAfter),
                            )
                            return
                        }

                        continuation.resume(bodyText to res.header("X-Generation-Id"))
                    }
                }
            })
        }

    private fun mapHttpError(
        statusCode: Int,
        bodyText: String,
        retryAfter: Double?,
    ): OpenRouterException {
        val isInFlightBudget = statusCode == 402 && isInFlightBudgetError(bodyText, retryAfter)
        if (isInFlightBudget) {
            return OpenRouterException.InFlightBudget(retryAfterSeconds = retryAfter)
        }

        return when (statusCode) {
            400 -> OpenRouterException.InvalidRequest(statusCode)
            401 -> OpenRouterException.InvalidKey()
            402 -> OpenRouterException.InsufficientCredits()
            403 -> OpenRouterException.Forbidden()
            408 -> OpenRouterException.Timeout(statusCode)
            429 -> OpenRouterException.RateLimited(retryAfterSeconds = retryAfter)
            in 500..599 -> OpenRouterException.ProviderFailure(statusCode)
            else -> OpenRouterException.ProviderFailure(statusCode)
        }
    }

    private fun isInFlightBudgetError(bodyText: String, retryAfter: Double?): Boolean {
        if (retryAfter != null) return true
        val errorObj = try {
            val root = json.parseToJsonElement(bodyText) as? JsonObject
            root?.get("error") as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return false

        val metadata = errorObj["metadata"] as? JsonObject
        val limitSource = metadata?.stringOrNull("limit_source")
        if (limitSource in IN_FLIGHT_LIMIT_SOURCES) return true

        val loweredMessage = errorObj.stringOrNull("message")?.lowercase().orEmpty()
        return "in-flight" in loweredMessage || "in_flight" in loweredMessage
    }

    private fun parseObject(bodyText: String): JsonObject {
        return try {
            json.parseToJsonElement(bodyText).jsonObject
        } catch (_: Exception) {
            throw OpenRouterException.ProviderFailure(200)
        }
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.doubleOrNull(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    companion object {
        private const val TAG = "OpenRouterClient"
        const val DEFAULT_BASE_URL = "https://openrouter.ai/api/v1/"
        const val ZDR_PROVIDER_PREFERENCES = """{"zdr":true,"data_collection":"deny","sort":"price"}"""

        private val IN_FLIGHT_LIMIT_SOURCES = setOf(
            "openrouter_in_flight_budget",
            "in_flight_budget_exhausted",
        )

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
