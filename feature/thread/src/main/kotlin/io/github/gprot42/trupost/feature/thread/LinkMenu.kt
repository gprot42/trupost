package io.github.gprot42.trupost.feature.thread

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.safety.LinkCleaner

/**
 * A long-pressed link: where it goes, which tracking tags would come off, and the choice to open it cleaned, open
 * it exactly as written (for the rare site that needs its tags), or copy it.
 */
@Composable
internal fun LinkMenu(uri: Uri, stripping: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val cleaned = remember(uri) { LinkCleaner.clean(uri.toString()) }
    val opened = if (stripping) cleaned.url else uri.toString()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(uri.host ?: uri.toString()) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(opened, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (stripping && cleaned.removed.isNotEmpty()) {
                    Text(stringResource(R.string.link_removed, cleaned.removed.joinToString(", ")), style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(onClick = {
                    onDismiss()
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(ClipData.newPlainText(uri.host.orEmpty(), opened))
                    Toast.makeText(context, R.string.link_copied, Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.link_copy)) }
                if (stripping && cleaned.removed.isNotEmpty()) {
                    TextButton(onClick = { onDismiss(); openExternally(context, uri) }) { Text(stringResource(R.string.link_open_original)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); openExternally(context, Uri.parse(opened)) }) { Text(stringResource(R.string.link_open)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.link_cancel)) } },
    )
}
