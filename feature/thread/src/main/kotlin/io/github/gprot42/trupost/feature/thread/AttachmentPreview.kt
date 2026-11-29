package io.github.gprot42.trupost.feature.thread

import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.gprot42.trupost.core.data.AttachmentPreviews
import io.github.gprot42.trupost.core.designsystem.component.AttachmentTile
import io.github.gprot42.trupost.core.model.Attachment
import kotlinx.coroutines.launch

/** Draws attachment previews; absent in previews and tests, where tiles show without pictures. */
val LocalAttachmentPreviews = staticCompositionLocalOf<AttachmentPreviews?> { null }

/** Pictures shown inside a message's text, fetched from the message's own parts. */
val LocalInlineImages = staticCompositionLocalOf<io.github.gprot42.trupost.core.data.InlineImages?> { null }

/**
 * An attachment tile with a picture of the file when it is a photo or a PDF. A file already on the phone is
 * drawn straight away; one that isn't is fetched only if the attachment setting allows it on this network,
 * otherwise a Preview button fetches it when tapped.
 */
@Composable
internal fun PreviewedAttachment(attachment: Attachment, onOpen: () -> Unit) {
    val previews = LocalAttachmentPreviews.current
    val detail = Formatter.formatShortFileSize(LocalContext.current, attachment.sizeBytes)
    if (previews == null || !previews.canPreview(attachment)) {
        AttachmentTile(attachment.filename, detail, onOpen)
        return
    }
    var picture by remember(attachment.id) { mutableStateOf(previews.cached(attachment)?.asImageBitmap()) }
    var loading by remember(attachment.id) { mutableStateOf(false) }
    var offer by remember(attachment.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(attachment.id, attachment.localPath) {
        if (picture != null) return@LaunchedEffect
        val fetch = previews.mayFetchByItself()
        val onPhone = attachment.localPath != null
        loading = onPhone || fetch
        picture = previews.load(attachment, fetch)?.asImageBitmap()
        loading = false
        offer = picture == null && !onPhone && !fetch
    }
    AttachmentTile(
        name = attachment.filename,
        detail = detail,
        onClick = onOpen,
        preview = picture,
        loading = loading,
        onPreview = if (offer) {
            {
                offer = false
                loading = true
                scope.launch {
                    picture = previews.load(attachment, fetch = true)?.asImageBitmap()
                    loading = false
                }
            }
        } else {
            null
        },
    )
}
