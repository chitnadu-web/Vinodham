package com.devxrohan.nuvora

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun DnsSettingsDialog(initial: AppDnsSettings, close: () -> Unit, save: (AppDnsSettings) -> Unit) {
    var enabled by remember(initial) { mutableStateOf(initial.enabled) }
    var provider by remember(initial) { mutableStateOf(initial.provider) }
    var custom by remember(initial) { mutableStateOf(initial.customUrl) }
    var picking by remember { mutableStateOf(false) }
    val invalid = enabled && provider == DnsEndpoint.Custom && validDnsEndpoint(custom) == null
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appStringResource(R.string.ui_dns_pref)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(appStringResource(R.string.app_text_use_dns_over_https), Modifier.weight(1f))
                    Switch(enabled, { enabled = it })
                }
                if (enabled) {
                    SettingsTile(appStringResource(R.string.app_text_resolver), provider.label) { picking = true }
                    if (provider == DnsEndpoint.Custom) {
                        OutlinedTextField(custom, { custom = it }, Modifier.fillMaxWidth().remoteTextField(),
                            label = { Text(appStringResource(R.string.app_text_https_resolver_url)) }, singleLine = true, isError = invalid)
                    }
                }
                Text(appStringResource(R.string.app_text_applies_to_catalog_sign_in_and_repository_requests_failed_look),
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            DialogActionButton(enabled = !invalid, onClick = { save(AppDnsSettings(enabled, provider, custom)); close() }) { Text(appStringResource(R.string.nuvora_save)) }
        },
        dismissButton = { DialogActionButton(onClick = close) { Text(appStringResource(R.string.nuvora_cancel)) } },
    )
    if (picking) ChoiceDialog(appStringResource(R.string.app_text_dns_resolver), DnsEndpoint.entries.map { it.name to it.label }, provider.name,
        close = { picking = false }) { provider = DnsEndpoint.valueOf(it) }
}
