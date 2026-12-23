package io.github.gprot42.trupost.core.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Request shape and response handling for each provider, against a local server. */
class AiClientTest {
    private val server = MockWebServer()
    private lateinit var client: AiClient

    @Before
    fun setUp() {
        server.start()
        client = AiClient(OkHttpClient()) { server.url("/").toString() }
    }

    @After
    fun tearDown() = server.shutdown()

    private fun request(provider: AiProvider, effort: GrokEffort? = null) =
        AiRequest(provider, "test-key", "model-x", system = "Be brief.", user = "Hello", effort = effort)

    @Test
    fun `Grok sends a bearer key, both messages and the Heavy reasoning effort`() = runTest {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":" Hi there "}}]}"""))
        assertEquals("Hi there", client.complete(request(AiProvider.XAI, GrokEffort.HEAVY)))

        val sent = server.takeRequest()
        assertEquals("/chat/completions", sent.path)
        assertEquals("Bearer test-key", sent.getHeader("Authorization"))
        assertEquals(
            """{"model":"model-x","messages":[{"role":"system","content":"Be brief."},{"role":"user","content":"Hello"}],""" +
                """"stream":false,"reasoning":{"effort":"xhigh"}}""",
            sent.body.readUtf8(),
        )
    }

    @Test
    fun `OpenRouter gets no reasoning field`() = runTest {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
        client.complete(request(AiProvider.OPENROUTER, GrokEffort.HEAVY))
        assertFalse(server.takeRequest().body.readUtf8().contains("reasoning"))
    }

    @Test
    fun `Gemini puts the key in a header, not the URL, and joins the answer parts`() = runTest {
        server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"Hi "},{"text":"there"}]}}]}"""))
        assertEquals("Hi there", client.complete(request(AiProvider.GEMINI)))

        val sent = server.takeRequest()
        assertEquals("/models/model-x:generateContent", sent.path)
        assertEquals("test-key", sent.getHeader("x-goog-api-key"))
        assertNull(sent.getHeader("Authorization"))
        assertEquals(
            """{"systemInstruction":{"parts":[{"text":"Be brief."}]},"contents":[{"role":"user","parts":[{"text":"Hello"}]}]}""",
            sent.body.readUtf8(),
        )
    }

    @Test
    fun `model lists are read per provider, and Gemini's keep only text models`() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"grok-4.7"},{"id":"grok-4.7-fast"}]}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"models":[{"name":"models/gemini-a","supportedGenerationMethods":["generateContent"]},
                {"name":"models/embed-b","supportedGenerationMethods":["embedContent"]}]}""",
            ),
        )
        assertEquals(listOf("grok-4.7", "grok-4.7-fast"), client.models(AiProvider.XAI, "k"))
        assertEquals("/models", server.takeRequest().path)
        assertEquals(listOf("gemini-a"), client.models(AiProvider.GEMINI, "k"))
    }

    @Test
    fun `errors become things the user can act on`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Incorrect API key"}}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"slow down"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"The model model-x does not exist"}}"""))
        server.enqueue(MockResponse().setBody("""{"candidates":[],"promptFeedback":{"blockReason":"SAFETY"}}"""))
        server.enqueue(MockResponse().setResponseCode(500).setBody("not json"))

        assertTrue(failureOf { client.complete(request(AiProvider.XAI)) } is AiException.BadKey)
        assertTrue(failureOf { client.complete(request(AiProvider.OPENROUTER)) } is AiException.RateLimited)
        assertEquals("model-x", (failureOf { client.complete(request(AiProvider.XAI)) } as AiException.UnknownModel).model)
        assertEquals("SAFETY", (failureOf { client.complete(request(AiProvider.GEMINI)) } as AiException.NoAnswer).reason)
        assertEquals(500, (failureOf { client.complete(request(AiProvider.XAI)) } as AiException.Server).code)
    }

    @Test
    fun `an unreachable provider is reported as offline`() = runTest {
        server.shutdown()
        assertTrue(failureOf { client.complete(request(AiProvider.XAI)) } is AiException.Offline)
    }

    private suspend fun failureOf(block: suspend () -> Unit): AiException = try {
        block()
        fail("expected a failure")
        error("unreachable")
    } catch (e: AiException) {
        e
    }

    @Test
    fun `a streamed Grok answer is reported as it grows`() = runTest {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}\n\n" +
                    ": keep-alive\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\" there\"}}]}\n\n" +
                    "data: [DONE]\n\n",
            ),
        )
        val seen = mutableListOf<String>()
        assertEquals("Hello there", client.stream(request(AiProvider.XAI, GrokEffort.FAST)) { seen += it })
        assertEquals(listOf("Hello", "Hello there"), seen)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"stream\":true"))
    }

    @Test
    fun `a streamed Gemini answer is reported as it grows`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Guten\"}]}}]}\n\n" +
                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\" Tag\"}]}}]}\n\n",
            ),
        )
        val seen = mutableListOf<String>()
        assertEquals("Guten Tag", client.stream(request(AiProvider.GEMINI)) { seen += it })
        assertEquals(listOf("Guten", "Guten Tag"), seen)
        assertEquals("/models/model-x:streamGenerateContent?alt=sse", server.takeRequest().path)
    }

    @Test
    fun `a refused streamed request says why`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key"}}"""))
        val error = runCatching { client.stream(request(AiProvider.XAI)) {} }.exceptionOrNull()
        assertTrue(error is AiException.BadKey)
    }

    @Test
    fun `stopping a streamed answer ends the request at once and reports no network error`() = runBlocking {
        val line = "data: {\"choices\":[{\"delta\":{\"content\":\"word \"}}]}\n\n"
        // One line a second for a minute.
        server.enqueue(MockResponse().setBody(line.repeat(60)).throttleBody(line.length.toLong(), 1, TimeUnit.SECONDS))
        val started = CompletableDeferred<Unit>()
        var failure: Throwable? = null
        val job = launch(Dispatchers.Default) {
            try {
                client.stream(request(AiProvider.XAI)) { started.complete(Unit) }
            } catch (e: Throwable) {
                failure = e
                throw e
            }
        }
        withTimeout(10_000) {
            started.await()
            job.cancelAndJoin()
        }
        assertTrue("$failure", failure is CancellationException)
    }
}
