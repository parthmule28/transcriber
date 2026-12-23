package com.parthmule.transcriber.network

import java.io.File
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
}
