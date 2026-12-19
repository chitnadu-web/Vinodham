package com.devxrohan.nuvora

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

class UpdateFileProvider : FileProvider()

internal class UpdateApkException(val messageResource: Int, reason: String) : IOException(reason)

internal object AppUpdateInstaller {
    private const val maxBytes = 512L * 1024 * 1024
    private val downloads = Mutex()
    private val client by lazy {
        AppNetwork.builder().followSslRedirects(false)
            .readTimeout(30, TimeUnit.SECONDS).callTimeout(10, TimeUnit.MINUTES).build()
    }
    private val knownAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    private val abiPattern = Regex("(?<![a-z0-9_])(?:${knownAbis.joinToString("|")})(?![a-z0-9_])")
    private val universalPattern = Regex("(?:^|[-_.])universal(?:[-_.]|$)")
    private val legacyUniversalPattern =
        Regex("""nuvora-v?\d+\.\d+\.\d+(?:-release)?\.apk""")

    private fun ReleaseApk.abi(): String? {
        val file = name.lowercase().replace("arm64_v8a", "arm64-v8a")
            .replace("armeabi_v7a", "armeabi-v7a").replace("x86-64", "x86_64")
        return abiPattern.find(file)?.value
    }

    fun asset(context: Context, release: GithubRelease): ReleaseApk? {
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        val installedAbi = when (File(context.applicationInfo.nativeLibraryDir.orEmpty()).name) {
            "arm" -> "armeabi-v7a"
            "arm64" -> "arm64-v8a"
            "x86" -> "x86"
            "x86_64" -> "x86_64"
            else -> null
        }
        val processAbis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        val rankedAbis = (listOfNotNull(installedAbi) + processAbis + supportedAbis)
            .filter { it in supportedAbis }.distinct()
        val eligible = release.apks.filter { it.size in 1..maxBytes }
        return rankedAbis.firstNotNullOfOrNull { abi -> eligible.firstOrNull { it.abi() == abi } }
            ?: eligible.firstOrNull { universalPattern.containsMatchIn(it.name.lowercase()) && it.abi() == null }
            ?: eligible.singleOrNull { legacyUniversalPattern.matches(it.name.lowercase()) }
    }

    suspend fun prepare(
        context: Context,
        release: GithubRelease,
        asset: ReleaseApk,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        downloads.withLock {
            val folder = File(context.cacheDir, "app-updates")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Couldn't open update storage")
            val apk = File(folder, "nuvora-${release.tag}.apk")
            if (apk.isFile && validationError(context, apk, release, asset) == null) return@withLock apk
            val staged = File.createTempFile("update-", ".apk", folder)
            try {
                val request = Request.Builder().url(asset.url).build()
                client.read(request) { response ->
                    if (!response.isSuccessful) throw IOException("Update HTTP ${response.code}")
                    val length = response.body.contentLength()
                    if (length > maxBytes) throw IOException("Update is too large")
                    response.body.byteStream().use { input ->
                        staged.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var written = 0L
                            var lastReport = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                written += count
                                if (written > maxBytes) throw IOException("Update is too large")
                                output.write(buffer, 0, count)
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastReport >= 200) {
                                    lastReport = now
                                    onProgress((written.toDouble() / asset.size).toFloat().coerceIn(0f, 1f))
                                }
                            }
                            if (written == 0L || asset.size > 0L && written != asset.size) throw IOException("Incomplete update")
                            onProgress(1f)
                        }
                    }
                }
                validationError(context, staged, release, asset)?.let { throw it }
                if (apk.exists() && !apk.delete() || !staged.renameTo(apk)) throw IOException("Couldn't save update")
                folder.listFiles()?.filter { it != apk }?.forEach { it.delete() }
                apk
            } finally {
                staged.delete()
            }
        }
    }

    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    suspend fun installOnTelevision(context: Context, apk: File, confirm: (Intent) -> Unit): Int {
        val app = context.applicationContext
        val installer = app.packageManager.packageInstaller
        val action = "${app.packageName}.UPDATE_STATUS.${UUID.randomUUID()}"
        val result = CompletableDeferred<Int>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != action || result.isCompleted) return
                when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        val confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                        if (confirmation == null) result.complete(PackageInstaller.STATUS_FAILURE)
                        else try {
                            confirm(confirmation)
                        } catch (failure: Exception) {
                            result.completeExceptionally(failure)
                        }
                    }
                    else -> result.complete(status)
                }
            }
        }
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val callback = PendingIntent.getBroadcast(app, 0, Intent(action).setPackage(app.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or flags)
        var registered = false
        var sessionId: Int? = null
        try {
            ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            withContext(Dispatchers.IO) {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(app.packageName)
                    setSize(apk.length())
                }
                val id = installer.createSession(params)
                sessionId = id
                installer.openSession(id).use { session ->
                    session.openWrite("base.apk", 0L, apk.length()).use { output ->
                        apk.inputStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                            }
                            session.fsync(output)
                        }
                    }
                    session.commit(callback.intentSender)
                }
            }
            val status = withTimeoutOrNull(180_000L) { result.await() }
                ?: return PackageInstaller.STATUS_FAILURE
            sessionId = null
            return status
        } finally {
            try {
                if (registered) app.unregisterReceiver(receiver)
                callback.cancel()
            } finally {
                sessionId?.let { id ->
                    withContext(NonCancellable + Dispatchers.IO) { runCatching { installer.abandonSession(id) } }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun validationError(
        context: Context, file: File, release: GithubRelease, asset: ReleaseApk,
    ): UpdateApkException? {
        if (file.length() != asset.size) return UpdateApkException(R.string.update_download_failed, "APK size mismatch")
        val declaredAbi = asset.abi()
        val supported = Build.SUPPORTED_ABIS.toSet()
        val compatible = try {
            ZipFile(file).use { apk ->
                apk.entries().asSequence().any { entry ->
                    val abi = entry.name.takeIf { it.startsWith("lib/") && it.endsWith(".so") }
                        ?.substringAfter("lib/")?.substringBefore('/')
                    abi != null && abi in supported && (declaredAbi == null || abi == declaredAbi)
                }
            }
        } catch (_: IOException) {
            false
        }
        if (!compatible) return UpdateApkException(
            R.string.update_no_compatible_apk, "APK has no compatible native libraries for ${asset.name}",
        )
        val pm = context.packageManager
        val legacy = Build.VERSION.SDK_INT < 28
        val flags = if (legacy) PackageManager.GET_SIGNATURES else PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags)
        // Older firmware can fail the archive signature lookup. Read the
        // manifest separately in that case. The system installer still checks
        // the APK signature against the installed app before replacing it.
        val candidate = archive ?: (if (legacy) pm.getPackageArchiveInfo(file.absolutePath, 0) else null)
            ?: return UpdateApkException(R.string.update_apk_unreadable, "Package manager couldn't parse the update APK")
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (candidate.packageName != context.packageName) {
            return UpdateApkException(R.string.update_package_mismatch, "APK package name does not match")
        }
        if (parseAppVersion(candidate.versionName.orEmpty()) != release.version ||
            PackageInfoCompat.getLongVersionCode(candidate) <= PackageInfoCompat.getLongVersionCode(installed)) {
            return UpdateApkException(R.string.update_version_mismatch, "APK version does not match the update")
        }
        fun signers(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners.orEmpty().toSet()
            else info.signatures.orEmpty().toSet()
        val installedSigners = signers(installed)
        val candidateSigners = signers(candidate)
        if (legacy && candidateSigners.isEmpty()) {
            AppLogger.warn("Legacy package manager couldn't read APK signing certificates; using the system installer")
            return null
        }
        if (installedSigners.isEmpty() || candidateSigners != installedSigners) {
            return UpdateApkException(R.string.update_signature_mismatch, "APK signing certificate does not match")
        }
        return null
    }
}
