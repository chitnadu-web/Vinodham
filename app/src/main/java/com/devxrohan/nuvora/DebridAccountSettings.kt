package com.devxrohan.nuvora

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun debridAccountContent(service: DebridService): LazyListScope.() -> Unit {
    val account by service.account.collectAsState()
    val scope = rememberCoroutineScope()
    var managing by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var provider by remember { mutableStateOf(DebridProvider.Real) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun submit(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Couldn't verify or update the debrid account." }
            finally { busy = false }
        }
    }
    if (editing) {
        fun close() { editing = false; key = "" }
        AlertDialog(
            onDismissRequest = ::close,
            title = { Text(appStringResource(R.string.app_text_connect_debrid_account)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DebridProvider.entries.forEach { option ->
                        CatalogChoiceChip(selected = provider == option, onClick = { provider = option },
                            label = { Text(option.label) })
                    }
                    OutlinedTextField(key, { key = it }, Modifier.remoteTextField(), label = { Text(appStringResource(R.string.app_text_api_key)) },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    Text(appStringResource(R.string.app_text_playing_a_magnet_sends_it_to_your_selected_account))
                }
            },
            confirmButton = {
                DialogActionButton(enabled = key.isNotBlank(), onClick = {
                    val selected = provider
                    val apiKey = key
                    close()
                    submit { service.connect(selected, apiKey) }
                }, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(R.string.app_text_connect)) }
            },
            dismissButton = { DialogActionButton(onClick = ::close) { Text(appStringResource(R.string.nuvora_cancel)) } },
        )
    }
    if (managing) {
        ConnectedAccountDialog(account?.provider?.label ?: "Debrid", close = { managing = false },
            verify = service::verify, disconnect = service::disconnect)
    }
    return {
        item(key = "debrid-account") {
            val current = account
            SettingsGroup("Debrid") {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                SettingsTile(current?.provider?.label ?: "Debrid account",
                    if (busy) "Checking account…" else current?.username ?: "Optional torrent playback account") {
                    if (!busy) {
                        if (current != null) managing = true
                        else { editing = true; error = null }
                    }
                }
            }
        }
    }
}
