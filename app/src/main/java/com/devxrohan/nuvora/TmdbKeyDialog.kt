package com.devxrohan.nuvora

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal fun normalizedTmdbKey(raw: String): String = raw.filterNot {
    it.isWhitespace() || it in '\u200B'..'\u200D' || it == '\u2060' || it == '\uFEFF'
}

internal fun isTmdbReadToken(key: String): Boolean = key.startsWith("eyJ") && key.count { it == '.' } == 2

@Composable
internal fun TmdbKeyDialog(initialKey: String, catalog: TmdbService, close: () -> Unit, save: (String) -> Unit) {
    var input by remember { mutableStateOf(initialKey) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appStringResource(R.string.app_text_tmdb_api_key)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    input, { input = it; error = null }, enabled = !checking, singleLine = true,
                    modifier = Modifier.remoteTextField(),
                    label = { Text(appStringResource(R.string.app_text_api_key)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = error != null,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (checking) LinearProgressIndicator()
            }
        },
        confirmButton = {
            DialogActionButton(enabled = !checking, onClick = {
                val key = normalizedTmdbKey(input)
                when {
                    key.isEmpty() -> { save(""); close() }
                    isTmdbReadToken(key) -> error = "Paste the shorter TMDB API key (v3)."
                    else -> {
                        checking = true
                        scope.launch {
                            try {
                                error = catalog.validateApiKey(key)
                                if (error == null) {
                                    save(key)
                                    close()
                                }
                            } finally {
                                checking = false
                            }
                        }
                    }
                }
            }) { Text(appStringResource(R.string.nuvora_save)) }
        },
        dismissButton = { DialogActionButton(onClick = close) { Text(appStringResource(R.string.nuvora_cancel)) } },
    )
}
