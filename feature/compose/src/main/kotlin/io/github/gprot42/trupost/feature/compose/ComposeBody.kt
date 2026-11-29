package io.github.gprot42.trupost.feature.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.html.ComposeHtml
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.ui.material3.RichTextEditor
import com.mohamedrejeb.richeditor.ui.material3.RichTextEditorDefaults

/**
 * The message text, with formatting. The editor leads and the ViewModel follows: [onBody] gets the plain text and
 * the HTML after each real change, never for merely loading the draft, so an untouched message still counts as
 * untouched when the screen closes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BodyEditor(
    rich: RichTextState,
    state: ComposeUiState,
    onBody: (String, String?) -> Unit,
    focus: FocusRequester,
    onFocus: (Boolean) -> Unit,
) {
    val currentOnBody by rememberUpdatedState(onBody)
    var shown by remember { mutableStateOf<String?>(null) }
    // The body changes from outside when the draft opens and when AI text is accepted (bodyRevision). Syncing back
    // on every change instead would race with typing and jump the cursor.
    LaunchedEffect(state.bodyRevision) {
        rich.config.linkColor = Color(LinkBlue)
        rich.setHtml(state.bodyHtml?.let(ComposeHtml::forEditor) ?: ComposeHtml.fromPlain(state.body))
        rich.selection = TextRange(state.bodyCursor.coerceIn(0, rich.annotatedString.length))
        shown = rich.toHtml()
    }
    LaunchedEffect(rich) {
        snapshotFlow { rich.annotatedString }.collect {
            val html = rich.toHtml()
            if (shown != null && html != shown) {
                shown = html
                currentOnBody(rich.toText(), html)
            }
        }
    }
    RichTextEditor(
        state = rich,
        placeholder = { Text(stringResource(R.string.compose_body_hint)) },
        textStyle = MaterialTheme.typography.bodyLarge,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        colors = RichTextEditorDefaults.richTextEditorColors(
            containerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 280.dp)
            .padding(horizontal = Space.xs)
            .focusRequester(focus)
            .onFocusChanged { onFocus(it.isFocused) },
    )
}

/** Bold, italic, underline, lists and links for the message text. Sits just above the keyboard. */
@Composable
internal fun FormatBar(rich: RichTextState, onPicture: () -> Unit) {
    var linking by remember { mutableStateOf(false) }
    val style = rich.currentSpanStyle
    Column(Modifier.fillMaxWidth().background(MailTheme.colors.paper)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.s, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FormatButton("B", stringResource(R.string.compose_format_bold), style.fontWeight == FontWeight.Bold, TextStyle(fontWeight = FontWeight.Bold)) {
                rich.toggleSpanStyle(SpanStyle(fontWeight = FontWeight.Bold))
            }
            FormatButton("I", stringResource(R.string.compose_format_italic), style.fontStyle == FontStyle.Italic, TextStyle(fontStyle = FontStyle.Italic)) {
                rich.toggleSpanStyle(SpanStyle(fontStyle = FontStyle.Italic))
            }
            val underlined = style.textDecoration?.contains(TextDecoration.Underline) == true
            FormatButton("U", stringResource(R.string.compose_format_underline), underlined, TextStyle(textDecoration = TextDecoration.Underline)) {
                rich.toggleSpanStyle(SpanStyle(textDecoration = TextDecoration.Underline))
            }
            FormatButton("•", stringResource(R.string.compose_format_bullets), rich.isUnorderedList) { rich.toggleUnorderedList() }
            FormatButton("1.", stringResource(R.string.compose_format_numbers), rich.isOrderedList) { rich.toggleOrderedList() }
            FormatButton(stringResource(R.string.compose_format_link), stringResource(R.string.compose_format_link_add), rich.isLink) {
                if (rich.isLink) rich.removeLink() else linking = true
            }
            IconButton(onClick = onPicture) { Icon(MailIcons.Picture, stringResource(R.string.compose_insert_picture)) }
        }
    }
    if (linking) {
        LinkDialog(
            needsText = rich.selection.collapsed,
            onAdd = { text, url ->
                if (rich.selection.collapsed) rich.addLink(text.ifBlank { url }, url) else rich.addLinkToSelection(url)
                linking = false
            },
            onDismiss = { linking = false },
        )
    }
}

@Composable
private fun FormatButton(glyph: String, label: String, on: Boolean, glyphStyle: TextStyle = TextStyle(), onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            // Spoken as its name ("Bold, selected"), not as the letter.
            .semantics {
                contentDescription = label
                selected = on
            }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glyph,
            style = MaterialTheme.typography.titleMedium.merge(glyphStyle),
            color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

@Composable
private fun LinkDialog(needsText: Boolean, onAdd: (text: String, url: String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    val address = ComposeLinks.normalise(url)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.compose_format_link_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                if (needsText) {
                    OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.compose_format_link_text)) }, singleLine = true)
                }
                OutlinedTextField(
                    url,
                    { url = it },
                    label = { Text(stringResource(R.string.compose_format_link_address)) },
                    placeholder = { Text("example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { address?.let { onAdd(text.trim(), it) } }, enabled = address != null) {
                Text(stringResource(R.string.compose_format_link_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.compose_cancel)) } },
    )
}

/** Web and mail addresses only: a link in a message must never be `javascript:` or a file path. */
internal object ComposeLinks {
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

    fun normalise(input: String): String? {
        val url = input.trim()
        return when {
            url.isEmpty() || url.any(Char::isWhitespace) -> null
            url.startsWith("https://", true) || url.startsWith("http://", true) || url.startsWith("mailto:", true) -> url
            SCHEME.containsMatchIn(url) -> null
            '.' in url -> "https://$url"
            else -> null
        }
    }
}

private const val LinkBlue = 0xFF1A5FB4
