package io.github.gprot42.trupost.core.ai

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

class XaiSignInTest {
    private val server = MockWebServer()
    private lateinit var signIn: XaiSignIn

    @Before
    fun setUp() {
        server.start()
        signIn = XaiSignIn(OkHttpClient(), server.url("/").toString())
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `starting asks for a code and only ever points at x_ai`() = runTest {
        val body = """{"device_code":"dc","user_code":"ABCD-1234","verification_uri":"https://accounts.x.ai/oauth2/device",""" +
            """"verification_uri_complete":"https://evil.example/steal?code=ABCD-1234","interval":3,"expires_in":600}"""
        server.enqueue(MockResponse().setBody(body))
        val code = signIn.start()
        assertEquals("ABCD-1234", code.userCode)
        assertEquals("https://accounts.x.ai/oauth2/device", code.verificationUrl)
        assertEquals(3L, code.intervalSeconds)
        val sent = server.takeRequest()
        assertEquals("/oauth2/device/code", sent.path)
        assertTrue(sent.body.readUtf8().contains("client_id="))
    }

    @Test
    fun `polling tells waiting, slow down, refused and expired apart`() = runTest {
        listOf("authorization_pending", "slow_down", "access_denied", "expired_token").forEach {
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"$it"}"""))
        }
        assertEquals(XaiPoll.Waiting(slowDown = false), signIn.poll("dc"))
        assertEquals(XaiPoll.Waiting(slowDown = true), signIn.poll("dc"))
        assertEquals(XaiPoll.Refused, signIn.poll("dc"))
        assertEquals(XaiPoll.Expired, signIn.poll("dc"))
    }

    @Test
    fun `approval returns the tokens`() = runTest {
        server.enqueue(MockResponse().setBody("""{"access_token":"at","refresh_token":"rt","expires_in":900}"""))
        assertEquals(XaiPoll.Approved(XaiTokens("at", "rt", 900)), signIn.poll("dc"))
        assertTrue(server.takeRequest().body.readUtf8().contains("device_code=dc"))
    }

    @Test
    fun `a refused refresh means sign in again`() = runTest {
        server.enqueue(MockResponse().setBody("""{"access_token":"at2","expires_in":900}"""))
        assertEquals(XaiTokens("at2", null, 900), signIn.refresh("rt"))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        assertTrue(runCatching { signIn.refresh("rt") }.exceptionOrNull() is AiException.BadKey)
    }

    @Test
    fun `the email shown comes from the token, and junk is ignored`() {
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"email":"me@example.com"}""".toByteArray())
        assertEquals("me@example.com", XaiSignIn.emailOf("h.$payload.s"))
        assertNull(XaiSignIn.emailOf("not-a-token"))
        assertTrue(XaiSignIn.isXai("https://accounts.x.ai/oauth2/device?user_code=A"))
        assertFalse(XaiSignIn.isXai("http://accounts.x.ai/"))
        assertFalse(XaiSignIn.isXai("https://x.ai.evil.example/"))
    }
}
