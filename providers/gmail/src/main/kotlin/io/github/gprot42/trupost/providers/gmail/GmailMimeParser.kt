package io.github.gprot42.trupost.providers.gmail

import java.nio.charset.Charset
import java.util.Base64

data class ParsedAttachment(
    val partId: String,
    val attachmentId: String,
    val filename: String,
    val mimeType: String,
    val size: Long,
    val contentId: String?,
    val isInline: Boolean,
)

data class ParsedBody(
    val html: String?,
    val plainText: String?,
    val attachments: List<ParsedAttachment>,
    /** A meeting invitation's iCalendar text, when it came inline. */
    val calendar: String? = null,
    /** The invitation came as a file instead; its attachment ID, to download. */
    val calendarAttachmentId: String? = null,
)

/** Walks a Gmail `format=full` payload tree. The first text/html and text/plain parts win. */
object GmailMimeParser {

    private val charsetRegex = Regex("""charset\s*=\s*"?([^";\s]+)""", RegexOption.IGNORE_CASE)

    fun parse(payload: MessagePart): ParsedBody {
        var html: String? = null
        var plain: String? = null
        val attachments = mutableListOf<ParsedAttachment>()
        var calendar: String? = null
        var calendarFile: String? = null

        fun walk(part: MessagePart) {
            val mime = part.mimeType?.lowercase().orEmpty()
            val disposition = part.header("Content-Disposition")?.lowercase().orEmpty()
            val attachmentId = part.body?.attachmentId
            val isFile = !part.filename.isNullOrEmpty() || disposition.startsWith("attachment")
            // Invitations arrive as an unnamed text/calendar part, as an .ics file, or both.
            if (mime == "text/calendar" || part.filename?.endsWith(".ics", ignoreCase = true) == true) {
                if (calendar == null) calendar = decodeText(part)
                if (calendarFile == null) calendarFile = attachmentId
            }
            when {
                mime.startsWith("multipart/") || mime == "message/rfc822" -> part.parts?.forEach(::walk)
                isFile && attachmentId != null -> {
                    val contentId = part.header("Content-ID")?.trim()?.removePrefix("<")?.removeSuffix(">")
                    attachments += ParsedAttachment(
                        partId = part.partId ?: attachmentId,
                        attachmentId = attachmentId,
                        filename = part.filename?.takeIf { it.isNotBlank() } ?: "attachment",
                        mimeType = mime.ifEmpty { "application/octet-stream" },
                        size = part.body?.size ?: 0,
                        contentId = contentId,
                        isInline = contentId != null && !disposition.startsWith("attachment"),
                    )
                }
                isFile -> Unit // tiny inline files without an attachmentId: not supported yet
                mime == "text/html" && html == null -> html = decodeText(part)
                mime == "text/plain" && plain == null -> plain = decodeText(part)
            }
        }

        walk(payload)
        return ParsedBody(html, plain, attachments, calendar, calendarFile.takeIf { calendar == null })
    }

    fun decodeBase64Url(data: String): ByteArray = Base64.getUrlDecoder().decode(data.trim())

    private fun decodeText(part: MessagePart): String? {
        val data = part.body?.data ?: return null
        val name = part.header("Content-Type")?.let { charsetRegex.find(it)?.groupValues?.get(1) }
        val charset = runCatching { name?.let(Charset::forName) }.getOrNull() ?: Charsets.UTF_8
        return String(decodeBase64Url(data), charset)
    }
}
