package io.github.gprot42.trupost.providers.jmap

import io.github.gprot42.trupost.core.sync.OtherFiltersException
import io.github.gprot42.trupost.providers.imap.SieveScript
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Blocking through JMAP Sieve (RFC 9661) against a stand-in server that keeps scripts in memory. */
class JmapSieveTest {
    private val server = MockWebServer()

    /** Script id → (name, text, active). */
    private val scripts = linkedMapOf<String, Triple<String, String, Boolean>>()
    private val blobs = mutableMapOf<String, String>()
    private var nextId = 1
    private var extensions = listOf("fileinto", "include")
    private var sieve = true

    private fun client(): JmapClient {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        return JmapClient(JmapConfig(server.url("/session").toString(), "me@example.org", bearer = true), "token", OkHttpClient())
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `blocking makes and switches on the app's own script`() = runTest {
        val sieve = JmapSieve(client())
        assertTrue(sieve.available())
        sieve.setBlocked(setOf("spam@x.example"), "Trash")
        val (name, text, active) = scripts.values.single()
        assertEquals(SieveScript.NAME, name)
        assertTrue(active)
        assertTrue(text.contains("if address :is \"from\" [\"spam@x.example\"] {\r\n    fileinto \"Trash\";\r\n    stop;"))

        // Unblocking everyone switches it off again.
        sieve.setBlocked(emptySet(), "Trash")
        assertFalse(scripts.values.single().third)
    }

    @Test
    fun `filters made elsewhere keep running`() = runTest {
        scripts["w1"] = Triple("webmail", "keep;", true)
        JmapSieve(client()).setBlocked(setOf("spam@x.example"), "Trash")
        val ours = scripts.values.first { it.first == SieveScript.NAME }
        assertTrue(ours.third)
        assertTrue(ours.second.contains("include :personal \"webmail\";"))
        assertFalse(scripts.getValue("w1").third)

        JmapSieve(client2()).setBlocked(emptySet(), "Trash")
        assertTrue("the webmail filters run again", scripts.getValue("w1").third)
    }

    @Test
    fun `without include, other filters are never switched off`() = runTest {
        extensions = listOf("fileinto")
        scripts["w1"] = Triple("webmail", "keep;", true)
        try {
            JmapSieve(client()).setBlocked(setOf("spam@x.example"), "Trash")
            throw AssertionError("expected refusal")
        } catch (e: OtherFiltersException) {
            assertEquals("webmail", e.name)
        }
        assertTrue(scripts.getValue("w1").third)
    }

    @Test
    fun `a server without Sieve says so`() = runTest {
        sieve = false
        assertFalse(JmapSieve(client()).available())
    }

    /** A second client on the same running server (the first test step already started it). */
    private fun client2() = JmapClient(JmapConfig(server.url("/session").toString(), "me@example.org", bearer = true), "token", OkHttpClient())

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.path.orEmpty()
        return when {
            path.startsWith("/session") -> MockResponse().setBody(
                """{"apiUrl":"${server.url("/api")}","downloadUrl":"${server.url("/dl/")}{accountId}/{blobId}/{name}?t={type}",
                "uploadUrl":"${server.url("/up/")}{accountId}","primaryAccounts":{"urn:ietf:params:jmap:mail":"A"},
                "accounts":{"A":{"accountCapabilities":{"urn:ietf:params:jmap:mail":{}""" +
                    (if (sieve) ""","urn:ietf:params:jmap:sieve":{"sieveExtensions":${extensions.joinToString(",", "[", "]") { "\"$it\"" }}}""" else "") +
                    "}}}}",
            )
            path.startsWith("/up/") -> {
                val id = "b${nextId++}"
                blobs[id] = request.body.readUtf8()
                MockResponse().setBody("""{"blobId":"$id"}""")
            }
            path.startsWith("/dl/") -> MockResponse().setBody(blobs.getValue(path.removePrefix("/dl/A/").substringBefore('/')))
            else -> {
                val call = Json.parseToJsonElement(request.body.readUtf8()).jsonObject["methodCalls"]!!.jsonArray[0].jsonArray
                val method = call[0].jsonPrimitive.content
                val args = call[1].jsonObject
                MockResponse().setBody("""{"methodResponses":[["$method",${if (method == "SieveScript/get") list() else set(args)},"c0"]]}""")
            }
        }
    }

    private fun list(): String = scripts.entries.joinToString(",", """{"list":[""", "]}") { (id, s) ->
        val blob = blobs.entries.firstOrNull { it.value == s.second }?.key ?: "b-$id".also { blobs[it] = s.second }
        """{"id":"$id","name":"${s.first}","blobId":"$blob","isActive":${s.third}}"""
    }

    private fun set(args: JsonObject): String {
        var created: String? = null
        args["create"]?.jsonObject?.forEach { (key, v) ->
            val id = "s${nextId++}"
            scripts[id] = Triple(v.jsonObject["name"]!!.jsonPrimitive.content, blobs.getValue(v.jsonObject["blobId"]!!.jsonPrimitive.content), false)
            if (key == "s") created = id
        }
        args["update"]?.jsonObject?.forEach { (id, v) ->
            val old = scripts.getValue(id)
            scripts[id] = old.copy(second = blobs.getValue(v.jsonObject["blobId"]!!.jsonPrimitive.content))
        }
        args["onSuccessActivateScript"]?.jsonPrimitive?.content?.let { target ->
            val id = if (target == "#s") created!! else target
            scripts.replaceAll { key, s -> s.copy(third = key == id) }
        }
        if (args["onSuccessDeactivateScript"]?.jsonPrimitive?.content == "true") scripts.replaceAll { _, s -> s.copy(third = false) }
        return """{"created":${created?.let { """{"s":{"id":"$it"}}""" } ?: "null"}}"""
    }
}
