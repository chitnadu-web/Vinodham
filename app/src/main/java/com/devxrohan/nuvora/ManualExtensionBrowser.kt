package com.devxrohan.nuvora

import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.graphics.Bitmap
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.devxrohan.cs3engine.host.BrokerClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import okhttp3.HttpUrl

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ManualExtensionBrowser(
    address: HttpUrl,
    close: () -> Unit,
    retry: (() -> Unit)? = null,
    openImmediately: Boolean = false,
    onOpen: (() -> Unit)? = null,
    closeAll: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(openImmediately) }
    var pageVisible by remember { mutableStateOf(false) }
    var navigationFailed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var browser by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var mainFrameError by remember { mutableStateOf(false) }
    val complete by rememberUpdatedState(retry ?: close)
    val dismiss by rememberUpdatedState(close)
    LaunchedEffect(open, failed, navigationFailed) {
        if (open && retry != null && (failed || navigationFailed)) dismiss()
    }
    LaunchedEffect(open, pageVisible) {
        if (open && retry != null && !pageVisible) {
            delay(15_000)
            dismiss()
        }
    }
    LaunchedEffect(browser) {
        if (retry == null) return@LaunchedEffect
        val view = browser ?: return@LaunchedEffect
        var clearChecks = 0
        while (true) {
            delay(700)
            if (!loaded || publicExtensionPage(view.url)?.host != address.host) continue
            val check = suspendCancellableCoroutine<String?> { continuation ->
                try {
                    view.evaluateJavascript("""
                        (function() {
                            const title = (document.title || '').toLowerCase();
                            const challenge = /just a moment|verify.*human|checking your browser|security verification|captcha/.test(title) ||
                                !!document.querySelector('#challenge-form, #cf-challenge-running, .cf-turnstile, iframe[src*="challenges.cloudflare.com"], iframe[src*="recaptcha"], iframe[src*="hcaptcha"]');
                            return challenge ? 'challenge' : document.readyState === 'complete' && title.length > 0 ? 'ready' : 'loading';
                        })()
                    """.trimIndent()) { value ->
                        if (continuation.isActive) continuation.resume(value?.trim('"'))
                    }
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            if (check == "ready" && !mainFrameError) {
                clearChecks++
                if (clearChecks >= 2) {
                    complete()
                    break
                }
            } else clearChecks = 0
        }
    }
    if (!open) {
        AlertDialog(
            title = { Text(appStringResource(R.string.app_text_provider_verification)) },
            text = {
                Text(if (closeAll == null) "Open ${address.host} to complete the check."
                    else appStringResource(R.string.app_text_open_verification_queue, address.host))
            },
            onDismissRequest = close,
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val padding = PaddingValues(horizontal = 6.dp)
                    closeAll?.let { dismissAll ->
                        DialogActionButton(onClick = dismissAll, modifier = Modifier.weight(1f), contentPadding = padding) {
                            VerificationActionLabel(R.string.app_text_close_all_verifications)
                        }
                    }
                    DialogActionButton(onClick = close, modifier = Modifier.weight(1f), contentPadding = padding) {
                        VerificationActionLabel(if (closeAll == null) R.string.nuvora_cancel else R.string.nuvora_close)
                    }
                    DialogActionButton(onClick = { onOpen?.invoke(); open = true }, modifier = Modifier.weight(1.3f),
                        contentPadding = padding) {
                        VerificationActionLabel(R.string.app_text_open_browser)
                    }
                }
            },
        )
        return
    }
    LaunchedEffect(address) {
        val clock = BrokerClock.shared
        clock.pause()
        try {
            delay(if (retry == null) 120_000L else 45_000L)
            if (retry != null) dismiss()
        } finally {
            clock.resume()
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(address.host, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (retry != null && !failed) {
                        IconButton(onClick = retry, modifier = Modifier.tvIconFocus()) {
                            Icon(painterResource(R.drawable.ic_action_refresh), appStringResource(R.string.setup_retry),
                                modifier = Modifier.size(24.dp))
                        }
                    }
                    closeAll?.let {
                        DialogActionButton(onClick = it) { Text(appStringResource(R.string.app_text_close_all_verifications)) }
                    }
                    DialogActionButton(onClick = close) { Text(appStringResource(R.string.nuvora_close)) }
                }
                if (failed) {
                    Text(appStringResource(R.string.app_text_the_device_could_not_open_its_in_app_browser), Modifier.padding(16.dp))
                } else AndroidView(
                    factory = { context ->
                        runCatching {
                            WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.setSupportMultipleWindows(false)
                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        loaded = false
                                        mainFrameError = false
                                    }

                                    override fun onPageCommitVisible(view: WebView, url: String?) {
                                        if (publicExtensionPage(url)?.host == address.host) pageVisible = true
                                    }

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        loaded = true
                                        if (publicExtensionPage(url)?.host == address.host) pageVisible = true
                                    }

                                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                                        if (request.isForMainFrame) {
                                            mainFrameError = true
                                            if (errorResponse.statusCode !in setOf(403, 429, 503)) navigationFailed = true
                                        }
                                    }

                                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                        if (request.isForMainFrame) {
                                            mainFrameError = true
                                            navigationFailed = true
                                        }
                                    }

                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                        if (!request.isForMainFrame) return request.url.scheme != "https"
                                        val next = publicExtensionPage(request.url.toString())
                                        val blocked = next?.host != address.host
                                        if (blocked && !pageVisible) navigationFailed = true
                                        return blocked
                                    }
                                }
                                browser = this
                                loadUrl(address.toString())
                            }
                        }.getOrElse {
                            failed = true
                            android.view.View(context)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    onReset = null,
                    onRelease = { browser = null; (it as? WebView)?.destroy() },
                )
            }
        }
    }
}

@Composable
private fun VerificationActionLabel(label: Int) {
    Text(appStringResource(label), style = MaterialTheme.typography.labelMedium,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}
