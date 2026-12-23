package com.parthmule.transcriber.network

import android.util.Log
import com.parthmule.transcriber.data.CuratedChatModels
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

interface ChatApi {
    suspend fun complete(
        apiKey: String,
        model: String,
        messages: List<ChatMessagePayload>,
        reasoningEffort: String = "none",
        expectJsonObject: Boolean = false,
        maxTokens: Int? = null,
    ): ChatCompletionResult
}

/** OpenRouter chat client with the same zero-retention routing as [OpenRouterClient]. */
class OpenRouterChatClient(
    baseUrl: String = OpenRouterClient.DEFAULT_BASE_URL,
    httpClient: OkHttpClient = defaultHttpClient(),
) : ChatApi {

    private val url = baseUrl.trimEnd('/') + "/chat/completions"
    private val http = OpenRouterHttp(httpClient)

    override suspend fun complete(
        apiKey: String,
        model: String,
        messages: List<ChatMessagePayload>,
        reasoningEffort: String,
        expectJsonObject: Boolean,
        maxTokens: Int?,
    ): ChatCompletionResult {
        val curated = CuratedChatModels.byId(model) ?: throw OpenRouterException.InvalidRequest()
        val effort = if (curated.alwaysReasons && reasoningEffort == "none") "low" else reasoningEffort

        fun body(withOptionalFields: Boolean) = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                for (message in messages) {
                    addJsonObject {
                        put("role", message.role)
                        put("content", message.content)
                    }
                }
            }
            put("provider", PROVIDER_PREFERENCES)
            if (maxTokens != null) put("max_tokens", maxTokens)
            if (withOptionalFields) {
                putJsonObject("reasoning") {
                    put("effort", effort)
                    put("exclude", true)
                }
                if (expectJsonObject) putJsonObject("response_format") { put("type", "json_object") }
            }
        }

        return try {
            send(apiKey, body(withOptionalFields = true))
        } catch (_: OpenRouterException.InvalidRequest) {
            // Some providers reject these fields instead of ignoring them.
            send(apiKey, body(withOptionalFields = false))
        }
    }

    private suspend fun send(apiKey: String, body: JsonObject): ChatCompletionResult {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .post(SendOnceBody(body.toString().toRequestBody(JSON_MEDIA_TYPE)))
            .build()
        val startMs = System.currentTimeMillis()
        try {
            val (bodyText, generationId) = http.execute(request)
            val result = parse(http.parseObject(bodyText), generationId)
            runCatching {
                Log.d(
                    TAG,
                    "chat ok cost=${result.cost} genId=${result.generationId} " +
                        "elapsedMs=${System.currentTimeMillis() - startMs}",
                )
            }
            return result
        } catch (e: OpenRouterException) {
            runCatching {
                Log.w(
                    TAG,
                    "chat err status=${e.statusCode} type=${e.javaClass.simpleName} " +
                        "elapsedMs=${System.currentTimeMillis() - startMs}",
                )
            }
            throw e
        }
    }

    private fun parse(root: JsonObject, generationId: String?): ChatCompletionResult {
        // Providers can also fail after OpenRouter has already answered 200.
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val finishReason = choice?.stringOrNull("finish_reason")
        val content = (choice?.get("message") as? JsonObject)?.stringOrNull("content").orEmpty()
        val isCutOff = finishReason == "length" || finishReason == "content_filter"
        if (choice == null || finishReason == "error" || (content.isBlank() && !isCutOff)) {
            throw OpenRouterException.ProviderFailure(200)
        }
        val usage = root["usage"] as? JsonObject
        return ChatCompletionResult(
            content = content,
            promptTokens = usage?.intOrNull("prompt_tokens"),
            completionTokens = usage?.intOrNull("completion_tokens"),
            cachedTokens = (usage?.get("prompt_tokens_details") as? JsonObject)?.intOrNull("cached_tokens"),
            cost = usage?.doubleOrNull("cost"),
            generationId = generationId ?: root.stringOrNull("id"),
            isCutOff = isCutOff,
        )
    }

    /** Stops OkHttp from repeating a request that may already have been billed. */
    private class SendOnceBody(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    companion object {
        private const val TAG = "OpenRouterChatClient"
        private const val READ_TIMEOUT_MINUTES = 5L
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val PROVIDER_PREFERENCES = Json.parseToJsonElement(OpenRouterClient.ZDR_PROVIDER_PREFERENCES)

        /** Answers arrive all at once, so a long one keeps the connection silent for minutes. */
        fun defaultHttpClient(): OkHttpClient = OpenRouterClient.defaultHttpClient().newBuilder()
            .readTimeout(READ_TIMEOUT_MINUTES, TimeUnit.MINUTES)
            .build()
    }
}
