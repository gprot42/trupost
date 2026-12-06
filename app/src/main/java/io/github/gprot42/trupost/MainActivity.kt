package io.github.gprot42.trupost

import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import android.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import io.github.gprot42.trupost.core.data.InstantMail
import io.github.gprot42.trupost.core.data.ThemeMode
import io.github.gprot42.trupost.core.designsystem.theme.MailLook
import io.github.gprot42.trupost.feature.settings.AccountSettingsRoute
import io.github.gprot42.trupost.feature.settings.LicencesRoute
import io.github.gprot42.trupost.feature.settings.SortRulesRoute
import io.github.gprot42.trupost.feature.accounts.ExchangeSetupRoute
import io.github.gprot42.trupost.feature.accounts.JmapSetupRoute
import io.github.gprot42.trupost.feature.settings.SortRulesViewModel
import io.github.gprot42.trupost.feature.settings.AutoReplyRoute
import io.github.gprot42.trupost.feature.settings.AccountSettingsViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.model.MessageId
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeys
import androidx.lifecycle.repeatOnLifecycle
import io.github.gprot42.trupost.core.data.LiveUpdates
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.data.SyncScheduler
import io.github.gprot42.trupost.core.security.AppLockTimer
import io.github.gprot42.trupost.core.security.DeviceAuth
import android.view.WindowManager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import io.github.gprot42.trupost.feature.accounts.AddAccountRoute
import io.github.gprot42.trupost.feature.accounts.ImapSetupRoute
import io.github.gprot42.trupost.feature.accounts.ImapSetupViewModel
import io.github.gprot42.trupost.widget.InboxWidget
import io.github.gprot42.trupost.feature.library.AttachmentsRoute
import io.github.gprot42.trupost.feature.library.PeopleRoute
import io.github.gprot42.trupost.feature.search.SearchRoute
import io.github.gprot42.trupost.feature.search.SearchViewModel
import io.github.gprot42.trupost.core.designsystem.component.ListDetailLayout
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.gprot42.trupost.feature.settings.SubscriptionsRoute
import io.github.gprot42.trupost.core.data.Notifier
import android.content.Intent
import android.widget.Toast
import io.github.gprot42.trupost.core.data.IncomingMail
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import io.github.gprot42.trupost.feature.compose.ComposeMode
import io.github.gprot42.trupost.feature.compose.ComposeRoute
import io.github.gprot42.trupost.feature.compose.ComposeViewModel
import io.github.gprot42.trupost.feature.inbox.InboxRoute
import io.github.gprot42.trupost.feature.settings.SettingsRoute
import io.github.gprot42.trupost.feature.thread.ReplyKind
import io.github.gprot42.trupost.feature.thread.ThreadRoute
import io.github.gprot42.trupost.feature.thread.ThreadViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    @Inject lateinit var syncScheduler: SyncScheduler
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var liveUpdates: LiveUpdates

    @Inject lateinit var incomingMail: IncomingMail

    @Inject lateinit var securityKeys: SecurityKeys

    private val lockTimer = AppLockTimer()
    private val locked = mutableStateOf(false)
    private var appLockEnabled = false

    /** Conversation to open, set when a notification is tapped. */
    private val pendingThread = mutableStateOf<String?>(null)
    /** Set when the widget's pencil is tapped. */
    private val pendingCompose = mutableStateOf(false)

    /** A draft made from a mailto: link or something shared to the app, to open in compose. */
    private val pendingDraft = mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Notifier.EXTRA_THREAD_ID)?.let { pendingThread.value = it }
        if (intent.getBooleanExtra(EXTRA_COMPOSE, false)) pendingCompose.value = true
        handleCompose(intent)
    }

    /** mailto: links and Share: becomes a draft from the default account, opened in compose. */
    private fun handleCompose(intent: Intent) {
        val request = ComposeIntents.toRequest(intent) ?: return
        lifecycleScope.launch {
            when (val result = incomingMail.createDraft(request)) {
                IncomingMail.Result.NoAccount -> Toast.makeText(this@MainActivity, R.string.compose_intent_no_account, Toast.LENGTH_LONG).show()
                is IncomingMail.Result.Draft -> {
                    if (result.skippedFiles > 0) {
                        val text = resources.getQuantityString(R.plurals.compose_intent_skipped, result.skippedFiles, result.skippedFiles)
                        Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show()
                    }
                    pendingDraft.value = result.draftId
                }
            }
        }
    }

    /** NFC reader mode only while the security-key prompt is up, and only while on screen (Android's rule). */
    private fun watchForSecurityKeys() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                securityKeys.prompt.map { it != null }.distinctUntilChanged().collect { listenForSecurityKeys(securityKeys, it) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            intent.getStringExtra(Notifier.EXTRA_THREAD_ID)?.let { pendingThread.value = it }
            if (intent.getBooleanExtra(EXTRA_COMPOSE, false)) pendingCompose.value = true
            handleCompose(intent)
        }
        // Read once up front so the very first frame is already covered when the lock is on.
        val initial = runBlocking { settingsRepository.current() }
        appLockEnabled = initial.appLockEnabled
        val initialTheme = initial.theme
        applySecureFlag()
        lifecycleScope.launch {
            settingsRepository.settings.map { it.appLockEnabled }.distinctUntilChanged().collect {
                appLockEnabled = it
                applySecureFlag()
            }
        }
        // Instant notifications: the service can only be started while the app is on screen, so match it to the
        // setting here, both at launch and whenever the setting changes.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsRepository.settings.map { it.instantMail }.distinctUntilChanged().collect { InstantMail.apply(this@MainActivity, it) }
            }
        }
        // While the app is on screen: IMAP servers that support IDLE tell us about new mail straight away.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { liveUpdates.run() }
        }
        checkMailOnSchedule()
        watchForSecurityKeys()
        val themes = settingsRepository.settings.map { it.theme }.distinctUntilChanged()
        setContent {
            val theme by themes.collectAsState(initial = initialTheme)
            val look = when (theme) {
                ThemeMode.SYSTEM -> if (isSystemInDarkTheme()) MailLook.DARK else MailLook.LIGHT
                ThemeMode.LIGHT -> MailLook.LIGHT
                ThemeMode.DARK -> MailLook.DARK
                ThemeMode.TOKYO_MIDNIGHT -> MailLook.TOKYO_MIDNIGHT
            }
            val dark = look.isDark
            // Status and navigation bar icons follow the app's theme, not the phone's, when they differ.
            LaunchedEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            MailTheme(darkTheme = dark, look = look) {
                SecurityKeyPromptHost(securityKeys, hidden = locked.value)
                if (locked.value) {
                    LockScreen(onUnlock = ::promptUnlock)
                    return@MailTheme
                }
                val nav = rememberNavController()
                PendingNavigation(nav)
                NavHost(navController = nav, startDestination = Routes.INBOX) {
                    composable(Routes.INBOX) {
                        // Wide screens: the conversation opens in a pane beside the list, with its own back stack.
                        val detailNav = rememberNavController()
                        var twoPane by remember { mutableStateOf(false) }
                        var selected by rememberSaveable { mutableStateOf<String?>(null) }
                        // In two panes the conversation opens beside the list; otherwise it takes the screen.
                        // [message] is set for a row that is one message on its own (grouping off).
                        val openThread: (io.github.gprot42.trupost.core.model.ThreadId, MessageId?) -> Unit = { thread, message ->
                            val route = threadRoute(thread.value, message?.value)
                            if (twoPane) {
                                selected = thread.value
                                detailNav.navigate(route) {
                                    popUpTo(Routes.NO_SELECTION)
                                    launchSingleTop = true
                                }
                            } else {
                                nav.navigate(route)
                            }
                        }
                        ListDetailLayout(
                            onTwoPaneChanged = { twoPane = it },
                            detail = {
                                NavHost(navController = detailNav, startDestination = Routes.NO_SELECTION) {
                                    composable(Routes.NO_SELECTION) { NoConversationSelected() }
                                    composable(
                                        Routes.THREAD,
                                        arguments = threadArguments,
                                    ) {
                                        ThreadRoute(
                                            onBack = {
                                                selected = null
                                                detailNav.popBackStack(Routes.NO_SELECTION, inclusive = false)
                                            },
                                            onReply = { messageId, kind -> nav.reply(messageId, kind) },
                                            onOpenSettings = { nav.openSettings() },
                                            onSmartReply = { messageId, text -> nav.compose(mode = ComposeMode.REPLY, messageId = messageId.value, body = text) },
                                            onMakeRule = { address, account -> nav.makeRule(address, account) },
                                            onOpenNext = { next ->
                                                selected = next.value
                                                detailNav.navigate("thread/${Uri.encode(next.value)}") {
                                                    popUpTo(Routes.NO_SELECTION)
                                                    launchSingleTop = true
                                                }
                                            },
                                        )
                                    }
                                }
                            },
                            list = {
                        InboxRoute(
                            selectedThread = selected?.let { io.github.gprot42.trupost.core.model.ThreadId(it) }.takeIf { twoPane },
                            onAddAccount = { nav.navigate(Routes.ADD_ACCOUNT) },
                            onOpenThread = { openThread(it, null) },
                            onOpenMessage = { thread, message -> openThread(thread, message) },
                            onCompose = { accountId -> nav.compose(accountId = accountId?.value) },
                            onOpenDraft = { draftId -> nav.compose(draftId = draftId) },
                            onOpenSettings = { nav.openSettings() },
                            onSearch = { nav.navigate("search") },
                            onOpenSubscriptions = { nav.navigate(Routes.SUBSCRIPTIONS) },
                            onOpenPeople = { nav.navigate(Routes.PEOPLE) },
                            onOpenAttachments = { nav.navigate(Routes.ATTACHMENTS) },
                            onFixImapAccount = { nav.navigate("accounts/imap/edit/${Uri.encode(it.value)}") },
                        )
                            },
                        )
                    }
                    composable(
                        Routes.THREAD,
                        arguments = threadArguments,
                    ) {
                        ThreadRoute(
                            onBack = { nav.popBackStack() },
                            onReply = { messageId, kind -> nav.reply(messageId, kind) },
                            onOpenSettings = { nav.openSettings() },
                            onSmartReply = { messageId, text -> nav.compose(mode = ComposeMode.REPLY, messageId = messageId.value, body = text) },
                            onMakeRule = { address, account -> nav.makeRule(address, account) },
                            // Replace this conversation with the next one, so Back still goes to the list.
                            onOpenNext = { next -> nav.navigate("thread/${Uri.encode(next.value)}") { popUpTo(Routes.THREAD) { inclusive = true } } },
                        )
                    }
                    composable(
                        Routes.COMPOSE,
                        arguments = listOf(
                            ComposeViewModel.ARG_DRAFT_ID, ComposeViewModel.ARG_MODE,
                            ComposeViewModel.ARG_MESSAGE_ID, ComposeViewModel.ARG_ACCOUNT_ID, ComposeViewModel.ARG_TO, ComposeViewModel.ARG_BODY,
                        ).map { name -> navArgument(name) { type = NavType.StringType; nullable = true; defaultValue = null } },
                    ) {
                        ComposeRoute(
                            onClosed = { nav.popBackStack() },
                            onOpenSettings = { nav.openSettings() },
                            // After sending, land on the inbox where the "Sending… Undo" notice is.
                            onSent = { nav.popBackStack(Routes.INBOX, inclusive = false) },
                        )
                    }
                    composable(Routes.ADD_ACCOUNT) {
                        AddAccountRoute(
                            onBack = { nav.popBackStack() },
                            onDone = { nav.popBackStack(Routes.INBOX, inclusive = false) },
                            onImap = { preset -> nav.navigate(setupRoute(preset)) },
                            onOpenSettings = { nav.openSettings() },
                        )
                    }
                    composable(
                        Routes.IMAP_SETUP,
                        arguments = listOf(navArgument(ImapSetupViewModel.ARG_PRESET) { type = NavType.StringType }),
                    ) {
                        ImapSetupRoute(
                            onBack = { nav.popBackStack() },
                            onOpenSettings = { nav.openSettings() },
                            onDone = { nav.popBackStack(Routes.INBOX, inclusive = false) },
                        )
                    }
                    composable(Routes.JMAP_SETUP) {
                        JmapSetupRoute(onBack = { nav.popBackStack() }, onDone = { nav.popBackStack(Routes.INBOX, inclusive = false) })
                    }
                    composable(Routes.EXCHANGE_SETUP) {
                        ExchangeSetupRoute(onBack = { nav.popBackStack() }, onDone = { nav.popBackStack(Routes.INBOX, inclusive = false) })
                    }
                    composable(Routes.SUBSCRIPTIONS) {
                        SubscriptionsRoute(onBack = { nav.popBackStack() }, onOpenSettings = { nav.openSettings() })
                    }
                    composable(Routes.PEOPLE) {
                        PeopleRoute(
                            onBack = { nav.popBackStack() },
                            onWriteTo = { address -> nav.compose(to = address) },
                            onShowConversations = { address -> nav.navigate("search?q=${Uri.encode(address)}") },
                            onOpenSettings = { nav.openSettings() },
                        )
                    }
                    composable(Routes.ATTACHMENTS) {
                        AttachmentsRoute(
                            onBack = { nav.popBackStack() },
                            onOpenSettings = { nav.openSettings() },
                            onOpenThread = { nav.navigate("thread/${Uri.encode(it.value)}") },
                        )
                    }
                    composable(
                        Routes.SEARCH,
                        arguments = listOf(navArgument(SearchViewModel.ARG_QUERY) { type = NavType.StringType; nullable = true; defaultValue = null }),
                    ) {
                        SearchRoute(
                            onBack = { nav.popBackStack() },
                            onOpenSettings = { nav.openSettings() },
                            onOpenThread = { nav.navigate("thread/${Uri.encode(it.value)}") },
                        )
                    }
                    composable(Routes.SETTINGS) {
                        SettingsRoute(
                            onBack = { nav.popBackStack() },
                            onOpenAccount = { nav.navigate("settings/account/${Uri.encode(it.value)}") },
                            onAddAccount = { nav.navigate(Routes.ADD_ACCOUNT) },
                            onOpenLicences = { nav.navigate(Routes.LICENCES) },
                            onOpenRules = { nav.navigate("settings/rules") },
                        )
                    }
                    composable(Routes.LICENCES) { LicencesRoute(onBack = { nav.popBackStack() }) }
                    composable(
                        Routes.RULES,
                        arguments = listOf(
                            navArgument(SortRulesViewModel.ARG_FROM) { type = NavType.StringType; defaultValue = "" },
                            navArgument(SortRulesViewModel.ARG_ACCOUNT) { type = NavType.StringType; defaultValue = "" },
                        ),
                    ) { SortRulesRoute(onBack = { nav.popBackStack() }) }
                    composable(
                        Routes.ACCOUNT_SETTINGS,
                        arguments = listOf(navArgument(AccountSettingsViewModel.ARG_ACCOUNT_ID) { type = NavType.StringType }),
                    ) {
                        AccountSettingsRoute(
                            onBack = { nav.popBackStack() },
                            onEditServer = { nav.navigate("accounts/imap/edit/${Uri.encode(it.value)}") },
                            onSignInAgain = { nav.navigate(Routes.ADD_ACCOUNT) },
                            onAutoReply = { nav.navigate("settings/account/${Uri.encode(it.value)}/autoreply") },
                        )
                    }
                    composable(
                        Routes.AUTO_REPLY,
                        arguments = listOf(navArgument(AccountSettingsViewModel.ARG_ACCOUNT_ID) { type = NavType.StringType }),
                    ) {
                        AutoReplyRoute(onBack = { nav.popBackStack() })
                    }
                    composable(
                        Routes.IMAP_EDIT,
                        arguments = listOf(navArgument(ImapSetupViewModel.ARG_ACCOUNT_ID) { type = NavType.StringType }),
                    ) {
                        ImapSetupRoute(
                            onBack = { nav.popBackStack() },
                            onDone = { nav.popBackStack() },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (lockTimer.shouldLock(appLockEnabled)) {
            locked.value = true
            promptUnlock()
        }
    }

    override fun onStop() {
        super.onStop()
        lockTimer.onBackground()
        // Reads, archives and so on made in the app show on the widget once you leave.
        lifecycleScope.launch { runCatching { InboxWidget.refresh(applicationContext) } }
    }

    /** Opens what a notification, the widget, a mailto: link or a share asked for, once the screen is ready. */
    @Composable
    private fun PendingNavigation(nav: NavHostController) {
        val openThread by pendingThread
        LaunchedEffect(openThread) {
            openThread?.let {
                nav.navigate("thread/${Uri.encode(it)}")
                pendingThread.value = null
            }
        }
        val openDraft by pendingDraft
        LaunchedEffect(openDraft) {
            openDraft?.let {
                // NEW, not DRAFT: leaving without touching it discards it, like any new message.
                nav.compose(draftId = it, mode = ComposeMode.NEW)
                pendingDraft.value = null
            }
        }
        val openCompose by pendingCompose
        LaunchedEffect(openCompose) {
            if (openCompose) {
                nav.compose()
                pendingCompose.value = false
            }
        }
    }

    companion object {
        const val EXTRA_COMPOSE = "io.github.gprot42.trupost.COMPOSE"
    }

    private fun promptUnlock() {
        if (!DeviceAuth.available(this)) {
            // The screen lock was removed since the app lock was turned on: nothing to unlock with.
            lockTimer.onUnlocked()
            locked.value = false
            return
        }
        DeviceAuth.prompt(
            this,
            title = getString(R.string.lock_prompt_title),
            subtitle = getString(R.string.lock_prompt_subtitle),
            onSuccess = {
                lockTimer.onUnlocked()
                locked.value = false
            },
            onFailure = { /* stay locked; the lock screen has an Unlock button */ },
        )
    }

    /** Hide mail from screenshots and the recent-apps preview while the app lock is on. */
    /**
     * Opening the app, or coming back to it, checks for mail straight away (unless it was checked within the last
     * minute), so what you see is current. After that, while the app stays open, mail is checked on the same schedule
     * as in the background (Settings → Sync and storage → Check for new mail; 15 minutes unless changed).
     */
    private fun checkMailOnSchedule() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var returning = true
                while (true) {
                    val every = settingsRepository.current().backgroundSyncMinutes.takeIf { it > 0 } ?: OpenOnlyMinutes
                    val fresh = if (returning) MinuteMs else every * MinuteMs
                    returning = false
                    val wait = syncScheduler.lastCheckedAt() + fresh - System.currentTimeMillis()
                    if (wait > 0) {
                        delay(wait)
                    } else {
                        syncScheduler.syncNow()
                        delay(every * MinuteMs)
                    }
                }
            }
        }
    }

    private fun applySecureFlag() {
        if (appLockEnabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

/** With "Check for new mail: only while the app is open", how often the open app checks. */
private const val OpenOnlyMinutes = 15
private const val MinuteMs = 60_000L

private object Routes {
    const val INBOX = "inbox"
    const val THREAD = "thread/{${ThreadViewModel.ARG_THREAD_ID}}?messageId={${ThreadViewModel.ARG_MESSAGE_ID}}"
    const val COMPOSE = "compose?draftId={draftId}&mode={mode}&messageId={messageId}&accountId={accountId}&to={to}&body={body}"
    const val ADD_ACCOUNT = "accounts/add"
    const val SETTINGS = "settings"
    const val SEARCH = "search?q={${SearchViewModel.ARG_QUERY}}"
    const val PEOPLE = "people"
    const val ATTACHMENTS = "attachments"
    const val NO_SELECTION = "no-selection"
    const val SUBSCRIPTIONS = "subscriptions"
    const val JMAP_SETUP = "accounts/jmap"
    const val EXCHANGE_SETUP = "accounts/exchange"
    const val IMAP_SETUP = "accounts/imap/{${ImapSetupViewModel.ARG_PRESET}}"
    const val LICENCES = "settings/licences"
    const val RULES = "settings/rules?${SortRulesViewModel.ARG_FROM}={${SortRulesViewModel.ARG_FROM}}" +
        "&${SortRulesViewModel.ARG_ACCOUNT}={${SortRulesViewModel.ARG_ACCOUNT}}"
    const val AUTO_REPLY = "settings/account/{${AccountSettingsViewModel.ARG_ACCOUNT_ID}}/autoreply"
    const val IMAP_EDIT = "accounts/imap/edit/{${ImapSetupViewModel.ARG_ACCOUNT_ID}}"
    const val ACCOUNT_SETTINGS = "settings/account/{${AccountSettingsViewModel.ARG_ACCOUNT_ID}}"
}

private val threadArguments = listOf(
    navArgument(ThreadViewModel.ARG_THREAD_ID) { type = NavType.StringType },
    navArgument(ThreadViewModel.ARG_MESSAGE_ID) { type = NavType.StringType; nullable = true; defaultValue = null },
)

private fun threadRoute(threadId: String, messageId: String?) =
    "thread/${Uri.encode(threadId)}" + (messageId?.let { "?messageId=${Uri.encode(it)}" } ?: "")

/** Settings from anywhere; never stacks a second copy. */
private fun NavHostController.openSettings() = navigate(Routes.SETTINGS) { launchSingleTop = true }

private fun NavHostController.compose(
    draftId: String? = null,
    mode: ComposeMode? = null,
    messageId: String? = null,
    accountId: String? = null,
    to: String? = null,
    body: String? = null,
) {
    val params = listOfNotNull(
        draftId?.let { "draftId=${Uri.encode(it)}" },
        mode?.let { "mode=${it.name}" },
        messageId?.let { "messageId=${Uri.encode(it)}" },
        accountId?.let { "accountId=${Uri.encode(it)}" },
        to?.let { "to=${Uri.encode(it)}" },
        body?.let { "body=${Uri.encode(it)}" },
    )
    navigate("compose" + if (params.isEmpty()) "" else "?" + params.joinToString("&"))
}

/** The setup screen for an "Add account" choice: JMAP has its own, the rest share the IMAP/POP3 one. */
private fun setupRoute(preset: String) = when (preset) {
    "jmap" -> Routes.JMAP_SETUP
    "exchange" -> Routes.EXCHANGE_SETUP
    else -> "accounts/imap/$preset"
}

/** A new sorting rule, filled in with [address] as the sender to look for, in [accountId]. */
private fun NavHostController.makeRule(address: String, accountId: String) =
    navigate("settings/rules?${SortRulesViewModel.ARG_FROM}=${Uri.encode(address)}&${SortRulesViewModel.ARG_ACCOUNT}=${Uri.encode(accountId)}")

private fun NavHostController.reply(messageId: MessageId, kind: ReplyKind) = compose(
    mode = when (kind) {
        ReplyKind.REPLY -> ComposeMode.REPLY
        ReplyKind.REPLY_ALL -> ComposeMode.REPLY_ALL
        ReplyKind.FORWARD -> ComposeMode.FORWARD
    },
    messageId = messageId.value,
)
