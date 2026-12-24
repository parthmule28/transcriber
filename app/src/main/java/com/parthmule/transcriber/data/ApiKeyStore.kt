package com.parthmule.transcriber.data

import android.content.Context
import android.content.SharedPreferences
import com.parthmule.transcriber.network.Release
import com.parthmule.transcriber.network.SemVer
import com.parthmule.transcriber.network.UpdateChecker

interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getLong(key: String, default: Long): Long
    fun putLong(key: String, value: Long)
}

class SharedPreferencesKeyValueStore(
    context: Context,
    name: String = PREFS_NAME,
) : KeyValueStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String?) {
        prefs.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)

    override fun putLong(key: String, value: Long) {
        prefs.edit().putLong(key, value).apply()
    }

    private companion object {
        const val PREFS_NAME = "transcriber_secure_prefs"
    }
}

data class CuratedSttModel(
    val id: String,
    val displayName: String,
    val priceHint: String,
    val supportsDiarization: Boolean,
    /** Whether `response_format=verbose_json` gives timed segments. Checked live for every model. */
    val supportsVerboseJson: Boolean = true,
) {
    /** [priceHint] without its description. */
    val price: String get() = priceHint.substringBefore(" · ")
}

/** The models behind the "Transcript" and "With speakers" options, from the choices in Settings. */
data class SttModelChoice(
    val plain: CuratedSttModel,
    val withSpeakers: CuratedSttModel,
    val speakersByDefault: Boolean,
) {
    fun model(withSpeakers: Boolean): CuratedSttModel = if (withSpeakers) this.withSpeakers else plain

    /** The model for the other parts of a job that began with [modelId], so its price does not change. */
    fun resumeModelId(modelId: String): String =
        CuratedSttModels.byId(modelId)?.id ?: model(speakersByDefault).id

    /** Whether a job that used [modelId] asked for speakers. */
    fun hadSpeakers(modelId: String): Boolean =
        CuratedSttModels.byId(modelId)?.supportsDiarization ?: speakersByDefault
}

/**
 * Verified ZDR-compliant speech-to-text models on OpenRouter.
 * Prices reflect live `endpoints/zdr` data checked during PR #2 setup.
 */
object CuratedSttModels {
    const val DEFAULT_MODEL_ID = "openai/whisper-large-v3-turbo"
    const val DEFAULT_SPEAKER_MODEL_ID = "nvidia/nemotron-3.5-transcribe"

    val ALL: List<CuratedSttModel> = listOf(
        CuratedSttModel(
            id = "openai/whisper-large-v3-turbo",
            displayName = "Whisper Large V3 Turbo",
            priceHint = "$0.012/hr · Fast default",
            supportsDiarization = false,
        ),
        CuratedSttModel(
            id = "openai/whisper-large-v3",
            displayName = "Whisper Large V3",
            priceHint = "$0.027/hr · Higher accuracy",
            supportsDiarization = false,
        ),
        CuratedSttModel(
            id = "nvidia/nemotron-3.5-transcribe",
            displayName = "Nemotron 3.5 Transcribe",
            priceHint = "$0.06/hr · Speaker labels",
            supportsDiarization = true,
        ),
        CuratedSttModel(
            id = "elevenlabs/scribe-v3",
            displayName = "ElevenLabs Scribe v3",
            priceHint = "$0.20/hr · Meetings & calls",
            supportsDiarization = true,
        ),
    )

    val IDS: Set<String> = ALL.map { it.id }.toSet()

    fun byId(id: String?): CuratedSttModel? = ALL.firstOrNull { it.id == id }
}

data class CuratedChatModel(
    val id: String,
    val displayName: String,
    val priceHint: String,
    val contextLabel: String,
    /** The model rejects requests that turn reasoning off. */
    val alwaysReasons: Boolean = false,
)

/**
 * Text models for summaries, translation and chat, all with ZDR endpoints on OpenRouter.
 * Prices are the cheapest input price in `endpoints/zdr` when they were added.
 */
object CuratedChatModels {
    const val DEFAULT_MODEL_ID = "deepseek/deepseek-v4.1-flash"

    val ALL: List<CuratedChatModel> = listOf(
        CuratedChatModel(
            id = DEFAULT_MODEL_ID,
            displayName = "DeepSeek V4.1 Flash",
            priceHint = "~$0.03/M in",
            contextLabel = "1M ctx · Fast default",
        ),
        CuratedChatModel(
            id = "tencent/hy4-flash",
            displayName = "Tencent Hy4 Flash",
            priceHint = "~$0.02/M in",
            contextLabel = "262K–1M ctx · Ultra-cheap",
        ),
        CuratedChatModel(
            id = "z-ai/glm-5.3-flash",
            displayName = "GLM 5.3 Flash",
            priceHint = "~$0.04/M in",
            contextLabel = "1M ctx · Long-context",
            alwaysReasons = true,
        ),
        CuratedChatModel(
            id = "openai/gpt-5.6-luna",
            displayName = "GPT-5.6 Luna",
            priceHint = "~$0.10/M in",
            contextLabel = "1M ctx · OpenAI ZDR",
        ),
    )

    fun byId(id: String?): CuratedChatModel? = ALL.firstOrNull { it.id == id }
}

/** A spoken language the user can pin; a null [code] lets the model detect it. */
data class CuratedLanguage(
    val code: String?,
    val displayName: String,
)

object CuratedLanguages {
    val ALL: List<CuratedLanguage> = listOf(
        CuratedLanguage(code = null, displayName = "Auto-detect"),
        CuratedLanguage(code = "en", displayName = "English"),
        CuratedLanguage(code = "hi", displayName = "Hindi"),
        CuratedLanguage(code = "mr", displayName = "Marathi"),
        CuratedLanguage(code = "gu", displayName = "Gujarati"),
        CuratedLanguage(code = "ta", displayName = "Tamil"),
        CuratedLanguage(code = "te", displayName = "Telugu"),
        CuratedLanguage(code = "es", displayName = "Spanish"),
        CuratedLanguage(code = "fr", displayName = "French"),
        CuratedLanguage(code = "de", displayName = "German"),
        CuratedLanguage(code = "ar", displayName = "Arabic"),
        CuratedLanguage(code = "ja", displayName = "Japanese"),
    )

    val CODES: Set<String> = ALL.mapNotNull { it.code }.toSet()
}

/**
 * Stores the OpenRouter API key encrypted via [SecretCipher] alongside non-secret
 * app preferences (ZDR acknowledgement, selected models and language,
 * cached update check).
 */
class ApiKeyStore(
    private val prefs: KeyValueStore,
    private val cipher: SecretCipher,
) {
    fun saveKey(rawKey: String) {
        val trimmed = rawKey.trim()
        require(trimmed.isNotEmpty()) { "API key must not be blank." }

        val existing = loadKey()
        val encrypted = cipher.encrypt(trimmed)
        prefs.putString(KEY_API_CIPHERTEXT, encrypted)
        if (existing != trimmed) {
            prefs.putBoolean(KEY_ZDR_ACKNOWLEDGED, false)
        }
    }

    fun loadKey(): String? {
        val encrypted = prefs.getString(KEY_API_CIPHERTEXT) ?: return null
        return try {
            cipher.decrypt(encrypted).takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    fun hasKey(): Boolean = loadKey() != null

    /**
     * Fast non-blocking check for whether encrypted key bytes exist in SharedPreferences.
     * Call [hasKey] on a background dispatcher to verify Keystore decryption.
     */
    fun hasStoredKeyCiphertext(): Boolean = !prefs.getString(KEY_API_CIPHERTEXT).isNullOrBlank()

    fun forgetKey() {
        prefs.putString(KEY_API_CIPHERTEXT, null)
        prefs.putBoolean(KEY_ZDR_ACKNOWLEDGED, false)
    }

    fun isZdrAcknowledged(): Boolean = prefs.getBoolean(KEY_ZDR_ACKNOWLEDGED, false)

    fun setZdrAcknowledged(acknowledged: Boolean) {
        prefs.putBoolean(KEY_ZDR_ACKNOWLEDGED, acknowledged)
    }

    fun selectedModelId(): String {
        val stored = prefs.getString(KEY_SELECTED_MODEL)
        return if (stored != null && stored in CuratedSttModels.IDS) {
            stored
        } else {
            CuratedSttModels.DEFAULT_MODEL_ID
        }
    }

    fun setSelectedModelId(modelId: String) {
        val model = requireNotNull(CuratedSttModels.byId(modelId)) { "Unsupported transcription model." }
        val previous = CuratedSttModels.byId(selectedModelId())
        if (previous != null && previous.supportsDiarization != model.supportsDiarization) {
            prefs.putString(KEY_OTHER_KIND_MODEL, previous.id)
        }
        prefs.putString(KEY_SELECTED_MODEL, modelId)
    }

    /** The selected model for its kind, and for the other kind the last one selected or its default. */
    fun sttModelChoice(): SttModelChoice {
        val candidates = listOf(
            selectedModelId(),
            prefs.getString(KEY_OTHER_KIND_MODEL),
            CuratedSttModels.DEFAULT_MODEL_ID,
            CuratedSttModels.DEFAULT_SPEAKER_MODEL_ID,
        ).mapNotNull(CuratedSttModels::byId)
        return SttModelChoice(
            plain = candidates.first { !it.supportsDiarization },
            withSpeakers = candidates.first { it.supportsDiarization },
            speakersByDefault = candidates.first().supportsDiarization,
        )
    }

    /** The model [chosenId] of a job, or the one in Settings if it has none or it was retired. */
    fun jobModelId(chosenId: String?): String = CuratedSttModels.byId(chosenId)?.id ?: selectedModelId()

    /** Model for summaries, translation and chat. */
    fun selectedChatModelId(): String =
        CuratedChatModels.byId(prefs.getString(KEY_SELECTED_CHAT_MODEL))?.id ?: CuratedChatModels.DEFAULT_MODEL_ID

    fun setSelectedChatModelId(modelId: String) {
        require(CuratedChatModels.byId(modelId) != null) { "Unsupported AI model." }
        prefs.putString(KEY_SELECTED_CHAT_MODEL, modelId)
    }

    /** Selected spoken language, or null for auto-detect. */
    fun selectedLanguageCode(): String? =
        prefs.getString(KEY_SELECTED_LANGUAGE)?.takeIf { it in CuratedLanguages.CODES }

    fun setSelectedLanguageCode(code: String?) {
        require(code == null || code in CuratedLanguages.CODES) { "Unsupported transcription language." }
        prefs.putString(KEY_SELECTED_LANGUAGE, code)
    }

    /** Automatic checks run at most once a day; a clock set back in time does not block them. */
    fun isUpdateCheckDue(nowMillis: Long): Boolean {
        val last = prefs.getLong(KEY_LAST_UPDATE_CHECK, 0L)
        return nowMillis < last || nowMillis - last >= UPDATE_CHECK_INTERVAL_MILLIS
    }

    fun recordUpdateCheckAttempt(nowMillis: Long) {
        prefs.putLong(KEY_LAST_UPDATE_CHECK, nowMillis)
    }

    fun cacheLatestRelease(release: Release) {
        prefs.putString(KEY_LATEST_UPDATE_TAG, release.version)
        prefs.putString(KEY_LATEST_UPDATE_URL, release.downloadUrl)
    }

    /** The cached release if it is newer than [installedVersion]. */
    fun availableUpdate(installedVersion: String): Release? {
        val version = prefs.getString(KEY_LATEST_UPDATE_TAG) ?: return null
        val url = prefs.getString(KEY_LATEST_UPDATE_URL)?.takeIf(UpdateChecker::isTrustedUrl) ?: return null
        return Release(version, url).takeIf { SemVer.compare(installedVersion, version) < 0 }
    }

    companion object {
        private const val UPDATE_CHECK_INTERVAL_MILLIS = 24L * 60 * 60 * 1000
        const val KEY_API_CIPHERTEXT = "openrouter_api_key_ciphertext"
        const val KEY_ZDR_ACKNOWLEDGED = "zdr_acknowledged"
        const val KEY_SELECTED_MODEL = "selected_model_id"
        const val KEY_OTHER_KIND_MODEL = "other_kind_model_id"
        const val KEY_SELECTED_CHAT_MODEL = "selected_chat_model_id"
        const val KEY_SELECTED_LANGUAGE = "selected_language_code"
        const val KEY_LAST_UPDATE_CHECK = "last_update_check_millis"
        const val KEY_LATEST_UPDATE_TAG = "latest_update_tag"
        const val KEY_LATEST_UPDATE_URL = "latest_update_url"
    }
}
