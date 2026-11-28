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
import net.openid.appauth.AuthorizationException
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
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

    private fun fresh() = AddAccountUiState(googleAvailable = authorizer.isAvailable, googleInBrowser = googleBrowser.isConfigured)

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
        val result = authorizer.authorize()
        val pending = result.pendingIntent
        MailLog.i(TAG, "google: answered; consentNeeded=${result.hasResolution()} token=${result.accessToken != null}")
        if (result.hasResolution() && pending != null) {
            _events.send(AddAccountEvent.LaunchConsent(pending.intentSender))
        } else {
            finish(checkNotNull(result.accessToken) { "Play services gave neither a consent screen nor a token" })
        }
    }

    fun onConsentResult(resultCode: Int, data: Intent?) {
        MailLog.i(TAG, "google: consent screen closed; resultCode=$resultCode hasData=${data != null}")
        if (resultCode != Activity.RESULT_OK) {
            // Backing out is not an error, but Google also closes the screen this way when it refuses the app,
            // and then the reason is in the result.
            val refusal = runCatching { authorizer.resultFromIntent(data) }.exceptionOrNull() as? Exception
            if (refusal == null || (refusal is ApiException && refusal.statusCode == CommonStatusCodes.CANCELED)) {
                MailLog.i(TAG, "google: cancelled by the user (${refusal?.let(::describe) ?: "no reason given"})")
                _state.value = fresh()
            } else {
                failed("google consent", refusal)
            }
            return
        }
        launchWorking("google") {
            val result = authorizer.resultFromIntent(data)
            MailLog.i(TAG, "google: consent given; token=${result.accessToken != null} scopes=${result.grantedScopes}")
            finish(checkNotNull(result.accessToken) { "consent given but Play services returned no token" })
        }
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
            is ApiException ->
                "Google Play services status ${e.statusCode} (${CommonStatusCodes.getStatusCodeString(e.statusCode)})" +
                    e.status.statusMessage?.let { ": $it" }.orEmpty()
            is AuthorizationException -> "Google sign-in error ${e.code} (${e.error ?: "no code"}): ${e.errorDescription ?: e.message}"
            is HttpException -> {
                val reply = runCatching { e.response()?.errorBody()?.string() }.getOrNull().orEmpty()
                "HTTP ${e.code()} from ${e.response()?.raw()?.request?.url?.host}: ${reply.replace(Regex("\\s+"), " ")}"
            }
            else -> "${e.javaClass.simpleName}: ${e.message}"
        },
    ).take(DETAIL_LENGTH)

    private fun classify(e: Exception): AddAccountError = when {
        e is ApiException && e.statusCode in NO_PLAY_SERVICES -> AddAccountError.NO_PLAY_SERVICES
        // DEVELOPER_ERROR: no Android OAuth client matches this package name + signing SHA-1.
        e is ApiException && e.statusCode == CommonStatusCodes.DEVELOPER_ERROR -> AddAccountError.OAUTH_NOT_CONFIGURED
        // The same thing as reported after the account is picked: status 8 with this marker in the message.
        e is ApiException && e.status.statusMessage.orEmpty().contains(UNREGISTERED) -> AddAccountError.OAUTH_NOT_CONFIGURED
        e is ApiException && e.statusCode == CommonStatusCodes.NETWORK_ERROR -> AddAccountError.NETWORK
        e is HttpException && e.code() == 403 -> AddAccountError.GMAIL_API_DISABLED
        e is IOException -> AddAccountError.NETWORK
        else -> AddAccountError.UNKNOWN
    }

    private companion object {
        const val TAG = "AddAccount"
        const val DETAIL_LENGTH = 400
        val NO_PLAY_SERVICES = setOf(
            CommonStatusCodes.API_NOT_CONNECTED,
            ConnectionResult.SERVICE_MISSING,
            ConnectionResult.SERVICE_DISABLED,
            ConnectionResult.SERVICE_INVALID,
        )
        const val UNREGISTERED = "UNREGISTERED_ON_API_CONSOLE"
    }
}
