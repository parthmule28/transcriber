package com.parthmule.transcriber.domain

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.putJsonArray

data class TranscriptSummaryContent(
    val suggestedTitle: String?,
    val overview: String,
    val keyPoints: List<String>,
    val actionItems: List<String>,
) {
    val isEmpty: Boolean
        get() = overview.isEmpty() && keyPoints.isEmpty() && actionItems.isEmpty()
}

/** Reads a model's summary answer, which is usually but not always the JSON it was asked for. */
object TranscriptSummaryParser {
    private const val MAX_TITLE_CHARS = 80
    private const val KEY_POINTS = "key_points"
    private const val ACTION_ITEMS = "action_items"
    private val WHITESPACE = Regex("\\s+")
    private val CODE_FENCE = Regex("^```\\w*\\s*|\\s*```$")
    private val BULLET = Regex("^[-*•]\\s+")

    /** Prose becomes the overview; JSON that cannot be read gives an empty summary. */
    fun parse(content: String): TranscriptSummaryContent {
        val text = content.trim().replace(CODE_FENCE, "").trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        val json = (if (start in 0..end) parseObject(text.substring(start, end + 1)) else null)
            ?: return TranscriptSummaryContent(null, if (start == 0) "" else text, emptyList(), emptyList())
        return TranscriptSummaryContent(
            suggestedTitle = json["suggested_title"].asText()
                .replace(WHITESPACE, " ")
                .trim(' ', '"', '“', '”')
                .take(MAX_TITLE_CHARS)
                .trim()
                .ifEmpty { null },
            overview = json["summary"].asText(),
            keyPoints = json[KEY_POINTS].asItems(),
            actionItems = json[ACTION_ITEMS].asItems(),
        )
    }

    fun encodeLists(summary: TranscriptSummaryContent): String = buildJsonObject {
        putJsonArray(KEY_POINTS) { summary.keyPoints.forEach { add(it) } }
        putJsonArray(ACTION_ITEMS) { summary.actionItems.forEach { add(it) } }
    }.toString()

    /** The saved summary, or null if there is none. */
    fun fromStorage(suggestedTitle: String?, summaryText: String?, listsJson: String?): TranscriptSummaryContent? {
        if (summaryText == null) return null
        val lists = parseObject(listsJson.orEmpty())
        return TranscriptSummaryContent(
            suggestedTitle = suggestedTitle,
            overview = summaryText,
            keyPoints = lists?.get(KEY_POINTS).asItems(),
            actionItems = lists?.get(ACTION_ITEMS).asItems(),
        )
    }

    private fun parseObject(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    private fun JsonElement?.asItems(): List<String> = when (this) {
        is JsonArray -> map { it.asText() }
        else -> listOf(asText())
    }.map { it.replace(BULLET, "") }.filter { it.isNotEmpty() }

    /** Models sometimes answer with an object such as a task and its owner instead of a sentence. */
    private fun JsonElement?.asText(): String = when (this) {
        is JsonPrimitive -> contentOrNull.orEmpty().trim()
        is JsonObject -> values.map { it.asText() }.filter { it.isNotEmpty() }.joinToString(" · ")
        is JsonArray -> map { it.asText() }.filter { it.isNotEmpty() }.joinToString(", ")
        null -> ""
    }
}
