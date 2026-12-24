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
    private val log: (priority: Int, line: String) -> Unit = { priority, line ->
        runCatching { Log.println(priority, TAG, line) }
    },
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
            send(apiKey, model, body(withOptionalFields = true))
        } catch (_: OpenRouterException.InvalidRequest) {
            // Some providers reject these fields instead of ignoring them.
            send(apiKey, model, body(withOptionalFields = false))
        }
    }

    private suspend fun send(apiKey: String, model: String, body: JsonObject): ChatCompletionResult {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .post(SendOnceBody(body.toString().toRequestBody(JSON_MEDIA_TYPE)))
            .build()
        val startMs = System.currentTimeMillis()
        var metadata: ResponseMetadata? = null
        // Some phones hide everything below a warning.
        fun logEnd(outcome: String, isProblem: Boolean) = log(
            if (isProblem) Log.WARN else Log.INFO,
            listOfNotNull(
                "chat $outcome model=$model", metadata?.toLog(), "elapsedMs=${System.currentTimeMillis() - startMs}",
            ).joinToString(" "),
        )
        try {
            val (bodyText, generationId) = http.execute(request)
            // Logged even if the body cannot be read, to look up what it cost.
            metadata = ResponseMetadata(JsonObject(emptyMap()), generationId)
            val root = http.parseObject(bodyText)
            val answer = ResponseMetadata(root, generationId).also { metadata = it }
            val result = parse(root, answer)
            logEnd("ok", isProblem = result.isCutOff)
            return result
        } catch (e: OpenRouterException) {
            logEnd("err status=${e.statusCode} type=${e.javaClass.simpleName}", isProblem = true)
            throw e
        }
    }

    private fun parse(root: JsonObject, metadata: ResponseMetadata): ChatCompletionResult {
        // Providers can also fail after OpenRouter has already answered 200.
        val choice = root.firstChoice()
        val content = (choice?.get("message") as? JsonObject)?.stringOrNull("content").orEmpty()
        if (choice == null || metadata.finishReason == "error" || (content.isBlank() && !metadata.isCutOff)) {
            throw OpenRouterException.ProviderFailure(200)
        }
        return ChatCompletionResult(
            content = content,
            promptTokens = metadata.promptTokens,
            completionTokens = metadata.completionTokens,
            cachedTokens = metadata.cachedTokens,
            cost = metadata.cost,
            generationId = metadata.generationId,
            isCutOff = metadata.isCutOff,
        )
    }

    /** Everything about a response that is safe to log: how it ended and what it used, never its text. */
    private class ResponseMetadata(root: JsonObject, generationId: String?) {
        private val choice = root.firstChoice()
        private val usage = root["usage"] as? JsonObject
        private val provider = root.stringOrNull("provider")
        private val nativeFinishReason = choice?.stringOrNull("native_finish_reason")
        val finishReason = choice?.stringOrNull("finish_reason")
        val promptTokens = usage?.intOrNull("prompt_tokens")
        val completionTokens = usage?.intOrNull("completion_tokens")
        val cachedTokens = (usage?.get("prompt_tokens_details") as? JsonObject)?.intOrNull("cached_tokens")
        val cost = usage?.doubleOrNull("cost")
        val generationId = generationId ?: root.stringOrNull("id")

        /** Only "stop" means the model finished. A connection that broke early can give no reason at all. */
        val isCutOff = finishReason != "stop"

        fun toLog(): String =
            "provider=${safe(provider, PROVIDER_NAME)} finishReason=${safe(finishReason)} " +
                "nativeFinishReason=${safe(nativeFinishReason)} promptTokens=$promptTokens " +
                "completionTokens=$completionTokens cachedTokens=$cachedTokens cost=$cost " +
                "isCutOff=$isCutOff genId=${safe(generationId)}"

        /** The server chooses these values, so anything that does not look like a name or code stays out. */
        private fun safe(value: String?, shape: Regex = CODE): String? =
            if (value == null || shape.matches(value)) value else "other"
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
        private val CODE = Regex("[A-Za-z0-9_.:-]{1,80}")
        private val PROVIDER_NAME = Regex("[A-Za-z0-9_.&()/ -]{1,40}")
        private const val READ_TIMEOUT_MINUTES = 5L
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val PROVIDER_PREFERENCES = Json.parseToJsonElement(OpenRouterClient.ZDR_PROVIDER_PREFERENCES)

        /** Answers arrive all at once, so a long one keeps the connection silent for minutes. */
        fun defaultHttpClient(): OkHttpClient = OpenRouterClient.defaultHttpClient().newBuilder()
            .readTimeout(READ_TIMEOUT_MINUTES, TimeUnit.MINUTES)
            .build()
    }
}

private fun JsonObject.firstChoice(): JsonObject? = (this["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
