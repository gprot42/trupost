package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.model.AccountId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton
import io.github.gprot42.trupost.core.common.NetworkRoute

enum class SwipeAction { ARCHIVE, DELETE, READ_TOGGLE, SNOOZE, NONE }

/** The buttons under a message, in the order you chose. "Reply all" rides with Reply when it applies. */
enum class MessageButton {
    DELETE,
    REPLY,
    FORWARD,
    ARCHIVE,
    ;

    companion object {
        // Delete and Archive at the right end, under a right thumb; the far left is the hardest place to reach one-handed.
        val DEFAULT_ORDER = listOf(REPLY, FORWARD, ARCHIVE, DELETE)

        /** Reads a stored order; unknown names are dropped and missing buttons come back at the end, so none is lost. */
        fun parse(stored: String?): List<MessageButton> {
            val chosen = stored.orEmpty().split(',').mapNotNull { name -> entries.firstOrNull { it.name == name.trim() } }.distinct()
            return chosen + DEFAULT_ORDER.filterNot { it in chosen }
        }
    }
}

enum class NotifyMode { ALL, VIP_ONLY, OFF }

enum class ThemeMode { SYSTEM, LIGHT, DARK, TOKYO_MIDNIGHT }

/** Remote images in messages: ask each time (the default, so senders can't see you opened it) or always load. */
enum class RemoteImages { ASK, ALWAYS }

/** Where to go after archiving, deleting or snoozing an open conversation. */
enum class AfterThreadAction { LIST, NEWER, OLDER }

/** How much each inbox row shows. Compact drops the preview line and tightens the spacing. */
enum class ListDensity { COMFORTABLE, COMPACT }

/** When attachments of new mail are downloaded ahead of time, so they open instantly and offline. */
enum class AttachmentDownload { ON_TAP, WIFI, ALWAYS }

/** How the app's connections leave the phone: directly, through Tor (Orbot), or through a proxy you name. */
enum class ProxyMode { OFF, TOR, CUSTOM }

data class MailSettings(
    /**
     * Swipe from right to left. Off unless you choose an action: it is the gesture most easily made by accident
     * (scrolling with a thumb), so out of the box it does nothing.
     */
    val swipeLeft: SwipeAction = SwipeAction.NONE,
    /** The buttons under a message, left to right. */
    val messageButtons: List<MessageButton> = MessageButton.DEFAULT_ORDER,
    /** Accounts (IDs) whose server runs your sorting rules itself, as mail arrives (Sieve). */
    val serverRuleAccounts: Set<String> = emptySet(),
    /** Swipe from left to right. */
    val swipeRight: SwipeAction = SwipeAction.READ_TOGGLE,
    val undoSendSeconds: Int = 10,
    val notifyMode: NotifyMode = NotifyMode.ALL,
    val quietHoursEnabled: Boolean = false,
    /** Hours of the day (0–23); the window may wrap past midnight. */
    val quietStart: Int = 22,
    val quietEnd: Int = 7,
    /** First-time senders wait in the Screener instead of the inbox. */
    val screenerEnabled: Boolean = false,
    /** "Remind me if nobody replies" is offered when writing; on unless switched off. */
    val followUpReminders: Boolean = true,
    /** Require fingerprint/face/screen-lock to open the app; also hides content in the recents screen. */
    val appLockEnabled: Boolean = false,
    /**
     * Short reply suggestions under conversations with people. Worked out on the phone, but Google's ML Kit
     * library also checks in with Google, so it is off until you turn it on.
     */
    val smartReplies: Boolean = false,
    /** Attachments downloaded to the phone are stored encrypted (off by default). */
    val encryptAttachments: Boolean = false,
    /** Per-account notification choice; accounts not in the map use [notifyMode]. Keyed by account ID. */
    val accountNotify: Map<String, NotifyMode> = emptyMap(),
    /** Account that new messages are written from when there's more than one. Null: the first account. */
    val defaultAccountId: String? = null,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /**
     * "Today cards": pick flights, parcels, bills and events out of mail (on this phone) and show them above the
     * inbox. Off by default: many people would rather their mail app didn't read into their mail at all.
     */
    val todayCards: Boolean = false,
    /** Suggest recipients from the phone's contacts as well as from mail history. Needs Android's permission. */
    val phoneContacts: Boolean = false,
    /** In a dark theme, show messages light-on-dark too (their colours are flipped; pictures are left alone). */
    val darkMessages: Boolean = true,
    /** Size of the text inside messages, in percent. Pinching a message changes it. */
    val messageTextZoom: Int = 100,
    val remoteImages: RemoteImages = RemoteImages.ASK,
    /** Take tracking tags (utm_…, fbclid, mc_eid…) out of links before opening them. */
    val stripLinkTracking: Boolean = true,
    /** Senders whose remote images always load. Lower-case addresses. Known trackers stay blocked regardless. */
    val imageSenders: Set<String> = emptySet(),
    /** Message IDs whose images you loaded by hand, so they show again next time without asking. */
    val imageMessages: Set<String> = emptySet(),
    /** Senders whose "be careful" notes are hidden. Lower-case addresses. "May be forged" warnings still show. */
    val trustedSenders: Set<String> = emptySet(),
    /** Message IDs whose warning you dismissed as safe. */
    val safeMessages: Set<String> = emptySet(),
    /** Ask before deleting a conversation (toolbar or swipe). */
    val confirmDelete: Boolean = false,
    val afterThreadAction: AfterThreadAction = AfterThreadAction.LIST,
    val attachmentDownload: AttachmentDownload = AttachmentDownload.ON_TAP,
    /** Delete downloaded attachment files of mail older than this many days; 0 keeps them. They re-download on tap. */
    val attachmentKeepDays: Int = 0,
    /**
     * How far back a full sync fetches (first sync, or after this changes). New mail always arrives whatever its
     * date, and nothing ages out on its own; making this shorter removes older mail once. Search finds the rest.
     */
    val syncWindowDays: Int = 30,
    /** Background check interval in minutes; 0 = only while the app is open (no new-mail notifications). */
    val backgroundSyncMinutes: Int = 15,
    /** Keep watching for new mail with a foreground service, so notifications arrive within moments. */
    val instantMail: Boolean = false,
    val density: ListDensity = ListDensity.COMFORTABLE,
    /** Off: every message is its own row and opens on its own, and actions apply to that message only. */
    val groupConversations: Boolean = true,
    /** A coloured circle with the sender's initial at the start of each row in the inbox. */
    val senderPictures: Boolean = true,
    val proxyMode: ProxyMode = ProxyMode.OFF,
    /** For [ProxyMode.CUSTOM]: an HTTP proxy that supports CONNECT. */
    val proxyHost: String = "",
    val proxyPort: Int = ORBOT_HTTP_PORT,
) {
    /** Where connections go with these settings; null for direct. */
    fun route(): NetworkRoute.Via? = when (proxyMode) {
        ProxyMode.OFF -> null
        ProxyMode.TOR -> NetworkRoute.Via(ORBOT_HOST, ORBOT_HTTP_PORT)
        ProxyMode.CUSTOM -> NetworkRoute.Via(proxyHost, proxyPort)
    }

    fun notifyModeFor(accountId: String): NotifyMode = accountNotify[accountId] ?: notifyMode

    fun loadsImagesFrom(address: String): Boolean = remoteImages == RemoteImages.ALWAYS || address.lowercase() in imageSenders

    companion object {
        val UNDO_SEND_CHOICES = listOf(5, 10, 20, 30)

        /** Orbot's HTTP tunnel (Tor's HTTPTunnelPort), on by default in Orbot. */
        const val ORBOT_HOST = "127.0.0.1"
        const val ORBOT_HTTP_PORT = 8118
        val TEXT_ZOOM_CHOICES = listOf(100, 125, 150, 175, 200, 250, 300)
        const val MIN_TEXT_ZOOM = 75
        const val MAX_TEXT_ZOOM = 300
        val SYNC_WINDOW_CHOICES = listOf(30, 90, 365)
        val ATTACHMENT_KEEP_CHOICES = listOf(0, 30, 90, 365)

        /** Android won't run periodic work more often than every 15 minutes. */
        val BACKGROUND_SYNC_CHOICES = listOf(15, 30, 60, 0)
    }
}

private val Context.settingsStore by preferencesDataStore(name = "settings")

@Suppress("TooManyFunctions") // one small setter per setting; splitting them up would only scatter the keys
@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountDao: AccountDao,
) {
    private val swipeLeftKey = stringPreferencesKey("swipe_left")
    private val messageButtonsKey = stringPreferencesKey("message_buttons")
    private val serverRulesKey = stringSetPreferencesKey("server_rule_accounts")
    private val swipeRightKey = stringPreferencesKey("swipe_right")
    private val undoKey = intPreferencesKey("undo_send_seconds")
    private val notifyKey = stringPreferencesKey("notify_mode")
    private val quietKey = booleanPreferencesKey("quiet_enabled")
    private val quietStartKey = intPreferencesKey("quiet_start")
    private val quietEndKey = intPreferencesKey("quiet_end")
    private val screenerKey = booleanPreferencesKey("screener_enabled")
    private val followUpKey = booleanPreferencesKey("follow_up_reminders")
    private val senderPicturesKey = booleanPreferencesKey("sender_pictures")
    private val appLockKey = booleanPreferencesKey("app_lock_enabled")
    private val smartRepliesKey = booleanPreferencesKey("smart_replies")
    private val encryptAttachmentsKey = booleanPreferencesKey("encrypt_attachments")
    private val defaultAccountKey = stringPreferencesKey("default_account")
    private val themeKey = stringPreferencesKey("theme")
    private val darkMessagesKey = booleanPreferencesKey("dark_messages")
    private val phoneContactsKey = booleanPreferencesKey("phone_contacts")
    private val todayCardsKey = booleanPreferencesKey("today_cards")
    private val messageZoomKey = intPreferencesKey("message_text_zoom")
    private val remoteImagesKey = stringPreferencesKey("remote_images")
    private val imageSendersKey = stringSetPreferencesKey("image_senders")
    private val imageMessagesKey = stringSetPreferencesKey("image_messages")
    private val trustedSendersKey = stringSetPreferencesKey("trusted_senders")
    private val safeMessagesKey = stringSetPreferencesKey("safe_messages")
    private val confirmDeleteKey = booleanPreferencesKey("confirm_delete")
    private val stripLinksKey = booleanPreferencesKey("strip_link_tracking")
    private val afterActionKey = stringPreferencesKey("after_thread_action")
    private val attachmentDownloadKey = stringPreferencesKey("attachment_download")
    private val attachmentKeepKey = intPreferencesKey("attachment_keep_days")
    private val syncWindowKey = intPreferencesKey("sync_window_days")
    private val backgroundSyncKey = intPreferencesKey("background_sync_minutes")
    private val instantMailKey = booleanPreferencesKey("instant_mail")
    private val densityKey = stringPreferencesKey("list_density")
    private val groupKey = booleanPreferencesKey("group_conversations")
    private val proxyModeKey = stringPreferencesKey("proxy_mode")
    private val proxyHostKey = stringPreferencesKey("proxy_host")
    private val proxyPortKey = intPreferencesKey("proxy_port")

    val settings: Flow<MailSettings> = context.settingsStore.data.map { p ->
        val defaults = MailSettings()
        MailSettings(
            swipeLeft = p[swipeLeftKey].toSwipe() ?: defaults.swipeLeft,
            messageButtons = MessageButton.parse(p[messageButtonsKey]),
            serverRuleAccounts = p[serverRulesKey].orEmpty(),
            swipeRight = p[swipeRightKey].toSwipe() ?: defaults.swipeRight,
            undoSendSeconds = p[undoKey]?.takeIf { it in MailSettings.UNDO_SEND_CHOICES } ?: defaults.undoSendSeconds,
            notifyMode = p[notifyKey]?.let { runCatching { NotifyMode.valueOf(it) }.getOrNull() } ?: defaults.notifyMode,
            quietHoursEnabled = p[quietKey] ?: defaults.quietHoursEnabled,
            quietStart = p[quietStartKey]?.takeIf { it in 0..23 } ?: defaults.quietStart,
            quietEnd = p[quietEndKey]?.takeIf { it in 0..23 } ?: defaults.quietEnd,
            screenerEnabled = p[screenerKey] ?: defaults.screenerEnabled,
            followUpReminders = p[followUpKey] ?: defaults.followUpReminders,
            appLockEnabled = p[appLockKey] ?: defaults.appLockEnabled,
            smartReplies = p[smartRepliesKey] ?: defaults.smartReplies,
            encryptAttachments = p[encryptAttachmentsKey] ?: defaults.encryptAttachments,
            accountNotify = p.asMap().mapNotNull { (k, v) ->
                val id = k.name.removePrefix(ACCOUNT_NOTIFY_PREFIX).takeIf { k.name.startsWith(ACCOUNT_NOTIFY_PREFIX) }
                val mode = (v as? String)?.let { runCatching { NotifyMode.valueOf(it) }.getOrNull() }
                if (id != null && mode != null) id to mode else null
            }.toMap(),
            defaultAccountId = p[defaultAccountKey],
            theme = p[themeKey].toEnum<ThemeMode>() ?: defaults.theme,
            darkMessages = p[darkMessagesKey] ?: defaults.darkMessages,
            phoneContacts = p[phoneContactsKey] ?: defaults.phoneContacts,
            todayCards = p[todayCardsKey] ?: defaults.todayCards,
            instantMail = p[instantMailKey] ?: defaults.instantMail,
            messageTextZoom = (p[messageZoomKey] ?: defaults.messageTextZoom).coerceIn(MailSettings.MIN_TEXT_ZOOM, MailSettings.MAX_TEXT_ZOOM),
            remoteImages = p[remoteImagesKey].toEnum<RemoteImages>() ?: defaults.remoteImages,
            imageSenders = p[imageSendersKey] ?: defaults.imageSenders,
            imageMessages = p[imageMessagesKey] ?: defaults.imageMessages,
            trustedSenders = p[trustedSendersKey] ?: defaults.trustedSenders,
            safeMessages = p[safeMessagesKey] ?: defaults.safeMessages,
            confirmDelete = p[confirmDeleteKey] ?: defaults.confirmDelete,
            stripLinkTracking = p[stripLinksKey] ?: defaults.stripLinkTracking,
            afterThreadAction = p[afterActionKey].toEnum<AfterThreadAction>() ?: defaults.afterThreadAction,
            attachmentDownload = p[attachmentDownloadKey].toEnum<AttachmentDownload>() ?: defaults.attachmentDownload,
            attachmentKeepDays = p[attachmentKeepKey]?.takeIf { it in MailSettings.ATTACHMENT_KEEP_CHOICES } ?: defaults.attachmentKeepDays,
            syncWindowDays = p[syncWindowKey]?.takeIf { it in MailSettings.SYNC_WINDOW_CHOICES } ?: defaults.syncWindowDays,
            backgroundSyncMinutes = p[backgroundSyncKey]?.takeIf { it in MailSettings.BACKGROUND_SYNC_CHOICES } ?: defaults.backgroundSyncMinutes,
            density = p[densityKey].toEnum<ListDensity>() ?: defaults.density,
            groupConversations = p[groupKey] ?: defaults.groupConversations,
            senderPictures = p[senderPicturesKey] ?: defaults.senderPictures,
            proxyMode = p[proxyModeKey].toEnum<ProxyMode>() ?: defaults.proxyMode,
            proxyHost = p[proxyHostKey] ?: defaults.proxyHost,
            proxyPort = p[proxyPortKey]?.takeIf { it in 1..MAX_PORT } ?: defaults.proxyPort,
        )
    }

    suspend fun current(): MailSettings = settings.first()

    /** Every setting as stored, for a backup; leaves out bookkeeping that belongs to this install only. */
    suspend fun exportRaw(): Map<String, Any> = context.settingsStore.data.first().asMap()
        .mapKeys { it.key.name }
        .filterKeys { !it.startsWith(NOTIFIED_PREFIX) }

    /** Puts settings from a backup back; unknown names are kept too, so a newer backup loses nothing. */
    suspend fun importRaw(values: Map<String, Any>) {
        context.settingsStore.edit { prefs ->
            values.filterKeys { !it.startsWith(NOTIFIED_PREFIX) }.forEach { (name, value) ->
                @Suppress("UNCHECKED_CAST")
                when (value) {
                    is Boolean -> prefs[booleanPreferencesKey(name)] = value
                    is Int -> prefs[intPreferencesKey(name)] = value
                    is Long -> prefs[longPreferencesKey(name)] = value
                    is Float -> prefs[androidx.datastore.preferences.core.floatPreferencesKey(name)] = value
                    is String -> prefs[stringPreferencesKey(name)] = value
                    is Set<*> -> prefs[stringSetPreferencesKey(name)] = value as Set<String>
                }
            }
        }
    }

    suspend fun setMessageButtons(order: List<MessageButton>) {
        context.settingsStore.edit { it[messageButtonsKey] = MessageButton.parse(order.joinToString(",") { b -> b.name }).joinToString(",") { b -> b.name } }
    }

    suspend fun setServerRules(accountId: AccountId, on: Boolean) {
        context.settingsStore.edit {
            val now = it[serverRulesKey].orEmpty()
            it[serverRulesKey] = if (on) now + accountId.value else now - accountId.value
        }
    }

    suspend fun setSwipeLeft(action: SwipeAction) {
        context.settingsStore.edit { it[swipeLeftKey] = action.name }
    }

    suspend fun setSwipeRight(action: SwipeAction) {
        context.settingsStore.edit { it[swipeRightKey] = action.name }
    }

    suspend fun setUndoSendSeconds(seconds: Int) {
        context.settingsStore.edit { it[undoKey] = seconds }
    }

    suspend fun setNotifyMode(mode: NotifyMode) {
        context.settingsStore.edit { it[notifyKey] = mode.name }
    }

    suspend fun setQuietHours(enabled: Boolean, start: Int, end: Int) {
        context.settingsStore.edit {
            it[quietKey] = enabled
            it[quietStartKey] = start.coerceIn(0, 23)
            it[quietEndKey] = end.coerceIn(0, 23)
        }
    }

    suspend fun setAppLock(enabled: Boolean) {
        context.settingsStore.edit { it[appLockKey] = enabled }
    }

    suspend fun setEncryptAttachments(enabled: Boolean) {
        context.settingsStore.edit { it[encryptAttachmentsKey] = enabled }
    }

    suspend fun setSmartReplies(enabled: Boolean) {
        context.settingsStore.edit { it[smartRepliesKey] = enabled }
    }

    suspend fun setSenderPictures(enabled: Boolean) {
        context.settingsStore.edit { it[senderPicturesKey] = enabled }
    }

    suspend fun setFollowUpReminders(enabled: Boolean) {
        context.settingsStore.edit { it[followUpKey] = enabled }
    }

    suspend fun setScreenerEnabled(enabled: Boolean) {
        context.settingsStore.edit { it[screenerKey] = enabled }
    }

    /** Last notified message time per account, so each message notifies once and old mail never does. */
    suspend fun notifiedUpTo(accountId: String): Long? = context.settingsStore.data.first()[longPreferencesKey("notified_$accountId")]

    suspend fun setNotifiedUpTo(accountId: String, at: Long) {
        context.settingsStore.edit { it[longPreferencesKey("notified_$accountId")] = at }
    }

    suspend fun setSignature(accountId: AccountId, signature: String) = accountDao.setSignature(accountId.value, signature)

    /** Signatures for send-as addresses that have their own, by lowercase address. The rest use their account's. */
    val aliasSignatures: Flow<Map<String, String>> = context.settingsStore.data.map { prefs ->
        prefs.asMap().mapNotNull { (key, value) ->
            if (key.name.startsWith(ALIAS_SIGNATURE_PREFIX) && value is String) key.name.removePrefix(ALIAS_SIGNATURE_PREFIX) to value else null
        }.toMap()
    }

    /** Blank goes back to the account's signature. */
    suspend fun setAliasSignature(address: String, signature: String) {
        val key = stringPreferencesKey(ALIAS_SIGNATURE_PREFIX + address.trim().lowercase())
        context.settingsStore.edit { if (signature.isBlank()) it.remove(key) else it[key] = signature }
    }

    /** Null goes back to the setting for all accounts. */
    suspend fun setAccountNotifyMode(accountId: AccountId, mode: NotifyMode?) {
        val key = stringPreferencesKey(ACCOUNT_NOTIFY_PREFIX + accountId.value)
        context.settingsStore.edit { if (mode == null) it.remove(key) else it[key] = mode.name }
    }

    suspend fun setDefaultAccount(accountId: AccountId?) {
        context.settingsStore.edit { if (accountId == null) it.remove(defaultAccountKey) else it[defaultAccountKey] = accountId.value }
    }

    suspend fun setAttachmentKeepDays(days: Int) {
        context.settingsStore.edit { it[attachmentKeepKey] = days }
    }

    /** For [ProxyMode.CUSTOM], [host] and [port] must be set; they are kept for next time otherwise. */
    suspend fun setProxy(mode: ProxyMode, host: String, port: Int) {
        require(mode != ProxyMode.CUSTOM || (host.isNotBlank() && port in 1..MAX_PORT)) { "incomplete proxy" }
        context.settingsStore.edit {
            it[proxyModeKey] = mode.name
            it[proxyHostKey] = host.trim()
            it[proxyPortKey] = port
        }
    }

    suspend fun setInstantMail(enabled: Boolean) {
        context.settingsStore.edit { it[instantMailKey] = enabled }
    }

    suspend fun setTodayCards(enabled: Boolean) {
        context.settingsStore.edit { it[todayCardsKey] = enabled }
    }

    suspend fun setPhoneContacts(enabled: Boolean) {
        context.settingsStore.edit { it[phoneContactsKey] = enabled }
    }

    suspend fun setDarkMessages(enabled: Boolean) {
        context.settingsStore.edit { it[darkMessagesKey] = enabled }
    }

    suspend fun setMessageTextZoom(percent: Int) {
        context.settingsStore.edit { it[messageZoomKey] = percent.coerceIn(MailSettings.MIN_TEXT_ZOOM, MailSettings.MAX_TEXT_ZOOM) }
    }

    suspend fun setTheme(mode: ThemeMode) {
        context.settingsStore.edit { it[themeKey] = mode.name }
    }

    suspend fun setRemoteImages(mode: RemoteImages) {
        context.settingsStore.edit { it[remoteImagesKey] = mode.name }
    }

    suspend fun setImagesFromSender(address: String, always: Boolean) {
        val a = address.trim().lowercase()
        context.settingsStore.edit {
            val current = it[imageSendersKey].orEmpty()
            it[imageSendersKey] = if (always) current + a else current - a
        }
    }

    /** Remembers that this message's images were loaded by hand. Old entries are dropped so the list can't grow forever. */
    suspend fun rememberImagesLoaded(messageId: String) {
        context.settingsStore.edit {
            val current = it[imageMessagesKey].orEmpty()
            val kept = if (current.size >= MAX_SAFE_MESSAGES) current.drop(current.size / 2).toSet() else current
            it[imageMessagesKey] = kept + messageId
        }
    }

    /**
     * Hides (or shows again) safety warnings: for everything from [sender], for the one message [messageId], or
     * both. Old message entries are dropped so that list can't grow forever.
     */
    suspend fun setWarningsHidden(hidden: Boolean, sender: String? = null, messageId: String? = null) {
        context.settingsStore.edit {
            if (sender != null) {
                val a = sender.trim().lowercase()
                val current = it[trustedSendersKey].orEmpty()
                it[trustedSendersKey] = if (hidden) current + a else current - a
            }
            if (messageId != null) {
                val current = it[safeMessagesKey].orEmpty()
                val kept = if (current.size >= MAX_SAFE_MESSAGES) current.drop(current.size / 2).toSet() else current
                it[safeMessagesKey] = if (hidden) kept + messageId else kept - messageId
            }
        }
    }

    suspend fun setStripLinkTracking(enabled: Boolean) {
        context.settingsStore.edit { it[stripLinksKey] = enabled }
    }

    suspend fun setConfirmDelete(enabled: Boolean) {
        context.settingsStore.edit { it[confirmDeleteKey] = enabled }
    }

    suspend fun setAfterThreadAction(action: AfterThreadAction) {
        context.settingsStore.edit { it[afterActionKey] = action.name }
    }

    suspend fun setAttachmentDownload(mode: AttachmentDownload) {
        context.settingsStore.edit { it[attachmentDownloadKey] = mode.name }
    }

    suspend fun setSyncWindowDays(days: Int) {
        context.settingsStore.edit { it[syncWindowKey] = days }
    }

    suspend fun setBackgroundSyncMinutes(minutes: Int) {
        context.settingsStore.edit { it[backgroundSyncKey] = minutes }
    }

    /** How the message list looks; pass only what changes. */
    suspend fun setListStyle(density: ListDensity? = null, groupConversations: Boolean? = null) {
        context.settingsStore.edit {
            if (density != null) it[densityKey] = density.name
            if (groupConversations != null) it[groupKey] = groupConversations
        }
    }

    /** Drops everything stored for a removed account. */
    suspend fun forgetAccount(accountId: AccountId) {
        val id = accountId.value
        context.settingsStore.edit {
            it.remove(longPreferencesKey("notified_$id"))
            it.remove(stringPreferencesKey(ACCOUNT_NOTIFY_PREFIX + id))
            it[serverRulesKey] = it[serverRulesKey].orEmpty() - id
            if (it[defaultAccountKey] == id) it.remove(defaultAccountKey)
        }
    }

    private fun String?.toSwipe() = toEnum<SwipeAction>()

    private inline fun <reified E : Enum<E>> String?.toEnum(): E? = this?.let { runCatching { enumValueOf<E>(it) }.getOrNull() }

    private companion object {
        const val MAX_SAFE_MESSAGES = 500
        const val ACCOUNT_NOTIFY_PREFIX = "notify_mode_account_"
        const val ALIAS_SIGNATURE_PREFIX = "alias_sig_"
        const val NOTIFIED_PREFIX = "notified_"
        const val MAX_PORT = 65_535
    }
}
