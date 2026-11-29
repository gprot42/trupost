package io.github.gprot42.trupost.providers.gmail

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Checks request shape and JSON mapping against recorded-style Gmail responses. */
class GmailApiTest {
    private val server = MockWebServer()
    private lateinit var api: GmailApi

    @Before
    fun setUp() {
        server.start()
        api = GmailApi.create(OkHttpClient(), server.url("/").toString())
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `get message metadata sends repeated header params and parses response`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"id":"18c1","threadId":"18c0","labelIds":["INBOX","UNREAD"],"snippet":"Hi &amp; welcome",
                 "historyId":"9001","internalDate":"1700000000000","sizeEstimate":1234,
                 "payload":{"mimeType":"multipart/mixed","headers":[{"name":"From","value":"Alice <a@x.com>"},
                 {"name":"Subject","value":"Hello"}]}}
                """.trimIndent(),
            ),
        )
        val msg = api.getMessage("Bearer t", "18c1", GmailApi.FORMAT_METADATA, listOf("From", "Subject"))

        val req = server.takeRequest()
        assertEquals("Bearer t", req.getHeader("Authorization"))
        assertEquals(
            "/gmail/v1/users/me/messages/18c1?format=metadata&metadataHeaders=From&metadataHeaders=Subject",
            req.path,
        )
        assertEquals(listOf("INBOX", "UNREAD"), msg.labelIds)
        assertEquals("Alice <a@x.com>", msg.payload?.header("from"))
        assertEquals("1700000000000", msg.internalDate)
    }

    @Test
    fun `a block filter sends the sender to Trash, and only that shape counts as ours`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"f1","criteria":{"from":"spam@x.example"},"action":{"addLabelIds":["TRASH"]}}"""))
        api.createFilter("Bearer t", GmailFilter(criteria = FilterCriteria(from = "spam@x.example"), action = FilterAction(addLabelIds = listOf("TRASH"))))
        val create = server.takeRequest()
        assertEquals("/gmail/v1/users/me/settings/filters", create.path)
        assertEquals("""{"criteria":{"from":"spam@x.example"},"action":{"addLabelIds":["TRASH"]}}""", create.body.readUtf8())

        server.enqueue(
            MockResponse().setBody(
                """{"filter":[{"id":"f1","criteria":{"from":"spam@x.example"},"action":{"addLabelIds":["TRASH"]}},
                {"id":"f2","criteria":{"from":"boss@x.example"},"action":{"addLabelIds":["IMPORTANT"]}},
                {"id":"f3","criteria":{"from":"x@y","subject":"sale"},"action":{"addLabelIds":["TRASH"]}}]}""",
            ),
        )
        val ours = api.filters("Bearer t").filter.orEmpty().filter(GmailEngine::isBlockFilter).map { it.id }
        assertEquals("filters you made yourself are left alone", listOf("f1"), ours)
    }

    @Test
    fun `label create, rename and delete have the right shape`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"Label_7","name":"Receipts","type":"user"}"""))
        assertEquals("Label_7", api.createLabel("Bearer t", NewLabel("Receipts")).id)
        val create = server.takeRequest()
        assertEquals("POST", create.method)
        assertEquals("/gmail/v1/users/me/labels", create.path)
        assertEquals("""{"name":"Receipts"}""", create.body.readUtf8())

        server.enqueue(MockResponse().setBody("""{"id":"Label_7","name":"Bills"}"""))
        assertEquals("Bills", api.renameLabel("Bearer t", "Label_7", NewLabel("Bills")).name)
        val rename = server.takeRequest()
        assertEquals("PATCH", rename.method)
        assertEquals("/gmail/v1/users/me/labels/Label_7", rename.path)

        server.enqueue(MockResponse().setResponseCode(204))
        api.deleteLabel("Bearer t", "Label_7")
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/gmail/v1/users/me/labels/Label_7", delete.path)
    }

    @Test
    fun `history response tolerates missing fields`() = runTest {
        server.enqueue(MockResponse().setBody("""{"historyId":"42"}"""))
        val resp = api.listHistory("Bearer t", startHistoryId = "40")
        assertNull(resp.history)
        assertEquals("42", resp.historyId)
        assertEquals("/gmail/v1/users/me/history?startHistoryId=40&maxResults=500", server.takeRequest().path)
    }

    @Test
    fun `history parses added and deleted records`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"history":[{"id":"41","messages":[{"id":"m1","threadId":"t1"}],
                  "messagesAdded":[{"message":{"id":"m1","threadId":"t1","labelIds":["INBOX"]}}]},
                 {"id":"42","messagesDeleted":[{"message":{"id":"m0","threadId":"t0"}}]}],
                 "historyId":"42"}
                """.trimIndent(),
            ),
        )
        val delta = HistoryDelta.from(api.listHistory("Bearer t", "40").history.orEmpty())
        assertEquals(setOf("m1"), delta.changed)
        assertEquals(setOf("m0"), delta.removed)
    }

    @Test
    fun `batch modify posts label changes`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        api.batchModify("Bearer t", BatchModifyRequest(listOf("a", "b"), removeLabelIds = listOf("INBOX")))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/gmail/v1/users/me/messages/batchModify", req.path)
        assertEquals("""{"ids":["a","b"],"removeLabelIds":["INBOX"]}""", req.body.readUtf8())
    }

    @Test
    fun `send posts raw message and thread`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"new","threadId":"t1"}"""))
        val ref = api.send("Bearer t", SendRequest(raw = "abc", threadId = "t1"))
        val req = server.takeRequest()
        assertEquals("/gmail/v1/users/me/messages/send", req.path)
        assertEquals("""{"raw":"abc","threadId":"t1"}""", req.body.readUtf8())
        assertEquals("new", ref.id)
    }

    @Test
    fun `new message omits thread id`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"new"}"""))
        api.send("Bearer t", SendRequest(raw = "abc"))
        assertEquals("""{"raw":"abc"}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `labels, send-as aliases and spam listing`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"labels":[{"id":"INBOX","name":"INBOX","type":"system"},{"id":"Label_7","name":"Receipts","type":"user"}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"sendAs":[{"sendAsEmail":"me@x.com","isPrimary":true},
                {"sendAsEmail":"work@y.com","displayName":"Me at work","verificationStatus":"accepted"}]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"messages":[{"id":"s1"}]}"""))

        assertEquals("Receipts", api.labels("Bearer t").labels?.single { it.type == "user" }?.name)
        assertEquals("/gmail/v1/users/me/labels", server.takeRequest().path)
        assertEquals("Me at work", api.sendAs("Bearer t").sendAs?.last()?.displayName)
        assertEquals("/gmail/v1/users/me/settings/sendAs", server.takeRequest().path)
        api.listMessages("Bearer t", query = "newer_than:30d", maxResults = 200, labelIds = "SPAM", includeSpamTrash = true)
        assertEquals(
            "/gmail/v1/users/me/messages?q=newer_than%3A30d&maxResults=200&labelIds=SPAM&includeSpamTrash=true",
            server.takeRequest().path,
        )
    }

    @Test
    fun `vacation responder round trip`() = runTest {
        server.enqueue(MockResponse().setBody("""{"enableAutoReply":true,"responseSubject":"Away","responseBodyPlainText":"Back Monday"}"""))
        server.enqueue(MockResponse().setBody("""{"enableAutoReply":false}"""))
        assertEquals("Back Monday", api.vacation("Bearer t").responseBodyPlainText)
        server.takeRequest()
        api.setVacation("Bearer t", GmailVacation(enableAutoReply = false))
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("/gmail/v1/users/me/settings/vacation", put.path)
        assertEquals("""{"enableAutoReply":false}""", put.body.readUtf8())
    }
}
