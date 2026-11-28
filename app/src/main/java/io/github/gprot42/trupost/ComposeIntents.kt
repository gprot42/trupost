package io.github.gprot42.trupost

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import io.github.gprot42.trupost.core.data.ComposeRequest
import io.github.gprot42.trupost.core.mime.MailtoLink

/**
 * Reads what another app wants written: a `mailto:` link (tapped in a browser, or "Send email" in another app)
 * or something shared to us (text, links, files). Null for any other intent.
 */
object ComposeIntents {
    fun toRequest(intent: Intent): ComposeRequest? = when (intent.action) {
        Intent.ACTION_SENDTO, Intent.ACTION_VIEW -> intent.data?.takeIf { it.scheme.equals("mailto", ignoreCase = true) }?.let { data ->
            val link = MailtoLink.parse(data.toString())
            // Some apps put the subject/body in extras instead of the link.
            withExtras(intent, ComposeRequest(link.to, link.cc, link.bcc, link.subject, link.body))
        }
        Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> withExtras(intent, ComposeRequest(files = streams(intent)))
        else -> null
    }

    private fun withExtras(intent: Intent, base: ComposeRequest): ComposeRequest = base.copy(
        to = base.to + intent.getStringArrayExtra(Intent.EXTRA_EMAIL).orEmpty(),
        cc = base.cc + intent.getStringArrayExtra(Intent.EXTRA_CC).orEmpty(),
        bcc = base.bcc + intent.getStringArrayExtra(Intent.EXTRA_BCC).orEmpty(),
        subject = base.subject.ifEmpty { intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().lineSequence().joinToString(" ") },
        body = base.body.ifEmpty { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty() },
    )

    private fun streams(intent: Intent): List<Uri> = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    } else {
        listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
    }
}
