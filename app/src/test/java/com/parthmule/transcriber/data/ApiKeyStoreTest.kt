package com.parthmule.transcriber.data

import com.parthmule.transcriber.network.Release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class InMemoryKeyValueStore : KeyValueStore {
    val strings = mutableMapOf<String, String>()
    val booleans = mutableMapOf<String, Boolean>()
    val longs = mutableMapOf<String, Long>()

    override fun getString(key: String): String? = strings[key]

    override fun putString(key: String, value: String?) {
        if (value == null) strings.remove(key) else strings[key] = value
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default

    override fun putBoolean(key: String, value: Boolean) {
        booleans[key] = value
    }

    override fun getLong(key: String, default: Long): Long = longs[key] ?: default

    override fun putLong(key: String, value: Long) {
        longs[key] = value
    }
}

internal class ReversingFakeCipher : SecretCipher {
    override fun encrypt(plaintext: String): String = "enc:${plaintext.reversed()}"

    override fun decrypt(ciphertext: String): String {
        if (!ciphertext.startsWith("enc:")) throw IllegalStateException("corrupted")
        return ciphertext.removePrefix("enc:").reversed()
    }
}

class ApiKeyStoreTest {

    @Test
    fun saveAndLoadKey_roundTripsTrimmedWithoutStoringPlaintext() {
        val prefs = InMemoryKeyValueStore()
        val store = ApiKeyStore(prefs, ReversingFakeCipher())
        val secret = "sk-or-v1-test-secret"

        store.saveKey("  $secret  ")

        val storedRaw = prefs.strings[ApiKeyStore.KEY_API_CIPHERTEXT]
        assertNotEquals(secret, storedRaw)
        assertFalse(storedRaw!!.contains(secret))
        assertEquals(secret, store.loadKey())
        assertTrue(store.hasKey())
    }

    @Test(expected = IllegalArgumentException::class)
    fun saveKey_rejectsBlankKey() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.saveKey("   ")
    }

    @Test
    fun replacingKey_resetsZdrAcknowledgement() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.saveKey("sk-or-v1-first")
        store.setZdrAcknowledged(true)
        assertTrue(store.isZdrAcknowledged())

        store.saveKey("sk-or-v1-second")

        assertFalse(store.isZdrAcknowledged())
    }

    @Test
    fun savingIdenticalKey_preservesZdrAcknowledgement() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.saveKey("sk-or-v1-same")
        store.setZdrAcknowledged(true)

        store.saveKey("sk-or-v1-same")

        assertTrue(store.isZdrAcknowledged())
    }

    @Test
    fun forgetKey_clearsCredentialAndResetsZdrAcknowledgement() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.saveKey("sk-or-v1-secret")
        store.setZdrAcknowledged(true)

        store.forgetKey()

        assertNull(store.loadKey())
        assertFalse(store.hasKey())
        assertFalse(store.isZdrAcknowledged())
    }

    @Test
    fun corruptedCiphertext_returnsNullSafely() {
        val prefs = InMemoryKeyValueStore()
        prefs.putString(ApiKeyStore.KEY_API_CIPHERTEXT, "not-valid-ciphertext")
        val store = ApiKeyStore(prefs, ReversingFakeCipher())

        assertNull(store.loadKey())
        assertFalse(store.hasKey())
    }

    @Test
    fun selectedModel_defaultsToTurboAndPersistsChoice() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        assertEquals(CuratedSttModels.DEFAULT_MODEL_ID, store.selectedModelId())

        store.setSelectedModelId("nvidia/nemotron-3.5-transcribe")
        assertEquals("nvidia/nemotron-3.5-transcribe", store.selectedModelId())
    }

    @Test(expected = IllegalArgumentException::class)
    fun selectedModel_rejectsUnknownModel() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.setSelectedModelId("unknown/model")
    }

    @Test
    fun selectedChatModel_defaultsAndPersistsSeparatelyFromTranscription() {
        val prefs = InMemoryKeyValueStore()
        val store = ApiKeyStore(prefs, ReversingFakeCipher())
        assertEquals("deepseek/deepseek-v4.1-flash", store.selectedChatModelId())

        store.setSelectedChatModelId("tencent/hy4-flash")

        assertEquals("tencent/hy4-flash", ApiKeyStore(prefs, ReversingFakeCipher()).selectedChatModelId())
        assertEquals(CuratedSttModels.DEFAULT_MODEL_ID, store.selectedModelId())
    }

    @Test
    fun selectedChatModel_removedModelRevertsToDefault() {
        val prefs = InMemoryKeyValueStore()
        prefs.putString("selected_chat_model_id", "retired/model")

        assertEquals(CuratedChatModels.DEFAULT_MODEL_ID, ApiKeyStore(prefs, ReversingFakeCipher()).selectedChatModelId())
    }

    @Test(expected = IllegalArgumentException::class)
    fun selectedChatModel_rejectsTranscriptionModels() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.setSelectedChatModelId(CuratedSttModels.DEFAULT_MODEL_ID)
    }

    @Test
    fun selectedLanguage_defaultsToAutoDetect() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())

        assertNull(store.selectedLanguageCode())
        assertEquals(CuratedLanguage(null, "Auto-detect"), CuratedLanguages.ALL.first())
    }

    @Test
    fun selectedLanguage_persistsChoiceAndResetsToAutoDetect() {
        val prefs = InMemoryKeyValueStore()
        val store = ApiKeyStore(prefs, ReversingFakeCipher())

        store.setSelectedLanguageCode("hi")
        assertEquals("hi", ApiKeyStore(prefs, ReversingFakeCipher()).selectedLanguageCode())

        store.setSelectedLanguageCode(null)
        assertNull(store.selectedLanguageCode())
    }

    @Test(expected = IllegalArgumentException::class)
    fun selectedLanguage_rejectsUnknownCode() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.setSelectedLanguageCode("xx")
    }

    @Test
    fun selectedLanguage_unknownStoredCodeRevertsToAutoDetect() {
        val prefs = InMemoryKeyValueStore()
        prefs.putString("selected_language_code", "klingon")

        assertNull(ApiKeyStore(prefs, ReversingFakeCipher()).selectedLanguageCode())
    }

    @Test
    fun updateCheck_isDueInitiallyThenOnlyAfter24Hours() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        val start = 1_800_000_000_000L
        val day = 24L * 60 * 60 * 1000
        assertTrue(store.isUpdateCheckDue(start))

        store.recordUpdateCheckAttempt(start)

        assertFalse(store.isUpdateCheckDue(start + day - 1))
        assertTrue(store.isUpdateCheckDue(start + day))
    }

    @Test
    fun updateCheck_isDueWhenClockMovedBackwards() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.recordUpdateCheckAttempt(1_800_000_000_000L)

        assertTrue(store.isUpdateCheckDue(1_700_000_000_000L))
    }

    @Test
    fun availableUpdate_disappearsOnceInstalled() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        val release = Release("0.5.0", "https://github.com/parthmule28/transcriber/releases/tag/v0.5.0")
        assertNull(store.availableUpdate("0.4.0"))

        store.cacheLatestRelease(release)

        assertEquals(release, store.availableUpdate("0.4.0"))
        assertNull(store.availableUpdate("0.5.0"))
        assertNull(store.availableUpdate("0.6.0"))
    }

    @Test
    fun availableUpdate_ignoresUnsafeCachedUrl() {
        val prefs = InMemoryKeyValueStore()
        prefs.putString("latest_update_tag", "0.5.0")
        prefs.putString("latest_update_url", "intent://github.com/x")

        assertNull(ApiKeyStore(prefs, ReversingFakeCipher()).availableUpdate("0.4.0"))
    }

    private val turbo = "openai/whisper-large-v3-turbo"
    private val whisper = "openai/whisper-large-v3"
    private val nemotron = "nvidia/nemotron-3.5-transcribe"
    private val scribe = "elevenlabs/scribe-v3"

    private fun SttModelChoice.ids() = Triple(plain.id, withSpeakers.id, speakersByDefault)

    @Test
    fun modelChoice_followsTheModelInSettings() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        assertEquals(Triple(turbo, nemotron, false), store.sttModelChoice().ids())

        store.setSelectedModelId(scribe)

        val choice = store.sttModelChoice()
        assertEquals(Triple(turbo, scribe, true), choice.ids())
        assertEquals(scribe, choice.model(withSpeakers = true).id)
        assertEquals(turbo, choice.model(withSpeakers = false).id)
    }

    @Test
    fun modelChoice_remembersThePreferredModelOfTheOtherKind() {
        val prefs = InMemoryKeyValueStore()
        // Chosen in a version that only stored the selection.
        prefs.putString("selected_model_id", whisper)
        val store = ApiKeyStore(prefs, ReversingFakeCipher())

        store.setSelectedModelId(nemotron)
        store.setSelectedModelId(scribe)
        assertEquals(Triple(whisper, scribe, true), store.sttModelChoice().ids())

        store.setSelectedModelId(turbo)
        assertEquals(Triple(turbo, scribe, false), store.sttModelChoice().ids())
    }

    @Test
    fun modelChoice_ignoresRetiredModels() {
        val prefs = InMemoryKeyValueStore()
        prefs.putString("selected_model_id", "retired/model")
        prefs.putString("other_kind_model_id", "retired/speakers")

        assertEquals(Triple(turbo, nemotron, false), ApiKeyStore(prefs, ReversingFakeCipher()).sttModelChoice().ids())
    }

    @Test
    fun modelChoice_retriesTheKindTheJobStartedWith() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        assertTrue(store.sttModelChoice().hadSpeakers(nemotron))
        assertFalse(store.sttModelChoice().hadSpeakers(whisper))

        store.setSelectedModelId(scribe)
        assertFalse("Settings must not add speakers halfway", store.sttModelChoice().hadSpeakers(turbo))
        assertTrue("unknown models follow Settings", store.sttModelChoice().hadSpeakers("retired/model"))
    }

    @Test
    fun modelChoice_resumesWithTheSameModelWhateverSettingsSay() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.setSelectedModelId(scribe)
        store.setSelectedModelId(whisper)

        val choice = store.sttModelChoice()
        assertEquals("not the pricier Scribe", nemotron, choice.resumeModelId(nemotron))
        assertEquals(turbo, choice.resumeModelId(turbo))
        assertEquals(whisper, choice.resumeModelId("retired/model"))
    }

    @Test
    fun modelPrices_areShortEnoughForOneLine() {
        assertEquals(
            listOf("$0.012/hr", "$0.027/hr", "$0.06/hr", "$0.20/hr"),
            CuratedSttModels.ALL.map { it.price },
        )
    }

    @Test
    fun jobModel_isTheChosenOneOrElseTheOneInSettings() {
        val store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
        store.setSelectedModelId(whisper)

        assertEquals(nemotron, store.jobModelId(nemotron))
        assertEquals(whisper, store.jobModelId(null))
        assertEquals(whisper, store.jobModelId("retired/model"))
    }
}
