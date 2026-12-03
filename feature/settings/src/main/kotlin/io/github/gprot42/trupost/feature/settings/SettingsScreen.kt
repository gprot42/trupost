package io.github.gprot42.trupost.feature.settings

import io.github.gprot42.trupost.core.designsystem.component.readableWidth
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.data.AccountRepository
import io.github.gprot42.trupost.core.data.AfterThreadAction
import io.github.gprot42.trupost.core.data.AppInfo
import io.github.gprot42.trupost.core.data.DemoMailbox
import java.util.Optional
import io.github.gprot42.trupost.core.data.AttachmentDownload
import io.github.gprot42.trupost.core.data.ListDensity
import io.github.gprot42.trupost.core.data.MailRules
import io.github.gprot42.trupost.core.data.MailSettings
import io.github.gprot42.trupost.core.data.NotifyMode
import io.github.gprot42.trupost.core.data.RemoteImages
import io.github.gprot42.trupost.core.data.SenderPrefs
import io.github.gprot42.trupost.core.data.MessageButton
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.data.SmartReplySource
import io.github.gprot42.trupost.core.data.SwipeAction
import io.github.gprot42.trupost.core.data.SyncSettings
import io.github.gprot42.trupost.core.data.ThemeMode
import io.github.gprot42.trupost.core.data.SyncScheduler
import io.github.gprot42.trupost.core.data.FollowUps
import io.github.gprot42.trupost.core.data.AssistantRepository
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.gprot42.trupost.core.data.StorageUsage
import io.github.gprot42.trupost.core.data.StorageRepository
import io.github.gprot42.trupost.core.designsystem.component.InitialBadge
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val settings: MailSettings = MailSettings(),
    val accounts: List<Account> = emptyList(),
    val blocked: List<SenderPrefs> = emptyList(),
    val vips: List<SenderPrefs> = emptyList(),
    /** Space the app uses on the phone; null until measured. */
    val storage: StorageUsage? = null,
) {
    /** The account new mail is written from: the chosen one if it still exists, else the first. */
    val defaultAccount: Account? get() = accounts.firstOrNull { it.id.value == settings.defaultAccountId } ?: accounts.firstOrNull()
}

// One one-line setter per setting, and one source per kind of setting; grouping them would only hide that.
@Suppress("TooManyFunctions", "LongParameterList")
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    accounts: AccountRepository,
    private val rules: MailRules,
    private val sync: SyncSettings,
    val appInfo: AppInfo,
    private val demo: Optional<DemoMailbox>,
    smartReplySource: Optional<SmartReplySource>,
    private val storage: StorageRepository,
    private val assistant: AssistantRepository,
    private val scheduler: SyncScheduler,
    private val followUps: FollowUps,
) : ViewModel() {
    /** Off: also drops the reminders still waiting. */
    fun setFollowUpReminders(on: Boolean) = viewModelScope.launch {
        repo.setFollowUpReminders(on)
        if (!on) followUps.cancelAll()
    }

    /** Suggested replies need Google's ML Kit, which the F-Droid build leaves out. */
    val smartRepliesAvailable: Boolean = smartReplySource.isPresent

    /** Off: also forgets what was found. On: a sync follows, which looks through the mail on the phone. */
    fun setTodayCards(on: Boolean) = viewModelScope.launch {
        repo.setTodayCards(on)
        if (on) scheduler.syncNow() else assistant.forgetEverything()
    }

    private val usage = MutableStateFlow<StorageUsage?>(null)

    /** Measures the space used. Called when the storage page opens and after anything is removed. */
    fun measureStorage() = viewModelScope.launch { usage.value = storage.usage() }

    fun freeUpSpace() = viewModelScope.launch {
        storage.removeDownloads()
        usage.value = storage.usage()
    }

    fun setAttachmentKeepDays(days: Int) = viewModelScope.launch {
        repo.setAttachmentKeepDays(days)
        if (days > 0) storage.removeDownloads(days)
        usage.value = storage.usage()
    }

    /** Debug builds only: a sample mailbox for testing, loaded from About. Never offered on first run. */
    val demoAvailable: Boolean get() = demo.isPresent

    fun loadDemo() = viewModelScope.launch { demo.orElse(null)?.load() }

    val state = combine(repo.settings, accounts.accounts, rules.observeBlocked(), rules.observeVips(), usage, ::SettingsUiState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun setNotifyMode(m: NotifyMode) = viewModelScope.launch { repo.setNotifyMode(m) }
    fun setQuiet(enabled: Boolean, start: Int, end: Int) = viewModelScope.launch { repo.setQuietHours(enabled, start, end) }
    fun setAppLock(on: Boolean) = viewModelScope.launch { repo.setAppLock(on) }
    fun setSmartReplies(on: Boolean) = viewModelScope.launch { repo.setSmartReplies(on) }
    fun setScreener(on: Boolean) = viewModelScope.launch { if (on) rules.enableScreener() else rules.disableScreener() }
    fun unblock(address: String) = viewModelScope.launch { rules.unblock(address) }
    fun removeVip(address: String) = viewModelScope.launch { rules.setVip(address, false) }

    fun setSwipeLeft(a: SwipeAction) = viewModelScope.launch { repo.setSwipeLeft(a) }
    fun setMessageButtons(order: List<MessageButton>) = viewModelScope.launch { repo.setMessageButtons(order) }
    fun setSwipeRight(a: SwipeAction) = viewModelScope.launch { repo.setSwipeRight(a) }
    fun setUndoSend(s: Int) = viewModelScope.launch { repo.setUndoSendSeconds(s) }
    fun setDefaultAccount(id: AccountId) = viewModelScope.launch { repo.setDefaultAccount(id) }
    fun setTheme(t: ThemeMode) = viewModelScope.launch { repo.setTheme(t) }
    fun setInstantMail(on: Boolean) = viewModelScope.launch { repo.setInstantMail(on) }
    fun setPhoneContacts(on: Boolean) = viewModelScope.launch { repo.setPhoneContacts(on) }
    fun setDarkMessages(on: Boolean) = viewModelScope.launch { repo.setDarkMessages(on) }
    fun setMessageTextZoom(percent: Int) = viewModelScope.launch { repo.setMessageTextZoom(percent) }
    fun setRemoteImages(r: RemoteImages) = viewModelScope.launch { repo.setRemoteImages(r) }
    fun forgetImageSender(address: String) = viewModelScope.launch { repo.setImagesFromSender(address, false) }
    fun forgetTrustedSender(address: String) = viewModelScope.launch { repo.setWarningsHidden(false, sender = address) }
    fun setConfirmDelete(on: Boolean) = viewModelScope.launch { repo.setConfirmDelete(on) }
    fun setAfterAction(a: AfterThreadAction) = viewModelScope.launch { repo.setAfterThreadAction(a) }
    fun setDensity(d: ListDensity) = viewModelScope.launch { repo.setListStyle(density = d) }
    fun setSenderPictures(on: Boolean) = viewModelScope.launch { repo.setSenderPictures(on) }

    fun setGroupConversations(on: Boolean) = viewModelScope.launch { repo.setListStyle(groupConversations = on) }
    fun setWindowDays(days: Int) = viewModelScope.launch { sync.setWindowDays(days) }
    fun setBackgroundSync(minutes: Int) = viewModelScope.launch { sync.setBackgroundSyncMinutes(minutes) }
    fun setAttachmentDownload(mode: AttachmentDownload) = viewModelScope.launch { repo.setAttachmentDownload(mode) }
    fun setStripLinkTracking(on: Boolean) = viewModelScope.launch { repo.setStripLinkTracking(on) }
}

/** Where a settings row can send you: to an account, to add one, or to the licence list. */
data class SettingsNav(
    val onOpenAccount: (AccountId) -> Unit = {},
    val onAddAccount: () -> Unit = {},
    val onOpenLicences: () -> Unit = {},
    val onOpenRules: () -> Unit = {},
)

/**
 * Settings: a home screen (search, accounts, categories with a summary of what's set) and one page per category.
 * The pages live inside this route, so Back steps from a page to the home screen and then out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsRoute(
    onBack: () -> Unit,
    onOpenAccount: (AccountId) -> Unit = {},
    onAddAccount: () -> Unit = {},
    onOpenLicences: () -> Unit = {},
    onOpenRules: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<SettingsDialog?>(null) }
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val nav = SettingsNav(onOpenAccount, onAddAccount, onOpenLicences, onOpenRules)
    val homeScroll = rememberScrollState()
    val up = { if (page != null) page = null else onBack() }
    BackHandler(enabled = page != null) { page = null }

    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = up) { Icon(MailIcons.Back, stringResource(R.string.settings_back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        AnimatedContent(page, Modifier.fillMaxSize().padding(padding), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "settings") { shown ->
            if (shown == null) {
                Column(Modifier.fillMaxSize().imePadding().verticalScroll(homeScroll).readableWidth()) {
                    SettingsHome(state, viewModel.appInfo, query, onQuery = { query = it }, nav = nav, onOpenPage = { page = it })
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).readableWidth()) {
                    LargeTitle(stringResource(shown.titleRes))
                    SettingsPageContent(shown, state, viewModel, nav, onDialog = { dialog = it })
                    Spacer(Modifier.height(Space.xxl))
                }
            }
        }
    }

    SettingsDialogs(dialog, state, viewModel, onDismiss = { dialog = null })
}

@Composable
private fun SettingsHome(
    state: SettingsUiState,
    appInfo: AppInfo,
    query: String,
    onQuery: (String) -> Unit,
    nav: SettingsNav,
    onOpenPage: (SettingsPage) -> Unit,
) {
    LargeTitle(stringResource(R.string.settings_title))
    SearchField(query, onQuery, hint = stringResource(R.string.settings_search), clearLabel = stringResource(R.string.settings_search_clear))
    if (query.isNotBlank()) {
        SearchResults(query, onOpenPage)
    } else {
        AccountsGroup(state, nav)
        SettingsGroup(stringResource(R.string.settings_group_app)) {
            SettingsPage.entries.forEach { p ->
                row {
                    SettingRow(
                        title = stringResource(p.titleRes),
                        subtitle = pageSummary(p, state, appInfo),
                        icon = p.icon,
                        tint = p.tint(),
                        chevron = true,
                        onClick = { onOpenPage(p) },
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(Space.xxl))
}

@Composable
private fun AccountsGroup(state: SettingsUiState, nav: SettingsNav) {
    SettingsGroup(stringResource(R.string.settings_accounts)) {
        state.accounts.forEach { account ->
            row {
                SettingRow(
                    title = account.email,
                    subtitle = stringResource(if (account.needsReauth) R.string.settings_account_needs_sign_in else account.provider.labelRes()),
                    chevron = true,
                    leading = { InitialBadge(account.email.first().uppercase(), Modifier.size(36.dp)) },
                    trailing = if (account.needsReauth) {
                        { Icon(MailIcons.Alert, null, tint = MaterialTheme.colorScheme.error) }
                    } else {
                        null
                    },
                    onClick = { nav.onOpenAccount(account.id) },
                )
            }
        }
        row {
            SettingRow(title = stringResource(R.string.settings_add_account), icon = MailIcons.Plus, onClick = nav.onAddAccount)
        }
    }
}

/** Settings whose name, page or keywords contain what was typed. Tapping one opens its page. */
@Composable
private fun SearchResults(query: String, onOpenPage: (SettingsPage) -> Unit) {
    val q = query.trim().lowercase()
    val matches = SettingsIndex.entries.map { it to stringResource(it.titleRes) }.filter { (entry, title) ->
        title.lowercase().contains(q) || stringResource(entry.page.titleRes).lowercase().contains(q) ||
            entry.keywordsRes?.let { stringResource(it) }.orEmpty().contains(q)
    }
    if (matches.isEmpty()) {
        Text(
            stringResource(R.string.settings_search_none, query.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.xl),
        )
        return
    }
    SettingsGroup(pluralStringResource(R.plurals.settings_search_results, matches.size, matches.size)) {
        matches.forEach { (entry, title) ->
            row {
                SettingRow(
                    title = title,
                    subtitle = stringResource(entry.page.titleRes),
                    icon = entry.page.icon,
                    tint = entry.page.tint(),
                    chevron = true,
                    onClick = { onOpenPage(entry.page) },
                )
            }
        }
    }
}
