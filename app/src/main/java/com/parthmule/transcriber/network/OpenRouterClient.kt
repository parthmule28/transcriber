package com.parthmule.transcriber.network

import android.util.Log
import com.parthmule.transcriber.data.CuratedSttModels
import com.parthmule.transcriber.domain.SpeakerSegments
import com.parthmule.transcriber.domain.TimedWord
import com.parthmule.transcriber.domain.TranscriptSegmentData
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
 *
 * @param labelSpeakers ask for speaker labels where the model supports them
 */
class OpenRouterClient(
    baseUrl: String = DEFAULT_BASE_URL,
    httpClient: OkHttpClient = defaultHttpClient(),
    private val labelSpeakers: Boolean = true,
) : TranscriptionApi {

    private val normalizedBaseUrl = baseUrl.trimEnd('/') + "/"
    private val http = OpenRouterHttp(httpClient)

    // What models refused, so that a long job does not upload every chunk twice. Speakers are
    // given up first, because timestamps usually still work without them.
    private val modelsWithoutSpeakers: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val plainJsonModels: MutableSet<String> = ConcurrentHashMap.newKeySet()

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
        val curated = CuratedSttModels.ALL.firstOrNull { it.id == model } ?: throw OpenRouterException.InvalidRequest()
        val chunk = ChunkUpload(apiKey, audioFile, mimeType, model, language)
        if (!curated.supportsVerboseJson || model in plainJsonModels) return upload(chunk)

        val asksForSpeakers = curated.supportsDiarization && labelSpeakers && model !in modelsWithoutSpeakers
        val timing = buildList {
            add("response_format" to "verbose_json")
            add("timestamp_granularities[]" to "segment")
            if (asksForSpeakers) add("diarize" to "true")
        }
        return try {
            upload(chunk, timing)
        } catch (error: OpenRouterException) {
            // Only some providers of a model label speakers. If none is up, the answer can be 404.
            val isRejected = error is OpenRouterException.InvalidRequest ||
                (asksForSpeakers && error is OpenRouterException.ModelUnavailable)
            if (!isRejected) throw error
            // Remembered only if this works; otherwise the audio itself was refused.
            upload(chunk).also { (if (asksForSpeakers) modelsWithoutSpeakers else plainJsonModels) += model }
        }
    }

    private class ChunkUpload(
        val apiKey: String,
        val audioFile: File,
        val mimeType: String,
        val model: String,
        val language: String?,
    )

    private suspend fun upload(
        chunk: ChunkUpload,
        extraFields: List<Pair<String, String>> = emptyList(),
    ): ChunkTranscriptionResult {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                name = "file",
                filename = chunk.audioFile.name,
                body = chunk.audioFile.asRequestBody(chunk.mimeType.toMediaType()),
            )
            .addFormDataPart("model", chunk.model)
            .addFormDataPart("provider", ZDR_PROVIDER_PREFERENCES)
            .addFormDataPart("temperature", "0")
            .apply {
                if (!chunk.language.isNullOrBlank()) {
                    addFormDataPart("language", chunk.language)
                }
                for ((name, value) in extraFields) addFormDataPart(name, value)
            }
            .build()

        val request = Request.Builder()
            .url(normalizedBaseUrl + "audio/transcriptions")
            .header("Authorization", "Bearer ${chunk.apiKey}")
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
            segments = SpeakerSegments.build(text, parseWords(root), parseSegments(root)),
        )
    }

    private fun parseSegments(root: JsonObject): List<TranscriptSegmentData> =
        (root["segments"] as? JsonArray).orEmpty().mapNotNull { element ->
            val segment = element as? JsonObject ?: return@mapNotNull null
            TranscriptSegmentData(
                startSeconds = segment.doubleOrNull("start") ?: return@mapNotNull null,
                endSeconds = segment.doubleOrNull("end") ?: return@mapNotNull null,
                text = segment.stringOrNull("text")?.trim() ?: return@mapNotNull null,
                speakerId = segment.speakerId(),
            )
        }

    private fun parseWords(root: JsonObject): List<TimedWord> =
        (root["words"] as? JsonArray).orEmpty().mapNotNull { element ->
            val word = element as? JsonObject ?: return@mapNotNull null
            if (word.stringOrNull("type") == "audio_event") return@mapNotNull null
            TimedWord(
                startSeconds = word.doubleOrNull("start") ?: return@mapNotNull null,
                endSeconds = word.doubleOrNull("end") ?: return@mapNotNull null,
                text = word.stringOrNull("word") ?: return@mapNotNull null,
                speakerId = word.speakerId(),
            )
        }

    /** "speaker_1", "1" and 1 all become "1", so every provider's labels look the same. */
    private fun JsonObject.speakerId(): String? = listOf("speaker_label", "speaker", "speaker_id")
        .firstNotNullOfOrNull { key -> (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }
        ?.let { NUMBERED_SPEAKER.matchEntire(it)?.groupValues?.get(1) ?: it }

    companion object {
        private const val TAG = "OpenRouterClient"
        private val NUMBERED_SPEAKER = Regex("(?:speaker|spk)[\\s_:-]*(\\d+)", RegexOption.IGNORE_CASE)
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
