package com.devxrohan.nuvora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AppWarningsDialog(close: () -> Unit) {
    val warnings by AppLogger.warnings.collectAsState()
    val clock = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appStringResource(R.string.app_text_recent_app_warnings)) },
        text = {
            if (warnings.isEmpty()) Text(appStringResource(R.string.app_text_no_warnings_in_this_session))
            else LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(warnings, key = AppLogEntry::id) { entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(clock.format(Date(entry.time)), style = MaterialTheme.typography.labelSmall)
                        SelectionContainer { Text(entry.message, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
        },
        confirmButton = { DialogActionButton(onClick = close) { Text(appStringResource(R.string.nuvora_close)) } },
    )
}
