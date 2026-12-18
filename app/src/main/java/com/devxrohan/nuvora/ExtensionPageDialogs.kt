package com.devxrohan.nuvora

import android.view.View
import android.view.ViewGroup
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

internal class ExtensionPageDialogs : WebChromeClient() {
    private var page: WebView? = null
    var pending by mutableStateOf<PagePrompt?>(null)
        private set

    fun attach(root: View) {
        val web = root.pageWebView() ?: return
        if (web.webChromeClient != null) return
        page = web
        web.webChromeClient = this
    }

    fun release() {
        pending?.let { complete(it, false) }
        page?.let { if (it.webChromeClient === this) it.webChromeClient = null }
        page = null
    }

    override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean =
        show(view, PagePrompt(message, null, false, result))

    override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean =
        show(view, PagePrompt(message, null, true, result))

    override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean =
        show(view, PagePrompt(message, defaultValue.orEmpty(), true, result))

    private fun show(view: WebView, prompt: PagePrompt): Boolean {
        if (view !== page || pending != null) prompt.result.cancel()
        else pending = prompt
        return true
    }

    fun complete(prompt: PagePrompt, accept: Boolean, text: String? = null) {
        if (pending !== prompt) return
        pending = null
        val result = prompt.result
        when {
            !accept -> result.cancel()
            result is JsPromptResult -> result.confirm(text.orEmpty())
            else -> result.confirm()
        }
    }
}

internal class PagePrompt(val message: String, val default: String?, val canCancel: Boolean, val result: JsResult)

private fun View.pageWebView(): WebView? {
    if (this is WebView) return this
    if (this is ViewGroup) {
        for (index in 0 until childCount) getChildAt(index).pageWebView()?.let { return it }
    }
    return null
}

@Composable
internal fun ExtensionPagePrompt(dialogs: ExtensionPageDialogs) {
    val prompt = dialogs.pending ?: return
    key(prompt) {
        var answer by remember { mutableStateOf(prompt.default.orEmpty()) }
        val initial = remember { FocusRequester() }
        val reject = { dialogs.complete(prompt, false) }
        val accept = { dialogs.complete(prompt, true, answer) }
        AlertDialog(
            onDismissRequest = reject,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(prompt.message, Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()))
                    if (prompt.default != null) {
                        OutlinedTextField(answer, { answer = it },
                            Modifier.fillMaxWidth().focusRequester(initial).remoteTextField(),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { accept() }),
                        )
                    }
                    LaunchedEffect(initial) {
                        withFrameNanos { }
                        initial.requestFocus()
                    }
                }
            },
            confirmButton = {
                DialogActionButton(onClick = accept,
                    modifier = (if (prompt.default == null) Modifier.focusRequester(initial) else Modifier)) {
                    Text(appStringResource(R.string.ui_ok))
                }
            },
            dismissButton = if (prompt.canCancel) {
                { DialogActionButton(onClick = reject) { Text(appStringResource(R.string.nuvora_cancel)) } }
            } else null,
        )
    }
}
