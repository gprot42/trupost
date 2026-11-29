package io.github.gprot42.trupost.providers.graph

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant

class GraphApiTest {
    private val server = MockWebServer()
    private lateinit var api: GraphApi

    @Before
    fun setUp() {
        server.start()
        api = GraphApi.create(OkHttpClient(), server.url("/v1.0/").toString())
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `delta page parses messages, removals and links`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"@odata.nextLink":"https://graph.microsoft.com/v1.0/next?token=2",
                 "value":[
                   {"id":"AAA=","conversationId":"C1","subject":"Hello","bodyPreview":"Hi  there",
                    "receivedDateTime":"2026-11-24T10:00:00Z","isRead":false,"hasAttachments":true,
                    "internetMessageId":"<m1@x>","from":{"emailAddress":{"name":"Alice","address":"alice@x.com"}},
                    "toRecipients":[{"emailAddress":{"name":"Me","address":"me@x.com"}}],
                    "flag":{"flagStatus":"flagged"},"parentFolderId":"inbox-id"},
                   {"id":"BBB=","@removed":{"reason":"deleted"}}
                 ]}
                """.trimIndent(),
            ),
        )
        val page = api.delta("Bearer t", server.url("/v1.0/me/mailFolders/inbox/messages/delta").toString())
        assertEquals("https://graph.microsoft.com/v1.0/next?token=2", page.nextLink)
        assertNull(page.deltaLink)
        val (m, gone) = page.value
        assertEquals("alice@x.com", m.from?.emailAddress?.address)
        assertEquals("flagged", m.flag?.flagStatus)
        assertNull(m.removed)
        assertNotNull(gone.removed)

        val req = server.takeRequest()
        assertTrue("immutable IDs requested", req.getHeader("Prefer")!!.contains("IdType=\"ImmutableId\""))
        assertEquals("Bearer t", req.getHeader("Authorization"))
    }

    @Test
    fun `move and mime send have the right shape`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"AAA="}"""))
        api.move("Bearer t", "AAA=", MoveRequest("archive"))
        val move = server.takeRequest()
        assertEquals("/v1.0/me/messages/AAA=/move", move.path)
        assertEquals("""{"destinationId":"archive"}""", move.body.readUtf8())

        server.enqueue(MockResponse().setResponseCode(202))
        api.sendMime("Bearer t", "TUlNRQ==".toRequestBody("text/plain".toMediaType()))
        val send = server.takeRequest()
        assertEquals("/v1.0/me/sendMail", send.path)
        assertEquals("text/plain; charset=utf-8", send.getHeader("Content-Type"))
        assertEquals("TUlNRQ==", send.body.readUtf8())
    }

    @Test
    fun `initial delta url filters to the sync window`() {
        val url = GraphEngine.initialDeltaUrl("inbox", Duration.ofDays(30), Instant.parse("2026-11-24T12:00:00Z"))
        assertTrue(url.startsWith("https://graph.microsoft.com/v1.0/me/mailFolders/inbox/messages/delta?\$select="))
        assertTrue(url.endsWith("&\$filter=receivedDateTime%20ge%202026-10-25T12%3A00%3A00Z"))
    }

    @Test
    fun `a block rule deletes the sender's mail and has the app's name`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"R1","displayName":"Trupost: blocked spam@x.example"}"""))
        api.createMessageRule(
            "Bearer t",
            GraphRule(
                displayName = GraphEngine.BLOCK_RULE_PREFIX + "spam@x.example", sequence = 1, isEnabled = true,
                conditions = RuleConditions(listOf(Recipient(EmailAddressDto(address = "spam@x.example")))),
                actions = RuleActions(delete = true, stopProcessingRules = true),
            ),
        )
        val create = server.takeRequest()
        assertEquals("/v1.0/me/mailFolders/inbox/messageRules", create.path)
        assertEquals(
            """{"displayName":"Trupost: blocked spam@x.example","sequence":1,"isEnabled":true,""" +
                """"conditions":{"fromAddresses":[{"emailAddress":{"address":"spam@x.example"}}]},"actions":{"delete":true,"stopProcessingRules":true}}""",
            create.body.readUtf8(),
        )
    }

    @Test
    fun `folder create, rename and delete have the right shape`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"F1","displayName":"Receipts","totalItemCount":0,"childFolderCount":0}"""))
        val made = api.createFolder("Bearer t", GraphFolderName("Receipts"))
        assertEquals("F1", made.id)
        val create = server.takeRequest()
        assertEquals("POST", create.method)
        assertEquals("/v1.0/me/mailFolders", create.path)
        assertEquals("""{"displayName":"Receipts"}""", create.body.readUtf8())

        server.enqueue(MockResponse().setBody("""{"id":"F1","displayName":"Bills"}"""))
        api.renameFolder("Bearer t", "F1", GraphFolderName("Bills"))
        val rename = server.takeRequest()
        assertEquals("PATCH", rename.method)
        assertEquals("/v1.0/me/mailFolders/F1", rename.path)

        server.enqueue(MockResponse().setBody("""{"id":"F1","totalItemCount":3,"childFolderCount":1}"""))
        val counted = api.folder("Bearer t", "F1")
        assertEquals(3, counted.totalItemCount)
        assertEquals(1, counted.childFolderCount)
        server.takeRequest()

        server.enqueue(MockResponse().setResponseCode(204))
        api.deleteFolder("Bearer t", "F1")
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/v1.0/me/mailFolders/F1", delete.path)
    }

    @Test
    fun `folder list parses names and hidden flag`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"value":[{"id":"AAMk1","displayName":"Receipts","isHidden":false},{"id":"AAMk2","displayName":"Hidden","isHidden":true}]}""",
            ),
        )
        val page = api.folders("Bearer t")
        assertEquals("/v1.0/me/mailFolders?%24top=200", server.takeRequest().path)
        assertEquals(listOf("Receipts", "Hidden"), page.value.map { it.displayName })
        assertEquals(true, page.value[1].isHidden)
    }

    @Test
    fun `out-of-office read and scheduled update`() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"alwaysEnabled","externalReplyMessage":"<p>Away</p>"}"""))
        server.enqueue(MockResponse().setResponseCode(200))
        assertEquals("alwaysEnabled", api.autoReplies("Bearer t").status)
        assertEquals("/v1.0/me/mailboxSettings/automaticRepliesSetting", server.takeRequest().path)

        api.setMailboxSettings(
            "Bearer t",
            GraphMailboxSettings(
                GraphAutoReplies(status = "scheduled", scheduledEndDateTime = GraphDateTime("2026-12-01T23:59:59", "UTC")),
            ),
        )
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals(
            """{"automaticRepliesSetting":{"status":"scheduled","scheduledEndDateTime":{"dateTime":"2026-12-01T23:59:59","timeZone":"UTC"}}}""",
            patch.body.readUtf8(),
        )
    }
}
