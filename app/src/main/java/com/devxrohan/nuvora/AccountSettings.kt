package com.devxrohan.nuvora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun accountSettingsContent(accounts: TrackingAccounts): LazyListScope.() -> Unit {
    val connected by accounts.sessions.collectAsState()
    val scope = rememberCoroutineScope()
    val animeContent = animeTrackingSettings(accounts.anime)
    val debridContent = debridAccountContent(accounts.debrid)
    val signIn = remember(accounts) { TrackerSignInRunner(accounts) }
    var managing by remember { mutableStateOf<Tracker?>(null) }
    var editing by remember { mutableStateOf<Tracker?>(null) }
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var waiting by remember { mutableStateOf<Pair<Tracker, DeviceCode>?>(null) }
    var currentJob by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun start(service: Tracker, credentials: TrackerCredentials) {
        busy = true
        error = null
        currentJob = scope.launch {
            try {
                signIn.signIn(service, credentials) { waiting = service to it }
                waiting = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                waiting = null
                error = failure.message ?: "Couldn't sign in"
            } finally {
                busy = false
            }
        }
    }

    val content: LazyListScope.() -> Unit = {
        item {
            SettingsGroup(appStringResource(R.string.app_text_tracking_services)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp)) }
                Tracker.entries.forEach { service ->
                    SettingsTile(service.label, if (service in connected) "Connected" else "Connect your account") {
                        if (!busy) {
                            if (service in connected) managing = service
                            else {
                                val saved = accounts.credentials(service)
                                id = saved.clientId
                                secret = saved.secret
                                editing = service
                            }
                        }
                    }
                    HorizontalDivider()
                }
                animeContent()
            }
        }
        debridContent(this)
    }

    managing?.let { service ->
        ConnectedAccountDialog(service.label, close = { managing = null },
            verify = { accounts.verify(service) }, disconnect = { accounts.disconnect(service) })
    }
    editing?.let { service ->
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(appStringResource(R.string.ui_connect_account, service.label)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(id, { id = it }, modifier = Modifier.remoteTextField(),
                    label = { Text(appStringResource(R.string.app_text_client_id)) }, singleLine = true)
                if (service == Tracker.Trakt) OutlinedTextField(secret, { secret = it }, label = { Text(appStringResource(R.string.app_text_client_secret)) },
                    modifier = Modifier.remoteTextField(), singleLine = true, visualTransformation = PasswordVisualTransformation())
            }
        }, confirmButton = {
            DialogActionButton(enabled = id.isNotBlank() && (service != Tracker.Trakt || secret.isNotBlank()), onClick = {
                val credentials = TrackerCredentials(id, secret)
                editing = null
                start(service, credentials)
            }) { Text(appStringResource(R.string.setup_next)) }
        }, dismissButton = { DialogActionButton(onClick = { editing = null }) { Text(appStringResource(R.string.nuvora_cancel)) } })
    }

    waiting?.let { (service, code) ->
        fun cancel() {
            currentJob?.cancel()
            waiting = null
        }
        TrackingAuthorizationDialog(service, code, ::cancel)
    }
    return content

}


@Composable
internal fun ConnectedAccountDialog(
    account: String,
    close: () -> Unit,
    verify: suspend () -> Unit,
    disconnect: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(account) { mutableStateOf(false) }
    val connectedLabel = appStringResource(R.string.tracker_account_connected)
    val verifiedLabel = appStringResource(R.string.tracker_account_verified)
    var status by remember(account) { mutableStateOf(connectedLabel) }
    fun submit(verifyOnly: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (verifyOnly) {
                    verify()
                    status = verifiedLabel
                } else {
                    disconnect()
                    close()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = failure.message ?: "Couldn't update this account."
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(account) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(status)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                DialogActionButton(onClick = { submit(false) }, enabled = !busy) { Text("Disconnect") }
            }
        },
        confirmButton = {
            DialogActionButton(onClick = { submit(true) }, enabled = !busy) { Text(appStringResource(R.string.tracker_check_connection)) }
        },
        dismissButton = {
            DialogActionButton(onClick = close, enabled = !busy) {
                Text(appStringResource(R.string.nuvora_cancel))
            }
        },
    )
}
