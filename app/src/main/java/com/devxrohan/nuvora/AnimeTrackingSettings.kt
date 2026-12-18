package com.devxrohan.nuvora

import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun animeTrackingSettings(accounts: AnimeTrackingAccounts): @Composable () -> Unit {
    val sessions by accounts.sessions.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var managing by remember { mutableStateOf<AnimeTracker?>(null) }
    var editing by remember { mutableStateOf<AnimeTracker?>(null) }
    var attempt by remember { mutableStateOf<MalAuthorization?>(null) }
    var client by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var requireLink by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun submit(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Couldn't update the tracking account. Check your credentials and try again." }
            finally { busy = false }
        }
    }

    editing?.let { tracker ->
        val mal = tracker == AnimeTracker.Mal
        val validClient = client.trim().matches(Regex("[A-Za-z0-9._~-]{1,256}"))
        AlertDialog(
            onDismissRequest = { editing = null; pin = ""; secret = "" },
            title = { Text(appStringResource(R.string.ui_connect_account, tracker.label)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(client, { client = it; requireLink = false }, Modifier.remoteTextField(),
                        label = { Text(appStringResource(R.string.app_text_client_id)) }, singleLine = true)
                    if (mal) {
                        Text("Register " + malRedirect + " as the app redirect.")
                        OutlinedTextField(secret, { secret = it }, Modifier.remoteTextField(),
                            label = { Text(appStringResource(R.string.app_text_client_secret_optional)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    } else {
                        Text(appStringResource(R.string.app_text_register_the_anilist_pin_redirect_for_this_client))
                        SelectionContainer { Text("https://anilist.co/api/v2/oauth/pin") }
                        DialogActionButton(enabled = validClient, onClick = {
                            val url = aniListPinUrl(client.trim())
                            requireLink = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isFailure
                        }, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(R.string.app_text_open_anilist)) }
                        if (requireLink && validClient) SelectionContainer { Text(aniListPinUrl(client.trim())) }
                        OutlinedTextField(pin, { pin = it }, Modifier.remoteTextField(),
                            label = { Text(appStringResource(R.string.app_text_anilist_access_token)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    }
                }
            },
            confirmButton = {
                DialogActionButton(enabled = validClient && (mal || pin.isNotBlank()), onClick = {
                    editing = null
                    if (mal) {
                        attempt = MalAuthorization.start(client.trim())
                    } else {
                        val accountClient = client.trim()
                        val token = pin
                        pin = ""
                        submit { accounts.connectAniList(accountClient, token) }
                    }
                }, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(R.string.setup_next)) }
            },
            dismissButton = { DialogActionButton(onClick = { editing = null; pin = ""; secret = "" }) { Text(appStringResource(R.string.nuvora_cancel)) } },
        )
    }
    attempt?.let { current ->
        MalSignInWebPage(current, dismiss = { attempt = null; secret = "" }) { response ->
            if (attempt != current) return@MalSignInWebPage
            attempt = null
            val clientSecret = secret.trim()
            secret = ""
            submit { accounts.connectMal(current, response, clientSecret) }
        }
    }
    managing?.let { tracker ->
        ConnectedAccountDialog(tracker.label, close = { managing = null },
            verify = { accounts.verify(tracker) }, disconnect = { accounts.disconnect(tracker) })
    }
    return {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp)) }
        AnimeTracker.entries.forEachIndexed { index, tracker ->
            val connected = tracker in sessions
            if (index > 0) HorizontalDivider()
            SettingsTile(tracker.label, if (connected) "Connected" else "Sync anime progress") {
                if (!busy) {
                    if (connected) managing = tracker
                    else {
                        client = accounts.clientId(tracker)
                        pin = ""
                        secret = ""
                        error = null
                        requireLink = false
                        editing = tracker
                    }
                }
            }
        }
    }
}

@Composable
private fun MalSignInWebPage(attempt: MalAuthorization, dismiss: () -> Unit, accept: (String) -> Unit) {
    val callback by rememberUpdatedState(accept)
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(.94f).fillMaxHeight(.88f), shape = MaterialTheme.shapes.large) {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("MyAnimeList", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = dismiss, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(R.string.nuvora_cancel)) }
                }
                AndroidView(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.setSupportMultipleWindows(false)
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    if (!request.isForMainFrame) return false
                                    val address = request.url.toString()
                                    if (isMalCallback(address)) {
                                        callback(address)
                                        return true
                                    }
                                    return !isMalSignInPage(address)
                                }

                                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                    if (isMalSignInPage(url)) return
                                    view.stopLoading()
                                    if (isMalCallback(url)) callback(url)
                                }
                            }
                            loadUrl(attempt.url.toString())
                        }
                    },
                    onReset = null,
                    onRelease = { page -> page.stopLoading(); page.destroy() },
                )
            }
        }
    }
}
