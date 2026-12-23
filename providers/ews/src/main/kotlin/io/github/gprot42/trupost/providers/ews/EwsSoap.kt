package io.github.gprot42.trupost.providers.ews

import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.providers.ews.EwsClient.Companion.MESSAGES
import io.github.gprot42.trupost.providers.ews.EwsClient.Companion.TYPES
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.time.Instant
import java.util.Base64

/** A message as the app lists it. */
data class EwsItem(
    val id: String,
    val parentFolderId: String?,
    val subject: String,
    val from: EmailAddress?,
    val to: String,
    val cc: String,
    val receivedAtMillis: Long,
    val isRead: Boolean,
    val flagged: Boolean,
    val hasAttachments: Boolean,
    val internetMessageId: String?,
    val conversationId: String?,
    val inReplyTo: String?,
    val references: String?,
)

/** One page of changes in a folder since [state] was last given. */
data class EwsChanges(
    val state: String,
    val done: Boolean,
    /** New or changed items (read and flag changes included), to fetch. */
    val changed: List<String>,
    val deleted: List<String>,
    /** When the server told us, so mail older than the sync window can be passed over without fetching it. */
    val receivedAt: Map<String, Long>,
)

data class EwsFolder(val id: String, val name: String, val folderClass: String?, val total: Int, val children: Int)

data class OofSettings(val enabled: Boolean, val message: String, val endsAtMillis: Long?)

/** The few EWS operations the app uses, as SOAP bodies, and readers for their answers. */
@Suppress("TooManyFunctions") // one builder and one reader per operation
object EwsSoap {
    /** The flag a message carries in Outlook (PR_FLAG_STATUS); 2 is "flagged". Works on every Exchange version. */
    private const val FLAG_TAG = """<t:ExtendedFieldURI PropertyTag="0x1090" PropertyType="Integer"/>"""
    private const val FLAGGED = "2"

    private val SUMMARY_FIELDS = listOf(
        "item:Subject", "item:DateTimeReceived", "message:From", "message:ToRecipients", "message:CcRecipients",
        "message:IsRead", "item:HasAttachments", "message:InternetMessageId", "item:ConversationId", "item:ParentFolderId",
        "message:References", "item:InReplyTo",
    )

    fun folderId(id: String) = if (id in DISTINGUISHED) """<t:DistinguishedFolderId Id="$id"/>""" else """<t:FolderId Id="${xml(id)}"/>"""

    // ---- folders ----

    fun getFolders(ids: List<String>) = "<m:GetFolder><m:FolderShape><t:BaseShape>IdOnly</t:BaseShape>" +
        """<t:AdditionalProperties><t:FieldURI FieldURI="folder:DisplayName"/><t:FieldURI FieldURI="folder:TotalCount"/>""" +
        """<t:FieldURI FieldURI="folder:ChildFolderCount"/><t:FieldURI FieldURI="folder:FolderClass"/></t:AdditionalProperties>""" +
        "</m:FolderShape><m:FolderIds>${ids.joinToString("") { folderId(it) }}</m:FolderIds></m:GetFolder>"

    /** Every folder under the mailbox root, nested ones too. */
    fun findFolders() = """<m:FindFolder Traversal="Deep"><m:FolderShape><t:BaseShape>IdOnly</t:BaseShape>""" +
        """<t:AdditionalProperties><t:FieldURI FieldURI="folder:DisplayName"/><t:FieldURI FieldURI="folder:TotalCount"/>""" +
        """<t:FieldURI FieldURI="folder:ChildFolderCount"/><t:FieldURI FieldURI="folder:FolderClass"/></t:AdditionalProperties>""" +
        """</m:FolderShape><m:ParentFolderIds>${folderId("msgfolderroot")}</m:ParentFolderIds></m:FindFolder>"""

    fun createFolder(name: String, parent: String = "msgfolderroot") =
        "<m:CreateFolder><m:ParentFolderId>${folderId(parent)}</m:ParentFolderId><m:Folders><t:Folder>" +
            "<t:FolderClass>IPF.Note</t:FolderClass><t:DisplayName>${xml(name)}</t:DisplayName></t:Folder></m:Folders></m:CreateFolder>"

    fun renameFolder(id: String, name: String) = "<m:UpdateFolder><m:FolderChanges><t:FolderChange>${folderId(id)}<t:Updates>" +
        """<t:SetFolderField><t:FieldURI FieldURI="folder:DisplayName"/><t:Folder><t:DisplayName>${xml(name)}</t:DisplayName></t:Folder>""" +
        "</t:SetFolderField></t:Updates></t:FolderChange></m:FolderChanges></m:UpdateFolder>"

    /** To Deleted Items, as Outlook does: never gone for good from here. */
    fun deleteFolder(id: String) = """<m:DeleteFolder DeleteType="MoveToDeletedItems"><m:FolderIds>${folderId(id)}</m:FolderIds></m:DeleteFolder>"""

    fun folders(doc: Document): List<EwsFolder> = doc.all(TYPES, "Folder").mapNotNull { f ->
        val id = f.child(TYPES, "FolderId")?.getAttribute("Id") ?: return@mapNotNull null
        EwsFolder(
            id = id,
            name = f.text(TYPES, "DisplayName").orEmpty(),
            folderClass = f.text(TYPES, "FolderClass"),
            total = f.text(TYPES, "TotalCount")?.toIntOrNull() ?: 0,
            children = f.text(TYPES, "ChildFolderCount")?.toIntOrNull() ?: 0,
        )
    }

    // ---- items ----

    fun syncFolderItems(folder: String, state: String?, max: Int) = "<m:SyncFolderItems><m:ItemShape><t:BaseShape>IdOnly</t:BaseShape>" +
        """<t:AdditionalProperties><t:FieldURI FieldURI="item:DateTimeReceived"/></t:AdditionalProperties></m:ItemShape>""" +
        "<m:SyncFolderId>${folderId(folder)}</m:SyncFolderId>" +
        (state?.let { "<m:SyncState>${xml(it)}</m:SyncState>" } ?: "") +
        "<m:MaxChangesReturned>$max</m:MaxChangesReturned></m:SyncFolderItems>"

    fun changes(doc: Document): EwsChanges {
        val changed = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val received = mutableMapOf<String, Long>()
        doc.first(MESSAGES, "Changes")?.childElements()?.forEach { change ->
            val id = change.descendant(TYPES, "ItemId")?.getAttribute("Id") ?: return@forEach
            when (change.localName) {
                "Create", "Update", "ReadFlagChange" -> {
                    changed += id
                    change.descendant(TYPES, "DateTimeReceived")?.textContent?.let { received[id] = Instant.parse(it).toEpochMilli() }
                }
                "Delete" -> deleted += id
            }
        }
        return EwsChanges(
            state = doc.first(MESSAGES, "SyncState")?.textContent.orEmpty(),
            done = doc.first(MESSAGES, "IncludesLastItemInRange")?.textContent != "false",
            changed = changed.distinct(),
            deleted = deleted,
            receivedAt = received,
        )
    }

    fun getItems(ids: List<String>) = "<m:GetItem><m:ItemShape><t:BaseShape>IdOnly</t:BaseShape><t:AdditionalProperties>" +
        SUMMARY_FIELDS.joinToString("") { """<t:FieldURI FieldURI="$it"/>""" } + FLAG_TAG +
        "</t:AdditionalProperties></m:ItemShape><m:ItemIds>${ids.joinToString("") { itemId(it) }}</m:ItemIds></m:GetItem>"

    /** The whole message as MIME, for its body, attachments and the original for signatures. */
    fun getMime(id: String) = "<m:GetItem><m:ItemShape><t:BaseShape>IdOnly</t:BaseShape><t:IncludeMimeContent>true</t:IncludeMimeContent>" +
        "</m:ItemShape><m:ItemIds>${itemId(id)}</m:ItemIds></m:GetItem>"

    fun mime(doc: Document): ByteArray? = doc.first(TYPES, "MimeContent")?.textContent?.let { Base64.getMimeDecoder().decode(it.trim()) }

    /** Messages in one folder received since [sinceMillis], newest first: for opening a folder sync doesn't follow. */
    fun findRecent(folder: String, sinceMillis: Long, max: Int) =
        """<m:FindItem Traversal="Shallow"><m:ItemShape><t:BaseShape>IdOnly</t:BaseShape></m:ItemShape>""" +
            """<m:IndexedPageItemView MaxEntriesReturned="$max" Offset="0" BasePoint="Beginning"/>""" +
            """<m:Restriction><t:IsGreaterThanOrEqualTo><t:FieldURI FieldURI="item:DateTimeReceived"/>""" +
            """<t:FieldURIOrConstant><t:Constant Value="${Instant.ofEpochMilli(sinceMillis)}"/></t:FieldURIOrConstant>""" +
            "</t:IsGreaterThanOrEqualTo></m:Restriction>" +
            """<m:SortOrder><t:FieldOrder Order="Descending"><t:FieldURI FieldURI="item:DateTimeReceived"/></t:FieldOrder></m:SortOrder>""" +
            "<m:ParentFolderIds>${folderId(folder)}</m:ParentFolderIds></m:FindItem>"

    /** Subject or body containing [query]; works on every version (Exchange 2010 has no search syntax). */
    fun search(folders: List<String>, query: String, max: Int) =
        """<m:FindItem Traversal="Shallow"><m:ItemShape><t:BaseShape>IdOnly</t:BaseShape></m:ItemShape>""" +
            """<m:IndexedPageItemView MaxEntriesReturned="$max" Offset="0" BasePoint="Beginning"/>""" +
            "<m:Restriction><t:Or>" + listOf("item:Subject", "item:Body").joinToString("") { field ->
                """<t:Contains ContainmentMode="Substring" ContainmentComparison="IgnoreCase"><t:FieldURI FieldURI="$field"/>""" +
                    """<t:Constant Value="${xml(query)}"/></t:Contains>"""
            } + "</t:Or></m:Restriction>" +
            """<m:SortOrder><t:FieldOrder Order="Descending"><t:FieldURI FieldURI="item:DateTimeReceived"/></t:FieldOrder></m:SortOrder>""" +
            "<m:ParentFolderIds>${folders.joinToString("") { folderId(it) }}</m:ParentFolderIds></m:FindItem>"

    fun itemIds(doc: Document): List<String> = doc.all(TYPES, "ItemId").map { it.getAttribute("Id") }.distinct()

    /** Meeting invitations, replies and cancellations are kinds of message with element names of their own. */
    private val messageKinds =
        listOf("Message", "MeetingRequest", "MeetingResponse", "MeetingCancellation", "MeetingMessage")

    fun items(doc: Document): List<EwsItem> = messageKinds.flatMap { doc.all(TYPES, it) }.mapNotNull { m ->
        val id = m.child(TYPES, "ItemId")?.getAttribute("Id") ?: return@mapNotNull null
        EwsItem(
            id = id,
            parentFolderId = m.child(TYPES, "ParentFolderId")?.getAttribute("Id"),
            subject = m.text(TYPES, "Subject").orEmpty(),
            from = m.child(TYPES, "From")?.let(::mailbox),
            to = m.child(TYPES, "ToRecipients")?.let(::recipients).orEmpty(),
            cc = m.child(TYPES, "CcRecipients")?.let(::recipients).orEmpty(),
            receivedAtMillis = m.text(TYPES, "DateTimeReceived")?.let { Instant.parse(it).toEpochMilli() } ?: System.currentTimeMillis(),
            isRead = m.text(TYPES, "IsRead") == "true",
            flagged = m.all(TYPES, "ExtendedProperty").any { it.text(TYPES, "Value") == FLAGGED },
            hasAttachments = m.text(TYPES, "HasAttachments") == "true",
            internetMessageId = m.text(TYPES, "InternetMessageId"),
            conversationId = m.child(TYPES, "ConversationId")?.getAttribute("Id"),
            inReplyTo = m.text(TYPES, "InReplyTo"),
            references = m.text(TYPES, "References"),
        )
    }

    /** Item IDs Exchange couldn't find (deleted meanwhile), in the order asked. */
    fun missing(doc: Document, asked: List<String>): List<String> {
        val messages = doc.all(MESSAGES, "GetItemResponseMessage")
        return asked.filterIndexed { i, _ -> messages.getOrNull(i)?.text(MESSAGES, "ResponseCode") == "ErrorItemNotFound" }
    }

    fun setRead(ids: List<String>, read: Boolean) = updateItems(ids) {
        """<t:SetItemField><t:FieldURI FieldURI="message:IsRead"/><t:Message><t:IsRead>$read</t:IsRead></t:Message></t:SetItemField>"""
    }

    fun setFlag(ids: List<String>, flagged: Boolean) = updateItems(ids) {
        if (flagged) {
            "<t:SetItemField>$FLAG_TAG<t:Message><t:ExtendedProperty>$FLAG_TAG<t:Value>$FLAGGED</t:Value></t:ExtendedProperty></t:Message></t:SetItemField>"
        } else {
            "<t:DeleteItemField>$FLAG_TAG</t:DeleteItemField>"
        }
    }

    private fun updateItems(ids: List<String>, update: () -> String) =
        """<m:UpdateItem MessageDisposition="SaveOnly" ConflictResolution="AlwaysOverwrite" SuppressReadReceipts="true"><m:ItemChanges>""" +
            ids.joinToString("") { "<t:ItemChange>${itemId(it)}<t:Updates>${update()}</t:Updates></t:ItemChange>" } +
            "</m:ItemChanges></m:UpdateItem>"

    /** Moves items; Exchange gives each a new ID in its new folder, returned in the same order. */
    fun move(ids: List<String>, to: String) = "<m:MoveItem><m:ToFolderId>${folderId(to)}</m:ToFolderId>" +
        "<m:ItemIds>${ids.joinToString("") { itemId(it) }}</m:ItemIds><m:ReturnNewItemIds>true</m:ReturnNewItemIds></m:MoveItem>"

    /** Old ID → new ID after [move]; an item the server no longer had maps to null. */
    fun moved(doc: Document, asked: List<String>): Map<String, String?> {
        val messages = doc.all(MESSAGES, "MoveItemResponseMessage")
        return asked.mapIndexed { i, old -> old to messages.getOrNull(i)?.descendant(TYPES, "ItemId")?.getAttribute("Id") }.toMap()
    }

    /**
     * Sends a MIME message and keeps a copy in Sent Items. Bcc goes as its own list: Exchange doesn't take it from
     * the MIME headers.
     */
    fun send(mime: ByteArray, bcc: List<EmailAddress>) = """<m:CreateItem MessageDisposition="SendAndSaveCopy">""" +
        "<m:SavedItemFolderId>${folderId("sentitems")}</m:SavedItemFolderId><m:Items><t:Message>" +
        """<t:MimeContent CharacterSet="UTF-8">${Base64.getEncoder().encodeToString(mime)}</t:MimeContent>""" +
        bccList(bcc) +
        "</t:Message></m:Items></m:CreateItem>"

    private fun bccList(bcc: List<EmailAddress>) = if (bcc.isEmpty()) {
        ""
    } else {
        "<t:BccRecipients>" + bcc.joinToString("") { "<t:Mailbox><t:EmailAddress>${xml(it.address)}</t:EmailAddress></t:Mailbox>" } + "</t:BccRecipients>"
    }

    // ---- inbox rules (blocked senders) ----

    /** Name of each inbox rule the app makes to block a sender; the address follows. */
    const val BLOCK_RULE_PREFIX = "Trupost: blocked "

    fun getInboxRules(email: String) = "<m:GetInboxRules><m:MailboxSmtpAddress>${xml(email)}</m:MailboxSmtpAddress></m:GetInboxRules>"

    /** Rule ID → name, for every inbox rule on the server. */
    fun inboxRules(doc: Document): Map<String, String> = doc.all(TYPES, "Rule").mapNotNull { r ->
        val id = r.text(TYPES, "RuleId") ?: return@mapNotNull null
        id to r.text(TYPES, "DisplayName").orEmpty()
    }.toMap()

    /**
     * Adds "from this sender: delete" rules (to Deleted Items) and removes old ones. Rules made in desktop Outlook
     * are kept: if the server would have to drop them (ErrorOutlookRuleBlobExists), it refuses instead.
     */
    fun updateBlockRules(add: Collection<String>, removeIds: Collection<String>) =
        "<m:UpdateInboxRules><m:RemoveOutlookRuleBlob>false</m:RemoveOutlookRuleBlob><m:Operations>" +
            add.joinToString("") { address ->
                "<t:CreateRuleOperation><t:Rule><t:DisplayName>${xml(BLOCK_RULE_PREFIX + address)}</t:DisplayName>" +
                    "<t:Priority>1</t:Priority><t:IsEnabled>true</t:IsEnabled><t:Conditions><t:FromAddresses>" +
                    "<t:Address><t:EmailAddress>${xml(address)}</t:EmailAddress></t:Address></t:FromAddresses></t:Conditions>" +
                    "<t:Actions><t:Delete>true</t:Delete><t:StopProcessingRules>true</t:StopProcessingRules></t:Actions>" +
                    "</t:Rule></t:CreateRuleOperation>"
            } +
            removeIds.joinToString("") { "<t:DeleteRuleOperation><t:RuleId>${xml(it)}</t:RuleId></t:DeleteRuleOperation>" } +
            "</m:Operations></m:UpdateInboxRules>"

    // ---- out of office ----

    fun getOof(email: String) = """<m:GetUserOofSettingsRequest><t:Mailbox><t:Address>${xml(email)}</t:Address></t:Mailbox></m:GetUserOofSettingsRequest>"""

    fun oof(doc: Document): OofSettings {
        val settings = doc.first(TYPES, "OofSettings")
        val state = settings?.text(TYPES, "OofState")
        val ends = settings?.child(TYPES, "Duration")?.text(TYPES, "EndTime")?.let { Instant.parse(it).toEpochMilli() }
        val message = settings?.child(TYPES, "ExternalReply")?.text(TYPES, "Message")
            ?: settings?.child(TYPES, "InternalReply")?.text(TYPES, "Message")
        return OofSettings(
            enabled = state == "Enabled" || state == "Scheduled",
            message = message.orEmpty(),
            endsAtMillis = ends.takeIf { state == "Scheduled" },
        )
    }

    /** The same reply for people inside and outside your organisation, as the app has one message. */
    fun setOof(email: String, oof: OofSettings, now: Long = System.currentTimeMillis()): String {
        val state = when {
            !oof.enabled -> "Disabled"
            oof.endsAtMillis != null -> "Scheduled"
            else -> "Enabled"
        }
        val duration = oof.endsAtMillis?.takeIf { oof.enabled }?.let {
            "<t:Duration><t:StartTime>${Instant.ofEpochMilli(now)}</t:StartTime><t:EndTime>${Instant.ofEpochMilli(it)}</t:EndTime></t:Duration>"
        }.orEmpty()
        val reply = "<t:Message>${xml(oof.message)}</t:Message>"
        return "<m:SetUserOofSettingsRequest><t:Mailbox><t:Address>${xml(email)}</t:Address></t:Mailbox><t:UserOofSettings>" +
            "<t:OofState>$state</t:OofState><t:ExternalAudience>All</t:ExternalAudience>$duration" +
            "<t:InternalReply>$reply</t:InternalReply><t:ExternalReply>$reply</t:ExternalReply></t:UserOofSettings></m:SetUserOofSettingsRequest>"
    }

    // ---- errors ----

    /** Throws for the first answer that isn't a success, unless its code is one of [allowed]. */
    fun check(doc: Document, vararg allowed: String) {
        val failed = doc.all(MESSAGES, "*").filter { it.hasAttribute("ResponseClass") && it.getAttribute("ResponseClass") == "Error" }
            .firstOrNull { (it.text(MESSAGES, "ResponseCode") ?: "Error") !in allowed } ?: return
        throw EwsException(failed.text(MESSAGES, "ResponseCode") ?: "Error", failed.text(MESSAGES, "MessageText").orEmpty())
    }

    // ---- helpers ----

    private fun itemId(id: String) = """<t:ItemId Id="${xml(id)}"/>"""

    private fun mailbox(e: Element): EmailAddress? {
        val box = e.child(TYPES, "Mailbox") ?: e
        val address = box.text(TYPES, "EmailAddress") ?: return null
        return EmailAddress(address, box.text(TYPES, "Name")?.takeIf { it.isNotBlank() && it != address })
    }

    private fun recipients(e: Element) = e.all(TYPES, "Mailbox").mapNotNull(::mailbox).joinToString(", ") { a ->
        a.formatted()
    }

    internal fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    private fun Document.first(ns: String, name: String) = getElementsByTagNameNS(ns, name).item(0) as? Element

    private fun Document.all(ns: String, name: String): List<Element> =
        getElementsByTagNameNS(ns, name).let { list -> (0 until list.length).mapNotNull { list.item(it) as? Element } }

    private fun Element.all(ns: String, name: String): List<Element> =
        getElementsByTagNameNS(ns, name).let { list -> (0 until list.length).mapNotNull { list.item(it) as? Element } }

    private fun Element.childElements(): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun Element.child(ns: String, name: String) = childElements().firstOrNull { it.namespaceURI == ns && it.localName == name }

    private fun Element.descendant(ns: String, name: String) = getElementsByTagNameNS(ns, name).item(0) as? Element

    private fun Element.text(ns: String, name: String) = child(ns, name)?.textContent

    /** Exchange's own names for the folders every mailbox has. */
    val DISTINGUISHED =
        setOf("inbox", "sentitems", "deleteditems", "junkemail", "drafts", "outbox", "msgfolderroot", "archivemsgfolderroot")
}
