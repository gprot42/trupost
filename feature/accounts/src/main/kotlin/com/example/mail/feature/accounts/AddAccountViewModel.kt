package com.example.mail.feature.accounts

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.mail.core.common.MailLog
import com.example.mail.core.data.SyncScheduler
import com.example.mail.providers.gmail.GmailAccountSetup
import com.example.mail.providers.graph.GraphAccountSetup
import com.example.mail.providers.graph.MicrosoftAuth
import com.example.mail.providers.gmail.GmailAuthorizer
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.io.IOException
import javax.inject.Inject

enum class AddAccountError { OAUTH_NOT_CONFIGURED, MICROSOFT_NOT_CONFIGURED, GMAIL_API_DISABLED, NETWORK, UNKNOWN }

data class AddAccountUiState(val working: Boolean = false, val error: AddAccountError? = null)

sealed interface AddAccountEvent {
    data class LaunchConsent(val intentSender: IntentSender) : AddAccountEvent
    data class LaunchMicrosoft(val intent: Intent) : AddAccountEvent
    data object Done : AddAccountEvent
}

@HiltViewModel
class AddAccountViewModel @Inject constructor(
    private val authorizer: GmailAuthorizer,
    private val setup: GmailAccountSetup,
    private val scheduler: SyncScheduler,
    private val microsoft: MicrosoftAuth,
    private val graphSetup: GraphAccountSetup,
) : ViewModel() {

    private val _state = MutableStateFlow(AddAccountUiState())
    val state: StateFlow<AddAccountUiState> = _state.asStateFlow()

    private val _events = Channel<AddAccountEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    fun addGmail() = launchWorking {
        val result = authorizer.authorize()
        val pending = result.pendingIntent
        if (result.hasResolution() && pending != null) {
            _events.send(AddAccountEvent.LaunchConsent(pending.intentSender))
        } else {
            finish(checkNotNull(result.accessToken))
        }
    }

    fun onConsentResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK) {
            _state.value = AddAccountUiState() // user backed out: not an error
            return
        }
        launchWorking { finish(checkNotNull(authorizer.resultFromIntent(data).accessToken)) }
    }

    fun addMicrosoft() {
        if (!microsoft.isConfigured) {
            _state.value = AddAccountUiState(error = AddAccountError.MICROSOFT_NOT_CONFIGURED)
            return
        }
        launchWorking { _events.send(AddAccountEvent.LaunchMicrosoft(microsoft.signInIntent())) }
    }

    fun onMicrosoftResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            _state.value = AddAccountUiState()
            return
        }
        launchWorking {
            graphSetup.complete(microsoft.completeSignIn(data))
            scheduler.syncNow()
            _state.value = AddAccountUiState()
            _events.send(AddAccountEvent.Done)
        }
    }

    private suspend fun finish(accessToken: String) {
        setup.complete(accessToken)
        scheduler.syncNow()
        _state.value = AddAccountUiState()
        _events.send(AddAccountEvent.Done)
    }

    private fun launchWorking(block: suspend () -> Unit) {
        _state.value = AddAccountUiState(working = true)
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                MailLog.w(TAG, "add account failed", e)
                _state.value = AddAccountUiState(error = classify(e))
            }
        }
    }

    private fun classify(e: Exception): AddAccountError = when {
        // DEVELOPER_ERROR: no Android OAuth client matches this package name + signing SHA-1.
        e is ApiException && e.statusCode == CommonStatusCodes.DEVELOPER_ERROR -> AddAccountError.OAUTH_NOT_CONFIGURED
        e is ApiException && e.statusCode == CommonStatusCodes.NETWORK_ERROR -> AddAccountError.NETWORK
        e is HttpException && e.code() == 403 -> AddAccountError.GMAIL_API_DISABLED
        e is IOException -> AddAccountError.NETWORK
        else -> AddAccountError.UNKNOWN
    }

    private companion object {
        const val TAG = "AddAccount"
    }
}
