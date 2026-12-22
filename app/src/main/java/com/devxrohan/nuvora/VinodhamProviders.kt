package com.devxrohan.nuvora

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

/** Providers the user switched off on this device, by name. */
internal object HiddenProviders {
    var names by mutableStateOf(emptySet<String>())
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("vinodham_providers", Context.MODE_PRIVATE)

    fun load(context: Context) {
        names = prefs(context).getStringSet("hidden", null).orEmpty().toSet()
    }

    fun show(context: Context, name: String, shown: Boolean) {
        names = if (shown) names - name else names + name
        prefs(context).edit().putStringSet("hidden", names).apply()
    }
}

/** Lets the user choose which providers of the assigned plugins are shown, and open each plugin's own options. */
@Composable
internal fun VinodhamProvidersDialog(store: ProviderRepository, close: () -> Unit) {
    val context = LocalContext.current
    val installed by store.installed.collectAsState()
    var editing by remember { mutableStateOf<CloudStreamScreen.Settings?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(store) {
        HiddenProviders.load(context)
        try { store.restore() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Could not load the plugins." }
    }
    editing?.let { screen ->
        CloudStreamExtensionDialog(store, screen) { failure ->
            editing = null
            error = failure
        }
        return
    }
    val assigned = VinodhamAccess.catalog.repos.flatMap { repo -> repo.plugins.filterValues { it.isNotEmpty() }.keys }.toSet()
    val plugins = installed.filter { it.metadata.internalName in assigned }.sortedBy { it.metadata.name.lowercase() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Providers") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                if (plugins.isEmpty()) item { Text("No plugins are ready yet. Please try again in a moment.") }
                items(plugins, key = { it.metadata.identity }) { plugin ->
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(plugin.metadata.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            if (plugin.hasSettings && plugin.error == null) {
                                TextButton({ error = null; editing = CloudStreamScreen.Settings(plugin) },
                                    Modifier.tvFocusHighlight()) { Text("Options") }
                            }
                        }
                        plugin.capabilities.forEach { provider ->
                            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(provider.name, Modifier.weight(1f))
                                Switch(provider.name !in HiddenProviders.names,
                                    { HiddenProviders.show(context, provider.name, it) }, Modifier.tvFocusHighlight())
                            }
                        }
                        plugin.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = { TextButton(close, Modifier.tvFocusHighlight()) { Text("Done") } },
    )
}
