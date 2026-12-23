package io.github.gprot42.trupost.feature.thread

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.data.MailRepository
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.MessageId
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A message exactly as the mail server stores it: every header, then the body as it was sent. */
sealed interface Original {
    data object Loading : Original

    /** Offline, gone from the server, or an account type that can't hand it over. */
    data object Unavailable : Original

    /** [bytes] is the whole message, for saving; [pieces] is the part shown, in runs of lines; [cut] when that isn't all of it. */
    class Ready(val bytes: ByteArray, val pieces: List<String>, val cut: Boolean) : Original
}

/** Turning the stored message into text to show, and naming the file it is saved to. */
object OriginalText {
    /** Enough for every header and a long body; a message with large attachments is megabytes of base64 nobody reads. */
    const val MAX_SHOWN = 200_000
    private const val PIECE_LINES = 40
    private const val NAME_LENGTH = 60

    fun ready(bytes: ByteArray): Original.Ready {
        val shown = String(bytes, 0, minOf(bytes.size, MAX_SHOWN), Charsets.UTF_8).replace("\r\n", "\n")
        val pieces = shown.lines().chunked(PIECE_LINES).map { it.joinToString("\n") }
        return Original.Ready(bytes, pieces, cut = bytes.size > MAX_SHOWN)
    }

    /** "Re: Dinner on Friday?" becomes "Re Dinner on Friday.eml": nothing a file system would refuse. */
    fun fileName(subject: String): String {
        val safe = subject.map { if (it.isLetterOrDigit() || it in " -_") it else ' ' }.joinToString("")
            .replace(Regex(" +"), " ").trim().take(NAME_LENGTH).trim()
        return safe.ifEmpty { "message" } + ".eml"
    }
}

@HiltViewModel
class OriginalViewModel @Inject constructor(
    private val mail: MailRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val current = MutableStateFlow<Original>(Original.Loading)
    val state = current.asStateFlow()
    private var loading: Job? = null

    /** Fetched from the server each time and only held in memory, so nothing extra is stored on the phone. */
    fun load(id: MessageId) {
        loading?.cancel()
        current.value = Original.Loading
        loading = viewModelScope.launch {
            val raw = runCatching { mail.rawMessage(id) }.getOrNull()
            // Already looking at another message: this one's result must not replace it.
            ensureActive()
            current.value = if (raw == null) Original.Unavailable else withContext(Dispatchers.Default) { OriginalText.ready(raw) }
        }
    }

    fun clear() {
        loading?.cancel()
        current.value = Original.Loading
    }

    /** Writes the whole message to the file the user picked, as an .eml other mail programs open. */
    fun save(uri: Uri, onDone: (Boolean) -> Unit) {
        val bytes = (current.value as? Original.Ready)?.bytes ?: return
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null }.getOrDefault(false)
            }
            onDone(saved)
        }
    }
}

/** "Show original": the newest message first, with arrows to the others when the conversation has several. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OriginalMessageDialog(messages: List<MessageDetail>, onDismiss: () -> Unit, viewModel: OriginalViewModel = hiltViewModel()) {
    if (messages.isEmpty()) return
    var index by remember { mutableIntStateOf(messages.lastIndex) }
    val message = messages[index.coerceIn(messages.indices)]
    LaunchedEffect(message.summary.id) { viewModel.load(message.summary.id) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("message/rfc822")) { uri ->
        if (uri != null) {
            viewModel.save(uri) { ok ->
                Toast.makeText(context, if (ok) R.string.original_saved else R.string.original_save_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val close = { viewModel.clear(); onDismiss() }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column {
            OriginalHeader(index, messages.size, onMove = { index = it }, onClose = close)
            Box(Modifier.weight(1f, fill = false).fillMaxWidth()) { OriginalBody(state) }
            (state as? Original.Ready)?.let { ready ->
                OriginalButtons(
                    onCopy = { copy(context, ready.pieces.joinToString("\n")) },
                    onSave = { save.launch(OriginalText.fileName(message.summary.subject)) },
                )
            }
        }
    }
}

@Composable
private fun OriginalHeader(index: Int, count: Int, onMove: (Int) -> Unit, onClose: () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(MailIcons.Close, stringResource(R.string.original_close)) }
            Text(stringResource(R.string.original_title), style = MaterialTheme.typography.titleLarge)
        }
        if (count > 1) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = Space.s)) {
                IconButton(onClick = { onMove(index - 1) }, enabled = index > 0) {
                    Icon(MailIcons.ChevronRight, stringResource(R.string.original_older), Modifier.rotate(HalfTurn))
                }
                Text(
                    stringResource(R.string.original_position, index + 1, count),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = { onMove(index + 1) }, enabled = index < count - 1) {
                    Icon(MailIcons.ChevronRight, stringResource(R.string.original_newer))
                }
            }
        }
    }
}

@Composable
private fun OriginalBody(state: Original) {
    when (state) {
        Original.Loading -> CircularProgressIndicator(Modifier.padding(Space.xl))
        Original.Unavailable -> Text(
            stringResource(R.string.original_unavailable),
            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(Space.gutter),
        )
        is Original.Ready -> SelectionContainer {
            LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Space.gutter)) {
                items(state.pieces) { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                if (state.cut) {
                    item {
                        Text(
                            stringResource(R.string.original_cut),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = Space.m),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OriginalButtons(onCopy: () -> Unit, onSave: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(Space.m), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        OutlinedButton(onClick = onCopy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.original_copy)) }
        OutlinedButton(onClick = onSave, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.original_save)) }
    }
}

/** Android 13 and later show their own "copied" note; earlier versions say nothing, so we do. */
private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("message", text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, R.string.original_copied, Toast.LENGTH_SHORT).show()
}

private const val HalfTurn = 180f
