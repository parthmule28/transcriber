package com.parthmule.transcriber.network

import android.util.Log
import com.parthmule.transcriber.data.CuratedChatModels
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenRouterChatClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OpenRouterChatClient
    private val logged = mutableListOf<String>()
    private val logPriorities = mutableListOf<Int>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OpenRouterChatClient(
            baseUrl = server.url("/api/v1/").toString(),
            log = { priority, line ->
                logPriorities += priority
                logged += line
            },
        )
    }

    @After
    fun tearDown() = server.shutdown()

    private suspend fun complete(
        model: String = CuratedChatModels.DEFAULT_MODEL_ID,
        effort: String = "none",
        json: Boolean = false,
        maxTokens: Int? = null,
    ) = client.complete(
        apiKey = "sk-or-v1-test",
        model = model,
        messages = listOf(
            ChatMessagePayload("system", "Be brief."),
            ChatMessagePayload("user", "He said \"hi\"\nनमस्ते"),
        ),
        reasoningEffort = effort,
        expectJsonObject = json,
        maxTokens = maxTokens,
    )

    private fun RecordedRequest.json(): JsonObject = Json.parseToJsonElement(body.readUtf8()).jsonObject

    private fun answer(content: String = "Hello", finish: String = "stop") = MockResponse().setBody(
        """{"choices":[{"finish_reason":"$finish","message":{"role":"assistant","content":"$content"}}]}""",
    )

    private suspend fun errorFor(response: MockResponse): OpenRouterException {
        server.enqueue(response)
        return runCatching { complete() }.exceptionOrNull() as OpenRouterException
    }

    @Test
    fun complete_sendsPrivateRoutingReasoningAndMessages() = runTest {
        server.enqueue(answer())

        complete(maxTokens = 300)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/chat/completions", request.path)
        assertEquals("Bearer sk-or-v1-test", request.getHeader("Authorization"))
        val body = request.json()
        assertEquals("deepseek/deepseek-v4.1-flash", body.getValue("model").jsonPrimitive.content)
        assertEquals(
            Json.parseToJsonElement("""{"zdr":true,"data_collection":"deny","sort":"price"}"""),
            body["provider"],
        )
        assertEquals(Json.parseToJsonElement("""{"effort":"none","exclude":true}"""), body["reasoning"])
        assertEquals("300", body.getValue("max_tokens").jsonPrimitive.content)
        assertFalse("response_format" in body)
        val messages = body.getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user"), messages.map { it.getValue("role").jsonPrimitive.content })
        assertEquals("He said \"hi\"\nनमस्ते", messages[1].getValue("content").jsonPrimitive.content)
    }

    @Test
    fun complete_asksForJsonOnlyWhenExpected() = runTest {
        server.enqueue(answer())

        complete(json = true)

        val body = server.takeRequest().json()
        assertEquals(Json.parseToJsonElement("""{"type":"json_object"}"""), body["response_format"])
        assertFalse("max_tokens" in body)
    }

    @Test
    fun modelThatMustReason_getsTheLowestEffortItAccepts() = runTest {
        repeat(2) { server.enqueue(answer()) }

        complete(model = "z-ai/glm-5.3-flash", effort = "none")
        complete(model = "openai/gpt-5.6-luna", effort = "low")

        repeat(2) {
            val reasoning = server.takeRequest().json().getValue("reasoning").jsonObject
            assertEquals("low", reasoning.getValue("effort").jsonPrimitive.content)
        }
    }

    @Test
    fun complete_parsesAnswerUsageAndGenerationId() = runTest {
        server.enqueue(
            MockResponse().setHeader("X-Generation-Id", "gen-1").setBody(
                """
                {"id":"gen-body","choices":[{"finish_reason":"stop","message":{"content":"Hi"}}],
                 "usage":{"prompt_tokens":1200,"completion_tokens":80,"cost":0.00042,
                          "prompt_tokens_details":{"cached_tokens":1000}}}
                """,
            ),
        )

        assertEquals(
            ChatCompletionResult(
                content = "Hi",
                promptTokens = 1200,
                completionTokens = 80,
                cachedTokens = 1000,
                cost = 0.00042,
                generationId = "gen-1",
            ),
            complete(),
        )
    }

    @Test
    fun complete_toleratesMissingUsageAndKeepAliveWhitespace() = runTest {
        server.enqueue(
            MockResponse().setBody("""${"\n   \n"}{"id":"gen-body","choices":[{"message":{"content":"Hi"}}]}"""),
        )

        val result = complete()

        assertEquals("Hi", result.content)
        assertNull(result.cost)
        assertNull(result.cachedTokens)
        assertEquals("gen-body", result.generationId)
    }

    @Test
    fun badRequest_isRetriedOnceWithoutOptionalFields() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"unsupported"}}"""))
        server.enqueue(answer("Plain"))

        assertEquals("Plain", complete(json = true, maxTokens = 300).content)

        server.takeRequest()
        val retry = server.takeRequest().json()
        assertFalse("response_format" in retry)
        assertFalse("reasoning" in retry)
        assertEquals("300", retry.getValue("max_tokens").jsonPrimitive.content)
        assertEquals("true", retry.getValue("provider").jsonObject.getValue("zdr").jsonPrimitive.content)
    }

    @Test
    fun secondBadRequest_isReported() = runTest {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(400)) }

        val error = runCatching { complete() }.exceptionOrNull()

        assertTrue(error is OpenRouterException.InvalidRequest)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun errors_areMappedOnceWithoutLeakingTheResponse() = runTest {
        val secret = """{"error":{"message":"private transcript sk-or-v1-test"}}"""
        val expected = mapOf(
            401 to OpenRouterException.InvalidKey::class,
            402 to OpenRouterException.InsufficientCredits::class,
            403 to OpenRouterException.Forbidden::class,
            404 to OpenRouterException.ModelUnavailable::class,
            408 to OpenRouterException.Timeout::class,
            429 to OpenRouterException.RateLimited::class,
            502 to OpenRouterException.ProviderFailure::class,
            504 to OpenRouterException.Timeout::class,
            524 to OpenRouterException.Timeout::class,
        )
        for ((status, type) in expected) {
            val error = errorFor(MockResponse().setResponseCode(status).setBody(secret))
            assertEquals(type, error::class)
            assertFalse("private transcript" in error.toString() || "sk-or" in error.toString())
        }
        assertEquals(expected.size, server.requestCount)
    }

    @Test
    fun answersWithoutText_areErrors() = runTest {
        val bodies = listOf(
            """{"error":{"code":502,"message":"upstream"}}""",
            """{"choices":[]}""",
            """{"choices":[{"finish_reason":"stop","message":{"content":null}}]}""",
            """{"choices":[{"finish_reason":"error","message":{"content":"half an ans"}}]}""",
            """{"choices":[{"finish_reason":"stop","message":{"content":"  "}}]}""",
            "not json",
        )
        for (body in bodies) {
            val error = errorFor(MockResponse().setBody(body))
            assertTrue("$body gave $error", error is OpenRouterException.ProviderFailure)
        }
    }

    @Test
    fun cutOffAnswer_isMarked() = runTest {
        server.enqueue(answer("Half", finish = "length"))
        server.enqueue(answer("", finish = "length"))
        server.enqueue(answer("I can't help", finish = "content_filter"))
        server.enqueue(answer("", finish = "content_filter"))
        server.enqueue(answer("Whole"))

        assertTrue(complete().isCutOff)
        assertTrue("all tokens spent on reasoning", complete().isCutOff)
        assertTrue("stopped by a filter", complete().isCutOff)
        assertTrue("filtered completely", complete().isCutOff)
        assertFalse(complete().isCutOff)
    }

    @Test
    fun answerThatDidNotSayItFinished_isMarkedAsCutOff() = runTest {
        for (finish in listOf("", """"finish_reason":null,""", """"finish_reason":"tool_calls",""", """"finish_reason":7,""")) {
            server.enqueue(MockResponse().setBody("""{"choices":[{$finish"message":{"content":"Half"}}]}"""))
            val result = complete()
            assertEquals("Half", result.content)
            assertTrue(finish, result.isCutOff)
        }
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":""}}]}"""))
        assertTrue("empty", complete().isCutOff)
    }

    private fun lastLogWithoutTime() = logged.last().replace(Regex("elapsedMs=\\d+"), "elapsedMs=0")

    @Test
    fun finishedAnswer_logsWhyItEndedButNotWhatItSays() = runTest {
        server.enqueue(
            MockResponse().setHeader("X-Generation-Id", "gen-1").setBody(
                """
                {"id":"gen-body","provider":"DeepInfra","choices":[{"finish_reason":"length",
                "native_finish_reason":"max_tokens","message":{"content":"private answer"}}],
                "usage":{"prompt_tokens":10,"completion_tokens":5,"cost":0.0004,
                "prompt_tokens_details":{"cached_tokens":4}}}
                """,
            ),
        )

        complete()

        assertEquals(
            "chat ok model=deepseek/deepseek-v4.1-flash provider=DeepInfra finishReason=length " +
                "nativeFinishReason=max_tokens promptTokens=10 completionTokens=5 cachedTokens=4 cost=4.0E-4 " +
                "isCutOff=true genId=gen-1 elapsedMs=0",
            lastLogWithoutTime(),
        )
    }

    @Test
    fun rejectedAnswer_logsWhyItEnded() = runTest {
        errorFor(
            MockResponse().setBody(
                """
                {"id":"gen-2","provider":"Wafer","choices":[{"finish_reason":"error",
                "error":{"message":"private upstream"},"message":{"content":"private answer"}}],
                "usage":{"prompt_tokens":10,"cost":0.1}}
                """,
            ),
        )
        assertEquals(
            "chat err status=200 type=ProviderFailure model=deepseek/deepseek-v4.1-flash provider=Wafer " +
                "finishReason=error nativeFinishReason=null promptTokens=10 completionTokens=null cachedTokens=null " +
                "cost=0.1 isCutOff=true genId=gen-2 elapsedMs=0",
            lastLogWithoutTime(),
        )
    }

    @Test
    fun unreadableAnswer_logsItsGenerationId() = runTest {
        errorFor(MockResponse().setHeader("X-Generation-Id", "gen-3").setBody("not json"))
        assertTrue(logged.last(), "status=200" in logged.last() && "genId=gen-3" in logged.last())
    }

    @Test
    fun cutOffAnswersAndErrors_areLoggedAsWarnings() = runTest {
        server.enqueue(answer("Whole"))
        server.enqueue(answer("Half", finish = "length"))
        repeat(2) { complete() }
        errorFor(MockResponse().setResponseCode(500))
        errorFor(MockResponse().setBody("not json"))
        assertEquals(listOf(Log.INFO, Log.WARN, Log.WARN, Log.WARN), logPriorities)
    }

    @Test
    fun logs_neverHoldPrivateText() = runTest {
        val long = "private words ".repeat(20)
        server.enqueue(
            MockResponse().setBody(
                """{"provider":"private: \"words\"\nmore","choices":[{"finish_reason":"stop",
                "native_finish_reason":"$long","message":{"content":"private answer"}}]}""",
            ),
        )
        complete()
        errorFor(MockResponse().setBody("private, not JSON"))
        errorFor(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"private upstream"}}"""))

        assertEquals(3, logged.size)
        for (line in logged) {
            for (secret in listOf("private", "sk-or", "Be brief", "नमस्ते")) assertFalse(line, secret in line)
        }
        assertTrue(logged[0], "provider=other" in logged[0] && "nativeFinishReason=other" in logged[0])
        assertTrue(logged[2], "status=500 type=ProviderFailure model=deepseek/deepseek-v4.1-flash" in logged[2])
    }

    @Test
    fun timeoutWhileReadingTheAnswer_saysItMayHaveBeenBilled() = runTest {
        val impatient = OpenRouterClient.defaultHttpClient().newBuilder()
            .readTimeout(200, TimeUnit.MILLISECONDS).build()
        client = OpenRouterChatClient(server.url("/api/v1/").toString(), impatient)

        val error = errorFor(answer().setSocketPolicy(SocketPolicy.STALL_SOCKET_AT_START))
        val slowBody = errorFor(answer().setBodyDelay(2, TimeUnit.SECONDS))

        assertTrue("$error", error is OpenRouterException.Timeout)
        assertTrue("$slowBody", slowBody is OpenRouterException.Timeout)
    }

    @Test
    fun droppedConnection_isNotSilentlySentAgain() = runTest {
        // OkHttp only retries when it knows another address for the host.
        val address = InetAddress.getByName(server.hostName)
        val twoRoutes = OpenRouterChatClient.defaultHttpClient().newBuilder()
            .dns(object : Dns {
                override fun lookup(hostname: String) = listOf(address, address)
            })
            .build()
        client = OpenRouterChatClient(server.url("/api/v1/").toString(), twoRoutes)
        server.enqueue(answer().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(answer("billed twice"))

        val error = runCatching { complete() }.exceptionOrNull()

        assertTrue("$error", error is OpenRouterException.NetworkFailure)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun complete_neverFollowsRedirects() = runTest {
        MockWebServer().use { other ->
            other.start()
            for (status in listOf(302, 307, 308)) {
                errorFor(MockResponse().setResponseCode(status).setHeader("Location", other.url("/steal").toString()))
            }
            assertEquals("transcript sent elsewhere", 0, other.requestCount)
        }
    }

    @Test
    fun unknownModel_isRefusedWithoutARequest() = runTest {
        assertTrue(runCatching { complete(model = "unknown/model") }.exceptionOrNull() is OpenRouterException.InvalidRequest)
        assertEquals(0, server.requestCount)
    }
}
