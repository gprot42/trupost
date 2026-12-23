package io.github.gprot42.trupost.feature.compose

import io.github.gprot42.trupost.core.designsystem.component.readableWidth
import androidx.compose.runtime.saveable.rememberSaveable
import com.mohamedrejeb.richeditor.model.rememberRichTextState
import io.github.gprot42.trupost.core.ai.DraftText
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import io.github.gprot42.trupost.core.data.Contact
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.gprot42.trupost.core.designsystem.component.SettingsButton
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.github.gprot42.trupost.core.html.InlinePictures
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gprot42.trupost.core.data.currentTimePresets
import io.github.gprot42.trupost.core.designsystem.component.AttachmentTile
import io.github.gprot42.trupost.core.designsystem.component.TimeChoiceSheet
import io.github.gprot42.trupost.core.designsystem.component.TimeOption
import io.github.gprot42.trupost.core.designsystem.component.timeCancelLabel
import io.github.gprot42.trupost.core.designsystem.component.timeOkLabel
import io.github.gprot42.trupost.core.designsystem.component.timePickLabel
import io.github.gprot42.trupost.core.designsystem.component.timePresetLabel
import io.github.gprot42.trupost.core.designsystem.component.ListDivider
import io.github.gprot42.trupost.core.designsystem.component.Notice
import io.github.gprot42.trupost.core.designsystem.component.NoticeTone
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.DraftAttachment

@Composable
fun ComposeRoute(
    onClosed: () -> Unit,
    onSent: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    viewModel: ComposeViewModel = hiltViewModel(),
    aiViewModel: ComposeAiViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val ai by aiViewModel.state.collectAsStateWithLifecycle()
    var aiOpen by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.addAttachments(uris)
    }
    LaunchedEffect(Unit) {
        viewModel.events.collect {
            when (it) {
                ComposeEvent.Closed -> onClosed()
                ComposeEvent.Sent -> onSent()
            }
        }
    }
    BackHandler(onBack = viewModel::close)
    ComposeScreen(
        state = state,
        onOpenSettings = onOpenSettings,
        actions = ComposeActions(
            onClose = viewModel::close,
            onSend = viewModel::send,
            onSchedule = viewModel::schedule,
            onAttach = { pick.launch(arrayOf("*/*")) },
            onTo = viewModel::onTo,
            onCc = viewModel::onCc,
            onBcc = viewModel::onBcc,
            onPickSuggestion = viewModel::pickSuggestion,
            onAi = if (ai.provider != null) ({ aiOpen = true }) else null,
            onSubject = viewModel::onSubject,
            onBody = viewModel::onBody,
            onFrom = viewModel::onFrom,
            onShowCcBcc = viewModel::showCcBcc,
            onRemoveAttachment = viewModel::removeAttachment,
            onInsertPicture = viewModel::insertPicture,
            onFollowUp = viewModel::setFollowUp,
            onDiscard = viewModel::discard,
            onEncrypt = viewModel::onEncrypt,
            onDismissError = viewModel::dismissError,
        ),
    )
    if (aiOpen) {
        val sender = state.accounts.firstOrNull { it.id == state.from }?.displayName
        ComposeAiSheet(
            state = ai,
            hasOwnText = DraftText.own(state.body).isNotBlank(),
            onAsk = { aiViewModel.ask(it, state.body, state.fromAlias?.name ?: sender) },
            onConsent = aiViewModel::consent,
            onUse = { text ->
                viewModel.replaceWriting(text)
                aiViewModel.reset()
                aiOpen = false
            },
            onDismiss = {
                aiViewModel.reset()
                aiOpen = false
            },
        )
    }
}

data class ComposeActions(
    val onClose: () -> Unit = {},
    val onSend: () -> Unit = {},
    val onSchedule: (Long) -> Unit = {},
    val onAttach: () -> Unit = {},
    val onTo: (String) -> Unit = {},
    val onCc: (String) -> Unit = {},
    val onBcc: (String) -> Unit = {},
    val onPickSuggestion: (Contact) -> Unit = {},
    /** Null until an AI provider is set up in Settings; the entry is hidden then. */
    val onAi: (() -> Unit)? = null,
    val onSubject: (String) -> Unit = {},
    val onBody: (String, String?) -> Unit = { _, _ -> },
    val onFrom: (AccountId, EmailAddress?) -> Unit = { _, _ -> },
    val onShowCcBcc: () -> Unit = {},
    val onRemoveAttachment: (DraftAttachment) -> Unit = {},
    /** A chosen picture, and what to do with its marker once it is saved (put it at the cursor). */
    val onInsertPicture: (android.net.Uri, (String) -> Unit) -> Unit = { _, _ -> },
    /** "Remind me if nobody replies by" this time; null takes it off. */
    val onFollowUp: (Long?) -> Unit = {},
    val onDiscard: () -> Unit = {},
    val onEncrypt: (Boolean) -> Unit = {},
    val onDismissError: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
/** @param autoFocus false in screenshot tests, where a blinking cursor makes renders non-deterministic. */
fun ComposeScreen(state: ComposeUiState, actions: ComposeActions, autoFocus: Boolean = true, onOpenSettings: (() -> Unit)? = null) {
    var scheduling by remember { mutableStateOf(false) }
    if (scheduling) {
        TimeChoiceSheet(
            title = stringResource(R.string.compose_send_later),
            options = currentTimePresets().map { (key, at) -> TimeOption(timePresetLabel(key), at) },
            customLabel = timePickLabel(),
            confirmLabel = timeOkLabel(),
            cancelLabel = timeCancelLabel(),
            onPick = { at -> scheduling = false; actions.onSchedule(at) },
            onDismiss = { scheduling = false },
        )
    }
    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(state.mode.titleRes()), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = actions.onClose) { Icon(MailIcons.Close, stringResource(R.string.compose_close)) }
                },
                actions = {
                    // On a phone, five icons would squeeze the title to "New me…": Attach and Send stay in view, the
                    // rest go behind More. Wider screens show them all.
                    if (LocalConfiguration.current.screenWidthDp >= WideToolbarDp) {
                        SettingsButton(onOpenSettings)
                        IconButton(onClick = actions.onDiscard, enabled = !state.loading) {
                            Icon(MailIcons.Trash, stringResource(R.string.compose_discard))
                        }
                        IconButton(onClick = actions.onAttach, enabled = !state.loading) {
                            Icon(MailIcons.Paperclip, stringResource(R.string.compose_attach))
                        }
                        IconButton(onClick = { scheduling = true }, enabled = !state.loading && !state.sending) {
                            Icon(MailIcons.Clock, stringResource(R.string.compose_send_later))
                        }
                    } else {
                        IconButton(onClick = actions.onAttach, enabled = !state.loading) {
                            Icon(MailIcons.Paperclip, stringResource(R.string.compose_attach))
                        }
                        ComposeMoreMenu(
                            enabled = !state.loading,
                            canSchedule = !state.sending,
                            onSendLater = { scheduling = true },
                            onDiscard = actions.onDiscard,
                            onOpenSettings = onOpenSettings,
                        )
                    }
                    FilledIconButton(
                        onClick = actions.onSend,
                        enabled = !state.loading && !state.sending,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary),
                        modifier = Modifier.padding(end = Space.s).size(48.dp),
                    ) {
                        Icon(MailIcons.Send, stringResource(R.string.compose_send))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        if (state.loading) {
            Box(Modifier.fillMaxSize().padding(padding)) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
            return@Scaffold
        }
        // Put the cursor where the user will type first: To for a new message, the body for a reply.
        val toFocus = remember { FocusRequester() }
        val bodyFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            if (!autoFocus) return@LaunchedEffect
            if (state.to.isBlank()) toFocus.requestFocus() else bodyFocus.requestFocus()
        }
        val rich = rememberRichTextState()
        var bodyFocused by remember { mutableStateOf(false) }
        // Android's photo picker: no permission needed, and only the chosen picture is shared with the app.
        val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) actions.onInsertPicture(uri) { marker -> rich.addTextAfterSelection(" $marker ") }
        }
        // The format bar stays put above the keyboard while the message scrolls behind it.
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).readableWidth()) {
                Headers(state, actions, toFocus)
                if (state.followUpsOffered) FollowUpRow(state.followUpAt, actions.onFollowUp)
                AttachedFiles(state.attachments.filterNot { it.isInlinePicture }, actions.onRemoveAttachment)

                AiEntry(actions.onAi)
                BodyEditor(rich, state, actions.onBody, bodyFocus) { bodyFocused = it }
                InlinePictureStrip(state.attachments.filter { it.isInlinePicture }) { picture ->
                    // Its marker goes too, so no "[Picture N]" is left in the text.
                    picture.contentId?.let(InlinePictures::markerFor)?.let { marker ->
                        val html = rich.toHtml()
                        if (marker in html) rich.setHtml(html.replace(" $marker ", " ").replace(marker, ""))
                    }
                    actions.onRemoveAttachment(picture)
                }
            }
            if (bodyFocused) {
                FormatBar(rich) { pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            }
        }
    }
}

/** The files attached (not the pictures in the text), each with a button to take it off. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttachedFiles(files: List<DraftAttachment>, onRemove: (DraftAttachment) -> Unit) {
    if (files.isEmpty()) return
    val context = LocalContext.current
    FlowRow(
        Modifier.padding(horizontal = Space.l, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        files.forEach { a ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                AttachmentTile(a.filename, Formatter.formatShortFileSize(context, a.sizeBytes), onClick = {})
                IconButton(onClick = { onRemove(a) }) {
                    Icon(MailIcons.Close, stringResource(R.string.compose_remove_attachment, a.filename), Modifier.size(18.dp))
                }
            }
        }
    }
}

/** Any error, then From, To, Cc/Bcc and Subject. */
/** Offered when the sending account has an OpenPGP key: send this message so only its recipients can read it. */
@Composable
private fun EncryptRow(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = onChange).padding(horizontal = Space.gutter, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.compose_encrypt), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                stringResource(if (on) R.string.compose_encrypt_on else R.string.compose_encrypt_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = on, onCheckedChange = null)
    }
    ListDivider()
}

@Composable
private fun Headers(state: ComposeUiState, actions: ComposeActions, toFocus: FocusRequester) {
    state.error?.let { error ->
        Notice(
            text = errorText(error),
            tone = NoticeTone.Warning,
            actionLabel = stringResource(R.string.compose_ok),
            onAction = actions.onDismissError,
        )
    }
    if (state.accounts.size > 1 || state.accounts.any { it.aliases.isNotEmpty() }) {
        FromRow(state, actions.onFrom)
        ListDivider()
    }
    if (state.canEncrypt) EncryptRow(state.encrypt, actions.onEncrypt)
    RecipientInput(
        label = stringResource(R.string.compose_to),
        value = state.to,
        onValueChange = actions.onTo,
        focusRequester = toFocus,
        trailing = if (!state.showCcBcc) {
            { TextButton(onClick = actions.onShowCcBcc) { Text(stringResource(R.string.compose_cc_bcc)) } }
        } else {
            null
        },
    )
    Suggestions(state, RecipientField.TO, actions.onPickSuggestion)
    ListDivider()
    if (state.showCcBcc) {
        RecipientInput(stringResource(R.string.compose_cc), state.cc, actions.onCc)
        Suggestions(state, RecipientField.CC, actions.onPickSuggestion)
        ListDivider()
        RecipientInput(stringResource(R.string.compose_bcc), state.bcc, actions.onBcc)
        Suggestions(state, RecipientField.BCC, actions.onPickSuggestion)
        ListDivider()
    }
    Field(stringResource(R.string.compose_subject), state.subject, actions.onSubject, KeyboardType.Text, capitalize = true)
    ListDivider()
}

/** "Write with AI", shown once a provider is set up in Settings. */
@Composable
private fun AiEntry(onAi: (() -> Unit)?) {
    if (onAi == null) return
    TextButton(onClick = onAi, modifier = Modifier.padding(horizontal = Space.s)) {
        Icon(MailIcons.Sparkle, null, Modifier.padding(end = Space.s))
        Text(stringResource(R.string.compose_ai))
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    capitalize: Boolean = false,
    focusRequester: FocusRequester? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // Grows with large font sizes; screen readers get the label from the field itself instead.
            modifier = Modifier.widthIn(min = 64.dp).padding(end = Space.s).clearAndSetSemantics { },
        )
        TextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                imeAction = ImeAction.Next,
                capitalization = if (capitalize) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
            ),
            colors = transparentFieldColors(),
            modifier = Modifier.weight(1f).semantics { contentDescription = label }
                .let { m -> focusRequester?.let { m.focusRequester(it) } ?: m },
        )
        trailing?.invoke()
    }
}

/**
 * An address line. Keeps its own text and cursor; when the text is replaced from outside (a suggestion was picked)
 * the cursor moves to the end, ready for the next address.
 */
@Composable
private fun RecipientInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    focusRequester: FocusRequester? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    // Not focused (a loaded draft or reply): show the start of the line. Focused (a suggestion was just picked):
    // cursor at the end, ready for the next address.
    var focused by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    if (field.text != value) field = TextFieldValue(value, if (focused) TextRange(value.length) else TextRange.Zero)
    Row(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 64.dp).padding(end = Space.s).clearAndSetSemantics { },
        )
        TextField(
            value = field,
            onValueChange = {
                field = it
                if (it.text != value) onValueChange(it.text)
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            colors = transparentFieldColors(),
            modifier = Modifier.weight(1f).semantics { contentDescription = label }
                .onFocusChanged { focused = it.isFocused }
                .let { m -> focusRequester?.let { m.focusRequester(it) } ?: m },
        )
        trailing?.invoke()
    }
}

/** People matching the name being typed, from mail on this phone. */
@Composable
private fun Suggestions(state: ComposeUiState, field: RecipientField, onPick: (Contact) -> Unit) {
    if (state.suggestFor != field) return
    Column(Modifier.fillMaxWidth().padding(start = Space.gutter + 64.dp, end = Space.s, bottom = Space.xs)) {
        state.suggestions.forEach { c ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .clickable(onClickLabel = stringResource(R.string.compose_add_recipient)) { onPick(c) }
                    .padding(horizontal = Space.s, vertical = Space.xs),
            ) {
                Text(c.name ?: c.address, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (c.name != null) {
                    Text(
                        c.address,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun FromRow(state: ComposeUiState, onFrom: (AccountId, EmailAddress?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = state.fromAlias?.address ?: state.accounts.firstOrNull { it.id == state.from }?.email
    Row(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.compose_from),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(64.dp),
        )
        Box(Modifier.weight(1f)) {
            TextButton(onClick = { open = true }) { Text(current.orEmpty(), style = MaterialTheme.typography.bodyLarge) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                // Each account, then the other addresses it can send from.
                state.accounts.forEach { account ->
                    DropdownMenuItem(text = { Text(account.email) }, onClick = { onFrom(account.id, null); open = false })
                    account.aliases.forEach { alias ->
                        DropdownMenuItem(
                            text = { Text(alias.name?.let { "$it <${alias.address}>" } ?: alias.address) },
                            onClick = { onFrom(account.id, alias); open = false },
                            modifier = Modifier.padding(start = Space.m),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun transparentFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
    disabledContainerColor = Color.Transparent,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
)

@Composable
private fun errorText(error: ComposeError): String = when (error) {
    ComposeError.NoRecipients -> stringResource(R.string.compose_error_no_recipients)
    is ComposeError.InvalidAddresses -> stringResource(R.string.compose_error_invalid, error.addresses.joinToString(", "))
    ComposeError.AttachFailed -> stringResource(R.string.compose_error_attach)
    ComposeError.EncryptedBcc -> stringResource(R.string.compose_error_encrypted_bcc)
    ComposeError.ReplyNotEncrypted -> stringResource(R.string.compose_error_reply_not_encrypted)
    ComposeError.LoadFailed -> stringResource(R.string.compose_error_load)
    is ComposeError.NoKeys -> stringResource(R.string.compose_error_no_keys, error.addresses.joinToString(", "))
}

private fun ComposeMode.titleRes() = when (this) {
    ComposeMode.NEW, ComposeMode.DRAFT -> R.string.compose_title_new
    ComposeMode.REPLY -> R.string.compose_title_reply
    ComposeMode.REPLY_ALL -> R.string.compose_title_reply_all
    ComposeMode.FORWARD -> R.string.compose_title_forward
}

/** From this width on, the compose toolbar has room for every action. */
private const val WideToolbarDp = 600

/** Send later, Discard and Settings, behind one button on narrow screens. */
@Composable
private fun ComposeMoreMenu(
    enabled: Boolean,
    canSchedule: Boolean,
    onSendLater: () -> Unit,
    onDiscard: () -> Unit,
    onOpenSettings: (() -> Unit)?,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled) { Icon(MailIcons.More, stringResource(R.string.compose_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.compose_send_later)) },
                leadingIcon = { Icon(MailIcons.Clock, null) },
                enabled = canSchedule,
                onClick = { open = false; onSendLater() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.compose_discard)) },
                leadingIcon = { Icon(MailIcons.Trash, null) },
                onClick = { open = false; onDiscard() },
            )
            if (onOpenSettings != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(io.github.gprot42.trupost.core.designsystem.R.string.settings_open)) },
                    leadingIcon = { Icon(MailIcons.Settings, null) },
                    onClick = { open = false; onOpenSettings() },
                )
            }
        }
    }
}
