package com.parthmule.transcriber.network

import com.parthmule.transcriber.data.CuratedSttModels
import com.parthmule.transcriber.domain.TranscriptSegmentData
import java.io.File
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenRouterClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OpenRouterClient
    private lateinit var tempAudio: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OpenRouterClient(baseUrl = server.url("/api/v1/").toString())
        tempAudio = File.createTempFile("chunk_", ".m4a").apply {
            writeBytes("fake-aac-bytes".toByteArray())
        }
    }

    @After
    fun tearDown() {
        tempAudio.delete()
        server.shutdown()
    }

    @Test
    fun transcribeChunk_sendsMultipartWithZdrAndParsesUsage() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("X-Generation-Id", "gen-abc")
                .setBody("""{"text":"Hello Mom","usage":{"seconds":12.5,"cost":0.0004}}"""),
        )

        val result = client.transcribeChunk(
            apiKey = "sk-or-v1-test",
            audioFile = tempAudio,
            mimeType = "audio/mp4",
            model = "openai/whisper-large-v3-turbo",
            language = "en",
        )

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/api/v1/audio/transcriptions", recorded.path)
        assertEquals("Bearer sk-or-v1-test", recorded.getHeader("Authorization"))
        assertTrue(recorded.getHeader("Content-Type")!!.startsWith("multipart/form-data"))

        val body = recorded.body.readUtf8()
        assertTrue(body.contains("openai/whisper-large-v3-turbo"))
        assertTrue(body.contains("""{"zdr":true,"data_collection":"deny","sort":"price"}"""))
        assertTrue(body.contains("fake-aac-bytes"))
        assertTrue(body.contains("name=\"language\""))

        assertEquals("Hello Mom", result.text)
        assertEquals(12.5, result.usage!!.seconds!!, 0.0001)
        assertEquals(0.0004, result.usage!!.cost!!, 0.00001)
        assertEquals("gen-abc", result.generationId)
    }

    @Test
    fun transcribeChunk_omitsLanguagePartByDefault() = runTest {
        server.enqueue(MockResponse().setBody("""{"text":"Hello"}"""))

        client.transcribeChunk(
            apiKey = "sk-or-v1-test",
            audioFile = tempAudio,
            mimeType = "audio/mp4",
            model = "openai/whisper-large-v3-turbo",
        )

        val body = server.takeRequest().body.readUtf8()
        assertFalse(body.contains("name=\"language\""))
        assertTrue(body.contains("""{"zdr":true,"data_collection":"deny","sort":"price"}"""))
    }

    @Test
    fun transcribeChunk_sendsSelectedLanguageCode() = runTest {
        server.enqueue(MockResponse().setBody("""{"text":"Namaste"}"""))

        client.transcribeChunk(
            apiKey = "sk-or-v1-test",
            audioFile = tempAudio,
            mimeType = "audio/mp4",
            model = "openai/whisper-large-v3-turbo",
            language = "hi",
        )

        val languagePart = server.takeRequest().body.readUtf8()
            .substringAfter("name=\"language\"")
            .substringAfter("\r\n\r\n")
            .substringBefore("\r\n")
        assertEquals("hi", languagePart)
    }

    private suspend fun transcribe(model: String, client: OpenRouterClient = this.client) =
        client.transcribeChunk("sk-or-v1-test", tempAudio, "audio/mp4", model)

    private fun fieldsOf(request: RecordedRequest): Map<String, String> =
        Regex("name=\"([^\"]+)\"\r\n(?:[^\r]+\r\n)*\r\n([^\r]*)").findAll(request.body.readUtf8())
            .associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun transcribeChunk_asksForTimestampsAndSpeakersWhereSupported() = runTest {
        for (model in CuratedSttModels.ALL) {
            server.enqueue(MockResponse().setBody("""{"text":"Hi"}"""))
            transcribe(model.id)

            val fields = fieldsOf(server.takeRequest())
            assertEquals("verbose_json", fields["response_format"])
            assertEquals("segment", fields["timestamp_granularities[]"])
            assertEquals(model.id, if (model.supportsDiarization) "true" else null, fields["diarize"])
            assertEquals("""{"zdr":true,"data_collection":"deny","sort":"price"}""", fields["provider"])
        }
    }

    @Test
    fun transcribeChunk_canLeaveSpeakersOut() = runTest {
        server.enqueue(MockResponse().setBody("""{"text":"Hi"}"""))

        transcribe("elevenlabs/scribe-v3", OpenRouterClient(server.url("/api/v1/").toString(), labelSpeakers = false))

        val fields = fieldsOf(server.takeRequest())
        assertEquals("verbose_json", fields["response_format"])
        assertFalse("diarize" in fields)
    }

    @Test
    fun transcribeChunk_parsesSegments() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"text":"Hello there. Hi. Bye.","segments":[
                  {"id":0,"start":0.0,"end":1.2,"text":" Hello there.","speaker":0},
                  {"id":1,"start":1.5,"end":3,"text":"Hi.","speaker":1,"speaker_label":"speaker_1"},
                  {"id":2,"start":3.5,"end":4,"text":"Bye.","speaker_id":"A"},
                  {"id":3,"start":null,"end":5,"text":"broken"}, "junk"]}
                """,
            ),
        )

        assertEquals(
            listOf(
                TranscriptSegmentData(0.0, 1.2, "Hello there.", "0"),
                TranscriptSegmentData(1.5, 3.0, "Hi.", "1"),
                TranscriptSegmentData(3.5, 4.0, "Bye.", "A"),
            ),
            transcribe("nvidia/nemotron-3.5-transcribe").segments,
        )
    }

    @Test
    fun transcribeChunk_readsSpeakersFromWords() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"text":"Hello there. Hi.","segments":[{"id":0,"start":0,"end":3,"text":"Hello there. Hi."}],
                 "words":[{"word":"Hello","start":0,"end":0.4,"speaker":0,"speaker_label":"speaker_0"},
                          {"word":"(laughter)","start":0.4,"end":0.5,"speaker":3,"type":"audio_event"},
                          {"word":"there.","start":0.5,"end":1,"speaker":0,"speaker_label":"speaker_0"},
                          {"word":"Hi.","start":2,"end":2.5,"speaker":1,"speaker_label":"speaker_1"}]}
                """,
            ),
        )

        assertEquals(
            listOf(TranscriptSegmentData(0.0, 1.0, "Hello there.", "0"), TranscriptSegmentData(2.0, 2.5, "Hi.", "1")),
            transcribe("elevenlabs/scribe-v3").segments,
        )
    }

    @Test
    fun rejectedTimestamps_areRetriedOnceAsPlainJsonAndRemembered() = runTest {
        server.enqueue(MockResponse().setResponseCode(400))
        repeat(2) { server.enqueue(MockResponse().setBody("""{"text":"Plain"}""")) }

        repeat(2) {
            val result = transcribe("openai/whisper-large-v3")
            assertEquals("Plain", result.text)
            assertTrue(result.segments.isEmpty())
        }

        assertEquals("verbose_json", fieldsOf(server.takeRequest())["response_format"])
        repeat(2) { assertPlain(fieldsOf(server.takeRequest())) }
        assertEquals(3, server.requestCount)
    }

    private fun assertPlain(fields: Map<String, String>) {
        assertTrue(fields.keys.none { it in setOf("response_format", "timestamp_granularities[]", "diarize") })
        assertEquals("""{"zdr":true,"data_collection":"deny","sort":"price"}""", fields["provider"])
    }

    @Test
    fun rejectedSpeakers_doNotCostLaterPartsTheirTimestamps() = runTest {
        for (code in listOf(400, 404)) {
            val client = OpenRouterClient(server.url("/api/v1/").toString())
            server.enqueue(MockResponse().setResponseCode(code))
            repeat(2) { server.enqueue(MockResponse().setBody("""{"text":"Hi"}""")) }

            repeat(2) { assertEquals("Hi", transcribe("nvidia/nemotron-3.5-transcribe", client).text) }

            assertEquals("true", fieldsOf(server.takeRequest())["diarize"])
            assertPlain(fieldsOf(server.takeRequest()))
            val later = fieldsOf(server.takeRequest())
            assertEquals("verbose_json", later["response_format"])
            assertFalse("diarize" in later)
        }
    }

    @Test
    fun unavailableModelWithoutSpeakers_isNotRetried() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        val error = runCatching { transcribe("openai/whisper-large-v3") }.exceptionOrNull()
        assertTrue(error is OpenRouterException.ModelUnavailable)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun audioRejectedTwice_isReportedAndNotRemembered() = runTest {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(400)) }
        server.enqueue(MockResponse().setBody("""{"text":"Fine"}"""))

        val error = runCatching { transcribe("openai/whisper-large-v3") }.exceptionOrNull()
        assertTrue(error is OpenRouterException.InvalidRequest)
        assertEquals(2, server.requestCount)

        transcribe("openai/whisper-large-v3")
        repeat(2) { server.takeRequest() }
        assertEquals("verbose_json", fieldsOf(server.takeRequest())["response_format"])
    }

    @Test
    fun transcribeChunk_neverFollowsRedirects() = runTest {
        MockWebServer().use { otherServer ->
            otherServer.start()
            for (status in listOf(301, 302, 307, 308)) {
                server.enqueue(
                    MockResponse().setResponseCode(status).setHeader("Location", otherServer.url("/steal").toString()),
                )
                otherServer.enqueue(MockResponse().setBody("""{"text":"redirected"}"""))

                val error = runCatching {
                    client.transcribeChunk(
                        apiKey = "sk-or-v1-test",
                        audioFile = tempAudio,
                        mimeType = "audio/mp4",
                        model = "openai/whisper-large-v3-turbo",
                    )
                }.exceptionOrNull()

                assertEquals("audio sent elsewhere on $status", 0, otherServer.requestCount)
                assertEquals(status, (error as OpenRouterException.ProviderFailure).statusCode)
            }
        }
    }

    @Test
    fun checkKey_parsesLabelBudgetUsageAndZdrFlag() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "data": {
                        "label": "sk-or-v1-abc...xyz",
                        "limit_remaining": 4.19,
                        "usage": 0.012,
                        "data_policy": { "zdr_required": { "openai": true } }
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val status = client.checkKey("sk-or-v1-test")

        assertEquals("sk-or-v1-abc...xyz", status.label)
        assertEquals(4.19, status.limitRemaining!!, 0.001)
        assertEquals(0.012, status.usage!!, 0.001)
        assertEquals(true, status.zdrEnforcedForOpenAi)
    }

    @Test
    fun listAvailableModels_filtersAndOrdersCuratedZdrModels() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "data": [
                        { "id": "some/unlisted-model" },
                        { "id": "elevenlabs/scribe-v3" },
                        { "id": "openai/whisper-large-v3-turbo" }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val models = client.listAvailableModels("sk-or-v1-test")

        val recorded = server.takeRequest()
        assertEquals("/api/v1/models/user?output_modalities=transcription", recorded.path)
        assertEquals(
            listOf("openai/whisper-large-v3-turbo", "elevenlabs/scribe-v3"),
            models,
        )
    }

    @Test
    fun httpErrors_mapToSafeExceptionsWithoutLeakingKeyOrUpstreamMessage() = runTest {
        val secretKey = "sk-or-v1-never-leak"
        val secretBody = """{"error":{"message":"$secretKey private transcript"}}"""

        val cases = listOf(
            Triple(401, null, OpenRouterException.InvalidKey::class),
            Triple(402, null, OpenRouterException.InsufficientCredits::class),
            Triple(403, null, OpenRouterException.Forbidden::class),
            Triple(429, "5", OpenRouterException.RateLimited::class),
            Triple(503, null, OpenRouterException.ProviderFailure::class),
        )

        for ((code, retryAfter, expectedType) in cases) {
            val response = MockResponse().setResponseCode(code).setBody(secretBody)
            if (retryAfter != null) response.setHeader("Retry-After", retryAfter)
            server.enqueue(response)

            val thrown = try {
                client.transcribeChunk(
                    apiKey = secretKey,
                    audioFile = tempAudio,
                    mimeType = "audio/mp4",
                    model = "openai/whisper-large-v3-turbo",
                )
                null
            } catch (e: OpenRouterException) {
                e
            }

            assertTrue("Expected $expectedType for HTTP $code, got $thrown", expectedType.isInstance(thrown))
            assertFalse(thrown!!.userMessage.contains(secretKey))
            assertFalse(thrown.userMessage.contains("private transcript"))
            if (code == 429) {
                assertEquals(5.0, thrown.retryAfterSeconds!!, 0.001)
            }
        }
    }

    @Test
    fun http402InFlightBudget_mapsToInFlightBudgetExceptionWithRetryAfter() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(402)
                .setHeader("Retry-After", "4")
                .setBody(
                    """
                    {
                      "error": {
                        "message": "in-flight budget exceeded",
                        "metadata": { "limit_source": "openrouter_in_flight_budget" }
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val thrown = try {
            client.transcribeChunk(
                apiKey = "sk-or-v1-test",
                audioFile = tempAudio,
                mimeType = "audio/mp4",
                model = "openai/whisper-large-v3-turbo",
            )
            null
        } catch (e: OpenRouterException) {
            e
        }

        assertTrue(thrown is OpenRouterException.InFlightBudget)
        assertEquals(4.0, thrown!!.retryAfterSeconds!!, 0.001)
    }

    @Test
    fun serverError_keepsItsRetryAfter() = runTest {
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "7"))

        val error = runCatching { client.checkKey("sk-or-v1-test") }.exceptionOrNull() as OpenRouterException

        assertTrue(error is OpenRouterException.ProviderFailure)
        assertEquals(503, error.statusCode)
        assertEquals(7.0, error.retryAfterSeconds!!, 0.0)
    }
}
