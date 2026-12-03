package io.github.gprot42.trupost.feature.settings

import androidx.compose.runtime.LaunchedEffect
import android.text.format.Formatter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.gprot42.trupost.core.data.AppInfo
import io.github.gprot42.trupost.core.data.AttachmentDownload
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Tint
import io.github.gprot42.trupost.core.security.DeviceAuth

/** The categories on the settings home screen, in the order shown. */
enum class SettingsPage(@StringRes val titleRes: Int, val icon: ImageVector) {
    APPEARANCE(R.string.settings_appearance, MailIcons.Sun),
    INBOX(R.string.settings_page_inbox, MailIcons.Inbox),
    NOTIFICATIONS(R.string.settings_notifications, MailIcons.Bell),
    PRIVACY(R.string.settings_page_privacy, MailIcons.ShieldCheck),
    MASKED(R.string.masked_title, MailIcons.Shield),
    SENDING(R.string.settings_sending, MailIcons.Send),
    AI(R.string.settings_page_ai, MailIcons.Sparkle),
    SYNC(R.string.settings_sync, MailIcons.Sync),
    ABOUT(R.string.settings_about, MailIcons.Info),
}

/** Each category has its own colour, so the home screen can be scanned by colour as well as by word. */
@Composable
internal fun SettingsPage.tint(): Tint = when (this) {
    SettingsPage.APPEARANCE -> MailTheme.colors.packages
    SettingsPage.INBOX -> Tint(MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer)
    SettingsPage.NOTIFICATIONS -> MailTheme.colors.bills
    SettingsPage.PRIVACY -> MailTheme.colors.protection
    SettingsPage.MASKED -> MailTheme.colors.protection
    SettingsPage.SENDING -> MailTheme.colors.travel
    SettingsPage.AI -> MailTheme.colors.packages
    SettingsPage.SYNC -> Tint(MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer)
    SettingsPage.ABOUT -> Tint(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceContainerHigh)
}

/** What's currently set on a page, in a few words, so most questions are answered without opening it. */
@Composable
internal fun pageSummary(page: SettingsPage, state: SettingsUiState, appInfo: AppInfo): String {
    val s = state.settings
    val dot = " · "
    return when (page) {
        SettingsPage.APPEARANCE -> stringResource(R.string.settings_summary_theme, stringResource(s.theme.labelRes()))
        SettingsPage.INBOX -> stringResource(R.string.settings_summary_swipes, stringResource(s.swipeLeft.labelRes()), stringResource(s.swipeRight.labelRes()))
        SettingsPage.NOTIFICATIONS -> stringResource(s.notifyMode.labelRes()) + dot +
            stringResource(if (s.quietHoursEnabled) R.string.settings_summary_quiet_on else R.string.settings_summary_quiet_off)
        SettingsPage.PRIVACY -> stringResource(if (s.appLockEnabled) R.string.settings_summary_lock_on else R.string.settings_summary_lock_off) + dot +
            stringResource(if (s.screenerEnabled) R.string.settings_summary_screener_on else R.string.settings_summary_screener_off)
        SettingsPage.MASKED -> stringResource(R.string.masked_summary)
        SettingsPage.SENDING -> stringResource(
            R.string.settings_summary_undo,
            pluralStringResource(R.plurals.settings_seconds, s.undoSendSeconds, s.undoSendSeconds),
        )
        // The AI page shows its own state; the home row says what it's for.
        SettingsPage.AI -> stringResource(R.string.settings_summary_ai)
        SettingsPage.SYNC -> stringResource(windowLabelRes(s.syncWindowDays)) + dot + stringResource(checkLabelRes(s.backgroundSyncMinutes))
        SettingsPage.ABOUT -> stringResource(R.string.settings_summary_version, appInfo.versionName)
    }
}

/** Everything search can find: a setting's name, the page it's on, and other words people might type for it. */
internal object SettingsIndex {
    data class Entry(@StringRes val titleRes: Int, val page: SettingsPage, @StringRes val keywordsRes: Int? = null)

    val entries = listOf(
        Entry(R.string.settings_theme, SettingsPage.APPEARANCE, R.string.settings_keywords_theme),
        Entry(R.string.settings_swipe_left, SettingsPage.INBOX, R.string.settings_keywords_swipe),
        Entry(R.string.settings_swipe_right, SettingsPage.INBOX, R.string.settings_keywords_swipe),
        Entry(R.string.settings_density, SettingsPage.INBOX, R.string.settings_keywords_density),
        Entry(R.string.settings_sender_pictures, SettingsPage.INBOX, R.string.settings_keywords_sender_pictures),
        Entry(R.string.settings_grouping, SettingsPage.INBOX, R.string.settings_keywords_grouping),
        Entry(R.string.settings_message_buttons, SettingsPage.INBOX, R.string.settings_keywords_message_buttons),
        Entry(R.string.settings_after_action, SettingsPage.INBOX),
        Entry(R.string.settings_confirm_delete, SettingsPage.INBOX, R.string.settings_keywords_confirm),
        Entry(R.string.settings_rules, SettingsPage.INBOX, R.string.settings_keywords_rules),
        Entry(R.string.settings_notify_for, SettingsPage.NOTIFICATIONS, R.string.settings_keywords_notify),
        Entry(R.string.settings_quiet_hours, SettingsPage.NOTIFICATIONS, R.string.settings_keywords_quiet),
        Entry(R.string.settings_sound_all, SettingsPage.NOTIFICATIONS, R.string.settings_keywords_sound),
        Entry(R.string.settings_app_lock, SettingsPage.PRIVACY, R.string.settings_keywords_lock),
        Entry(R.string.settings_screener_toggle, SettingsPage.PRIVACY, R.string.settings_keywords_screener),
        Entry(R.string.settings_remote_images, SettingsPage.PRIVACY, R.string.settings_keywords_images),
        Entry(R.string.net_route, SettingsPage.PRIVACY, R.string.settings_keywords_network),
        Entry(R.string.settings_strip_links, SettingsPage.PRIVACY, R.string.settings_keywords_links),
        Entry(R.string.enc_title, SettingsPage.PRIVACY, R.string.settings_keywords_encryption),
        Entry(R.string.settings_vips, SettingsPage.PRIVACY),
        Entry(R.string.settings_blocked, SettingsPage.PRIVACY),
        Entry(R.string.settings_image_senders, SettingsPage.PRIVACY),
        Entry(R.string.masked_title, SettingsPage.MASKED, R.string.masked_keywords),
        Entry(R.string.settings_default_account, SettingsPage.SENDING, R.string.settings_keywords_default),
        Entry(R.string.settings_undo_send, SettingsPage.SENDING),
        Entry(R.string.settings_smart_replies, SettingsPage.SENDING, R.string.settings_keywords_replies),
        Entry(R.string.settings_page_ai, SettingsPage.AI, R.string.settings_keywords_ai),
        Entry(R.string.settings_keep_mail, SettingsPage.SYNC, R.string.settings_keywords_window),
        Entry(R.string.backup_title, SettingsPage.SYNC, R.string.settings_keywords_backup),
        Entry(R.string.settings_check_mail, SettingsPage.SYNC, R.string.settings_keywords_check),
        Entry(R.string.settings_download_attachments, SettingsPage.SYNC, R.string.settings_keywords_attachments),
        Entry(R.string.settings_version, SettingsPage.ABOUT),
        Entry(R.string.settings_privacy_policy, SettingsPage.ABOUT),
        Entry(R.string.settings_licences, SettingsPage.ABOUT),
    )
}

@Composable
internal fun SettingsPageContent(
    page: SettingsPage,
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    nav: SettingsNav,
    onDialog: (SettingsDialog) -> Unit,
) {
    when (page) {
        SettingsPage.APPEARANCE -> AppearancePage(state, onDialog, viewModel::setDarkMessages)
        SettingsPage.INBOX -> InboxPage(state, viewModel, onDialog, nav.onOpenRules)
        SettingsPage.NOTIFICATIONS -> NotificationsPage(state, viewModel, onDialog)
        SettingsPage.PRIVACY -> PrivacyPage(state, viewModel, onDialog)
        SettingsPage.MASKED -> MaskedAddressesPage()
        SettingsPage.SENDING -> SendingPage(state, viewModel, onDialog)
        SettingsPage.AI -> AiSettingsPage()
        SettingsPage.SYNC -> SyncPage(state, onDialog, viewModel)
        SettingsPage.ABOUT -> AboutPage(viewModel.appInfo, nav.onOpenLicences, if (viewModel.demoAvailable) ({ viewModel.loadDemo() }) else null)
    }
}

@Composable
private fun AppearancePage(state: SettingsUiState, onDialog: (SettingsDialog) -> Unit, onDarkMessages: (Boolean) -> Unit) {
    SettingsGroup {
        row {
            SettingRow(
                title = stringResource(R.string.settings_theme),
                subtitle = stringResource(state.settings.theme.labelRes()),
                icon = MailIcons.Sun,
                tint = SettingsPage.APPEARANCE.tint(),
                onClick = { onDialog(SettingsDialog.THEME) },
            )
        }
        row {
            SwitchRow(
                title = stringResource(R.string.settings_dark_messages),
                subtitle = stringResource(R.string.settings_dark_messages_detail),
                checked = state.settings.darkMessages,
                onChange = onDarkMessages,
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_text_size),
                subtitle = stringResource(R.string.settings_text_size_detail, state.settings.messageTextZoom),
                onClick = { onDialog(SettingsDialog.TEXT_SIZE) },
            )
        }
    }
}

@Composable
private fun InboxPage(state: SettingsUiState, viewModel: SettingsViewModel, onDialog: (SettingsDialog) -> Unit, onOpenRules: () -> Unit) {
    val s = state.settings
    SettingsGroup {
        row {
            SettingRow(
                title = stringResource(R.string.settings_rules),
                subtitle = stringResource(R.string.settings_rules_detail),
                chevron = true,
                onClick = onOpenRules,
            )
        }
    }
    SettingsGroup(stringResource(R.string.settings_group_list)) {
        row {
            SettingRow(
                title = stringResource(R.string.settings_density),
                subtitle = stringResource(s.density.labelRes()),
                onClick = { onDialog(SettingsDialog.DENSITY) },
            )
        }
        row {
            SwitchRow(
                title = stringResource(R.string.settings_sender_pictures),
                subtitle = stringResource(R.string.settings_sender_pictures_detail),
                checked = s.senderPictures,
                onChange = viewModel::setSenderPictures,
            )
        }
        row {
            SwitchRow(
                title = stringResource(R.string.settings_grouping),
                subtitle = stringResource(R.string.settings_grouping_detail),
                checked = s.groupConversations,
                onChange = viewModel::setGroupConversations,
            )
        }
        row { MessageButtonsRow(s.messageButtons, viewModel::setMessageButtons) }
    }
    SettingsGroup(stringResource(R.string.settings_swipe)) {
        row {
            SettingRow(
                title = stringResource(R.string.settings_swipe_left),
                subtitle = stringResource(s.swipeLeft.labelRes()),
                onClick = { onDialog(SettingsDialog.SWIPE_LEFT) },
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_swipe_right),
                subtitle = stringResource(s.swipeRight.labelRes()),
                onClick = { onDialog(SettingsDialog.SWIPE_RIGHT) },
            )
        }
    }
    SettingsGroup(stringResource(R.string.settings_group_conversations)) {
        row {
            SettingRow(
                title = stringResource(R.string.settings_after_action),
                subtitle = stringResource(s.afterThreadAction.labelRes()),
                onClick = { onDialog(SettingsDialog.AFTER) },
            )
        }
        row {
            SwitchRow(
                title = stringResource(R.string.settings_confirm_delete),
                subtitle = stringResource(R.string.settings_confirm_delete_detail),
                checked = s.confirmDelete,
                onChange = viewModel::setConfirmDelete,
            )
        }
    }
}

@Composable
private fun NotificationsPage(state: SettingsUiState, viewModel: SettingsViewModel, onDialog: (SettingsDialog) -> Unit) {
    val s = state.settings
    val context = LocalContext.current
    SettingsGroup(footer = if (state.accounts.size > 1) stringResource(R.string.settings_notify_all_accounts_hint) else null) {
        row {
            SettingRow(
                title = stringResource(R.string.settings_notify_for),
                subtitle = stringResource(s.notifyMode.labelRes()),
                onClick = { onDialog(SettingsDialog.NOTIFY) },
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_sound_all),
                subtitle = stringResource(R.string.settings_sound_all_detail),
                chevron = true,
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                        )
                    }
                },
            )
        }
    }
    SettingsGroup(stringResource(R.string.settings_quiet_hours)) {
        row {
            SwitchRow(
                title = stringResource(R.string.settings_quiet_hours),
                subtitle = stringResource(R.string.settings_quiet_hours_detail, hour(s.quietStart), hour(s.quietEnd)),
                checked = s.quietHoursEnabled,
                onChange = { viewModel.setQuiet(it, s.quietStart, s.quietEnd) },
            )
        }
        if (s.quietHoursEnabled) {
            row {
                SettingRow(stringResource(R.string.settings_quiet_from), hour(s.quietStart), onClick = { onDialog(SettingsDialog.QUIET_START) })
            }
            row {
                SettingRow(stringResource(R.string.settings_quiet_to), hour(s.quietEnd), onClick = { onDialog(SettingsDialog.QUIET_END) })
            }
        }
    }
}

@Composable
private fun PrivacyPage(state: SettingsUiState, viewModel: SettingsViewModel, onDialog: (SettingsDialog) -> Unit) {
    val s = state.settings
    val context = LocalContext.current
    val canLock = remember { DeviceAuth.available(context) }
    SettingsGroup(stringResource(R.string.settings_security)) {
        row {
            SwitchRow(
                title = stringResource(R.string.settings_app_lock),
                subtitle = stringResource(if (canLock) R.string.settings_app_lock_detail else R.string.settings_app_lock_unavailable),
                checked = s.appLockEnabled && canLock,
                enabled = canLock,
                onChange = { if (canLock) viewModel.setAppLock(it) },
            )
        }
        row { StorageEncryptionRow() }
        row { AttachmentEncryptionRow() }
    }
    SettingsGroup {
        row {
            SwitchRow(
                title = stringResource(R.string.settings_today_cards),
                subtitle = stringResource(R.string.settings_today_cards_detail),
                checked = s.todayCards,
                onChange = { viewModel.setTodayCards(it) },
            )
        }
    }
    SettingsGroup(stringResource(R.string.settings_group_senders)) {
        row {
            SwitchRow(
                title = stringResource(R.string.settings_screener_toggle),
                subtitle = stringResource(R.string.settings_screener_detail),
                checked = s.screenerEnabled,
                onChange = viewModel::setScreener,
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_remote_images),
                subtitle = stringResource(s.remoteImages.labelRes()) + ". " + stringResource(s.remoteImages.detailRes()),
                onClick = { onDialog(SettingsDialog.IMAGES) },
            )
        }
        row {
            SwitchRow(
                title = stringResource(R.string.settings_strip_links),
                subtitle = stringResource(R.string.settings_strip_links_detail),
                checked = s.stripLinkTracking,
                onChange = viewModel::setStripLinkTracking,
            )
        }
    }
    NetworkGroup()
    PeopleGroups(state, viewModel)
}

/** VIPs, trusted image senders and blocked senders; each list appears once it has someone in it. */
@Composable
private fun PeopleGroups(state: SettingsUiState, viewModel: SettingsViewModel) {
    val remove = stringResource(R.string.settings_remove)
    // Switching it on asks Android for the contacts permission; without it the setting stays off.
    val askContacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.setPhoneContacts(granted)
    }
    SettingsGroup {
        row {
            SwitchRow(
                title = stringResource(R.string.settings_phone_contacts),
                subtitle = stringResource(R.string.settings_phone_contacts_detail),
                checked = state.settings.phoneContacts,
                onChange = { on -> if (on) askContacts.launch(Manifest.permission.READ_CONTACTS) else viewModel.setPhoneContacts(false) },
            )
        }
    }
    AddressBookGroup(state.accounts)
    SettingsGroup(stringResource(R.string.settings_vips)) {
        state.vips.forEach { v -> row { PersonRow(v.address, remove) { viewModel.removeVip(v.address) } } }
    }
    SettingsGroup(stringResource(R.string.settings_image_senders)) {
        state.settings.imageSenders.sorted().forEach { a -> row { PersonRow(a, remove) { viewModel.forgetImageSender(a) } } }
    }
    SettingsGroup(stringResource(R.string.settings_trusted_senders)) {
        state.settings.trustedSenders.sorted().forEach { a -> row { PersonRow(a, remove) { viewModel.forgetTrustedSender(a) } } }
    }
    PgpKnownKeys(state.accounts)
    val unblock = stringResource(R.string.settings_unblock)
    SettingsGroup(stringResource(R.string.settings_blocked)) {
        state.blocked.forEach { b -> row { PersonRow(b.address, unblock) { viewModel.unblock(b.address) } } }
    }
    ServerBlocksGroup(anyBlocked = state.blocked.isNotEmpty())
    // Always shown, so an empty page still says where these lists come from.
    GroupNote(stringResource(R.string.settings_people_hint))
}

@Composable
private fun SendingPage(state: SettingsUiState, viewModel: SettingsViewModel, onDialog: (SettingsDialog) -> Unit) {
    val s = state.settings
    SettingsGroup {
        if (state.accounts.size > 1) {
            row {
                SettingRow(
                    title = stringResource(R.string.settings_default_account),
                    subtitle = state.defaultAccount?.email,
                    onClick = { onDialog(SettingsDialog.DEFAULT_ACCOUNT) },
                )
            }
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_undo_send),
                subtitle = pluralStringResource(R.plurals.settings_seconds, s.undoSendSeconds, s.undoSendSeconds),
                onClick = { onDialog(SettingsDialog.UNDO) },
            )
        }
        row {
            SwitchRow(
                title = stringResource(R.string.settings_follow_ups),
                subtitle = stringResource(R.string.settings_follow_ups_detail),
                checked = s.followUpReminders,
                onChange = viewModel::setFollowUpReminders,
            )
        }
    }
    if (viewModel.smartRepliesAvailable) {
        SettingsGroup(stringResource(R.string.settings_group_writing), footer = stringResource(R.string.settings_signature_where)) {
            row {
                SwitchRow(
                    title = stringResource(R.string.settings_smart_replies),
                    subtitle = stringResource(R.string.settings_smart_replies_detail),
                    checked = s.smartReplies,
                    onChange = viewModel::setSmartReplies,
                )
            }
        }
    }
}

@Composable
private fun SyncPage(state: SettingsUiState, onDialog: (SettingsDialog) -> Unit, viewModel: SettingsViewModel) {
    val onInstantMail: (Boolean) -> Unit = { viewModel.setInstantMail(it) }
    val s = state.settings
    SettingsGroup {
        row {
            SettingRow(
                title = stringResource(R.string.settings_keep_mail),
                subtitle = stringResource(R.string.settings_keep_mail_detail, stringResource(windowLabelRes(s.syncWindowDays))),
                onClick = { onDialog(SettingsDialog.KEEP) },
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_check_mail),
                subtitle = stringResource(checkLabelRes(s.backgroundSyncMinutes)) + ". " +
                    stringResource(if (s.backgroundSyncMinutes > 0) R.string.settings_check_detail else R.string.settings_check_open_detail),
                onClick = { onDialog(SettingsDialog.CHECK) },
            )
        }
        row {
            SwitchRow(
                title = stringResource(R.string.settings_instant),
                subtitle = stringResource(R.string.settings_instant_detail),
                checked = s.instantMail,
                onChange = onInstantMail,
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_download_attachments),
                subtitle = stringResource(s.attachmentDownload.labelRes()) +
                    if (s.attachmentDownload != AttachmentDownload.ON_TAP) ". " + stringResource(R.string.settings_download_detail) else "",
                onClick = { onDialog(SettingsDialog.DOWNLOAD) },
            )
        }
    }
    StorageGroup(state, onDialog, viewModel)
    BackupGroup()
}

/** How much space the app uses, and the two ways to get some back. */
@Composable
private fun StorageGroup(state: SettingsUiState, onDialog: (SettingsDialog) -> Unit, viewModel: SettingsViewModel) {
    LaunchedEffect(Unit) { viewModel.measureStorage() }
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    val used = state.storage
    SettingsGroup(stringResource(R.string.settings_storage), footer = stringResource(R.string.settings_storage_footer)) {
        row {
            SettingRow(
                title = stringResource(R.string.settings_storage_used, used?.let { size(it.total) } ?: "…"),
                subtitle = used?.let { stringResource(R.string.settings_storage_parts, size(it.mail), size(it.attachments), size(it.other)) },
                onClick = { viewModel.measureStorage() },
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_keep_files),
                subtitle = stringResource(keepFilesLabelRes(state.settings.attachmentKeepDays)),
                onClick = { onDialog(SettingsDialog.KEEP_FILES) },
            )
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_free_space),
                subtitle = stringResource(R.string.settings_free_space_detail, used?.let { size(it.attachments) } ?: "…"),
                onClick = { viewModel.freeUpSpace() },
            )
        }
    }
}

@Composable
private fun AboutPage(info: AppInfo, onOpenLicences: () -> Unit, onLoadDemo: (() -> Unit)?) {
    val context = LocalContext.current
    SettingsGroup(footer = stringResource(R.string.settings_about_detail)) {
        row {
            SettingRow(
                title = stringResource(R.string.settings_version),
                subtitle = stringResource(R.string.settings_version_value, info.versionName, info.versionCode),
            )
        }
        if (info.privacyPolicyUrl.isNotBlank()) {
            row {
                SettingRow(
                    title = stringResource(R.string.settings_privacy_policy),
                    subtitle = info.privacyPolicyUrl,
                    chevron = true,
                    onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.privacyPolicyUrl))) } },
                )
            }
        }
        row {
            SettingRow(
                title = stringResource(R.string.settings_licences),
                subtitle = stringResource(R.string.settings_licences_detail),
                chevron = true,
                onClick = onOpenLicences,
            )
        }
    }
    if (onLoadDemo != null) {
        var loaded by remember { mutableStateOf(false) }
        SettingsGroup(stringResource(R.string.settings_demo_group)) {
            row {
                SettingRow(
                    title = stringResource(R.string.settings_demo_load),
                    subtitle = stringResource(if (loaded) R.string.settings_demo_loaded else R.string.settings_demo_detail),
                    onClick = {
                        onLoadDemo()
                        loaded = true
                    },
                )
            }
        }
    }
}
