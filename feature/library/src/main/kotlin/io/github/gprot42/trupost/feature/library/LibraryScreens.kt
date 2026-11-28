package io.github.gprot42.trupost.feature.library

import io.github.gprot42.trupost.core.designsystem.component.SettingsButton
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import io.github.gprot42.trupost.core.data.AttachmentPreviews
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.data.LibraryAttachment
import io.github.gprot42.trupost.core.data.LibraryRepository
import io.github.gprot42.trupost.core.data.MailRepository
import io.github.gprot42.trupost.core.data.MailRules
import io.github.gprot42.trupost.core.data.Person
import io.github.gprot42.trupost.core.designsystem.component.EmptyState
import io.github.gprot42.trupost.core.designsystem.component.InitialBadge
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.component.ListDivider
import io.github.gprot42.trupost.core.designsystem.component.ListRow
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.rememberShortDate
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.ThreadId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

// ---------------- People ----------------

@HiltViewModel
class PeopleViewModel @Inject constructor(repo: LibraryRepository, private val rules: MailRules) : ViewModel() {
    val people = repo.people.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    fun setVip(p: Person, vip: Boolean) = viewModelScope.launch { rules.setVip(p.address, vip) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleRoute(
    onBack: () -> Unit,
    onWriteTo: (String) -> Unit,
    onShowConversations: (String) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    viewModel: PeopleViewModel = hiltViewModel(),
) {
    val people by viewModel.people.collectAsStateWithLifecycle()
    var chosen by remember { mutableStateOf<Person?>(null) }
    LibraryScaffold(onBack, onOpenSettings) {
        LazyColumn(Modifier.fillMaxSize()) {
            item { LargeTitle(stringResource(R.string.people_title), subtitle = stringResource(R.string.people_subtitle)) }
            val list = people
            if (list != null && list.isEmpty()) {
                item { EmptyState(MailIcons.Person, stringResource(R.string.people_empty_title), stringResource(R.string.people_empty_body)) }
            }
            items(list.orEmpty(), key = { it.address }) { p ->
                ListRow(
                    title = p.name,
                    subtitle = listOfNotNull(
                        p.address.takeIf { it != p.name },
                        pluralStringResource(R.plurals.people_messages, p.messageCount, p.messageCount),
                        rememberShortDate(p.lastAt),
                    ).joinToString(" · "),
                    leading = { InitialBadge(p.name.first().uppercase()) },
                    trailing = if (p.vip) {
                        { Icon(MailIcons.Star, stringResource(R.string.people_vip), tint = MailTheme.colors.packages.content) }
                    } else {
                        null
                    },
                    onClick = { chosen = p },
                )
                ListDivider()
            }
        }
    }
    chosen?.let { p ->
        ModalBottomSheet(onDismissRequest = { chosen = null }) {
            Column(Modifier.padding(bottom = Space.xl)) {
                Text(p.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = Space.gutter))
                Text(p.address, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.xs))
                ListRow(stringResource(R.string.people_write), leading = { Icon(MailIcons.Compose, null) }, onClick = { chosen = null; onWriteTo(p.address) })
                ListRow(stringResource(R.string.people_conversations), leading = { Icon(MailIcons.Search, null) }, onClick = { chosen = null; onShowConversations(p.address) })
                ListRow(
                    stringResource(if (p.vip) R.string.people_remove_vip else R.string.people_add_vip),
                    subtitle = stringResource(R.string.people_vip_detail),
                    leading = { Icon(if (p.vip) MailIcons.Star else MailIcons.StarOutline, null) },
                    onClick = { viewModel.setVip(p, !p.vip); chosen = null },
                )
            }
        }
    }
}

// ---------------- Attachments ----------------

enum class FileKind { ALL, IMAGES, DOCUMENTS, OTHER }

private fun FileKind.matches(mime: String): Boolean = when (this) {
    FileKind.ALL -> true
    FileKind.IMAGES -> mime.startsWith("image/")
    FileKind.DOCUMENTS -> mime == "application/pdf" || mime.startsWith("text/") || mime.contains("document") ||
        mime.contains("msword") || mime.contains("spreadsheet") || mime.contains("presentation") || mime.contains("excel")
    FileKind.OTHER -> !FileKind.IMAGES.matches(mime) && !FileKind.DOCUMENTS.matches(mime)
}

@HiltViewModel
class AttachmentsViewModel @Inject constructor(
    repo: LibraryRepository,
    private val mail: MailRepository,
    /** Pictures of photos and PDFs already on the phone; this list never downloads anything for them. */
    val previews: AttachmentPreviews,
) : ViewModel() {
    val attachments = repo.attachments.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val _open = Channel<Pair<File, String>?>(Channel.BUFFERED)
    val open = _open.receiveAsFlow()

    fun open(a: LibraryAttachment) = viewModelScope.launch {
        _open.send(runCatching { mail.attachmentFile(a.attachment.id) to a.attachment.mimeType }.getOrNull())
    }
}

@Composable
fun AttachmentsRoute(
    onBack: () -> Unit,
    onOpenThread: (ThreadId) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    viewModel: AttachmentsViewModel = hiltViewModel()) {
    val all by viewModel.attachments.collectAsStateWithLifecycle()
    var kind by remember { mutableStateOf(FileKind.ALL) }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        viewModel.open.collect { r ->
            if (r == null) Toast.makeText(context, R.string.attachments_failed, Toast.LENGTH_SHORT).show() else openFile(context, r.first, r.second)
        }
    }
    LibraryScaffold(onBack, onOpenSettings) {
        LazyColumn(Modifier.fillMaxSize()) {
            item { LargeTitle(stringResource(R.string.attachments_title), subtitle = stringResource(R.string.attachments_subtitle)) }
            item {
                Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    FileKind.entries.forEach { k ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(stringResource(k.labelRes())) })
                    }
                }
            }
            val list = all?.filter { kind.matches(it.attachment.mimeType) }
            if (list != null && list.isEmpty()) {
                item { EmptyState(MailIcons.Paperclip, stringResource(R.string.attachments_empty_title), stringResource(R.string.attachments_empty_body)) }
            }
            items(list.orEmpty(), key = { it.attachment.id }) { a ->
                ListRow(
                    title = a.attachment.filename,
                    subtitle = listOf(a.from, rememberShortDate(a.receivedAt), Formatter.formatShortFileSize(context, a.attachment.sizeBytes)).joinToString(" · "),
                    leading = { FileThumbnail(a.attachment, viewModel.previews) },
                    trailing = { TextButton(onClick = { onOpenThread(a.threadId) }) { Text(stringResource(R.string.attachments_message)) } },
                    onClick = { viewModel.open(a) },
                )
                ListDivider()
            }
        }
    }
}

/** A picture of the file when it is a photo or PDF already on the phone; otherwise an icon. */
@Composable
private fun FileThumbnail(attachment: Attachment, previews: AttachmentPreviews) {
    val picture by produceState(previews.cached(attachment)?.asImageBitmap(), attachment.id, attachment.localPath) {
        if (value == null && attachment.localPath != null) value = previews.load(attachment, fetch = false)?.asImageBitmap()
    }
    val shown = picture
    if (shown != null) {
        Image(
            shown,
            null,
            Modifier.size(40.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
        )
    } else {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(
                if (attachment.mimeType.startsWith("image/")) MailIcons.Inbox else MailIcons.Paperclip,
                null,
                Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private fun FileKind.labelRes() = when (this) {
    FileKind.ALL -> R.string.attachments_all
    FileKind.IMAGES -> R.string.attachments_images
    FileKind.DOCUMENTS -> R.string.attachments_documents
    FileKind.OTHER -> R.string.attachments_other
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryScaffold(onBack: () -> Unit, onOpenSettings: (() -> Unit)?, content: @Composable () -> Unit) {
    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.library_back)) } },
                actions = { SettingsButton(onOpenSettings) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding -> Column(Modifier.padding(padding)) { content() } }
}

private fun openFile(context: Context, file: File, mimeType: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(intent, null))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.attachments_no_app, Toast.LENGTH_SHORT).show()
    }
}
