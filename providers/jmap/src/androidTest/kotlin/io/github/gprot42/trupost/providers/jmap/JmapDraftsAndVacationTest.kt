package io.github.gprot42.trupost.providers.jmap

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.AutoReply
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** The JMAP engine's drafts and out-of-office against a scripted server that records every method call. */
@RunWith(AndroidJUnit4::class)
class JmapDraftsAndVacationTest {
    private val server = MockWebServer()
    private val calls = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    private lateinit var db: MailDatabase
    private lateinit var engine: JmapEngine
    private val me = Account(AccountId("jmap:me@example.org"), Provider.JMAP, "me@example.org", null)
    private var vacation = """{"id":"singleton","isEnabled":false,"subject":null,"textBody":null,"toDate":null}"""

    private fun answer(method: String, args: JsonObject): String = when (method) {
        "Mailbox/get" -> """{"list":[{"id":"mb-in","role":"inbox","name":"Inbox"},{"id":"mb-dr","role":"drafts","name":"Drafts"}]}"""
        "Email/import" -> """{"created":{"d":{"id":"e-new","blobId":"b-up"}}}"""
        "Email/set" -> """{"destroyed":${args["destroy"] ?: "[]"}}"""
        "Email/query" -> """{"ids":["e-1","e-2"]}"""
        "Email/get" -> if (args["#ids"] != null) """{"list":[{"id":"e-1","blobId":"b-1"},{"id":"e-2","blobId":"b-2"}]}""" else """{"list":[{"id":"e-1","blobId":"b-1"}]}"""
        "VacationResponse/get" -> """{"list":[$vacation]}"""
        "VacationResponse/set" -> {
            vacation = args["update"]!!.jsonObject["singleton"].toString().replace("{", """{"id":"singleton",""")
            """{"updated":{"singleton":null}}"""
        }
        else -> """{}"""
    }

    @Before
    fun setUp() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/session") -> MockResponse().setBody(
                        """{"apiUrl":"${server.url("/api")}","downloadUrl":"${server.url("/dl/")}{accountId}/{blobId}/{name}?t={type}",
                        "uploadUrl":"${server.url("/up/")}{accountId}","primaryAccounts":{"urn:ietf:params:jmap:mail":"A"}}""",
                    )
                    path.startsWith("/up/") -> MockResponse().setBody("""{"blobId":"b-up"}""")
                    path.startsWith("/dl/") -> MockResponse().setBody("raw draft")
                    else -> {
                        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                        val responses = body["methodCalls"]!!.jsonArray.joinToString(",") { c ->
                            val (m, a, id) = Triple(c.jsonArray[0].jsonPrimitive.content, c.jsonArray[1].jsonObject, c.jsonArray[2].jsonPrimitive.content)
                            calls += m to a
                            """["$m",${answer(m, a)},"$id"]"""
                        }
                        MockResponse().setBody("""{"methodResponses":[$responses]}""")
                    }
                }
            }
        }
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java).build()
        val config = JmapConfig(server.url("/session").toString(), me.email, bearer = true)
        db.accountDao().insertIfAbsent(AccountEntity(me.id.value, Provider.JMAP, me.email, null, serverConfig = config.toJson()))
        val tokens = object : TokenStore {
            override suspend fun put(accountId: String, secret: String) = Unit
            override suspend fun get(accountId: String) = "token"
            override suspend fun remove(accountId: String) = Unit
        }
        engine = JmapEngine(db.accountDao(), db.messageDao(), db.pendingOpDao(), db.folderStateDao(), tokens)
        engine.clientFor = { c, s -> JmapClient(c, s, OkHttpClient()) }
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    @Test
    fun draftsGoToTheDraftsMailboxAndReplaceTheOldCopy() = runBlocking {
        val draft = engine.saveDraft(me, OutgoingMessage(EmailAddress(me.email), listOf(EmailAddress("you@example.org")), subject = "Later", body = "Half"), "e-old")
        assertEquals("e-new", draft!!.remoteId)
        val import = calls.first { it.first == "Email/import" }.second["emails"]!!.jsonObject["d"]!!.jsonObject
        assertEquals("true", import["mailboxIds"]!!.jsonObject["mb-dr"]!!.jsonPrimitive.content)
        assertTrue(import["keywords"]!!.jsonObject.containsKey("\$draft"))
        // The old copy goes only after the new one is saved.
        val destroyed = calls.filter { it.first == "Email/set" }.single().second["destroy"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("e-old"), destroyed)
        assertTrue(calls.indexOfFirst { it.first == "Email/import" } < calls.indexOfFirst { it.first == "Email/set" })

        val listed = engine.listDrafts(me)!!
        assertEquals(listOf("e-1", "e-2"), listed.map { it.remoteId })
        assertEquals("mb-dr", calls.last { it.first == "Email/query" }.second["filter"]!!.jsonObject["inMailbox"]!!.jsonPrimitive.content)
        assertArrayEquals("raw draft".toByteArray(), engine.fetchDraft(me, "e-1"))
        engine.deleteDraft(me, "e-2")
        assertEquals("e-2", calls.last { it.first == "Email/set" }.second["destroy"]!!.jsonArray.single().jsonPrimitive.content)
    }

    @Test
    fun outOfOfficeIsReadAndWrittenAsVacationResponse() = runBlocking {
        assertFalse(engine.autoReply(me).enabled)
        val until = Instant.now().plusSeconds(86_400).toEpochMilli() / 1000 * 1000
        engine.setAutoReply(me, AutoReply(enabled = true, subject = "Away", message = "Back Monday.", endsAtMillis = until))
        val set = calls.last { it.first == "VacationResponse/set" }.second["update"]!!.jsonObject["singleton"]!!.jsonObject
        assertEquals("true", set["isEnabled"]!!.jsonPrimitive.content)
        assertEquals(Instant.ofEpochMilli(until).toString(), set["toDate"]!!.jsonPrimitive.content)
        val back = engine.autoReply(me)
        assertTrue(back.enabled)
        assertEquals("Away", back.subject)
        assertEquals("Back Monday.", back.message)
        assertEquals(until, back.endsAtMillis)

        engine.setAutoReply(me, AutoReply(enabled = false, subject = "", message = "", endsAtMillis = null))
        assertFalse(engine.autoReply(me).enabled)
        assertNull(engine.autoReply(me).endsAtMillis)
    }
}
