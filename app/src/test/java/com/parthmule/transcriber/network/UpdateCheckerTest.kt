package com.parthmule.transcriber.network

import com.parthmule.transcriber.data.ApiKeyStore
import com.parthmule.transcriber.data.InMemoryKeyValueStore
import com.parthmule.transcriber.data.ReversingFakeCipher
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val RELEASES = "https://github.com/parthmule28/transcriber/releases"
private const val PAGE_URL = "$RELEASES/tag/v0.5.0"
private const val APK_URL = "$RELEASES/download/v0.5.0/transcriber-v0.5.0.apk"

class UpdateCheckerTest {
    private lateinit var server: MockWebServer
    private lateinit var checker: UpdateChecker
    private lateinit var store: ApiKeyStore

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        checker = UpdateChecker(baseUrl = server.url("/").toString())
        store = ApiKeyStore(InMemoryKeyValueStore(), ReversingFakeCipher())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun releaseJson(
        tag: String = "v0.5.0",
        pageUrl: String = PAGE_URL,
        assets: String = """
            {"name":"SHA256SUMS.txt","browser_download_url":"$RELEASES/download/v0.5.0/SHA256SUMS.txt"},
            {"name":"transcriber-v0.5.0.apk","browser_download_url":"$APK_URL"}
        """,
        body: String = "Language picker",
    ) = """{"tag_name":"$tag","html_url":"$pageUrl","body":"$body","assets":[$assets]}"""

    private fun enqueue(body: String) = server.enqueue(MockResponse().setBody(body))

    @Test
    fun check_requestsLatestReleaseAnonymouslyAndPrefersApkAsset() = runTest {
        enqueue(releaseJson())

        val release = checker.check()

        assertEquals(Release("0.5.0", APK_URL, "Language picker"), release)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/repos/parthmule28/transcriber/releases/latest", request.path)
        assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        assertEquals("Transcriber-Android", request.getHeader("User-Agent"))
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun check_fallsBackToReleasePageWithoutApk() = runTest {
        enqueue(releaseJson(assets = ""))
        assertEquals(PAGE_URL, checker.check()?.downloadUrl)
    }

    @Test
    fun check_fallsBackToReleasePageWhenApkLinkIsUnsafe() = runTest {
        for (unsafe in listOf(
            "http://github.com/a.apk",
            "https://evil.example/a.apk",
            "https://github.com.evil.example/a.apk",
            "intent://github.com/a.apk",
        )) {
            enqueue(releaseJson(assets = """{"name":"a.apk","browser_download_url":"$unsafe"}"""))
            assertEquals(unsafe, PAGE_URL, checker.check()?.downloadUrl)
        }
    }

    @Test
    fun check_returnsNullWhenNoLinkIsSafe() = runTest {
        enqueue(releaseJson(pageUrl = "intent://github.com/x", assets = ""))
        assertNull(checker.check())
    }

    @Test
    fun check_truncatesLongReleaseNotes() = runTest {
        enqueue(releaseJson(body = "x".repeat(5_000)))

        val preview = checker.check()!!.notesPreview!!

        assertTrue("was ${preview.length}", preview.length <= 301)
        assertTrue(preview.endsWith("…"))
    }

    @Test
    fun check_returnsNullForErrorsAndMalformedResponses() = runTest {
        for (code in listOf(403, 404, 429, 500)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody(releaseJson()))
            assertNull("HTTP $code", checker.check())
        }
        for (body in listOf("", "not json", "[]", "{}", """{"tag_name":5}""", releaseJson(tag = "nightly"))) {
            enqueue(body)
            assertNull("body '$body'", checker.check())
        }
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertNull("disconnect", checker.check())
    }

    @Test
    fun refresh_reportsAndCachesNewerRelease() = runTest {
        enqueue(releaseJson())

        val result = checker.refresh(store, installedVersion = "0.4.0", nowMillis = 1_000L)

        assertEquals(UpdateCheckResult.Available(Release("0.5.0", APK_URL, "Language picker")), result)
        assertEquals(Release("0.5.0", APK_URL), store.availableUpdate("0.4.0"))
    }

    @Test
    fun refresh_reportsUpToDateForInstalledVersion() = runTest {
        enqueue(releaseJson())
        assertEquals(UpdateCheckResult.UpToDate, checker.refresh(store, "0.5.0", nowMillis = 1_000L))
    }

    @Test
    fun refresh_failureKeepsCachedReleaseAndThrottlesNextAutomaticCheck() = runTest {
        store.cacheLatestRelease(Release("0.5.0", APK_URL))
        server.enqueue(MockResponse().setResponseCode(403))

        val result = checker.refresh(store, installedVersion = "0.4.0", nowMillis = 1_000L)

        assertEquals(UpdateCheckResult.Failed, result)
        assertEquals(Release("0.5.0", APK_URL), store.availableUpdate("0.4.0"))
        assertEquals(false, store.isUpdateCheckDue(nowMillis = 2_000L))
    }
}
