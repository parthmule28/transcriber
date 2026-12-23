package com.parthmule.transcriber.domain

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The names given to speaker labels, stored with the transcript as a JSON object. */
internal object SpeakerNames {
    fun decode(json: String?): Map<String, String> {
        val root = try {
            json?.let(Json::parseToJsonElement) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        return root.orEmpty().mapNotNull { (speakerId, name) ->
            (name as? JsonPrimitive)?.contentOrNull?.let { speakerId to it }
        }.toMap()
    }

    /** Returns the new JSON. A blank [name] goes back to the default, and no names at all is null. */
    fun rename(json: String?, speakerId: String, name: String): String? {
        val others = decode(json) - speakerId
        val names = if (name.isBlank()) others else others + (speakerId to name.trim())
        return if (names.isEmpty()) null else JsonObject(names.mapValues { JsonPrimitive(it.value) }).toString()
    }

    /** Providers count speakers from 0. */
    fun label(speakerId: String, names: Map<String, String>): String =
        names[speakerId] ?: "Speaker ${speakerId.toIntOrNull()?.plus(1) ?: speakerId}"
}
