package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.providers.carddav.AddAddressBookResult
import io.github.gprot42.trupost.providers.carddav.AddressBook
import io.github.gprot42.trupost.providers.carddav.AddressBooks
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AddressBookViewModel @Inject constructor(private val addressBooks: AddressBooks) : ViewModel() {
    val books: StateFlow<List<AddressBook>> = addressBooks.books.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()

    private val _result = MutableStateFlow<AddAddressBookResult?>(null)
    val result: StateFlow<AddAddressBookResult?> = _result.asStateFlow()

    fun add(server: String, username: String, password: String, accountId: String?, onAdded: () -> Unit) = viewModelScope.launch {
        _working.value = true
        val outcome = addressBooks.add(server, username, password, accountId)
        _working.value = false
        _result.value = outcome
        if (outcome is AddAddressBookResult.Added) onAdded()
    }

    fun clearResult() {
        _result.value = null
    }

    fun remove(id: String) = viewModelScope.launch { addressBooks.remove(id) }

    fun setPassword(id: String, password: String) = viewModelScope.launch {
        _working.value = true
        addressBooks.setPassword(id, password)
        _working.value = false
    }

    fun syncNow() = viewModelScope.launch {
        _working.value = true
        addressBooks.syncAll(force = true)
        _working.value = false
    }
}

/** Address books on CardDAV servers: added here, used for address suggestions while writing. */
@Composable
internal fun AddressBookGroup(accounts: List<Account>, viewModel: AddressBookViewModel = hiltViewModel()) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    val result by viewModel.result.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var askingPassword by remember { mutableStateOf<AddressBook?>(null) }
    val remove = stringResource(R.string.settings_remove)
    SettingsGroup(stringResource(R.string.carddav_title), footer = stringResource(R.string.carddav_footer)) {
        books.forEach { book ->
            row {
                SettingRow(
                    title = book.name,
                    subtitle = bookStatus(book),
                    trailing = { TextButton(onClick = { viewModel.remove(book.id) }) { Text(remove) } },
                    // A refused or missing password is fixed by giving it again.
                    onClick = { if (book.lastError == AddressBooks.WRONG_PASSWORD) askingPassword = book },
                )
            }
        }
        row {
            SettingRow(
                title = stringResource(R.string.carddav_add),
                subtitle = stringResource(R.string.carddav_add_detail),
                enabled = !working,
                onClick = { adding = true },
            )
        }
        if (books.isNotEmpty()) {
            row {
                SettingRow(
                    title = stringResource(if (working) R.string.carddav_syncing else R.string.carddav_sync),
                    enabled = !working,
                    onClick = viewModel::syncNow,
                )
            }
        }
    }
    askingPassword?.let { book ->
        PasswordDialog(book, onSave = { viewModel.setPassword(book.id, it); askingPassword = null }, onDismiss = { askingPassword = null })
    }
    if (adding) {
        AddAddressBookDialog(
            accounts = accounts.filter { it.provider in setOf(Provider.IMAP, Provider.POP3, Provider.JMAP) },
            working = working,
            result = result,
            onAdd = { server, user, password, account -> viewModel.add(server, user, password, account) { adding = false } },
            onDismiss = {
                adding = false
                viewModel.clearResult()
            },
        )
    }
}

@Composable
private fun PasswordDialog(book: AddressBook, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(book.name) },
        text = {
            OutlinedTextField(
                value = password, onValueChange = { password = it }, label = { Text(stringResource(R.string.carddav_password)) },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(password) }, enabled = password.isNotEmpty()) { Text(stringResource(R.string.carddav_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun bookStatus(book: AddressBook): String {
    val error = book.lastError
    return when {
        error == AddressBooks.WRONG_PASSWORD -> stringResource(R.string.carddav_needs_password)
        error != null -> stringResource(R.string.carddav_sync_failed, error)
        book.lastSyncAtMillis == null -> stringResource(R.string.carddav_not_synced)
        else -> pluralStringResource(R.plurals.carddav_cards, book.cards, book.cards, book.server)
    }
}

@Composable
private fun AddAddressBookDialog(
    accounts: List<Account>,
    working: Boolean,
    result: AddAddressBookResult?,
    onAdd: (server: String, username: String, password: String, accountId: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var server by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var fromAccount by remember { mutableStateOf<Account?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.carddav_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                if (accounts.isNotEmpty()) {
                    Text(stringResource(R.string.carddav_from_account), style = MaterialTheme.typography.labelLarge)
                    accounts.forEach { a ->
                        FilterChip(
                            selected = fromAccount?.id == a.id,
                            onClick = {
                                fromAccount = a
                                server = AddressBooks.serverFor(a.email)
                                username = a.email
                            },
                            label = { Text(a.email) },
                        )
                    }
                }
                OutlinedTextField(
                    value = server, onValueChange = { server = it }, label = { Text(stringResource(R.string.carddav_server)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username, onValueChange = { username = it }, label = { Text(stringResource(R.string.carddav_username)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password, onValueChange = { password = it },
                    label = { Text(stringResource(R.string.carddav_password)) },
                    supportingText = fromAccount?.let { { Text(stringResource(R.string.carddav_password_from_account)) } },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                )
                resultText(result)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val ready = server.isNotBlank() && username.isNotBlank() && (password.isNotEmpty() || fromAccount != null)
            TextButton(onClick = { onAdd(server, username, password, fromAccount?.id?.value) }, enabled = ready && !working) {
                Text(stringResource(if (working) R.string.carddav_adding else R.string.carddav_add_button))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun resultText(result: AddAddressBookResult?): String? = when (result) {
    AddAddressBookResult.WrongPassword -> stringResource(R.string.carddav_wrong_password)
    AddAddressBookResult.NoneFound -> stringResource(R.string.carddav_none_found)
    is AddAddressBookResult.Failed -> stringResource(R.string.carddav_failed, result.reason)
    is AddAddressBookResult.Added, null -> null
}
