package com.devxrohan.nuvora

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * PIN access. The app only ever calls the Supabase functions in supabase/migrations/001_vinodham_access.sql with the
 * publishable key; every table is closed to it. The server decides which playlists and repositories a PIN may use.
 */
internal object VinodhamAccess {
    data class Country(
        val name: String,
        val keywords: List<String>,
        val hasLanguages: Boolean,
        val languages: List<String> = emptyList(),
    )
    data class Playlist(val id: String, val name: String, val url: String, val category: String, val language: String, val country: String = "")
    /** [plugins] maps each ticked plugin to the sections the admin wants it in. */
    data class Repo(
        val id: String,
        val name: String,
        val url: String,
        val language: String,
        val plugins: Map<String, Set<ContentArea>>,
        val country: String = "",
        val repoType: String = "live",
    )
    /**
     * [onlyLanguages] is what the admin ticked for this PIN; empty means every language.
     * [onlyCategories] is the ordered Live TV categories enabled for this PIN; empty means default.
     * [onlyProviders] is the list of allowed plugin internal names for this PIN; empty means all repo-enabled plugins.
     * [countries] is the ordered list of Live TV countries configured in Supabase for this PIN.
     */
    data class Catalog(
        val playlists: List<Playlist>,
        val repos: List<Repo>,
        val onlyLanguages: List<String> = emptyList(),
        val onlyCategories: List<String> = emptyList(),
        val onlyProviders: List<String> = emptyList(),
        val countries: List<Country> = emptyList(),
        val userName: String = "",
        val catalogVersion: Long = 1L,
        val movieLanguages: List<String> = emptyList(),
        val movieCategories: List<String> = emptyList(),
    ) {
        /** Only languages that actually have content for this PIN. */
        val languages: List<String> get() = (playlists.map { it.language } + repos.map { it.language }).distinct().sorted()
        val categories: List<String> get() = playlists.map { it.category }.distinct().sorted()
    }

    sealed interface Verdict {
        data object Ok : Verdict
        data class Rejected(val message: String) : Verdict
        data object Offline : Verdict
    }

    private const val PREFS = "vinodham_access"
    private const val OFFLINE_GRACE_MS = 3L * 24 * 60 * 60 * 1000

    var catalog by mutableStateOf(Catalog(emptyList(), emptyList()))
        private set
    var signedIn by mutableStateOf(false)
        private set
    /** Progress or failure of installing the assigned repositories; blank when there is nothing to report. */
    var contentStatus by mutableStateOf("")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun savedPin(context: Context): String? = prefs(context).getString("pin", null)?.takeIf { it.length == 6 }

    private fun deviceId(context: Context): String =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()

    private suspend fun rpc(name: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val connection = (URL("${BuildConfig.SUPABASE_URL}/rest/v1/rpc/$name").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer ${BuildConfig.SUPABASE_PUBLISHABLE_KEY}")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    /** The latest published app version for [abi], or null when it can't be read. */
    suspend fun latestVersion(abi: String = VinodhamUpdate.detectDeviceAbi()): JSONObject? = try {
        rpc("vin_get_app_version", JSONObject().put("p_abi", abi))
    } catch (_: Exception) {
        // Fallback for older Supabase schemas that still have 0-arg vin_get_app_version()
        try { rpc("vin_get_app_version", JSONObject()) } catch (_: Exception) { null }
    }

    internal fun parseCatalog(json: JSONObject): Catalog {
        fun <T> JSONArray?.mapObjects(block: (JSONObject) -> T): List<T> =
            if (this == null) emptyList() else (0 until length()).map { block(getJSONObject(it)) }
        fun JSONArray?.toStringList(capitalize: Boolean = false): List<String> =
            if (this == null) emptyList() else (0 until length()).mapNotNull { idx ->
                optString(idx).takeIf { it.isNotBlank() }?.let {
                    if (capitalize) it.replaceFirstChar(Char::uppercase) else it
                }
            }
        return Catalog(
            playlists = json.optJSONArray("playlists").mapObjects {
                Playlist(it.getString("id"), it.getString("name"), it.getString("url"), it.getString("category"),
                    it.getString("language"), it.optString("country"))
            },
            repos = json.optJSONArray("repos").mapObjects {
                val plugins = it.optJSONArray("plugins") ?: JSONArray()
                Repo(it.getString("id"), it.getString("name"), it.getString("url"), it.getString("language"),
                    (0 until plugins.length()).associate { parsePlugin(plugins.getString(it)) },
                    it.optString("country"), it.optString("repo_type", "live"))
            },
            onlyLanguages = json.optJSONArray("languages").toStringList(capitalize = true),
            onlyCategories = json.optJSONArray("categories").toStringList(capitalize = false),
            onlyProviders = json.optJSONArray("providers").toStringList(capitalize = false),
            countries = json.optJSONArray("countries").mapObjects {
                val name = it.optString("name").trim()
                val kws = it.optString("keywords").split(',').map { k -> k.trim() }.filter { k -> k.isNotEmpty() }
                val langs = it.optJSONArray("languages").toStringList(capitalize = true)
                Country(name, kws, it.optBoolean("has_languages", name.equals("India", ignoreCase = true)), langs)
            }.filter { it.name.isNotBlank() },
            userName = json.optString("user_name").trim(),
            catalogVersion = json.optLong("catalog_version", 1L),
            movieLanguages = json.optJSONArray("movie_languages").toStringList(capitalize = true),
            movieCategories = json.optJSONArray("movie_categories").toStringList(capitalize = false),
        )
    }

    // The dashboard stores "name|live,movies,series"; a bare name was saved before sections existed and means all.
    private fun parsePlugin(value: String): Pair<String, Set<ContentArea>> {
        if ('|' !in value) return value to (ContentArea.entries - ContentArea.Sports).toSet()
        val keys = value.substringAfterLast('|').split(',')
        return value.substringBeforeLast('|') to ContentArea.entries.filter { it.name.lowercase() in keys }.toSet()
    }

    private fun explain(json: JSONObject): String = when (json.optString("status")) {
        "invalid" -> "That PIN is not valid."
        "disabled" -> "This PIN has been disabled."
        "expired" -> "This PIN has expired."
        "device_limit" -> "This PIN is already used on the maximum number of devices."
        "device_disabled" -> "This device has been deactivated for this PIN."
        "locked" -> "Too many wrong attempts. Try again in ${json.optInt("retry_minutes", 15)} minutes."
        "denied" -> "Your access has ended. Enter a new PIN."
        else -> "Could not verify the PIN."
    }

    /** Verifies [pin] on the server and, if accepted, loads its catalogue. */
    suspend fun signIn(context: Context, pin: String): Verdict = try {
        val result = rpc("vin_verify_pin", JSONObject().put("p_pin", pin).put("p_device", deviceId(context))
            .put("p_device_name", "${Build.MANUFACTURER} ${Build.MODEL}".trim()))
        if (result.optString("status") != "ok") Verdict.Rejected(explain(result))
        else loadCatalog(context, pin)
    } catch (_: IOException) {
        Verdict.Offline
    } catch (_: org.json.JSONException) {
        Verdict.Rejected("Could not verify the PIN.")
    }

    /** Re-checks a saved PIN. A PIN revoked on the server is signed out here. */
    suspend fun refresh(context: Context): Verdict {
        val pin = savedPin(context) ?: return Verdict.Rejected("")
        return try {
            when (val verdict = loadCatalog(context, pin)) {
                is Verdict.Rejected -> verdict.also { signOut(context) }
                else -> verdict
            }
        } catch (_: IOException) {
            Verdict.Offline
        } catch (_: org.json.JSONException) {
            Verdict.Offline
        }
    }

    /** Silently reports installed plugin names to Supabase so the admin can toggle them per PIN. */
    suspend fun reportProviders(context: Context, providers: List<Pair<String, String>>) {
        val pin = savedPin(context) ?: return
        if (providers.isEmpty()) return
        val array = JSONArray()
        providers.distinctBy { it.first.lowercase() }.forEach { (internalName, displayName) ->
            array.put(JSONObject().put("internal_name", internalName).put("display_name", displayName))
        }
        runCatching {
            rpc("vin_report_providers", JSONObject()
                .put("p_pin", pin)
                .put("p_device", deviceId(context))
                .put("p_providers", array))
        }
    }

    private suspend fun loadCatalog(context: Context, pin: String): Verdict {
        val result = rpc("vin_get_catalog", JSONObject().put("p_pin", pin).put("p_device", deviceId(context)))
        if (result.optString("status") != "ok") return Verdict.Rejected(explain(result))
        val parsed = parseCatalog(result)
        prefs(context).edit().putString("pin", pin).putString("catalog", result.toString())
            .putLong("last_ok", System.currentTimeMillis()).apply()
        catalog = parsed
        signedIn = true
        return Verdict.Ok
    }

    /** When offline, the last verified catalogue is usable for a short grace period only. */
    fun continueOffline(context: Context): Boolean {
        val p = prefs(context)
        val cached = p.getString("catalog", null) ?: return false
        if (savedPin(context) == null || System.currentTimeMillis() - p.getLong("last_ok", 0) > OFFLINE_GRACE_MS) return false
        catalog = runCatching { parseCatalog(JSONObject(cached)) }.getOrNull() ?: return false
        signedIn = true
        return true
    }

    fun signOut(context: Context) {
        prefs(context).edit().clear().apply()
        catalog = Catalog(emptyList(), emptyList())
        signedIn = false
    }
}
