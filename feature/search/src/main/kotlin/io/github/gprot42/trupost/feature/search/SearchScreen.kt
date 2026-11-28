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
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import io.github.gprot42.trupost.core.model.SearchFilters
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
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

/** How far back a search looks. */
enum class SearchPeriod(val days: Long?) { ANY(null), WEEK(7), MONTH(30), YEAR(365) }

data class SearchUiState(
    val query: String = "",
    val results: List<MessageSummary> = emptyList(),
    val searchingServers: Boolean = false,
    val filters: SearchFilters = SearchFilters(),
    val period: SearchPeriod = SearchPeriod.ANY,
    val accounts: List<Account> = emptyList(),
) {
    /** Nothing has been asked yet: no words and no filters. */
    val isBlank: Boolean get() = query.isBlank() && filters.isEmpty
}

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
    private val filters = MutableStateFlow(SearchFilters())
    private val period = MutableStateFlow(SearchPeriod.ANY)
    private var remoteJob: Job? = null

    /** The words and the filters together: what is being asked. */
    private val asked = combine(query, filters) { q, f -> q to f }

    val state: StateFlow<SearchUiState> = combine(
        asked,
        combine(localIds, remoteIds) { l, r -> (l + r).distinct() }.flatMapLatest { repo.observe(it) },
        searching,
        period,
        repo.accounts,
    ) { (q, f), results, busy, period, accounts ->
        SearchUiState(q, if (q.isBlank() && f.isEmpty) emptyList() else results, busy, f, period, accounts)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    init {
        // Local results as you type; server search once typing pauses.
        viewModelScope.launch {
            asked.debounce(150).distinctUntilChanged().collect { (q, f) -> localIds.value = repo.local(q, f) }
        }
        viewModelScope.launch {
            asked.debounce(700).distinctUntilChanged().collect { (q, f) -> searchServers(q, f) }
        }
    }

    fun onQuery(q: String) {
        query.value = q
        if (q.isBlank() && filters.value.isEmpty) clearServerResults()
    }

    /** Changes the filters; the results on screen from the old ones no longer apply. */
    fun onFilters(change: SearchFilters.() -> SearchFilters) {
        filters.value = filters.value.change()
        clearServerResults()
    }

    fun onPeriod(choice: SearchPeriod) {
        period.value = choice
        onFilters { copy(since = choice.days?.let { Instant.now().minus(it, ChronoUnit.DAYS) }) }
    }

    fun submit() = searchServers(query.value, filters.value)

    private fun clearServerResults() {
        remoteJob?.cancel()
        remoteIds.value = emptyList()
        searching.value = false
    }

    companion object {
        const val ARG_QUERY = "q"
    }

    private fun searchServers(q: String, f: SearchFilters) {
        remoteJob?.cancel()
        // One letter is too vague to ask every server about, unless filters narrow it.
        if (q.trim().length < 2 && f.isEmpty) return
        remoteJob = viewModelScope.launch {
            searching.value = true
            try {
                remoteIds.value = repo.remote(q.trim(), f)
                localIds.value = repo.local(q, f) // server hits are now stored locally too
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
            SearchFilterRow(state, viewModel::onFilters, viewModel::onPeriod)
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
                state.isBlank -> EmptyState(MailIcons.Search, stringResource(R.string.search_empty_title), stringResource(R.string.search_empty_body))
                state.results.isEmpty() && !state.searchingServers -> {
                    val none = if (state.query.isBlank()) {
                        stringResource(R.string.search_none_filters)
                    } else {
                        stringResource(R.string.search_none_body, state.query)
                    }
                    EmptyState(MailIcons.Search, stringResource(R.string.search_none_title), none)
                }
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
