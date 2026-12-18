package com.devxrohan.nuvora

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun RepositoryInputDialog(
    title: String,
    label: String,
    value: String,
    onChange: (String) -> Unit,
    dismiss: () -> Unit,
    add: (String) -> Unit,
) {
    val context = LocalContext.current
    val field = remember { FocusRequester() }
    val remote = usesTelevisionLayout()
    val keyboard = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { }
            keyboard?.show()
        }
    }
    val ready = value.isNotBlank()
    fun submit() {
        if (ready) add(value.trim())
    }

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onChange,
                    readOnly = remote && !editing,
                    modifier = Modifier.fillMaxWidth().focusRequester(field)
                        .onFocusChanged { if (!it.isFocused) editing = false }
                        .remoteTextField(startEditing = { editing = true }),
                    label = { Text(label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, showKeyboardOnFocus = !remote),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                DialogActionButton(onClick = {
                    val item = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                    val pasted = item?.text?.toString() ?: item?.uri?.toString()
                    if (!pasted.isNullOrBlank()) onChange(pasted.trim())
                    field.requestFocus()
                }, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(R.string.app_text_paste)) }
            }
            LaunchedEffect(Unit) { field.requestFocus() }
        },
        confirmButton = {
            DialogActionButton(onClick = ::submit, enabled = ready) { Text(appStringResource(R.string.ui_duplicate_add)) }
        },
        dismissButton = {
            DialogActionButton(onClick = dismiss) { Text(appStringResource(R.string.nuvora_cancel)) }
        },
    )
}
