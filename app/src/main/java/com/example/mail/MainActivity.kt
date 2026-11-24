package com.example.mail

import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.mail.core.designsystem.theme.MailTheme
import com.example.mail.core.model.MessageId
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.mail.core.data.LiveUpdates
import com.example.mail.core.data.SettingsRepository
import com.example.mail.core.data.SyncScheduler
import com.example.mail.core.security.AppLockTimer
import com.example.mail.core.security.DeviceAuth
import android.view.WindowManager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import com.example.mail.feature.accounts.AddAccountRoute
import com.example.mail.feature.accounts.ImapSetupRoute
import com.example.mail.feature.accounts.ImapSetupViewModel
import com.example.mail.widget.InboxWidget
import com.example.mail.feature.library.AttachmentsRoute
import com.example.mail.feature.library.PeopleRoute
import com.example.mail.feature.search.SearchRoute
import com.example.mail.feature.search.SearchViewModel
import com.example.mail.core.designsystem.component.ListDetailLayout
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.mail.feature.settings.SubscriptionsRoute
import com.example.mail.core.data.Notifier
import android.content.Intent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.example.mail.feature.compose.ComposeMode
import com.example.mail.feature.compose.ComposeRoute
import com.example.mail.feature.compose.ComposeViewModel
import com.example.mail.feature.inbox.InboxRoute
import com.example.mail.feature.settings.SettingsRoute
import com.example.mail.feature.thread.ReplyKind
import com.example.mail.feature.thread.ThreadRoute
import com.example.mail.feature.thread.ThreadViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    @Inject lateinit var syncScheduler: SyncScheduler
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var liveUpdates: LiveUpdates

    private val lockTimer = AppLockTimer()
    private val locked = mutableStateOf(false)
    private var appLockEnabled = false

    /** Conversation to open, set when a notification is tapped. */
    private val pendingThread = mutableStateOf<String?>(null)
    /** Set when the widget's pencil is tapped. */
    private val pendingCompose = mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Notifier.EXTRA_THREAD_ID)?.let { pendingThread.value = it }
        if (intent.getBooleanExtra(EXTRA_COMPOSE, false)) pendingCompose.value = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            intent.getStringExtra(Notifier.EXTRA_THREAD_ID)?.let { pendingThread.value = it }
            if (intent.getBooleanExtra(EXTRA_COMPOSE, false)) pendingCompose.value = true
        }
        // Read once up front so the very first frame is already covered when the lock is on.
        appLockEnabled = runBlocking { settingsRepository.current().appLockEnabled }
        applySecureFlag()
        lifecycleScope.launch {
            settingsRepository.settings.map { it.appLockEnabled }.distinctUntilChanged().collect {
                appLockEnabled = it
                applySecureFlag()
            }
        }
        // While the app is on screen: IMAP servers that support IDLE tell us about new mail straight away.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { liveUpdates.run() }
        }
        // And everything is checked every couple of minutes (background sync is every 15).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    syncScheduler.syncNow()
                    delay(FOREGROUND_SYNC_MS)
                }
            }
        }
        setContent {
            MailTheme {
                if (locked.value) {
                    LockScreen(onUnlock = ::promptUnlock)
                    return@MailTheme
                }
                val nav = rememberNavController()
                val openThread by pendingThread
                LaunchedEffect(openThread) {
                    openThread?.let {
                        nav.navigate("thread/${Uri.encode(it)}")
                        pendingThread.value = null
                    }
                }
                val openCompose by pendingCompose
                LaunchedEffect(openCompose) {
                    if (openCompose) {
                        nav.compose()
                        pendingCompose.value = false
                    }
                }
                NavHost(navController = nav, startDestination = Routes.INBOX) {
                    composable(Routes.INBOX) {
                        // Wide screens: the conversation opens in a pane beside the list, with its own back stack.
                        val detailNav = rememberNavController()
                        var twoPane by remember { mutableStateOf(false) }
                        var selected by rememberSaveable { mutableStateOf<String?>(null) }
                        ListDetailLayout(
                            onTwoPaneChanged = { twoPane = it },
                            detail = {
                                NavHost(navController = detailNav, startDestination = Routes.NO_SELECTION) {
                                    composable(Routes.NO_SELECTION) { NoConversationSelected() }
                                    composable(
                                        Routes.THREAD,
                                        arguments = listOf(navArgument(ThreadViewModel.ARG_THREAD_ID) { type = NavType.StringType }),
                                    ) {
                                        ThreadRoute(
                                            onBack = {
                                                selected = null
                                                detailNav.popBackStack(Routes.NO_SELECTION, inclusive = false)
                                            },
                                            onReply = { messageId, kind -> nav.reply(messageId, kind) },
                                            onOpenSettings = { nav.openSettings() },
                                            onSmartReply = { messageId, text -> nav.compose(mode = ComposeMode.REPLY, messageId = messageId.value, body = text) },
                                        )
                                    }
                                }
                            },
                            list = {
                        InboxRoute(
                            selectedThread = selected?.let { com.example.mail.core.model.ThreadId(it) }.takeIf { twoPane },
                            onAddAccount = { nav.navigate(Routes.ADD_ACCOUNT) },
                            onOpenThread = {
                                if (twoPane) {
                                    selected = it.value
                                    detailNav.navigate("thread/${Uri.encode(it.value)}") {
                                        popUpTo(Routes.NO_SELECTION)
                                        launchSingleTop = true
                                    }
                                } else {
                                    nav.navigate("thread/${Uri.encode(it.value)}")
                                }
                            },
                            onCompose = { accountId -> nav.compose(accountId = accountId?.value) },
                            onOpenDraft = { draftId -> nav.compose(draftId = draftId) },
                            onOpenSettings = { nav.openSettings() },
                            onSearch = { nav.navigate("search") },
                            onOpenSubscriptions = { nav.navigate(Routes.SUBSCRIPTIONS) },
                            onOpenPeople = { nav.navigate(Routes.PEOPLE) },
                            onOpenAttachments = { nav.navigate(Routes.ATTACHMENTS) },
                        )
                            },
                        )
                    }
                    composable(
                        Routes.THREAD,
                        arguments = listOf(navArgument(ThreadViewModel.ARG_THREAD_ID) { type = NavType.StringType }),
                    ) {
                        ThreadRoute(
                            onBack = { nav.popBackStack() },
                            onReply = { messageId, kind -> nav.reply(messageId, kind) },
                            onOpenSettings = { nav.openSettings() },
                            onSmartReply = { messageId, text -> nav.compose(mode = ComposeMode.REPLY, messageId = messageId.value, body = text) },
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
                            onImap = { preset -> nav.navigate("accounts/imap/$preset") },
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
                        SettingsRoute(onBack = { nav.popBackStack() })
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

    companion object {
        const val EXTRA_COMPOSE = "com.example.mail.COMPOSE"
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
    private fun applySecureFlag() {
        if (appLockEnabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

private const val FOREGROUND_SYNC_MS = 2 * 60 * 1000L

private object Routes {
    const val INBOX = "inbox"
    const val THREAD = "thread/{${ThreadViewModel.ARG_THREAD_ID}}"
    const val COMPOSE = "compose?draftId={draftId}&mode={mode}&messageId={messageId}&accountId={accountId}&to={to}&body={body}"
    const val ADD_ACCOUNT = "accounts/add"
    const val SETTINGS = "settings"
    const val SEARCH = "search?q={${SearchViewModel.ARG_QUERY}}"
    const val PEOPLE = "people"
    const val ATTACHMENTS = "attachments"
    const val NO_SELECTION = "no-selection"
    const val SUBSCRIPTIONS = "subscriptions"
    const val IMAP_SETUP = "accounts/imap/{${ImapSetupViewModel.ARG_PRESET}}"
}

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

private fun NavHostController.reply(messageId: MessageId, kind: ReplyKind) = compose(
    mode = when (kind) {
        ReplyKind.REPLY -> ComposeMode.REPLY
        ReplyKind.REPLY_ALL -> ComposeMode.REPLY_ALL
        ReplyKind.FORWARD -> ComposeMode.FORWARD
    },
    messageId = messageId.value,
)
