package io.github.gprot42.trupost.providers.ews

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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** The SOAP client and its sign-in against a stand-in server, and reading Exchange's answers. */
class EwsClientTest {
    private val server = MockWebServer()
    private val password = "test-password"

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.shutdown()

    private fun client(user: String = "CORP\\pat") =
        EwsClient(EwsConfig(server.url("/EWS/Exchange.asmx").toString(), user), password, OkHttpClient(), allowPlainHttp = true)

    private fun ok(body: String) = MockResponse().setBody(envelope(body)).setHeader("Content-Type", "text/xml")

    @Test
    fun `signs in with NTLM in three steps`() {
        server.enqueue(MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "NTLM").addHeader("WWW-Authenticate", "Negotiate"))
        server.enqueue(MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "NTLM " + Base64.getEncoder().encodeToString(challenge())))
        server.enqueue(ok(GET_FOLDER_OK))
        client().call(EwsSoap.getFolders(listOf("inbox")))

        assertNull(server.takeRequest().getHeader("Authorization"))
        val hello = Base64.getDecoder().decode(server.takeRequest().getHeader("Authorization")!!.removePrefix("NTLM "))
        assertEquals(1, hello[8].toInt())
        val answer = Base64.getDecoder().decode(server.takeRequest().getHeader("Authorization")!!.removePrefix("NTLM "))
        assertEquals(3, answer[8].toInt())
        val b = ByteBuffer.wrap(answer).order(ByteOrder.LITTLE_ENDIAN)
        fun field(at: Int) = String(answer, b.getInt(at + 4), b.getShort(at).toInt(), Charsets.UTF_16LE)
        assertEquals("CORP", field(28))
        assertEquals("pat", field(36))
        assertFalse("the password itself is never sent", String(answer, Charsets.UTF_16LE).contains(password))
    }

    @Test
    fun `a wrong password ends after one answer`() {
        server.enqueue(MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "NTLM"))
        server.enqueue(MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "NTLM " + Base64.getEncoder().encodeToString(challenge())))
        server.enqueue(MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "NTLM"))
        try {
            client().call(EwsSoap.getFolders(listOf("inbox")))
            throw AssertionError("expected a refusal")
        } catch (_: EwsAuthException) {
        }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `falls back to Basic when that is all the server offers`() {
        server.enqueue(MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "Basic realm=\"mail\""))
        server.enqueue(ok(GET_FOLDER_OK))
        client("pat@corp.example").call(EwsSoap.getFolders(listOf("inbox")))
        server.takeRequest()
        val basic = server.takeRequest().getHeader("Authorization")!!
        assertEquals("pat@corp.example:$password", String(Base64.getDecoder().decode(basic.removePrefix("Basic "))))
    }

    @Test
    fun `plain http is refused`() {
        try {
            EwsClient(EwsConfig("http://mail.corp.example/EWS/Exchange.asmx", "pat"), password)
            throw AssertionError("expected refusal")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `the request is SOAP for Exchange 2010 SP1`() {
        server.enqueue(ok(GET_FOLDER_OK))
        client().call(EwsSoap.getFolders(listOf("inbox")))
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("""<t:RequestServerVersion Version="Exchange2010_SP1"/>"""))
        assertTrue(body.contains("""<t:DistinguishedFolderId Id="inbox"/>"""))
    }

    @Test
    fun `sync changes are read, with dates for the window`() {
        val doc = EwsClient.parse(envelope(SYNC_PAGE))
        EwsSoap.check(doc)
        val page = EwsSoap.changes(doc)
        assertEquals("STATE-2", page.state)
        assertFalse(page.done)
        assertEquals(listOf("A1", "A2", "A3"), page.changed)
        assertEquals(listOf("D1"), page.deleted)
        assertEquals(1764410400000L, page.receivedAt["A1"])
    }

    @Test
    fun `meeting invitations, replies and cancellations are messages too`() {
        for (kind in listOf("MeetingRequest", "MeetingResponse", "MeetingCancellation")) {
            val item = EwsSoap.items(EwsClient.parse(envelope(GET_ITEMS.replace("t:Message>", "t:$kind>")))).single()
            assertEquals("Budget", item.subject)
        }
    }

    @Test
    fun `messages are read with sender, recipients and flags`() {
        val items = EwsSoap.items(EwsClient.parse(envelope(GET_ITEMS)))
        assertEquals(1, items.size)
        val m = items[0]
        assertEquals("A1", m.id)
        assertEquals("F-INBOX", m.parentFolderId)
        assertEquals("Budget", m.subject)
        assertEquals("ana@corp.example", m.from!!.address)
        assertEquals("Ana Ruiz", m.from!!.name)
        assertEquals("Pat <pat@corp.example>, sam@corp.example", m.to)
        assertFalse(m.isRead)
        assertTrue("PR_FLAG_STATUS 2 is flagged", m.flagged)
        assertEquals("C1", m.conversationId)
        assertEquals("<b1@corp.example>", m.internetMessageId)
    }

    @Test
    fun `an error answer is thrown unless allowed`() {
        val doc = EwsClient.parse(envelope(NOT_FOUND))
        try {
            EwsSoap.check(doc)
            throw AssertionError("expected an error")
        } catch (e: EwsException) {
            assertEquals("ErrorItemNotFound", e.code)
        }
        EwsSoap.check(doc, "ErrorItemNotFound")
        assertEquals(listOf("gone"), EwsSoap.missing(doc, listOf("gone")))
    }

    @Test
    fun `a move gives each item its new ID`() {
        val moved = EwsSoap.moved(EwsClient.parse(envelope(MOVED)), listOf("OLD1", "OLD2"))
        assertEquals(mapOf("OLD1" to "NEW1", "OLD2" to null), moved)
    }

    @Test
    fun `block rules delete the sender's mail and keep Outlook's own rules`() {
        val rules = EwsSoap.inboxRules(
            EwsClient.parse(
                envelope(
                    """<m:GetInboxRulesResponse ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode><m:InboxRules>
                    <t:Rule><t:RuleId>R1</t:RuleId><t:DisplayName>Trupost: blocked spam@x.example</t:DisplayName></t:Rule>
                    <t:Rule><t:RuleId>R2</t:RuleId><t:DisplayName>Boss to folder</t:DisplayName></t:Rule>
                    </m:InboxRules></m:GetInboxRulesResponse>""",
                ),
            ),
        )
        assertEquals(mapOf("R1" to "Trupost: blocked spam@x.example", "R2" to "Boss to folder"), rules)
        val update = EwsSoap.updateBlockRules(listOf("new@x.example"), listOf("R1"))
        assertTrue(update.contains("<m:RemoveOutlookRuleBlob>false</m:RemoveOutlookRuleBlob>"))
        assertTrue(update.contains("<t:EmailAddress>new@x.example</t:EmailAddress>"))
        assertTrue(update.contains("<t:Delete>true</t:Delete>"))
        assertTrue(update.contains("<t:DeleteRuleOperation><t:RuleId>R1</t:RuleId></t:DeleteRuleOperation>"))
        assertFalse(update.contains("R2"))
    }

    @Test
    fun `out of office reads and writes`() {
        val oof = EwsSoap.oof(EwsClient.parse(envelope(OOF)))
        assertTrue(oof.enabled)
        assertEquals("Back Monday", oof.message)
        assertEquals(1767225600000L, oof.endsAtMillis)
        val set = EwsSoap.setOof("pat@corp.example", OofSettings(true, "Away & back <soon>", null))
        assertTrue(set.contains("<t:OofState>Enabled</t:OofState>"))
        assertTrue(set.contains("Away &amp; back &lt;soon&gt;"))
    }

    @Test
    fun `a document type declaration is refused`() {
        try {
            EwsClient.parse("""<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><x>&e;</x>""")
            throw AssertionError("expected refusal")
        } catch (_: java.io.IOException) {
        }
    }

    @Test
    fun `a server name becomes the EWS address`() {
        assertEquals("https://mail.corp.example/EWS/Exchange.asmx", EwsAccountSetup.ewsUrl("mail.corp.example"))
        assertEquals("https://mail.corp.example/EWS/Exchange.asmx", EwsAccountSetup.ewsUrl("https://mail.corp.example/"))
        assertEquals("https://x.example/ews/exchange.asmx", EwsAccountSetup.ewsUrl("https://x.example/ews/exchange.asmx"))
    }

    @Test
    fun `DOMAIN backslash user splits for NTLM`() {
        assertEquals("pat" to "CORP", EwsConfig("https://x", "CORP\\pat").ntlmUser)
        assertEquals("pat@corp.example" to "", EwsConfig("https://x", "pat@corp.example").ntlmUser)
    }

    private fun challenge(): ByteArray {
        val b = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
        b.put("NTLMSSP\u0000".toByteArray(Charsets.US_ASCII)).putInt(2)
        b.putShort(0).putShort(0).putInt(48)
        b.putInt(0xE2898215.toInt())
        b.put(ByteArray(8) { it.toByte() }).putLong(0)
        b.putShort(0).putShort(0).putInt(48)
        return b.array()
    }

    private fun envelope(body: String) = """<?xml version="1.0" encoding="utf-8"?>
        <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
            xmlns:m="http://schemas.microsoft.com/exchange/services/2006/messages"
            xmlns:t="http://schemas.microsoft.com/exchange/services/2006/types"><s:Body>$body</s:Body></s:Envelope>"""

    private companion object {
        const val GET_FOLDER_OK = """<m:GetFolderResponse><m:ResponseMessages><m:GetFolderResponseMessage ResponseClass="Success">
            <m:ResponseCode>NoError</m:ResponseCode><m:Folders><t:Folder><t:FolderId Id="F-INBOX"/><t:DisplayName>Inbox</t:DisplayName>
            </t:Folder></m:Folders></m:GetFolderResponseMessage></m:ResponseMessages></m:GetFolderResponse>"""

        const val SYNC_PAGE = """<m:SyncFolderItemsResponse><m:ResponseMessages><m:SyncFolderItemsResponseMessage ResponseClass="Success">
            <m:ResponseCode>NoError</m:ResponseCode><m:SyncState>STATE-2</m:SyncState><m:IncludesLastItemInRange>false</m:IncludesLastItemInRange>
            <m:Changes>
              <t:Create><t:Message><t:ItemId Id="A1" ChangeKey="k"/><t:DateTimeReceived>2025-11-29T10:00:00Z</t:DateTimeReceived></t:Message></t:Create>
              <t:Update><t:Message><t:ItemId Id="A2" ChangeKey="k"/></t:Message></t:Update>
              <t:ReadFlagChange><t:ItemId Id="A3" ChangeKey="k"/><t:IsRead>true</t:IsRead></t:ReadFlagChange>
              <t:Delete><t:ItemId Id="D1" ChangeKey="k"/></t:Delete>
            </m:Changes></m:SyncFolderItemsResponseMessage></m:ResponseMessages></m:SyncFolderItemsResponse>"""

        const val GET_ITEMS = """<m:GetItemResponse><m:ResponseMessages><m:GetItemResponseMessage ResponseClass="Success">
            <m:ResponseCode>NoError</m:ResponseCode><m:Items><t:Message>
              <t:ItemId Id="A1" ChangeKey="k"/><t:ParentFolderId Id="F-INBOX" ChangeKey="f"/><t:Subject>Budget</t:Subject>
              <t:DateTimeReceived>2025-11-29T10:00:00Z</t:DateTimeReceived><t:HasAttachments>false</t:HasAttachments>
              <t:ExtendedProperty><t:ExtendedFieldURI PropertyTag="0x1090" PropertyType="Integer"/><t:Value>2</t:Value></t:ExtendedProperty>
              <t:ConversationId Id="C1"/>
              <t:ToRecipients><t:Mailbox><t:Name>Pat</t:Name><t:EmailAddress>pat@corp.example</t:EmailAddress></t:Mailbox>
                <t:Mailbox><t:Name>sam@corp.example</t:Name><t:EmailAddress>sam@corp.example</t:EmailAddress></t:Mailbox></t:ToRecipients>
              <t:IsRead>false</t:IsRead><t:InternetMessageId>&lt;b1@corp.example&gt;</t:InternetMessageId>
              <t:From><t:Mailbox><t:Name>Ana Ruiz</t:Name><t:EmailAddress>ana@corp.example</t:EmailAddress></t:Mailbox></t:From>
            </t:Message></m:Items></m:GetItemResponseMessage></m:ResponseMessages></m:GetItemResponse>"""

        const val NOT_FOUND = """<m:GetItemResponse><m:ResponseMessages><m:GetItemResponseMessage ResponseClass="Error">
            <m:MessageText>The specified object was not found in the store.</m:MessageText><m:ResponseCode>ErrorItemNotFound</m:ResponseCode>
            <m:Items/></m:GetItemResponseMessage></m:ResponseMessages></m:GetItemResponse>"""

        const val MOVED = """<m:MoveItemResponse><m:ResponseMessages>
            <m:MoveItemResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode><m:Items><t:Message><t:ItemId Id="NEW1"/></t:Message></m:Items></m:MoveItemResponseMessage>
            <m:MoveItemResponseMessage ResponseClass="Error"><m:ResponseCode>ErrorItemNotFound</m:ResponseCode><m:Items/></m:MoveItemResponseMessage>
            </m:ResponseMessages></m:MoveItemResponse>"""

        const val OOF = """<GetUserOofSettingsResponse xmlns="http://schemas.microsoft.com/exchange/services/2006/messages">
            <ResponseMessage ResponseClass="Success"><ResponseCode>NoError</ResponseCode></ResponseMessage>
            <OofSettings xmlns="http://schemas.microsoft.com/exchange/services/2006/types"><OofState>Scheduled</OofState>
              <ExternalAudience>All</ExternalAudience><Duration><StartTime>2025-12-20T00:00:00Z</StartTime><EndTime>2026-01-01T00:00:00Z</EndTime></Duration>
              <InternalReply><Message>Back Monday</Message></InternalReply><ExternalReply><Message>Back Monday</Message></ExternalReply>
            </OofSettings></GetUserOofSettingsResponse>"""
    }
}
