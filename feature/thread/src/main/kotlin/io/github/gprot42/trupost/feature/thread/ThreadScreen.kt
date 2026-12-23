package io.github.gprot42.trupost.feature.thread

import io.github.gprot42.trupost.core.designsystem.component.readableWidth
import androidx.compose.ui.platform.LocalDensity
import io.github.gprot42.trupost.core.designsystem.component.SettingsButton
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import android.net.Uri
import androidx.compose.ui.res.pluralStringResource
import io.github.gprot42.trupost.core.data.MessageSecurity
import io.github.gprot42.trupost.core.safety.Level
import io.github.gprot42.trupost.core.assistant.Kind
import io.github.gprot42.trupost.core.data.AssistantCard
import io.github.gprot42.trupost.core.designsystem.component.ExplainSheet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import io.github.gprot42.trupost.core.data.UnsubscribeOptions
import io.github.gprot42.trupost.core.data.currentTimePresets
import io.github.gprot42.trupost.core.designsystem.component.TimeChoiceSheet
import io.github.gprot42.trupost.core.designsystem.component.TimeOption
import io.github.gprot42.trupost.core.designsystem.component.timeCancelLabel
import io.github.gprot42.trupost.core.designsystem.component.timeOkLabel
import io.github.gprot42.trupost.core.designsystem.component.timePickLabel
import io.github.gprot42.trupost.core.designsystem.component.timePresetLabel
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.FilledTonalButton
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.gprot42.trupost.core.model.EmailAddress
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.produceState
import io.github.gprot42.trupost.core.data.OpenedMail
import io.github.gprot42.trupost.core.data.Signer
import io.github.gprot42.trupost.core.data.OpenedFile
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gprot42.trupost.core.designsystem.component.AttachmentTile
import io.github.gprot42.trupost.providers.masked.Masked
import io.github.gprot42.trupost.core.ai.TranslateLanguages
import io.github.gprot42.trupost.core.data.MessageButton
import io.github.gprot42.trupost.core.designsystem.component.ListDivider
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.component.PrivacyShield
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.rememberLongDate
import io.github.gprot42.trupost.core.designsystem.rememberShortDate
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Motion
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.mime.InviteAnswer
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.designsystem.component.CheckListDialog
import io.github.gprot42.trupost.core.designsystem.component.PickerOption
import io.github.gprot42.trupost.core.designsystem.component.PickerDialog
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.safety.LinkCleaner
import io.github.gprot42.trupost.core.safety.LinkIssue

enum class ReplyKind { REPLY, REPLY_ALL, FORWARD }

@Composable
fun ThreadRoute(
    onBack: () -> Unit,
    onReply: (MessageId, ReplyKind) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    onSmartReply: (MessageId, String) -> Unit = { id, _ -> onReply(id, ReplyKind.REPLY) },
    /** After archiving or deleting, when the "open the next conversation" setting is on. */
    onOpenNext: (ThreadId) -> Unit = {},
    /** "Sort mail like this": opens a new sorting rule for this sender's address in this account. */
    onMakeRule: (address: String, accountId: String) -> Unit = { _, _ -> },
    viewModel: ThreadViewModel = hiltViewModel(),
    aiViewModel: ThreadAiViewModel = hiltViewModel(),
) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val failed by viewModel.bodyLoadFailed.collectAsStateWithLifecycle()
    val muted by viewModel.muted.collectAsStateWithLifecycle()
    val sender by viewModel.sender.collectAsStateWithLifecycle()
    val cards by viewModel.cards.collectAsStateWithLifecycle()
    val security by viewModel.security.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val place by viewModel.place.collectAsStateWithLifecycle()
    val inviteAnswers by viewModel.inviteAnswers.collectAsStateWithLifecycle()
    val inviteSubjects = InviteAnswer.entries.associateWith { stringResource(it.subjectRes()) }
    val ai by aiViewModel.state.collectAsStateWithLifecycle()
    var aiOpen by remember { mutableStateOf(false) }
    var originalOpen by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<ThreadPicker?>(null) }
    val printLabels = HtmlSanitizer.PrintLabels(
        from = stringResource(R.string.thread_print_from),
        to = stringResource(R.string.thread_print_to),
        cc = stringResource(R.string.thread_print_cc),
        date = stringResource(R.string.thread_print_date),
    )
    var confirmDelete by remember { mutableStateOf(false) }
    var reportFor by remember { mutableStateOf<String?>(null) }
    var confirmLink by remember { mutableStateOf<Pair<Uri, LinkIssue?>?>(null) }
    var explaining by remember { mutableStateOf<AssistantCard?>(null) }
    val context = LocalContext.current
    var confirmPage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is ThreadEvent.OpenFile -> openFile(context, event.uri, event.mimeType)
                is ThreadEvent.MaskedSwitched -> Toast.makeText(
                    context,
                    context.getString(if (event.enabled) R.string.masked_switched_on else R.string.masked_switched_off, event.email),
                    Toast.LENGTH_LONG,
                ).show()
                ThreadEvent.MaskedFailed -> Toast.makeText(context, R.string.masked_switch_failed, Toast.LENGTH_LONG).show()
                ThreadEvent.FolderExists -> Toast.makeText(context, R.string.thread_folder_exists, Toast.LENGTH_LONG).show()
                ThreadEvent.FolderFailed -> Toast.makeText(context, R.string.thread_folder_failed, Toast.LENGTH_LONG).show()
                is ThreadEvent.KeysSaved -> {
                    val who = event.addresses.joinToString(", ")
                    val text = if (who.isEmpty()) context.getString(R.string.pgp_key_none) else context.getString(R.string.pgp_key_saved, who)
                    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                }
                ThreadEvent.AttachmentFailed ->
                    Toast.makeText(context, R.string.thread_attachment_failed, Toast.LENGTH_SHORT).show()
                is ThreadEvent.InviteAnswered ->
                    Toast.makeText(context, context.getString(R.string.invite_sent, context.getString(event.answer.labelRes())), Toast.LENGTH_SHORT).show()
                ThreadEvent.InviteProposed -> Toast.makeText(context, R.string.invite_propose_sent, Toast.LENGTH_SHORT).show()
                ThreadEvent.InviteFailed -> Toast.makeText(context, R.string.invite_failed, Toast.LENGTH_LONG).show()
                is ThreadEvent.Close -> event.next?.let(onOpenNext) ?: onBack()
                ThreadEvent.Unsubscribed -> Toast.makeText(context, R.string.thread_unsubscribed, Toast.LENGTH_LONG).show()
                ThreadEvent.UnsubscribeFailed -> Toast.makeText(context, R.string.thread_unsubscribe_failed, Toast.LENGTH_LONG).show()
                is ThreadEvent.OpenUnsubscribePage -> confirmPage = event.url
            }
        }
    }
    LaunchedEffect(messages) {
        if (messages?.isEmpty() == true) onBack() // thread deleted elsewhere
    }

    // Dark themes show messages light on dark (unless switched off), on the app's own surface colour.
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val darkBodies = settings.darkMessages && MaterialTheme.colorScheme.background.luminance() < DarkLuminance
    val bodyStyle = BodyStyle(
        dark = darkBodies,
        background = if (darkBodies) surface.toArgb() else android.graphics.Color.WHITE,
        textZoom = settings.messageTextZoom,
        onTextZoom = viewModel::setMessageTextZoom,
    )
    val opened by viewModel.opened.collectAsStateWithLifecycle()
    val offeredKeys by viewModel.offeredKeys.collectAsStateWithLifecycle()
    val pgp = PgpNotes(
        opened, offeredKeys, onOpenFile = viewModel::openDecryptedFile, onSaveKey = viewModel::saveKey,
        onUseSecurityKey = viewModel::openWithSecurityKey,
    )
    var linkMenu by remember { mutableStateOf<Uri?>(null) }
    val maskedFor by viewModel.maskedFor.collectAsStateWithLifecycle()
    CompositionLocalProvider(
        LocalMaskedNotes provides MaskedNotes(maskedFor, viewModel::setMaskedEnabled),
        LocalBodyStyle provides bodyStyle,
        LocalPgpNotes provides pgp,
        LocalImageMemory provides ImageMemory(settings.imageMessages, viewModel::imagesLoaded),
        LocalAttachmentPreviews provides viewModel.previews,
        LocalInlineImages provides viewModel.inlineImages,
        LocalLinkMenu provides { linkMenu = it },
    ) {
        ThreadScreen(
            buttons = settings.messageButtons,
            translation = ai,
            messages = messages,
            bodyLoadFailed = failed,
            actions = ThreadActions(
                onMakeRule = { s -> onMakeRule(s.address, s.accountId) },
                onBack = onBack,
                onRetry = viewModel::loadBodies,
                onOpenAttachment = { viewModel.openAttachment(it.id, it.mimeType) },
                onArchive = viewModel::archive,
                onDelete = { if (settings.confirmDelete) confirmDelete = true else viewModel.delete() },
                onMarkUnread = viewModel::markUnread,
                onStar = viewModel::setStarred,
                onReply = onReply,
                onSnooze = viewModel::snooze,
                onToggleMute = viewModel::toggleMute,
                onBlock = viewModel::blockSender,
                onToggleVip = viewModel::toggleVip,
                onUnsubscribe = viewModel::unsubscribe,
                onAskAi = if (ai.provider != null) ({ aiOpen = true }) else null,
                onTranslate = if (ai.provider != null) ({ aiViewModel.ask(AiAsk.TranslateHere) }) else null,
                onHideTranslation = aiViewModel::hideTranslation,
                onMoveTo = { picking = ThreadPicker.MOVE },
                onLabels = { picking = ThreadPicker.LABELS },
                onSpam = { viewModel.moveTo(if (place?.inSpam == true) SystemLabels.INBOX else SystemLabels.SPAM) },
                onAnswerInvite = { id, answer -> viewModel.answerInvite(id, answer) { a, title -> inviteSubjects.getValue(a).format(title) } },
                onProposeInviteTime = { id, at ->
                    val whenText = proposedTimeText(at)
                    viewModel.proposeInviteTime(
                        id, at,
                        subject = { title -> context.getString(R.string.invite_subject_propose, title) },
                        body = context.getString(R.string.invite_propose_body, whenText),
                    )
                },
                onShowOriginal = { originalOpen = true },
                onPrint = {
                    messages?.takeIf { it.isNotEmpty() }?.let { ms ->
                        ConversationPrinter.print(context, ms.first().summary.subject, ms, printLabels)
                    }
                },
            ),
            muted = muted,
            sender = sender,
            cards = cards,
            onTrack = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
            onWhy = { explaining = it },
            security = security,
            onReport = { message, _ -> reportFor = message.summary.id.value },
            suggestions = suggestions,
            onSmartReply = onSmartReply,
            place = place,
            inviteAnswers = inviteAnswers,
            loadsImagesFrom = settings::loadsImagesFrom,
            onAlwaysLoadImages = viewModel::alwaysLoadImagesFrom,
            onOpenSettings = onOpenSettings,
            onLink = { uri, sec ->
                val host = uri.host.orEmpty()
                val flagged = sec?.safety?.linkIssues?.firstOrNull { it.actualHost.equals(host, ignoreCase = true) }
                // In suspicious mail, or for a link whose text lies, show where it really goes before leaving.
                // Tracking tags come off first (unless switched off), so the link opened is the cleaned one.
                val clean = if (settings.stripLinkTracking) Uri.parse(LinkCleaner.clean(uri.toString()).url) else uri
                if (flagged != null || sec?.warns == true) {
                    confirmLink = clean to flagged
                } else {
                    openExternally(context, clean)
                }
            },
        )
    }

    reportFor?.let { id ->
        val sec = security[id]
        val sender = messages?.firstOrNull { it.summary.id.value == id }?.summary?.from?.address
        if (sec == null || sender == null) {
            reportFor = null
        } else {
            SecurityReportSheet(
                sec,
                onDismiss = { reportFor = null },
                trust = ReportTrust(sender, onSafe = { viewModel.markSafe(id, it) }, onTrust = { viewModel.trustSender(sender, it) }),
            )
        }
    }

    if (originalOpen) OriginalMessageDialog(messages.orEmpty(), onDismiss = { originalOpen = false })
    if (!aiOpen) ThreadAiConsent(ai, aiViewModel::consent)
    if (aiOpen) {
        ThreadAiSheet(ai, onAsk = aiViewModel::ask, onConsent = aiViewModel::consent, onDismiss = { aiViewModel.cancel(); aiOpen = false })
    }

    place?.let { p ->
        ThreadPickers(
            picking, p,
            onMove = viewModel::moveTo, onNewFolder = viewModel::moveToNewFolder, onLabel = viewModel::setLabel,
            onDismiss = { picking = null },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.thread_delete_confirm_title)) },
            text = { Text(stringResource(R.string.thread_delete_confirm_body)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; viewModel.delete() }) {
                    Text(stringResource(R.string.thread_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.thread_cancel)) } },
        )
    }

    linkMenu?.let { uri -> LinkMenu(uri, settings.stripLinkTracking, onDismiss = { linkMenu = null }) }

    confirmLink?.let { (uri, issue) ->
        AlertDialog(
            onDismissRequest = { confirmLink = null },
            title = { Text(stringResource(R.string.thread_link_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    Text(stringResource(R.string.thread_link_body, uri.host.orEmpty()))
                    issue?.let { Text(stringResource(R.string.thread_link_reason, it.text()), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { confirmLink = null; openExternally(context, uri) }) { Text(stringResource(R.string.thread_link_open)) }
            },
            dismissButton = { TextButton(onClick = { confirmLink = null }) { Text(stringResource(R.string.thread_cancel)) } },
        )
    }

    explaining?.let { card ->
        ExplainSheet(
            title = stringResource(R.string.thread_why_title),
            reason = card.reason,
            detail = stringResource(if (card.fromStructuredData) R.string.thread_why_structured else R.string.thread_why_pattern),
            primaryLabel = stringResource(R.string.thread_why_hide),
            onPrimary = { viewModel.hideCard(card); explaining = null },
            secondaryLabel = stringResource(R.string.thread_why_wrong),
            onSecondary = { viewModel.cardNotCorrect(card); explaining = null },
            onDismiss = { explaining = null },
        )
    }

    // Web-page unsubscribes leave the app, so say where to first.
    confirmPage?.let { url ->
        AlertDialog(
            onDismissRequest = { confirmPage = null },
            title = { Text(stringResource(R.string.thread_unsubscribe_page_title)) },
            text = { Text(stringResource(R.string.thread_unsubscribe_page_body, UnsubscribeOptions.host(url))) },
            confirmButton = {
                TextButton(onClick = {
                    confirmPage = null
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }) { Text(stringResource(R.string.thread_open)) }
            },
            dismissButton = { TextButton(onClick = { confirmPage = null }) { Text(stringResource(R.string.thread_cancel)) } },
        )
    }
}

data class ThreadActions(
    val onMakeRule: (SenderInfo) -> Unit = {},
    val onBack: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpenAttachment: (Attachment) -> Unit = {},
    val onArchive: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onMarkUnread: () -> Unit = {},
    val onStar: (MessageId, Boolean) -> Unit = { _, _ -> },
    val onReply: (MessageId, ReplyKind) -> Unit = { _, _ -> },
    val onSnooze: (Long) -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onBlock: () -> Unit = {},
    val onToggleVip: () -> Unit = {},
    val onUnsubscribe: () -> Unit = {},
    val onPrint: () -> Unit = {},
    /** Every header and the message as the server stores it, to read, copy or save as an .eml file. */
    val onShowOriginal: () -> Unit = {},
    val onAnswerInvite: (MessageId, InviteAnswer) -> Unit = { _, _ -> },
    val onProposeInviteTime: (MessageId, Long) -> Unit = { _, _ -> },
    /** Null until an AI provider is set up in Settings; the menu entry is hidden then. */
    val onAskAi: (() -> Unit)? = null,
    /** Opens the AI sheet and translates the conversation straight away; null like [onAskAi]. */
    val onTranslate: (() -> Unit)? = null,
    val onHideTranslation: () -> Unit = {},
    val onMoveTo: () -> Unit = {},
    val onLabels: () -> Unit = {},
    /** Report spam, or Not spam when the conversation is already in Spam. */
    val onSpam: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThreadScreen(
    messages: List<MessageDetail>?,
    bodyLoadFailed: Boolean,
    actions: ThreadActions,
    muted: Boolean = false,
    sender: SenderInfo? = null,
    cards: List<AssistantCard> = emptyList(),
    onTrack: (String) -> Unit = {},
    onWhy: (AssistantCard) -> Unit = {},
    security: Map<String, MessageSecurity> = emptyMap(),
    onReport: (MessageDetail, MessageSecurity) -> Unit = { _, _ -> },
    onLink: (Uri, MessageSecurity?) -> Unit = { _, _ -> },
    suggestions: List<String> = emptyList(),
    onSmartReply: (MessageId, String) -> Unit = { _, _ -> },
    onOpenSettings: (() -> Unit)? = null,
    /** Whether a sender's remote images load without asking (setting, or "always for this sender"). */
    loadsImagesFrom: (String) -> Boolean = { false },
    onAlwaysLoadImages: (String) -> Unit = {},
    place: ThreadPlace? = null,
    inviteAnswers: Map<String, InviteAnswer> = emptyMap(),
    /** The buttons under the message, in the order chosen in Settings. */
    buttons: List<MessageButton> = MessageButton.DEFAULT_ORDER,
    /** Translating the conversation: the offer, the progress and the translation, all under the subject. */
    translation: ThreadAiState = ThreadAiState(),
) {
    var snoozing by remember { mutableStateOf(false) }
    val onBack = actions.onBack
    val onRetry = actions.onRetry
    val onOpenAttachment = actions.onOpenAttachment
    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(MailIcons.Back, contentDescription = stringResource(R.string.thread_back))
                    }
                },
                actions = {
                    // Archive and Delete live in the bottom bar, in reach of a thumb.
                    SpamButton(inSpam = place?.inSpam == true, onClick = actions.onSpam)
                    IconButton(onClick = { snoozing = true }) { Icon(MailIcons.Clock, stringResource(R.string.thread_snooze)) }
                    SettingsButton(onOpenSettings)
                    ThreadMenu(muted, sender, place, actions)
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
        bottomBar = {
            val last = messages?.lastOrNull()?.summary
            val latest = last?.id
            if (latest != null) {
                ReplyBar(
                    buttons = buttons,
                    others = hasOthers(last, place?.own.orEmpty()),
                    suggestions = suggestions,
                    onSuggestion = { text -> onSmartReply(latest, text) },
                    onReply = { kind -> actions.onReply(latest, kind) },
                    onArchive = actions.onArchive,
                    onDelete = actions.onDelete,
                )
            }
        },
    ) { padding ->
        if (snoozing) {
            TimeChoiceSheet(
                title = stringResource(R.string.thread_snooze_until),
                options = currentTimePresets().map { (key, at) -> TimeOption(timePresetLabel(key), at) },
                customLabel = timePickLabel(),
                confirmLabel = timeOkLabel(),
                cancelLabel = timeCancelLabel(),
                onPick = { at -> snoozing = false; actions.onSnooze(at) },
                onDismiss = { snoozing = false },
            )
        }
        if (messages == null) {
            Box(Modifier.fillMaxSize().padding(padding)) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
            return@Scaffold
        }
        // Expanded: the newest message and anything unread. Others collapse to one line.
        val expanded = remember(messages.map { it.summary.id }) {
            mutableStateMapOf<String, Boolean>().apply {
                messages.forEachIndexed { i, m -> put(m.summary.id.value, i == messages.lastIndex || !m.summary.isRead) }
            }
        }
        // Translating from the menu while reading further down: bring the translation, at the top, into view.
        val list = rememberLazyListState()
        LaunchedEffect(translation.translating) { if (translation.translating) list.animateScrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = list) {
            item(key = "subject") {
                Text(
                    messages.firstOrNull()?.summary?.subject?.ifEmpty { null } ?: stringResource(R.string.thread_no_subject),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier
                        .padding(start = Space.gutter, end = Space.gutter, bottom = Space.l)
                        .semantics { heading() },
                )
                // Mailing lists: offer the way out right where you're reading.
                if (sender?.unsubscribe != null) {
                    TextButton(onClick = actions.onUnsubscribe, modifier = Modifier.padding(start = Space.s)) {
                        Text(stringResource(R.string.thread_unsubscribe_from, sender.name))
                    }
                }
                TranslationSection(translation, actions.onTranslate, actions.onHideTranslation)
                cards.forEach { card -> AssistantCardView(card, onTrack, onWhy) }
                if (muted) {
                    Text(
                        stringResource(R.string.thread_muted_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.xs),
                    )
                }
            }
            if (bodyLoadFailed) {
                item(key = "error") {
                    Notice(
                        text = stringResource(R.string.thread_load_failed),
                        tone = NoticeTone.Warning,
                        actionLabel = stringResource(R.string.thread_retry),
                        onAction = onRetry,
                    )
                }
            }
            items(messages, key = { it.summary.id.value }) { message ->
                val id = message.summary.id.value
                val isExpanded = expanded[id] == true
                Column(Modifier.animateContentSize(tween(Motion.MEDIUM))) {
                    if (isExpanded) {
                        ExpandedMessage(
                            message,
                            onCollapse = { expanded[id] = false },
                            onOpenAttachment = onOpenAttachment,
                            onStar = { actions.onStar(message.summary.id, it) },
                            security = security[message.summary.id.value],
                            onReport = { security[message.summary.id.value]?.let { onReport(message, it) } },
                            onLink = { uri -> onLink(uri, security[message.summary.id.value]) },
                            inviteAnswer = { uid -> inviteAnswers[uid] },
                            onAnswerInvite = { actions.onAnswerInvite(message.summary.id, it) },
                            onProposeInviteTime = { actions.onProposeInviteTime(message.summary.id, it) },
                            autoLoadImages = loadsImagesFrom(message.summary.from.address),
                            onAlwaysLoadImages = { onAlwaysLoadImages(message.summary.from.address) },
                        )
                    } else {
                        CollapsedMessage(message, onExpand = { expanded[id] = true })
                    }
                    ListDivider()
                }
            }
        }
    }
}

@Composable
private fun CollapsedMessage(message: MessageDetail, onExpand: () -> Unit) {
    val s = message.summary
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.thread_expand), onClick = onExpand)
            .padding(horizontal = Space.gutter, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(s.from.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                s.snippet,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            rememberShortDate(s.receivedAt),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Space.m),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpandedMessage(
    message: MessageDetail,
    onCollapse: () -> Unit,
    onOpenAttachment: (Attachment) -> Unit,
    onStar: (Boolean) -> Unit,
    security: MessageSecurity? = null,
    onReport: () -> Unit = {},
    onLink: (Uri) -> Unit = {},
    autoLoadImages: Boolean = false,
    onAlwaysLoadImages: () -> Unit = {},
    inviteAnswer: (String) -> InviteAnswer? = { null },
    onAnswerInvite: (InviteAnswer) -> Unit = {},
    onProposeInviteTime: (Long) -> Unit = {},
) {
    val s = message.summary
    val imageMemory = LocalImageMemory.current
    var tapped by rememberSaveable(s.id.value) { mutableStateOf(false) }
    val loadedByTap = tapped || s.id.value in imageMemory.loaded
    val allowRemote = loadedByTap || autoLoadImages

    Column(Modifier.fillMaxWidth().padding(bottom = Space.l)) {
        // Header
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = stringResource(R.string.thread_collapse), onClick = onCollapse)
                .padding(horizontal = Space.gutter, vertical = Space.m),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.from.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    rememberLongDate(s.receivedAt),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = { onStar(!s.isStarred) }) {
                    Icon(
                        if (s.isStarred) MailIcons.Star else MailIcons.StarOutline,
                        contentDescription = stringResource(if (s.isStarred) R.string.thread_unstar else R.string.thread_star),
                        tint = if (s.isStarred) MailTheme.colors.packages.content else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            AddressLines(from = s.from.address, to = s.to, cc = s.cc)
        }

        val body = message.body
        if (body == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.l))
            return@Column
        }

        // Warning first: if the sender looks fake, say so before anything else.
        security?.takeIf { it.warns }?.safety?.let { report ->
            Notice(
                text = report.headlineText().orEmpty(),
                tone = if (report.level == Level.DANGER) NoticeTone.Warning else NoticeTone.Caution,
                actionLabel = stringResource(R.string.thread_report_details),
                onAction = onReport,
            )
        }

        InviteCard(body.calendar, inviteAnswer, onAnswerInvite, onProposeInviteTime)

        // Privacy shield: what this message could have done, and what we stopped. Tap for the full report.
        val trackers = security?.trackers?.trackerCount ?: 0
        val content = security?.trackers?.contentImages
            ?: if (remember(body.html) { body.html?.let(HtmlSanitizer::hasRemoteContent) == true }) 1 else 0
        PrivacyShield(
            text = when {
                trackers > 0 && allowRemote -> pluralStringResource(R.plurals.thread_shield_trackers_loaded, trackers, trackers)
                trackers > 0 -> pluralStringResource(R.plurals.thread_shield_trackers, trackers, trackers)
                content > 0 && allowRemote -> stringResource(R.string.thread_shield_loaded)
                content > 0 -> stringResource(R.string.thread_shield_blocked)
                else -> stringResource(R.string.thread_shield_clean)
            },
            protectedState = content == 0 || !allowRemote || trackers > 0,
            actionLabel = if (content > 0 && !allowRemote) stringResource(R.string.thread_load_images) else null,
            onAction = { tapped = true; imageMemory.onLoaded(s.id.value) },
            onClick = onReport,
            clickLabel = stringResource(R.string.thread_report_title),
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs),
        )
        // Loaded by hand: offer to stop asking for this sender (newsletters you trust).
        if (content > 0 && loadedByTap && !autoLoadImages) {
            TextButton(onClick = onAlwaysLoadImages, modifier = Modifier.padding(horizontal = Space.s)) {
                Text(stringResource(R.string.thread_always_load_images, s.from.address))
            }
        }

        PgpNotice(s.id.value)
        MaskedNotice(s.id.value)
        // Gmail's confidential mode: the text isn't in the email, so say where it is and offer to open it.
        remember(body) { ConfidentialMode.link(body) }?.let { link ->
            Notice(
                text = stringResource(R.string.thread_confidential),
                tone = NoticeTone.Info,
                actionLabel = stringResource(R.string.thread_confidential_open),
                onAction = { onLink(link) },
            )
        }

        // The message itself sits on a white "sheet": emails are authored for white backgrounds.
        Box(
            Modifier
                .padding(horizontal = Space.l, vertical = Space.s)
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(if (LocalBodyStyle.current.dark) Color(LocalBodyStyle.current.background) else MailTheme.colors.sheet),
        ) {
            val inline = LocalInlineImages.current
            // Only messages that show pictures in their text ask for them (from your provider, if not yet here).
            val pictures by produceState(emptyMap<String, String>(), s.id, body.html) {
                if (inline != null && body.html?.contains("cid:", ignoreCase = true) == true) value = inline.forMessage(s.id.value)
            }
            EmailBodyView(body, allowRemote, Modifier.fillMaxWidth(), onLink = onLink, inlineImages = pictures)
        }

        PgpFiles(s.id.value)

        val files = message.attachments.filterNot { it.isInline }
        if (files.isNotEmpty()) {
            FlowRow(
                Modifier.padding(horizontal = Space.l, vertical = Space.s),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                files.forEach { a -> PreviewedAttachment(a) { onOpenAttachment(a) } }
            }
        }
    }
}

/** What the Assistant found in this conversation, with the one action that matters (Track) and Why?. */
@Composable
private fun AssistantCardView(card: AssistantCard, onTrack: (String) -> Unit, onWhy: (AssistantCard) -> Unit) {
    val tint = when (card.kind) {
        Kind.PACKAGE -> MailTheme.colors.packages
        Kind.FLIGHT, Kind.HOTEL -> MailTheme.colors.travel
        Kind.BILL, Kind.RECEIPT -> MailTheme.colors.bills
    }
    val icon = when (card.kind) {
        Kind.PACKAGE -> MailIcons.Package
        Kind.FLIGHT, Kind.HOTEL -> MailIcons.Plane
        Kind.BILL, Kind.RECEIPT -> MailIcons.Receipt
    }
    // With large text, the buttons go on their own line so the details aren't squeezed into a sliver.
    val stacked = LocalDensity.current.fontScale >= 1.5f
    val buttons: @Composable () -> Unit = {
        card.url?.let { url ->
            TextButton(onClick = { onTrack(url) }) { Text(stringResource(R.string.thread_track), color = tint.content) }
        }
        TextButton(onClick = { onWhy(card) }) { Text(stringResource(R.string.thread_why_short), color = tint.content) }
    }
    Column(
        Modifier
            .padding(horizontal = Space.l, vertical = Space.xs)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(tint.container)
            .padding(start = Space.m, top = Space.s, bottom = Space.s, end = Space.xs),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(22.dp), tint = tint.content)
            Column(Modifier.weight(1f).padding(horizontal = Space.m)) {
                Text(card.title, style = MaterialTheme.typography.titleSmall, color = tint.content)
                val sub = listOfNotNull(card.detail.ifBlank { null }, card.reference?.takeIf { it !in card.detail }).joinToString(" · ")
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = tint.content)
            }
            if (!stacked) buttons()
        }
        if (stacked) Row(Modifier.align(Alignment.End)) { buttons() }
    }
}

/**
 * The things people do most with a message, pinned to the bottom where thumbs are, in the order chosen in Settings
 * (by default Reply, Forward, Archive, Delete). Reply is the primary action; Archive and Delete are icons, quieter
 * than the reply buttons, and Delete is in the warning colour.
 */
@Composable
private fun ReplyBar(
    onReply: (ReplyKind) -> Unit,
    buttons: List<MessageButton> = MessageButton.DEFAULT_ORDER,
    onArchive: () -> Unit = {},
    onDelete: () -> Unit = {},
    suggestions: List<String> = emptyList(),
    onSuggestion: (String) -> Unit = {},
    /** The message went to more than one person, so "Reply all" differs from "Reply". */
    others: Boolean = true,
) {
    val replyHint = stringResource(R.string.thread_suggestion_hint)
    Surface(color = MailTheme.colors.paper, modifier = Modifier.navigationBarsPadding()) {
        Column {
        if (suggestions.isNotEmpty()) {
            // Suggested replies: tapping one starts a reply that begins with it, ready to edit before sending.
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.l).padding(top = Space.s),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                suggestions.forEach { text ->
                    SuggestionChip(
                        onClick = { onSuggestion(text) },
                        label = { Text(text) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$text. $replyHint" },
                    )
                }
            }
        }
        // On a tablet the buttons would stretch across the whole pane; they stay together at a phone-like width.
        Row(
            Modifier.readableWidth(ReplyBarMax).padding(horizontal = Space.l, vertical = Space.s),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            // Named reply choices of equal weight. "Reply all" only appears when it would reach someone else.
            buttons.forEach { button ->
                when (button) {
                    MessageButton.REPLY -> {
                        ReplyChoice(MailIcons.Reply, stringResource(R.string.thread_reply), primary = true) { onReply(ReplyKind.REPLY) }
                        if (others) {
                            ReplyChoice(MailIcons.ReplyAll, stringResource(R.string.thread_reply_all)) { onReply(ReplyKind.REPLY_ALL) }
                        }
                    }
                    MessageButton.FORWARD -> ReplyChoice(MailIcons.Forward, stringResource(R.string.thread_forward)) { onReply(ReplyKind.FORWARD) }
                    MessageButton.ARCHIVE -> TidyChoice(MailIcons.Archive, stringResource(R.string.thread_archive), onClick = onArchive)
                    MessageButton.DELETE -> TidyChoice(MailIcons.Trash, stringResource(R.string.thread_delete), destructive = true, onClick = onDelete)
                }
            }
        }
        }
    }
}

/**
 * One of the reply bar's buttons: the icon with its name underneath, so nobody has to guess which arrow is which.
 * The name sits below the icon rather than beside it so three still fit on a narrow phone at a large font size.
 */
@Composable
private fun RowScope.ReplyChoice(icon: ImageVector, label: String, primary: Boolean = false, onClick: () -> Unit) {
    val content: @Composable RowScope.() -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }
    val modifier = Modifier.weight(1f).heightIn(min = 56.dp)
    val padding = PaddingValues(horizontal = Space.xs, vertical = Space.s)
    if (primary) {
        Button(onClick, modifier, contentPadding = padding, shape = MaterialTheme.shapes.medium, content = content)
    } else {
        FilledTonalButton(onClick, modifier, contentPadding = padding, shape = MaterialTheme.shapes.medium, content = content)
    }
}

/**
 * Archive or Delete in the reply bar: icon only, because both pictures are familiar and the names would crowd
 * out the reply buttons' names. Quieter than the reply buttons, and Delete is in the warning colour.
 */
@Composable
private fun TidyChoice(icon: ImageVector, label: String, destructive: Boolean = false, onClick: () -> Unit) {
    OutlinedButton(
        onClick,
        Modifier.size(width = 52.dp, height = 56.dp),
        contentPadding = PaddingValues(0.dp),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Icon(icon, label, Modifier.size(22.dp), tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun openFile(context: Context, uri: android.net.Uri, mimeType: String) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(intent, null))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.thread_no_app, Toast.LENGTH_SHORT).show()
    }
}

private enum class ThreadPicker { MOVE, LABELS }

private const val NewFolderKey = "\u0000new-folder"

private val ReplyBarMax = 640.dp

/** "Move to…" (Inbox, Archive, Spam, your folders) and Gmail's "Label as…" (tick labels on and off). */
@Composable
private fun ThreadPickers(
    picking: ThreadPicker?,
    place: ThreadPlace,
    onMove: (String) -> Unit,
    onNewFolder: (String) -> Unit,
    onLabel: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        NewFolderDialog(
            label = place.folders.any { it.isLabel },
            onSave = { naming = false; onNewFolder(it) },
            onDismiss = { naming = false },
        )
    }
    when (picking) {
        null -> Unit
        ThreadPicker.MOVE -> {
            val here = place.labels
            val options = listOf(
                PickerOption(SystemLabels.INBOX, stringResource(R.string.thread_box_inbox), MailIcons.Inbox),
                PickerOption(SystemLabels.ARCHIVE, stringResource(R.string.thread_box_archive), MailIcons.Archive),
                PickerOption(SystemLabels.SPAM, stringResource(R.string.thread_box_spam), MailIcons.Spam),
            ).filterNot { it.key == SystemLabels.INBOX && place.inInbox || it.key == SystemLabels.SPAM && place.inSpam } +
                place.folders.filter { it.labelId !in here }.map { PickerOption(it.labelId, it.name, if (it.isLabel) MailIcons.Label else MailIcons.Folder) } +
                listOfNotNull(if (place.canMakeFolder) PickerOption(NewFolderKey, stringResource(R.string.thread_new_folder), MailIcons.Plus) else null)
            PickerDialog(
                title = stringResource(R.string.thread_move_title),
                options = options,
                cancelLabel = stringResource(R.string.thread_cancel),
                onPick = {
                    onDismiss()
                    if (it.key == NewFolderKey) naming = true else onMove(it.key)
                },
                onDismiss = onDismiss,
            )
        }
        ThreadPicker.LABELS -> CheckListDialog(
            title = stringResource(R.string.thread_label_as),
            options = place.labelChoices.map { PickerOption(it.labelId, it.name) },
            checked = place.labels,
            doneLabel = stringResource(R.string.thread_done),
            onToggle = { option, on -> onLabel(option.key, on) },
            onDismiss = onDismiss,
        )
    }
}

/** Names a new folder (a label on Gmail) for Move to; the conversation goes into it once it's made. */
@Composable
private fun NewFolderDialog(label: Boolean, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (label) R.string.thread_new_label_title else R.string.thread_new_folder_title)) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text(stringResource(R.string.thread_folder_name)) })
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text(stringResource(R.string.thread_folder_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.thread_cancel)) } },
    )
}

/**
 * Translating, under the subject. A message in another language gets a tinted band offering to translate it (the
 * whole band is the button; nothing is sent until it's tapped). Once asked for, here or from the menu, the band
 * gives way to progress and then to the translation itself, which can be selected, and hidden again.
 */
@Composable
private fun TranslationSection(state: ThreadAiState, onTranslate: (() -> Unit)?, onHide: () -> Unit) {
    if (onTranslate == null) return
    val into = TranslateLanguages.displayName(state.translateTo)
    val text = state.translation
    when {
        text != null -> TranslationCard(into, text, busy = state.translating, onHide)
        state.translating -> TranslationBand(onClick = null) {
            Text(stringResource(R.string.thread_translating), style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Space.s))
        }
        state.translationError != null -> TranslationBand(onClick = onTranslate) {
            Text(state.translationError, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.thread_retry), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
        state.foreignLanguage != null -> TranslationBand(onClick = onTranslate) {
            Text(
                stringResource(R.string.thread_translate_suggest, TranslateLanguages.displayName(state.foreignLanguage)),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(stringResource(R.string.thread_ai_translate, into), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun TranslationBand(onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    Surface(
        onClick = onClick ?: {},
        enabled = onClick != null,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs),
    ) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
            Icon(MailIcons.Globe, null, Modifier.size(20.dp))
            Column(Modifier.padding(start = Space.m).weight(1f)) { content() }
        }
    }
}

@Composable
private fun TranslationCard(into: String, text: String, busy: Boolean, onHide: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs),
    ) {
        Column(Modifier.padding(start = Space.l, end = Space.l, top = Space.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(MailIcons.Globe, null, Modifier.size(20.dp))
                Text(
                    stringResource(R.string.thread_translated, into),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = Space.m).semantics { heading() },
                )
            }
            SelectionContainer(Modifier.padding(top = Space.s)) {
                // Announced once it is whole, not word by word as it arrives.
                val announce = if (busy) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                Text(text, style = MaterialTheme.typography.bodyLarge, modifier = announce)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Space.s))
            Text(stringResource(R.string.thread_ai_check), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = Space.s))
            TextButton(onClick = onHide, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.thread_translation_hide), color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

/** Report spam in one tap (or Not spam, from the Spam mailbox). The provider is told, and it can be undone. */
@Composable
private fun SpamButton(inSpam: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            if (inSpam) MailIcons.Inbox else MailIcons.Spam,
            stringResource(if (inSpam) R.string.thread_not_spam else R.string.thread_report_spam),
        )
    }
}

/** The ⋮ menu: everything that isn't a toolbar button. */
@Composable
private fun ThreadMenu(muted: Boolean, sender: SenderInfo?, place: ThreadPlace?, actions: ThreadActions) {
    var open by remember { mutableStateOf(false) }
    fun item(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit): @Composable () -> Unit = {
        DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, null) }, onClick = { open = false; onClick() })
    }
    Box {
        IconButton(onClick = { open = true }) { Icon(MailIcons.More, stringResource(R.string.thread_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.onAskAi?.let { item(stringResource(R.string.thread_ai), MailIcons.Sparkle, it)() }
            actions.onTranslate?.let { item(stringResource(R.string.thread_translate), MailIcons.Globe, it)() }
            item(stringResource(R.string.thread_mark_unread), MailIcons.Envelope, actions.onMarkUnread)()
            item(stringResource(R.string.thread_move_to), MailIcons.Folder, actions.onMoveTo)()
            if (place?.labelChoices?.isNotEmpty() == true) item(stringResource(R.string.thread_label_as), MailIcons.Label, actions.onLabels)()
            item(stringResource(if (place?.inSpam == true) R.string.thread_not_spam else R.string.thread_report_spam), MailIcons.Spam, actions.onSpam)()
            item(stringResource(R.string.thread_print), MailIcons.Print, actions.onPrint)()
            item(stringResource(R.string.thread_original), MailIcons.Source, actions.onShowOriginal)()
            val muteIcon = if (muted) MailIcons.Bell else MailIcons.BellOff
            item(stringResource(if (muted) R.string.thread_unmute else R.string.thread_mute), muteIcon, actions.onToggleMute)()
            if (sender != null) SenderMenuItems(sender, actions) { open = false }
        }
    }
}

@Composable
private fun SenderMenuItems(sender: SenderInfo, actions: ThreadActions, close: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(if (sender.vip) R.string.thread_remove_vip else R.string.thread_add_vip, sender.name)) },
        leadingIcon = { Icon(MailIcons.Person, null) },
        onClick = { close(); actions.onToggleVip() },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.thread_make_rule, sender.name)) },
        leadingIcon = { Icon(MailIcons.Folder, null) },
        onClick = { close(); actions.onMakeRule(sender) },
    )
    if (sender.unsubscribe != null) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.thread_unsubscribe)) },
            leadingIcon = { Icon(MailIcons.Close, null) },
            onClick = { close(); actions.onUnsubscribe() },
        )
    }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.thread_block, sender.name), color = MaterialTheme.colorScheme.error) },
        leadingIcon = { Icon(MailIcons.Block, null, tint = MaterialTheme.colorScheme.error) },
        onClick = { close(); actions.onBlock() },
    )
}

private fun InviteAnswer.subjectRes() = when (this) {
    InviteAnswer.ACCEPT -> R.string.invite_subject_accept
    InviteAnswer.MAYBE -> R.string.invite_subject_maybe
    InviteAnswer.DECLINE -> R.string.invite_subject_decline
}

/** Below this background brightness a theme counts as dark. */
private const val DarkLuminance = 0.5f

/** Messages whose images were loaded by hand before, which show again without asking, and how to add one. */
class ImageMemory(val loaded: Set<String> = emptySet(), val onLoaded: (String) -> Unit = {})

val LocalImageMemory = androidx.compose.runtime.staticCompositionLocalOf { ImageMemory() }

/** What the conversation knows about OpenPGP in its messages, and the two things that can be done about it. */
class PgpNotes(
    val opened: Map<String, OpenedMail> = emptyMap(),
    val offersKey: Set<String> = emptySet(),
    val onOpenFile: (String, OpenedFile) -> Unit = { _, _ -> },
    val onSaveKey: (String) -> Unit = {},
    val onUseSecurityKey: (String) -> Unit = {},
)

val LocalPgpNotes = compositionLocalOf { PgpNotes() }

/** The masked address each message came to, and switching it off or on from there. */
class MaskedNotes(
    val byMessage: Map<String, Masked> = emptyMap(),
    val onSwitch: (Masked, Boolean) -> Unit = { _, _ -> },
)

val LocalMaskedNotes = compositionLocalOf { MaskedNotes() }

/** "Sent to your masked address …": who gave this address away is no longer a mystery, and it's one tap to stop. */
@Composable
private fun MaskedNotice(messageId: String) {
    val notes = LocalMaskedNotes.current
    val address = notes.byMessage[messageId] ?: return
    val purpose = address.note?.let { " " + stringResource(R.string.masked_for, it) }.orEmpty()
    Notice(
        text = if (address.enabled) {
            stringResource(R.string.masked_to, address.email) + purpose
        } else {
            stringResource(R.string.masked_to_off, address.email) + purpose
        },
        tone = if (address.enabled) NoticeTone.Info else NoticeTone.Caution,
        actionLabel = stringResource(if (address.enabled) R.string.masked_turn_off else R.string.masked_turn_on),
        onAction = { notes.onSwitch(address, !address.enabled) },
        modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs),
    )
}

/** Above an encrypted message: whether it could be read and who signed it. Also offers to save a key it carries. */
@Composable
private fun PgpNotice(messageId: String) {
    val notes = LocalPgpNotes.current
    notes.opened[messageId]?.let { mail ->
        val saved = if (mail.certificateSaved) " " + stringResource(R.string.secure_certificate_saved) else ""
        val (text, tone) = when (mail.outcome) {
            OpenedMail.Outcome.READ -> {
                val opening =
                    stringResource(if (mail.encrypted) R.string.secure_encrypted else R.string.secure_signed_only)
                val tone = if (mail.signer.state in SuspectSignatures) NoticeTone.Warning else NoticeTone.Info
                "$opening ${signedText(mail.signer)}$saved" to tone
            }
            OpenedMail.Outcome.SIGNED_UNCHECKED -> stringResource(R.string.secure_signed_unchecked) + saved to NoticeTone.Info
            OpenedMail.Outcome.NO_KEY -> stringResource(R.string.pgp_no_key) to NoticeTone.Caution
            OpenedMail.Outcome.NOT_FOR_YOU -> stringResource(R.string.pgp_not_for_you) to NoticeTone.Caution
            OpenedMail.Outcome.BROKEN -> stringResource(R.string.pgp_broken) to NoticeTone.Warning
            OpenedMail.Outcome.NEEDS_SECURITY_KEY, OpenedMail.Outcome.SECURITY_KEY_CANCELLED ->
                stringResource(R.string.pgp_needs_security_key) to NoticeTone.Info
        }
        val needsKey = mail.outcome == OpenedMail.Outcome.NEEDS_SECURITY_KEY || mail.outcome == OpenedMail.Outcome.SECURITY_KEY_CANCELLED
        Notice(
            text = text,
            tone = tone,
            actionLabel = if (needsKey) stringResource(R.string.pgp_use_security_key) else null,
            onAction = { notes.onUseSecurityKey(messageId) },
        )
    }
    if (messageId in notes.offersKey) {
        Notice(
            text = stringResource(R.string.pgp_key_offered),
            tone = NoticeTone.Info,
            actionLabel = stringResource(R.string.pgp_key_save),
            onAction = { notes.onSaveKey(messageId) },
        )
    }
}

/** Whether Reply all would reach anyone Reply doesn't: several people, or one address that isn't yours (a mailing list). */
internal fun hasOthers(message: MessageSummary, own: Set<String>): Boolean {
    val people = (EmailAddress.parseList(message.to) + EmailAddress.parseList(message.cc)).map { it.address.lowercase() }
    return people.size > 1 || (own.isNotEmpty() && message.from.address.lowercase() !in own && people.any { it !in own })
}

private val SuspectSignatures = setOf(Signer.State.BAD, Signer.State.OTHER_KEY)

@Composable
private fun signedText(signer: Signer): String = when (signer.state) {
    Signer.State.GOOD -> stringResource(R.string.secure_signed_by, signer.name.orEmpty())
    Signer.State.UNKNOWN -> stringResource(R.string.secure_signed_unknown)
    Signer.State.UNVOUCHED -> stringResource(R.string.secure_signed_unvouched, signer.name.orEmpty())
    Signer.State.OTHER_KEY -> stringResource(R.string.secure_signed_other_key, signer.name.orEmpty())
    Signer.State.BAD -> stringResource(R.string.secure_signed_bad)
    Signer.State.NONE -> stringResource(R.string.secure_unsigned)
}

/** Files that were inside an encrypted message. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PgpFiles(messageId: String) {
    val notes = LocalPgpNotes.current
    val files = notes.opened[messageId]?.files.orEmpty()
    if (files.isEmpty()) return
    val context = LocalContext.current
    FlowRow(
        Modifier.padding(horizontal = Space.l, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        files.forEach { f ->
            AttachmentTile(
                name = f.name,
                detail = Formatter.formatShortFileSize(context, f.bytes.size.toLong()),
                onClick = { notes.onOpenFile(messageId, f) },
            )
        }
    }
}
