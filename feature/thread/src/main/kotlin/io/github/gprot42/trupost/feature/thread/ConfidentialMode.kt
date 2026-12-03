package io.github.gprot42.trupost.feature.thread

import android.net.Uri
import io.github.gprot42.trupost.core.model.MessageBody

/**
 * Gmail's confidential mode. A message sent that way doesn't travel as mail: the email only carries a link, and the
 * text stays on Google's servers, where it can expire or be taken back. So the app can't show it; what it can do is
 * say so plainly and open the link. (Sending one isn't possible from any app but Google's own: there is no public
 * way to ask Gmail for it.)
 */
internal object ConfidentialMode {
    /** The link that opens the message on Google's site, or null when this isn't a confidential-mode message. */
    fun link(body: MessageBody?): Uri? {
        val text = body?.html ?: body?.plainText ?: return null
        val found = LINK.find(text)?.value ?: return null
        return runCatching { Uri.parse(found.replace("&amp;", "&")) }.getOrNull()
    }

    /** Only ever Google's own confidential-mail address, over https. */
    private val LINK = Regex("""https://confidential-mail\.google\.com/msg/[A-Za-z0-9_\-./?=&;%+~]+""")
}
