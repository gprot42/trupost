package io.github.gprot42.trupost.providers.jmap

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class JmapClientTest {
    private val server = MockWebServer()
    private lateinit var client: JmapClient

    @Before
    fun setUp() {
        server.start()
        client = JmapClient(JmapConfig(server.url("/jmap/session").toString(), "me@example.org", bearer = true), "token-123", OkHttpClient())
    }

    @After
    fun tearDown() = server.shutdown()

    private fun session() = MockResponse().setBody(
        """
        {"apiUrl":"${server.url("/api/")}","downloadUrl":"${server.url("/download/")}{accountId}/{blobId}/{name}?type={type}",
         "uploadUrl":"${server.url("/upload/")}{accountId}/","eventSourceUrl":"${server.url("/events")}?types={types}&closeafter={closeafter}&ping={ping}",
         "primaryAccounts":{"urn:ietf:params:jmap:mail":"u1"},
         "accounts":{"u1":{"accountCapabilities":{"urn:ietf:params:jmap:mail":{},"urn:ietf:params:jmap:submission":{}}}}}
        """.trimIndent(),
    )

    @Test
    fun `reads the session with a bearer token`() = runTest {
        server.enqueue(session())
        val s = client.session()
        assertEquals("u1", s.accountId)
        assertTrue(s.canSubmit)
        assertEquals("Bearer token-123", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `batches calls in one request, fills in the account, and returns results by call`() = runTest {
        server.enqueue(session())
        server.enqueue(
            MockResponse().setBody(
                """{"methodResponses":[["Mailbox/get",{"list":[{"id":"m1","role":"inbox"}]},"c0"],["Identity/get",{"list":[]},"c1"]]}""",
            ),
        )
        val r = client.call("Mailbox/get" to buildJsonObject { put("ids", null as String?) }, "Identity/get" to buildJsonObject { })
        assertEquals("m1", r.getValue("c0")["list"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)
        server.takeRequest() // session
        val sent = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val calls = sent["methodCalls"]!!.jsonArray
        assertEquals(2, calls.size)
        assertEquals("u1", calls[0].jsonArray[1].jsonObject["accountId"]!!.jsonPrimitive.content)
        assertTrue(sent["using"]!!.jsonArray.any { it.jsonPrimitive.content == JmapClient.MAIL })
    }

    @Test
    fun `a method error and a refused token are told apart`() = runTest {
        server.enqueue(session())
        server.enqueue(MockResponse().setBody("""{"methodResponses":[["error",{"type":"cannotCalculateChanges"},"c0"]]}"""))
        val e = runCatching { client.call("Email/changes" to buildJsonObject { put("sinceState", "1") }) }.exceptionOrNull()
        assertEquals("cannotCalculateChanges", (e as JmapMethodException).type)

        val refused =
            JmapClient(JmapConfig(server.url("/jmap/session").toString(), "me@example.org", bearer = false), "wrong", OkHttpClient())
        server.enqueue(MockResponse().setResponseCode(401))
        assertThrows(JmapAuthException::class.java) { kotlinx.coroutines.runBlocking { refused.session() } }
    }

    @Test
    fun `uploads return a blob, downloads fill in the address template`() = runTest {
        server.enqueue(session())
        server.enqueue(MockResponse().setBody("""{"accountId":"u1","blobId":"B9","type":"message/rfc822","size":3}"""))
        assertEquals("B9", client.upload("abc".toByteArray(), "message/rfc822"))
        server.enqueue(MockResponse().setBody("raw"))
        assertArrayEquals("raw".toByteArray(), client.download("B9", "my file.eml", "message/rfc822"))
        server.takeRequest()
        assertEquals("/upload/u1/", server.takeRequest().path)
        assertEquals("/download/u1/B9/my%20file.eml?type=message%2Frfc822", server.takeRequest().path)
    }

    @Test
    fun `push signals once per state event`() = kotlinx.coroutines.runBlocking {
        server.enqueue(session())
        val events = "event: ping\ndata: {}\n\nevent: state\ndata: {\"changed\":{}}\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(events))
        withTimeout(5_000) { client.changes().first() }
        server.takeRequest()
        assertTrue(server.takeRequest().path!!.startsWith("/events?types=Email&closeafter=no"))
        Unit
    }

    @Test
    fun `the usual session address for an email address`() {
        assertEquals("https://api.fastmail.com/jmap/session", JmapConfig.sessionUrlFor("me@fastmail.com"))
        assertEquals("https://example.org/.well-known/jmap", JmapConfig.sessionUrlFor("me@example.org"))
    }
}
