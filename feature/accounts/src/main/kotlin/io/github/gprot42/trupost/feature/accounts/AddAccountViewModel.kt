package io.github.gprot42.trupost.feature.accounts

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.Redactor
import io.github.gprot42.trupost.core.data.SyncScheduler
import io.github.gprot42.trupost.providers.gmail.GmailAccountSetup
import io.github.gprot42.trupost.providers.graph.GraphAccountSetup
import io.github.gprot42.trupost.providers.graph.MicrosoftAuth
import io.github.gprot42.trupost.providers.gmail.GmailAuthorizer
import io.github.gprot42.trupost.providers.gmail.GoogleBrowserAuth
import io.github.gprot42.trupost.providers.gmail.PlayGrant
import io.github.gprot42.trupost.providers.gmail.PlayServicesException
import net.openid.appauth.AuthorizationException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.io.IOException
import javax.inject.Inject

enum class AddAccountError { NO_PLAY_SERVICES, OAUTH_NOT_CONFIGURED, MICROSOFT_NOT_CONFIGURED, GMAIL_API_DISABLED, NETWORK, UNKNOWN }

/** [detail] is the technical reason behind [error] (status code, server reply), shown so it can be reported. */
data class AddAccountUiState(
    val working: Boolean = false,
    val error: AddAccountError? = null,
    val detail: String? = null,
    /** False on phones without Google Play services, where one-tap Google sign-in can't work. */
    val googleAvailable: Boolean = true,
    /** Google sign-in in the browser is set up for this build, so Google works without Play services too. */
    val googleInBrowser: Boolean = false,
    /** Outlook sign-in is set up for this build (it needs the app registered with Microsoft). */
    val microsoftAvailable: Boolean = true,
)

sealed interface AddAccountEvent {
    data class LaunchConsent(val intentSender: IntentSender) : AddAccountEvent
    data class LaunchMicrosoft(val intent: Intent) : AddAccountEvent
    data class LaunchGoogleBrowser(val intent: Intent) : AddAccountEvent
    data object Done : AddAccountEvent
}

@HiltViewModel
class AddAccountViewModel @Inject constructor(
    private val authorizer: GmailAuthorizer,
    private val setup: GmailAccountSetup,
    private val scheduler: SyncScheduler,
    private val microsoft: MicrosoftAuth,
    private val graphSetup: GraphAccountSetup,
    private val googleBrowser: GoogleBrowserAuth,
) : ViewModel() {

    private val _state = MutableStateFlow(fresh())
    val state: StateFlow<AddAccountUiState> = _state.asStateFlow()

    private val _events = Channel<AddAccountEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private fun fresh() = AddAccountUiState(
        googleAvailable = authorizer.isAvailable,
        googleInBrowser = googleBrowser.isConfigured,
        microsoftAvailable = microsoft.isConfigured,
    )

    fun addGmail() {
        if (!authorizer.isAvailable) {
            MailLog.i(TAG, "google: no Google Play services on this phone")
            // Without Play services the browser is the way in, if this build has it set up.
            if (googleBrowser.isConfigured) addGmailInBrowser() else _state.value = fresh().copy(error = AddAccountError.NO_PLAY_SERVICES)
            return
        }
        signInWithGoogle()
    }

    /** Google's sign-in page in the phone's browser: works with or without Google Play services. */
    fun addGmailInBrowser() = launchWorking("google browser") {
        MailLog.i(TAG, "google: opening the browser sign-in")
        _events.send(AddAccountEvent.LaunchGoogleBrowser(googleBrowser.signInIntent()))
    }

    fun onGoogleBrowserResult(resultCode: Int, data: Intent?) {
        MailLog.i(TAG, "google: browser sign-in closed; resultCode=$resultCode hasData=${data != null}")
        if (resultCode != Activity.RESULT_OK || data == null) {
            _state.value = fresh()
            return
        }
        launchWorking("google browser") {
            val session = googleBrowser.completeSignIn(data)
            MailLog.i(TAG, "google: browser sign-in approved; reading the Gmail profile")
            val accountId = setup.complete(googleBrowser.accessTokenOf(session))
            googleBrowser.save(accountId.value, session)
            scheduler.syncNow()
            _state.value = fresh()
            _events.send(AddAccountEvent.Done)
        }
    }

    private fun signInWithGoogle() = launchWorking("google") {
        MailLog.i(TAG, "google: asking Play services for Gmail access")
        when (val grant = authorizer.authorize()) {
            is PlayGrant.NeedsConsent -> {
                MailLog.i(TAG, "google: answered; consent needed")
                _events.send(AddAccountEvent.LaunchConsent(grant.intentSender))
            }
            is PlayGrant.Token -> {
                MailLog.i(TAG, "google: answered with a token")
                finish(grant.accessToken)
            }
        }
    }

    fun onConsentResult(resultCode: Int, data: Intent?) {
        MailLog.i(TAG, "google: consent screen closed; resultCode=$resultCode hasData=${data != null}")
        // Backing out is not an error, but Google also closes the screen this way when it refuses the app,
        // and then the reason is in the result.
        val grant = try {
            authorizer.resultFromIntent(data)
        } catch (e: PlayServicesException) {
            if (resultCode == Activity.RESULT_OK || e.reason != PlayServicesException.Reason.CANCELLED) {
                failed("google consent", e)
            } else {
                MailLog.i(TAG, "google: cancelled by the user (${describe(e)})")
                _state.value = fresh()
            }
            return
        }
        if (resultCode != Activity.RESULT_OK || grant !is PlayGrant.Token) {
            MailLog.i(TAG, "google: closed without a token")
            _state.value = fresh()
            return
        }
        MailLog.i(TAG, "google: consent given; scopes=${grant.grantedScopes}")
        launchWorking("google") { finish(grant.accessToken) }
    }

    fun addMicrosoft() {
        if (!microsoft.isConfigured) {
            _state.value = fresh().copy(error = AddAccountError.MICROSOFT_NOT_CONFIGURED)
            return
        }
        launchWorking("microsoft") { _events.send(AddAccountEvent.LaunchMicrosoft(microsoft.signInIntent())) }
    }

    fun onMicrosoftResult(resultCode: Int, data: Intent?) {
        MailLog.i(TAG, "microsoft: sign-in closed; resultCode=$resultCode hasData=${data != null}")
        if (resultCode != Activity.RESULT_OK || data == null) {
            _state.value = fresh()
            return
        }
        launchWorking("microsoft") {
            graphSetup.complete(microsoft.completeSignIn(data))
            scheduler.syncNow()
            _state.value = fresh()
            _events.send(AddAccountEvent.Done)
        }
    }

    private suspend fun finish(accessToken: String) {
        MailLog.i(TAG, "google: token received; reading the Gmail profile")
        setup.complete(accessToken)
        MailLog.i(TAG, "google: account saved; starting first sync")
        scheduler.syncNow()
        _state.value = fresh()
        _events.send(AddAccountEvent.Done)
    }

    private fun launchWorking(what: String, block: suspend () -> Unit) {
        _state.value = fresh().copy(working = true)
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(what, e)
            }
        }
    }

    private fun failed(what: String, e: Exception) {
        val detail = describe(e)
        MailLog.w(TAG, "$what failed: ${classify(e)}: $detail", e)
        _state.value = fresh().copy(error = classify(e), detail = detail)
    }

    /** The technical reason in one line: Play services status, or the HTTP status and what the server replied. */
    private fun describe(e: Exception): String = Redactor.redact(
        when (e) {
            is PlayServicesException -> e.message.orEmpty()
            is AuthorizationException -> "Google sign-in error ${e.code} (${e.error ?: "no code"}): ${e.errorDescription ?: e.message}"
            is HttpException -> {
                val reply = runCatching { e.response()?.errorBody()?.string() }.getOrNull().orEmpty()
                "HTTP ${e.code()} from ${e.response()?.raw()?.request?.url?.host}: ${reply.replace(Regex("\\s+"), " ")}"
            }
            else -> "${e.javaClass.simpleName}: ${e.message}"
        },
    ).take(DETAIL_LENGTH)

    private fun classify(e: Exception): AddAccountError = when {
        e is PlayServicesException -> when (e.reason) {
            PlayServicesException.Reason.NOT_AVAILABLE -> AddAccountError.NO_PLAY_SERVICES
            PlayServicesException.Reason.NOT_REGISTERED -> AddAccountError.OAUTH_NOT_CONFIGURED
            PlayServicesException.Reason.TRANSIENT -> AddAccountError.NETWORK
            PlayServicesException.Reason.CANCELLED, PlayServicesException.Reason.OTHER -> AddAccountError.UNKNOWN
        }
        e is HttpException && e.code() == 403 -> AddAccountError.GMAIL_API_DISABLED
        e is IOException -> AddAccountError.NETWORK
        else -> AddAccountError.UNKNOWN
    }

    private companion object {
        const val TAG = "AddAccount"
        const val DETAIL_LENGTH = 400
    }
}
