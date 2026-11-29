package io.github.gprot42.trupost.providers.gmail

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Gmail's batch endpoint: what is sent, and reading an answer that mixes found, gone and refused messages. */
class GmailBatchTest {
    private val server = MockWebServer()
    private lateinit var batch: GmailBatch

    @Before
    fun setUp() {
        server.start()
        batch = GmailBatch(OkHttpClient(), server.url("/").toString())
    }

    @After
    fun tearDown() = server.shutdown()

    private fun part(i: Int, status: String, body: String) =
        "--batch_abc\r\nContent-Type: application/http\r\nContent-ID: <response-item$i>\r\n\r\n" +
            "HTTP/1.1 $status\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$body\r\n"

    @Test
    fun `one request carries every lookup, and each answer is read`() = runTest {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "multipart/mixed; boundary=batch_abc").setBody(
                part(0, "200 OK", """{"id":"m1","threadId":"t1","labelIds":["INBOX","UNREAD"],"snippet":"Hi"}""") +
                    part(1, "404 Not Found", """{"error":{"code":404}}""") +
                    part(2, "429 Too Many Requests", """{"error":{"code":429}}""") +
                    "--batch_abc--\r\n",
            ),
        )
        val result = batch.metadata("Bearer t", listOf("m1", "m2", "m3"), listOf("From", "Subject"))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/batch/gmail/v1", request.path)
        assertEquals("Bearer t", request.getHeader("Authorization"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/mixed; boundary=batch_"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("GET /gmail/v1/users/me/messages/m1?format=metadata&metadataHeaders=From&metadataHeaders=Subject"))
        assertTrue(body.contains("Content-ID: <item2>"))

        assertEquals(listOf("m1"), result.messages.map { it.id })
        assertEquals(listOf("INBOX", "UNREAD"), result.messages.single().labelIds)
        assertEquals(setOf("m2"), result.gone)
        assertEquals("the rate-limited one is asked for again", setOf("m3"), result.retry)
    }

    @Test
    fun `an answer that leaves one out asks for it again`() = runTest {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "multipart/mixed; boundary=\"batch_abc\"")
                .setBody(part(0, "200 OK", """{"id":"m1","threadId":"t1"}""") + "--batch_abc--\r\n"),
        )
        val result = batch.metadata("Bearer t", listOf("m1", "m2"), emptyList())
        assertEquals(setOf("m2"), result.retry)
    }

    @Test(expected = GmailUnauthorizedException::class)
    fun `a refused sign-in is reported as such`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        batch.metadata("Bearer t", listOf("m1"), emptyList())
    }
}
