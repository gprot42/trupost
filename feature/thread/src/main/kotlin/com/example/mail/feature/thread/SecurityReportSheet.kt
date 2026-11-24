package com.example.mail.feature.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.example.mail.core.data.MessageSecurity
import com.example.mail.core.designsystem.icon.MailIcons
import com.example.mail.core.designsystem.theme.MailTheme
import com.example.mail.core.designsystem.theme.Space
import com.example.mail.core.designsystem.theme.Tint
import com.example.mail.core.safety.CheckId
import com.example.mail.core.safety.Status

/** The full per-message report behind the privacy shield: what was blocked, and how the sender checks out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecurityReportSheet(security: MessageSecurity, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter).padding(bottom = Space.xl),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            Text(stringResource(R.string.thread_report_title), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)

            val t = security.trackers
            if (t == null) {
                ReportRow(stringResource(R.string.report_trackers), stringResource(R.string.report_plain), Status.PASS)
            } else {
                ReportRow(
                    stringResource(R.string.report_trackers),
                    if (t.trackerCount == 0) stringResource(R.string.report_trackers_none)
                    else pluralStringResource(R.plurals.report_trackers_blocked, t.trackerCount, t.trackerCount, t.trackerHosts.joinToString(", ")),
                    Status.PASS,
                )
                ReportRow(
                    stringResource(R.string.report_images),
                    stringResource(if (t.contentImages > 0) R.string.report_images_blocked else R.string.report_images_none),
                    Status.PASS,
                )
            }
            ReportRow(
                stringResource(R.string.report_receipt),
                stringResource(if (security.readReceiptRequested) R.string.report_receipt_requested else R.string.report_receipt_none),
                if (security.readReceiptRequested) Status.PASS else Status.INFO,
            )
            security.safety.checks.forEach { c ->
                val title = stringResource(
                    when (c.id) {
                        CheckId.AUTHENTICATION -> R.string.report_auth
                        CheckId.IMPERSONATION -> R.string.report_name
                        CheckId.LOOKALIKE -> R.string.report_domain
                        CheckId.LINKS -> R.string.report_links
                        CheckId.FIRST_CONTACT -> R.string.report_first
                    },
                )
                val extra = if (c.id == CheckId.LINKS) security.safety.linkIssues.joinToString("") { "\n• “${it.text.take(60)}” ${it.reason}" } else ""
                ReportRow(title, c.detail + extra, c.status)
            }
            Text(stringResource(R.string.report_local), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReportRow(title: String, detail: String, status: Status) {
    val colors = MailTheme.colors
    val (tint, icon, label) = when (status) {
        Status.PASS -> Triple(colors.protection, MailIcons.ShieldCheck, "OK")
        Status.WARN -> Triple(colors.packages, MailIcons.Alert, "Be careful")
        Status.FAIL -> Triple(Tint(MaterialTheme.colorScheme.onErrorContainer, MaterialTheme.colorScheme.errorContainer), MailIcons.Alert, "Problem")
        Status.INFO -> Triple(Tint(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant), MailIcons.Shield, "Info")
    }
    Row(Modifier.semantics(mergeDescendants = true) { stateDescription = label }, verticalAlignment = Alignment.Top) {
        Box(Modifier.size(36.dp).background(tint.container, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = tint.content)
        }
        Column(Modifier.padding(start = Space.m)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
