package io.github.gprot42.trupost.feature.search

import io.github.gprot42.trupost.core.designsystem.component.SettingsButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.data.SearchRepository
import io.github.gprot42.trupost.core.designsystem.component.EmptyState
import io.github.gprot42.trupost.core.designsystem.component.ListDivider
import io.github.gprot42.trupost.core.designsystem.component.MessageRow
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.rememberShortDate
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import io.github.gprot42.trupost.core.model.ThreadId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SearchUiState(
    val query: String = "",
    val results: List<MessageSummary> = emptyList(),
    val searchingServers: Boolean = false,
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repo: SearchRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    /** Optional starting query, e.g. a person's address from the People screen. */
    private val query = MutableStateFlow(savedStateHandle.get<String>(ARG_QUERY).orEmpty())
    private val localIds = MutableStateFlow<List<MessageId>>(emptyList())
    private val remoteIds = MutableStateFlow<List<MessageId>>(emptyList())
    private val searching = MutableStateFlow(false)
    private var remoteJob: Job? = null

    val state: StateFlow<SearchUiState> = combine(
        query,
        combine(localIds, remoteIds) { l, r -> (l + r).distinct() }.flatMapLatest { repo.observe(it) },
        searching,
    ) { q, results, busy -> SearchUiState(q, if (q.isBlank()) emptyList() else results, busy) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    init {
        // Local results as you type; server search once typing pauses.
        viewModelScope.launch {
            query.debounce(150).distinctUntilChanged().collect { q -> localIds.value = repo.local(q) }
        }
        viewModelScope.launch {
            query.debounce(700).distinctUntilChanged().collect { q -> searchServers(q) }
        }
    }

    fun onQuery(q: String) {
        query.value = q
        if (q.isBlank()) {
            remoteJob?.cancel()
            remoteIds.value = emptyList()
            searching.value = false
        }
    }

    fun submit() = searchServers(query.value)

    companion object {
        const val ARG_QUERY = "q"
    }

    private fun searchServers(q: String) {
        remoteJob?.cancel()
        if (q.trim().length < 2) return
        remoteJob = viewModelScope.launch {
            searching.value = true
            try {
                remoteIds.value = repo.remote(q.trim())
                localIds.value = repo.local(q) // server hits are now stored locally too
            } finally {
                searching.value = false
            }
        }
    }
}

@Composable
fun SearchRoute(
    onBack: () -> Unit,
    onOpenThread: (ThreadId) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Scaffold(containerColor = MailTheme.colors.paper) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.search_back)) }
                TextField(
                    value = state.query,
                    onValueChange = viewModel::onQuery,
                    placeholder = { Text(stringResource(R.string.search_hint)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { viewModel.submit() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f).focusRequester(focus),
                )
                SettingsButton(onOpenSettings)
            }
            if (state.searchingServers) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.search_servers),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.xs),
                )
            }
            when {
                state.query.isBlank() -> EmptyState(MailIcons.Search, stringResource(R.string.search_empty_title), stringResource(R.string.search_empty_body))
                state.results.isEmpty() && !state.searchingServers ->
                    EmptyState(MailIcons.Search, stringResource(R.string.search_none_title), stringResource(R.string.search_none_body, state.query))
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(state.results, key = { it.id.value }) { m ->
                        MessageRow(
                            sender = m.from.displayName,
                            subject = m.subject.ifBlank { stringResource(R.string.search_no_subject) },
                            snippet = m.snippet,
                            date = rememberShortDate(m.receivedAt),
                            unread = !m.isRead,
                            starred = m.isStarred,
                            hasAttachments = m.hasAttachments,
                            onClick = { onOpenThread(m.threadId) },
                        )
                        ListDivider()
                    }
                }
            }
        }
    }
}
