package io.github.gprot42.trupost.providers.masked

import io.github.gprot42.trupost.providers.jmap.JmapClient
import io.github.gprot42.trupost.providers.jmap.JmapConfig
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The three services' request shapes, as their documentation gives them, against scripted servers. */
class MaskedServicesTest {
    private val server = MockWebServer()
    private val seen = CopyOnWriteArrayList<Pair<RecordedRequest, String>>()
    private var answer: (RecordedRequest, String) -> MockResponse = { _, _ -> MockResponse().setResponseCode(404) }
    private val http = OkHttpClient()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                seen += request to body
                return answer(request, body)
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private val base get() = server.url("/").toString()

    // ---- SimpleLogin ----

    @Test
    fun simpleLoginListsPagesCreatesTogglesAndDeletes() {
        val page0 = (1..20).joinToString(",") {
            """{"id":$it,"email":"a$it@sl.test","enabled":true,"note":null,"creation_timestamp":1700000000,"nb_forward":2}"""
        }
        answer = { r, _ ->
            when {
                r.getHeader("Authentication") != "sl-key" -> json("""{"error":"Wrong api key"}""", 401)
                r.path!!.startsWith("/api/v2/aliases?page_id=0") -> json("""{"aliases":[$page0]}""")
                r.path!!.startsWith("/api/v2/aliases?page_id=1") -> json("""{"aliases":[{"id":21,"email":"Shop@sl.test","enabled":false,"note":"shop"}]}""")
                r.path!!.startsWith("/api/alias/random/new") -> json("""{"id":99,"email":"new@sl.test","enabled":true,"note":"news"}""", 201)
                r.path == "/api/aliases/21/toggle" -> json("""{"enabled":true}""")
                r.method == "DELETE" -> json("""{"deleted":true}""")
                else -> json("{}", 404)
            }
        }
        val sl = SimpleLogin("sl-key", base, http)
        val all = sl.list()
        assertEquals(21, all.size)
        assertEquals(MaskedAddress("21", "shop@sl.test", false, "shop", null, null), all.last())
        assertEquals(1_700_000_000_000L, all.first().createdAtMillis)

        val made = sl.create("news", "https://news.example/signup")
        assertEquals("new@sl.test", made.email)
        val create = seen.first { it.first.path!!.startsWith("/api/alias/random/new") }
        assertEquals("news.example", create.first.requestUrl!!.queryParameter("hostname"))
        assertEquals("""{"note":"news"}""", create.second)

        sl.setEnabled("21", true)
        assertEquals(1, seen.count { it.first.path == "/api/aliases/21/toggle" })
        sl.delete("21")
        assertTrue(seen.any { it.first.method == "DELETE" && it.first.path == "/api/aliases/21" })

        assertThrows(MaskedAuthException::class.java) { SimpleLogin("wrong", base, http).list() }
    }

    // ---- addy.io ----

    @Test
    @Suppress("CyclomaticComplexMethod") // the scripted server answers each call it is asked
    fun addyListsCreatesOnTheDefaultDomainAndSwitches() {
        answer = { r, _ ->
            when {
                r.getHeader("Authorization") != "Bearer addy-token" -> json("{}", 401)
                r.getHeader("X-Requested-With") != "XMLHttpRequest" -> json("{}", 400)
                r.path!!.startsWith("/api/v1/aliases?") && r.requestUrl!!.queryParameter("page[number]") == "1" ->
                    json(
                        """{"data":[{"id":"u-1","email":"one@anonaddy.me","active":true,"description":"one",""" +
                            """"created_at":"2026-11-01 10:00:00","emails_forwarded":5}],"meta":{"last_page":2}}""",
                    )
                r.path!!.startsWith("/api/v1/aliases?") -> json("""{"data":[{"id":"u-2","email":"two@anonaddy.me","active":false}],"meta":{"last_page":2}}""")
                r.path == "/api/v1/account-details" -> json("""{"data":{"default_alias_domain":"anonaddy.me","default_alias_format":"random_words"}}""")
                r.path == "/api/v1/aliases" && r.method == "POST" ->
                    json("""{"data":{"id":"u-3","email":"fresh@anonaddy.me","active":true,"description":"shop · shop.example"}}""", 201)
                r.path == "/api/v1/active-aliases" -> json("""{"data":{"id":"u-2","active":true}}""")
                r.method == "DELETE" -> MockResponse().setResponseCode(204)
                else -> json("{}", 404)
            }
        }
        val addy = Addy("addy-token", base, http)
        val all = addy.list()
        assertEquals(listOf("one@anonaddy.me", "two@anonaddy.me"), all.map { it.email })
        assertEquals(5, all[0].forwarded)
        assertFalse(all[1].enabled)
        assertTrue(all[0].createdAtMillis != null)

        assertEquals("fresh@anonaddy.me", addy.create("shop", "shop.example").email)
        val create = seen.first { it.first.path == "/api/v1/aliases" && it.first.method == "POST" }.second
        assertTrue(create, create.contains("\"domain\":\"anonaddy.me\"") && create.contains("\"format\":\"random_words\""))

        addy.setEnabled("u-2", true)
        assertEquals("""{"id":"u-2"}""", seen.first { it.first.path == "/api/v1/active-aliases" }.second)
        addy.setEnabled("u-2", false)
        assertTrue(seen.any { it.first.method == "DELETE" && it.first.path == "/api/v1/active-aliases/u-2" })
        addy.delete("u-2")
        assertTrue(seen.any { it.first.method == "DELETE" && it.first.path == "/api/v1/aliases/u-2" })
    }

    // ---- Fastmail ----

    private val session = """{"apiUrl":"%s","downloadUrl":"x","uploadUrl":"x","primaryAccounts":{"urn:ietf:params:jmap:mail":"A1"},
        "accounts":{"A1":{"accountCapabilities":{"urn:ietf:params:jmap:mail":{},"https://www.fastmail.com/dev/maskedemail":{}}}}}"""

    @Test
    fun fastmailUsesMaskedEmailOverJmap() = runBlocking {
        answer = { r, body ->
            when {
                r.path == "/session" -> json(session.format(server.url("/api")))
                body.contains("MaskedEmail/get") -> json(
                    """{"methodResponses":[["MaskedEmail/get",{"list":[
                      {"id":"m1","email":"Abc@fastmail.test","state":"enabled","description":"","forDomain":"https://shop.example","createdAt":"2026-11-01T10:00:00Z"},
                      {"id":"m2","email":"gone@fastmail.test","state":"deleted","description":"old"},
                      {"id":"m3","email":"off@fastmail.test","state":"disabled","description":"newsletter"}]},"c0"]]}""",
                )
                body.contains("\"create\"") ->
                    json("""{"methodResponses":[["MaskedEmail/set",{"created":{"new":{"id":"m4","email":"made@fastmail.test"}}},"c0"]]}""")
                body.contains("\"update\"") -> json("""{"methodResponses":[["MaskedEmail/set",{"updated":{"m3":null}},"c0"]]}""")
                else -> json("{}", 404)
            }
        }
        val config = JmapConfig(server.url("/session").toString(), "me@fastmail.test", bearer = true)
        val fastmail = FastmailMasked(JmapClient(config, "token", http))
        assertTrue(fastmail.available())
        val all = fastmail.list()
        assertEquals(listOf("abc@fastmail.test", "off@fastmail.test"), all.map { it.email })
        assertEquals("shop.example", all[0].note)
        assertFalse(all[1].enabled)

        assertEquals("made@fastmail.test", fastmail.create("shop", "https://shop.example/basket").email)
        val create = seen.last { it.second.contains("\"create\"") }.second
        assertTrue(create, create.contains("\"state\":\"enabled\"") && create.contains("\"forDomain\":\"https://shop.example\""))
        assertTrue(create, create.contains("https://www.fastmail.com/dev/maskedemail"))

        fastmail.setEnabled("m3", true)
        assertTrue(seen.last().second.contains("\"m3\":{\"state\":\"enabled\"}"))
    }
}
