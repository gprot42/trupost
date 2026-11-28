package io.github.gprot42.trupost.providers.gmail

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GmailPacingTest {
    private val server = MockWebServer()
    private val waits = mutableListOf<Long>()
    private var clock = 0L
    private val client = OkHttpClient.Builder()
        .addInterceptor(GmailPacing(spacingMillis = 40, backoffMillis = 100, sleep = { waits += it; clock += it }, now = { clock }))
        .build()

    @After fun tearDown() = server.shutdown()

    private fun get() = client.newCall(Request.Builder().url(server.url("/gmail/v1/users/me/messages/1")).build()).execute()

    private fun rateLimited() = MockResponse().setResponseCode(403).setBody(
        """{"error":{"code":403,"message":"User-rate limit exceeded.","errors":[{"domain":"usageLimits","reason":"userRateLimitExceeded"}]}}""",
    )

    @Test
    fun `a rate-limit refusal is retried and the caller only sees the answer`() {
        server.enqueue(rateLimited())
        server.enqueue(rateLimited())
        server.enqueue(MockResponse().setBody("{}"))
        get().use { assertEquals(200, it.code) }
        assertEquals(3, server.requestCount)
        assertTrue("waited between tries: $waits", waits.size >= 2 && waits.all { it >= 100 })
    }

    @Test
    fun `a refusal that never clears comes back as try-later, not forbidden`() {
        repeat(5) { server.enqueue(rateLimited()) }
        get().use { assertEquals(429, it.code) }
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `a real permission refusal is not retried`() {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"error":{"code":403,"message":"Insufficient Permission","errors":[{"reason":"insufficientPermissions"}]}}"""),
        )
        get().use { assertEquals(403, it.code) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `server errors are retried and not-found is not`() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody("{}"))
        get().use { assertEquals(200, it.code) }
        server.enqueue(MockResponse().setResponseCode(404))
        get().use { assertEquals(404, it.code) }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `requests are spaced out`() {
        repeat(3) { server.enqueue(MockResponse().setBody("{}")) }
        repeat(3) { get().close() }
        assertEquals(listOf(40L, 40L), waits)
    }
}
