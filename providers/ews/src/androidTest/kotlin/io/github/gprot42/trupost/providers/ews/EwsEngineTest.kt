package io.github.gprot42.trupost.providers.ews

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.PendingOp
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.Base64

/** The Exchange engine against a stand-in EWS server: sync, bodies, flags, archiving (new IDs) and sending. */
class EwsEngineTest {
    private val server = MockWebServer()
    private lateinit var db: MailDatabase
    private lateinit var engine: EwsEngine
    private val me = Account(AccountId("ews:pat@corp.example"), Provider.EXCHANGE, "pat@corp.example", null)
    private val exchange = FakeExchange()

    @Before
    fun setUp() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setBody(exchange.answer(request.body.readUtf8()))
        }
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MailDatabase::class.java).build()
        val config = EwsConfig(server.url("/EWS/Exchange.asmx").toString(), "CORP\\pat")
        db.accountDao().insertIfAbsent(AccountEntity(me.id.value, Provider.EXCHANGE, me.email, null, serverConfig = config.toJson()))
        val tokens = object : TokenStore {
            override suspend fun put(accountId: String, secret: String) = Unit
            override suspend fun get(accountId: String) = "test-password"
            override suspend fun remove(accountId: String) = Unit
        }
        engine = EwsEngine(db.accountDao(), db.messageDao(), db.pendingOpDao(), db.folderStateDao(), tokens)
        engine.clientFor = { c, p -> EwsClient(c, p, OkHttpClient(), allowPlainHttp = true) }
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    private suspend fun labels(id: String) = db.messageDao().labelsOf(listOf(id)).map { it.labelId }.toSet()

    @Test
    fun syncReadArchiveAndSyncAgain() = runBlocking {
        engine.initialSync(me, Duration.ofDays(30))
        val all = db.messageDao().findByRemoteIds(me.id.value, listOf("I1", "I-OLD"))
        assertEquals("mail older than the window isn't fetched", listOf("I1"), all.map { it.remoteId })
        val row = all.single()
        assertEquals("Budget", row.subject)
        assertEquals("ana@corp.example", row.fromAddress)
        assertEquals(setOf(SystemLabels.INBOX, SystemLabels.UNREAD), labels(row.id))

        engine.fetchBody(me, MessageId(row.id))
        val details = db.messageDao().getWithDetails(row.id)!!
        assertTrue(details.body!!.plainText!!.contains("Numbers attached"))
        assertEquals(listOf("numbers.csv"), details.attachments.map { it.filename })
        val file = details.attachments.single()
        val csv = engine.downloadAttachment(me, Attachment(file.id, MessageId(row.id), file.filename, file.mimeType, file.sizeBytes, isInline = false, localPath = null))
        assertEquals("a,b\n1,2", String(csv).replace("\r\n", "\n").trim())

        engine.apply(me, PendingOp.Modify(listOf(MessageId(row.id)), removeLabels = setOf(SystemLabels.UNREAD)))
        assertTrue(exchange.items.getValue("I1").read)

        engine.apply(me, PendingOp.Modify(listOf(MessageId(row.id)), addLabels = setOf(SystemLabels.ARCHIVE), removeLabels = setOf(SystemLabels.INBOX)))
        assertNotNull("an Archive folder was made", exchange.folderNamed("Archive"))
        val moved = db.messageDao().get(row.id)!!
        assertFalse("Exchange gave it a new ID", moved.remoteId == "I1")
        assertEquals(exchange.folderNamed("Archive"), exchange.items.getValue(moved.remoteId).folder)

        engine.deltaSync(me, Duration.ofDays(30))
        val after = db.messageDao().get(row.id)
        assertNotNull("the same message, not deleted and fetched again", after)
        assertEquals(setOf(SystemLabels.ARCHIVE), labels(row.id))
    }

    @Test
    fun sendingKeepsBccOutOfTheHeaders() = runBlocking {
        engine.send(
            me,
            OutgoingMessage(
                EmailAddress(me.email), listOf(EmailAddress("ana@corp.example")), bcc = listOf(EmailAddress("boss@corp.example")),
                subject = "Hi", body = "Hello",
            ),
        )
        val sent = exchange.lastCreate!!
        assertTrue(sent.contains("""MessageDisposition="SendAndSaveCopy""""))
        assertTrue(sent.contains("<t:EmailAddress>boss@corp.example</t:EmailAddress>"))
        val mime = String(Base64.getDecoder().decode(Regex("<t:MimeContent[^>]*>([^<]+)</t:MimeContent>").find(sent)!!.groupValues[1]))
        assertTrue(mime.contains("Subject: Hi"))
        assertFalse(mime.contains("boss@corp.example"))
    }
}

/** Just enough of Exchange: folders, messages with MIME, a change log per folder, moves with new IDs. */
private class FakeExchange {
    data class Item(val folder: String, val subject: String, val received: Instant, var read: Boolean, var flagged: Boolean, val mime: String)

    val folders = linkedMapOf("F-INBOX" to "Inbox", "F-SENT" to "Sent Items", "F-DEL" to "Deleted Items", "F-JUNK" to "Junk Email")
    private val wellKnown = mapOf("inbox" to "F-INBOX", "sentitems" to "F-SENT", "deleteditems" to "F-DEL", "junkemail" to "F-JUNK")
    val items = linkedMapOf<String, Item>()

    /** Per folder: (change number, Create or Delete, item ID). */
    private val log = mutableListOf<Triple<String, String, String>>()
    var lastCreate: String? = null
    private var nextId = 1

    init {
        add("I1", "F-INBOX", "Budget", Instant.now().minus(Duration.ofDays(1)), BUDGET)
        add("I-OLD", "F-INBOX", "Ancient", Instant.now().minus(Duration.ofDays(400)), "Subject: Ancient\r\n\r\nOld\r\n")
    }

    fun folderNamed(name: String) = folders.entries.firstOrNull { it.value == name }?.key

    private fun add(id: String, folder: String, subject: String, at: Instant, mime: String) {
        items[id] = Item(folder, subject, at, read = false, flagged = false, mime = mime)
        log += Triple(folder, "Create", id)
    }

    private fun folderOf(body: String, tag: String): String {
        val section = body.substringAfter("<m:$tag>")
        Regex("""DistinguishedFolderId Id="(\w+)"""").find(section)?.let { return wellKnown.getValue(it.groupValues[1]) }
        return Regex("""FolderId Id="([^"]+)"""").find(section)!!.groupValues[1]
    }

    private fun ids(body: String) = Regex("""<t:ItemId Id="([^"]+)"""").findAll(body).map { it.groupValues[1] }.toList()

    fun answer(body: String): String = envelope(
        when {
            "<m:GetFolder>" in body -> {
                val asked = Regex("""(?:DistinguishedFolderId|FolderId) Id="([^"]+)"""").findAll(body.substringAfter("<m:FolderIds>")).map { it.groupValues[1] }
                "<m:GetFolderResponse><m:ResponseMessages>" + asked.joinToString("") { a ->
                    val id = wellKnown[a] ?: a
                    val name = folders[id]
                    if (name == null) {
                        """<m:GetFolderResponseMessage ResponseClass="Error"><m:ResponseCode>ErrorFolderNotFound</m:ResponseCode></m:GetFolderResponseMessage>"""
                    } else {
                        """<m:GetFolderResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode><m:Folders>${folder(id)}</m:Folders></m:GetFolderResponseMessage>"""
                    }
                } + "</m:ResponseMessages></m:GetFolderResponse>"
            }
            "<m:FindFolder" in body -> """<m:FindFolderResponse><m:ResponseMessages><m:FindFolderResponseMessage ResponseClass="Success">""" +
                "<m:ResponseCode>NoError</m:ResponseCode><m:RootFolder><t:Folders>${folders.keys.joinToString("") { folder(it) }}</t:Folders></m:RootFolder>" +
                "</m:FindFolderResponseMessage></m:ResponseMessages></m:FindFolderResponse>"
            "<m:CreateFolder>" in body -> {
                val id = "F-NEW${nextId++}"
                folders[id] = Regex("<t:DisplayName>([^<]+)</t:DisplayName>").find(body)!!.groupValues[1]
                """<m:CreateFolderResponse><m:ResponseMessages><m:CreateFolderResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode>""" +
                    """<m:Folders><t:Folder><t:FolderId Id="$id"/></t:Folder></m:Folders></m:CreateFolderResponseMessage></m:ResponseMessages></m:CreateFolderResponse>"""
            }
            "<m:SyncFolderItems>" in body -> {
                val folder = folderOf(body, "SyncFolderId")
                val since = Regex("<m:SyncState>(\\d+)</m:SyncState>").find(body)?.groupValues?.get(1)?.toInt() ?: 0
                val changes = log.withIndex().drop(since).filter { it.value.first == folder }.joinToString("") { (_, e) ->
                    val received = items[e.third]?.received?.let { "<t:DateTimeReceived>$it</t:DateTimeReceived>" }.orEmpty()
                    if (e.second == "Create") "<t:Create><t:Message><t:ItemId Id=\"${e.third}\"/>$received</t:Message></t:Create>"
                    else "<t:Delete><t:ItemId Id=\"${e.third}\"/></t:Delete>"
                }
                """<m:SyncFolderItemsResponse><m:ResponseMessages><m:SyncFolderItemsResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode>""" +
                    "<m:SyncState>${log.size}</m:SyncState><m:IncludesLastItemInRange>true</m:IncludesLastItemInRange><m:Changes>$changes</m:Changes>" +
                    "</m:SyncFolderItemsResponseMessage></m:ResponseMessages></m:SyncFolderItemsResponse>"
            }
            "<m:GetItem>" in body -> {
                val mime = "<t:IncludeMimeContent>true" in body
                "<m:GetItemResponse><m:ResponseMessages>" + ids(body).joinToString("") { id ->
                    val item = items[id]
                    if (item == null) {
                        """<m:GetItemResponseMessage ResponseClass="Error"><m:ResponseCode>ErrorItemNotFound</m:ResponseCode><m:Items/></m:GetItemResponseMessage>"""
                    } else {
                        """<m:GetItemResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode><m:Items>${message(id, item, mime)}</m:Items></m:GetItemResponseMessage>"""
                    }
                } + "</m:ResponseMessages></m:GetItemResponse>"
            }
            "<m:UpdateItem" in body -> {
                ids(body).forEach { id ->
                    if ("<t:IsRead>true</t:IsRead>" in body) items[id]?.read = true
                    if ("<t:IsRead>false</t:IsRead>" in body) items[id]?.read = false
                }
                """<m:UpdateItemResponse><m:ResponseMessages><m:UpdateItemResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode></m:UpdateItemResponseMessage></m:ResponseMessages></m:UpdateItemResponse>"""
            }
            "<m:MoveItem>" in body -> {
                val to = folderOf(body, "ToFolderId")
                "<m:MoveItemResponse><m:ResponseMessages>" + ids(body).joinToString("") { old ->
                    val item = items.remove(old)!!
                    val new = "M${nextId++}"
                    log += Triple(item.folder, "Delete", old)
                    items[new] = item.copy(folder = to)
                    log += Triple(to, "Create", new)
                    """<m:MoveItemResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode><m:Items><t:Message><t:ItemId Id="$new"/></t:Message></m:Items></m:MoveItemResponseMessage>"""
                } + "</m:ResponseMessages></m:MoveItemResponse>"
            }
            "<m:CreateItem" in body -> {
                lastCreate = body
                """<m:CreateItemResponse><m:ResponseMessages><m:CreateItemResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode><m:Items/></m:CreateItemResponseMessage></m:ResponseMessages></m:CreateItemResponse>"""
            }
            else -> error("unexpected request: ${body.take(200)}")
        },
    )

    private fun folder(id: String) = """<t:Folder><t:FolderId Id="$id"/><t:DisplayName>${folders[id]}</t:DisplayName>""" +
        "<t:TotalCount>${items.values.count { it.folder == id }}</t:TotalCount><t:ChildFolderCount>0</t:ChildFolderCount><t:FolderClass>IPF.Note</t:FolderClass></t:Folder>"

    private fun message(id: String, item: Item, mime: Boolean) = "<t:Message><t:ItemId Id=\"$id\"/>" +
        (if (mime) "<t:MimeContent CharacterSet=\"UTF-8\">${Base64.getEncoder().encodeToString(item.mime.toByteArray())}</t:MimeContent>" else "") +
        """<t:ParentFolderId Id="${item.folder}"/><t:Subject>${item.subject}</t:Subject><t:DateTimeReceived>${item.received}</t:DateTimeReceived>""" +
        "<t:HasAttachments>true</t:HasAttachments><t:ConversationId Id=\"C-$id\"/>" +
        "<t:ToRecipients><t:Mailbox><t:EmailAddress>pat@corp.example</t:EmailAddress></t:Mailbox></t:ToRecipients>" +
        "<t:IsRead>${item.read}</t:IsRead><t:From><t:Mailbox><t:Name>Ana</t:Name><t:EmailAddress>ana@corp.example</t:EmailAddress></t:Mailbox></t:From></t:Message>"

    private fun envelope(body: String) = """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"""" +
        """ xmlns:m="http://schemas.microsoft.com/exchange/services/2006/messages" xmlns:t="http://schemas.microsoft.com/exchange/services/2006/types">""" +
        "<s:Body>$body</s:Body></s:Envelope>"

    companion object {
        val BUDGET = "From: Ana <ana@corp.example>\r\nTo: pat@corp.example\r\nSubject: Budget\r\nMIME-Version: 1.0\r\n" +
            "Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n--b\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nNumbers attached.\r\n" +
            "--b\r\nContent-Type: text/csv; name=\"numbers.csv\"\r\nContent-Disposition: attachment; filename=\"numbers.csv\"\r\n\r\na,b\n1,2\r\n--b--\r\n"
    }
}
