package io.github.gprot42.trupost

import android.app.Activity
import android.nfc.NfcAdapter
import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.DialogProperties
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPrompt
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPrompt.Notice
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPrompt.Stage
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPurpose
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeys
import io.github.gprot42.trupost.core.designsystem.theme.Space

/** Shows the security-key prompt whenever something is waiting for the key; not over the app lock. */
@Composable
internal fun SecurityKeyPromptHost(keys: SecurityKeys, hidden: Boolean) {
    val prompt by keys.prompt.collectAsState()
    val shown = prompt ?: return
    if (!hidden) SecurityKeyPromptDialog(shown, keys::enterPin, keys::cancel)
}

/**
 * The one security-key prompt: PIN, then "hold your key to the phone or plug it in", then "keep holding". Shown
 * wherever the person is when something needs the key.
 */
@Composable
internal fun SecurityKeyPromptDialog(prompt: SecurityKeyPrompt, onPin: (CharArray) -> Unit, onCancel: () -> Unit) {
    var pin by remember(prompt.stage, prompt.triesLeft) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val submit = {
        if (pin.length >= MinPin) {
            onPin(pin.toCharArray())
            pin = ""
        }
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(titleOf(prompt.purpose))) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                prompt.notice?.let { Text(stringResource(noticeText(it)), color = MaterialTheme.colorScheme.error) }
                when (prompt.stage) {
                    Stage.PIN -> {
                        prompt.triesLeft?.let {
                            Text(stringResource(R.string.security_key_wrong_pin, it), color = MaterialTheme.colorScheme.error)
                        }
                        OutlinedTextField(
                            value = pin,
                            onValueChange = { pin = it.filter(Char::isDigit).take(MaxPin) },
                            label = { Text(stringResource(R.string.security_key_pin)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    }
                    Stage.PRESENT -> Text(stringResource(R.string.security_key_present))
                    Stage.WORKING -> {
                        Text(stringResource(R.string.security_key_working))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Stage.BLOCKED -> Text(stringResource(R.string.security_key_blocked))
                }
            }
        },
        confirmButton = {
            if (prompt.stage == Stage.PIN) {
                TextButton(onClick = submit, enabled = pin.length >= MinPin) { Text(stringResource(R.string.security_key_continue)) }
            }
        },
        dismissButton = {
            if (prompt.stage != Stage.WORKING) {
                TextButton(onClick = onCancel) {
                    Text(stringResource(if (prompt.stage == Stage.BLOCKED) R.string.security_key_close else R.string.security_key_cancel))
                }
            }
        },
    )
}

private fun titleOf(purpose: SecurityKeyPurpose) = when (purpose) {
    SecurityKeyPurpose.SET_UP -> R.string.security_key_title_set_up
    SecurityKeyPurpose.OPEN_MESSAGE -> R.string.security_key_title_open
    SecurityKeyPurpose.OPEN_DRAFT -> R.string.security_key_title_draft
    SecurityKeyPurpose.SEND -> R.string.security_key_title_send
}

private fun noticeText(notice: Notice) = when (notice) {
    Notice.WRONG_KEY -> R.string.security_key_wrong_key
    Notice.CONNECTION_LOST -> R.string.security_key_lost
    Notice.NOT_OPENPGP -> R.string.security_key_not_openpgp
    Notice.USB_REFUSED -> R.string.security_key_usb_refused
}

/** OpenPGP cards require at least six digits for the user PIN; most allow up to 127 characters. */
private const val MinPin = 6
private const val MaxPin = 64

/**
 * While a prompt is up, NFC tags come to the app instead of starting other apps, and smartcards among them are
 * handed to [SecurityKeys]. Android turns reader mode off by itself when the app leaves the screen.
 */
internal fun Activity.listenForSecurityKeys(keys: SecurityKeys, on: Boolean) {
    val adapter = NfcAdapter.getDefaultAdapter(this) ?: return
    if (on) {
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
        adapter.enableReaderMode(this, keys::nfcTag, flags, Bundle())
    } else {
        adapter.disableReaderMode(this)
    }
}
