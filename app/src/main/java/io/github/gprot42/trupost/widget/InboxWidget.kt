package io.github.gprot42.trupost.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.ColorFilter
import androidx.glance.color.ColorProvider
import io.github.gprot42.trupost.core.designsystem.theme.Palette
import io.github.gprot42.trupost.MainActivity
import io.github.gprot42.trupost.R
import io.github.gprot42.trupost.core.data.MailRepository
import io.github.gprot42.trupost.core.data.MailboxListener
import io.github.gprot42.trupost.core.data.Notifier
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.ThreadSummary
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/**
 * Home-screen widget: unread conversations in the inbox, newest first. Tapping one opens it; the pencil
 * opens a new message. With the app lock on, it shows only how many are unread, never who or what.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InboxWidget : GlanceAppWidget() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun mail(): MailRepository
        fun settings(): SettingsRepository
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val deps = EntryPointAccessors.fromApplication(context, Deps::class.java)
        // A live flow, not a one-off read: while the widget session is running, update() only recomposes.
        val state = deps.settings().settings.flatMapLatest { settings ->
            val screen = if (settings.screenerEnabled) MailRepository.Screen.SCREENED_IN else MailRepository.Screen.ALL
            deps.mail().observeInbox(null, SystemLabels.INBOX, screen).map { all ->
                WidgetState(all.filter { it.isUnread }, settings.appLockEnabled)
            }
        }
        val initial = state.first()
        provideContent {
            val current by state.collectAsState(initial)
            GlanceTheme { WidgetContent(context, current.unread, current.locked) }
        }
    }

    companion object {
        suspend fun refresh(context: Context) = InboxWidget().updateAll(context)
    }
}

class InboxWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = InboxWidget()
}

@Module
@InstallIn(SingletonComponent::class)
object InboxWidgetModule {
    @Provides
    @IntoSet
    fun refreshAfterSync(@ApplicationContext context: Context): MailboxListener = MailboxListener { InboxWidget.refresh(context) }
}

private data class WidgetState(val unread: List<ThreadSummary>, val locked: Boolean)

// Same tokens as the app (core:designsystem Palette); day/night follows the system's dark theme.
private val Ink = DayNight(Palette.Light.ink, Palette.Dark.ink)
private val Muted = DayNight(Palette.Light.inkMuted, Palette.Dark.inkMuted)
private val Paper = DayNight(Palette.Light.paper, Palette.Dark.paper)
private val Accent = DayNight(Palette.Light.lagoon, Palette.Dark.lagoon)
private val OnAccent = DayNight(Palette.Light.onLagoon, Palette.Dark.onLagoon)

@Suppress("FunctionName")
private fun DayNight(day: Long, night: Long) = ColorProvider(day = Color(day), night = Color(night))

@Composable
private fun WidgetContent(context: Context, unread: List<ThreadSummary>, locked: Boolean) {
    val openApp = actionStartActivity(Intent(context, MainActivity::class.java))
    Column(GlanceModifier.fillMaxSize().background(Paper).cornerRadius(24.dp).padding(12.dp)) {
        Row(GlanceModifier.fillMaxWidth().padding(start = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight().clickable(openApp)) {
                Text(context.getString(R.string.widget_title), style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Ink))
                Text(
                    if (unread.isEmpty()) context.getString(R.string.widget_none)
                    else context.resources.getQuantityString(R.plurals.widget_unread, unread.size, unread.size),
                    style = TextStyle(fontSize = 13.sp, color = Muted),
                )
            }
            Box(
                GlanceModifier.size(48.dp).cornerRadius(24.dp).background(Accent)
                    .clickable(actionStartActivity(Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_COMPOSE, true)))
                    .semantics { contentDescription = context.getString(R.string.widget_compose) },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    ImageProvider(R.drawable.ic_widget_compose), contentDescription = null, modifier = GlanceModifier.size(22.dp),
                    colorFilter = ColorFilter.tint(OnAccent),
                )
            }
        }
        when {
            locked -> Message(context.getString(R.string.widget_locked), openApp)
            unread.isEmpty() -> Message(context.getString(R.string.widget_all_read), openApp)
            else -> LazyColumn(GlanceModifier.fillMaxSize()) {
                items(unread.take(MAX_ROWS), itemId = { it.threadId.value.hashCode().toLong() }) { t ->
                    Column(
                        GlanceModifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp).clickable(
                            actionStartActivity(Intent(context, MainActivity::class.java).putExtra(Notifier.EXTRA_THREAD_ID, t.threadId.value)),
                        ),
                    ) {
                        Text(t.latest.from.displayName, maxLines = 1, style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Ink))
                        Text(
                            t.latest.subject.ifBlank { context.getString(R.string.widget_no_subject) },
                            maxLines = 1,
                            style = TextStyle(fontSize = 13.sp, color = Ink),
                        )
                        Spacer(GlanceModifier.size(2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String, action: androidx.glance.action.Action) {
    Box(GlanceModifier.fillMaxSize().clickable(action), contentAlignment = Alignment.Center) {
        Text(text, style = TextStyle(fontSize = 14.sp, color = Muted))
    }
}

private const val MAX_ROWS = 20
