package io.github.gprot42.trupost.feature.thread

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.gprot42.trupost.core.safety.Check
import io.github.gprot42.trupost.core.safety.Level
import io.github.gprot42.trupost.core.safety.LinkIssue
import io.github.gprot42.trupost.core.safety.LinkProblem
import io.github.gprot42.trupost.core.safety.SafetyNote
import io.github.gprot42.trupost.core.safety.SafetyReport

/** The safety checks' findings in the reader's language (core:safety gives codes and details, and English). */
@Suppress("CyclomaticComplexMethod") // a lookup table: one sentence per finding
@Composable
internal fun Check.text(firstLink: LinkIssue? = null): String {
    fun arg(i: Int) = args.getOrNull(i).orEmpty()
    return when (note) {
        SafetyNote.AUTH_UNKNOWN -> stringResource(R.string.safety_auth_unknown)
        SafetyNote.AUTH_DMARC_FAILED -> stringResource(R.string.safety_auth_dmarc_failed)
        SafetyNote.AUTH_SIGNATURES_FAILED -> stringResource(R.string.safety_auth_signatures_failed)
        SafetyNote.AUTH_VERIFIED -> stringResource(R.string.safety_auth_verified)
        SafetyNote.AUTH_PARTIAL -> stringResource(R.string.safety_auth_partial, arg(0), arg(1), arg(2))
        SafetyNote.NAME_SHOWS_OTHER_ADDRESS -> stringResource(R.string.safety_name_other_address, arg(0), arg(1))
        SafetyNote.NAME_SAYS_BRAND -> stringResource(R.string.safety_name_brand, arg(0), arg(1))
        SafetyNote.NAME_MATCHES -> stringResource(R.string.safety_name_matches)
        SafetyNote.DOMAIN_SPECIAL_CHARACTERS -> stringResource(R.string.safety_domain_special, arg(0))
        SafetyNote.DOMAIN_IMITATES -> stringResource(R.string.safety_domain_imitates, arg(0), arg(1))
        SafetyNote.DOMAIN_OK -> stringResource(R.string.safety_domain_ok)
        SafetyNote.LINKS_OK -> stringResource(R.string.safety_links_ok)
        SafetyNote.LINKS_MISMATCH -> {
            val n = arg(0).toIntOrNull() ?: 1
            pluralStringResource(R.plurals.safety_links_mismatch, n, n, firstLink?.text().orEmpty())
        }
        SafetyNote.SENDER_KNOWN -> stringResource(R.string.safety_sender_known)
        SafetyNote.FIRST_CONTACT_PRESSURE -> stringResource(R.string.safety_first_contact_pressure)
        SafetyNote.FIRST_CONTACT -> stringResource(R.string.safety_first_contact)
    }
}

/** What a misleading link does, completing "This link …". */
@Composable
internal fun LinkIssue.text(): String = when (problem) {
    LinkProblem.BARE_IP ->
        claimed?.let { stringResource(R.string.safety_link_says_ip, it) } ?: stringResource(R.string.safety_link_ip)
    LinkProblem.LOOKALIKE_CHARACTERS ->
        claimed?.let { stringResource(R.string.safety_link_says_lookalike, it) } ?: stringResource(R.string.safety_link_lookalike)
    LinkProblem.MISMATCH -> stringResource(R.string.safety_link_mismatch, claimed.orEmpty(), actualHost)
}

/** The one-line warning at the top of a suspicious message, or null when there is nothing to warn about. */
@Composable
internal fun SafetyReport.headlineText(): String? {
    val about = headlineCheck ?: return headline
    val sentence = about.text(linkIssues.firstOrNull())
    return when (level) {
        Level.DANGER -> stringResource(R.string.safety_headline_danger, sentence)
        Level.CAUTION -> stringResource(R.string.safety_headline_caution, sentence)
        Level.OK -> null
    }
}
