package com.devxrohan.nuvora

import android.Manifest
import android.app.DownloadManager
import android.content.pm.PackageManager
import android.os.Build
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class DownloadEntry(
    val id: Long,
    val item: MediaItem,
    val status: Int,
    val bytes: Long,
    val total: Long,
    val uri: Uri?,
    val reason: Int?,
    val canRetry: Boolean,
    val managed: Boolean = false,
    val createdAt: Long = 0,
    val error: String? = null,
) {
    fun offlineStream(): StreamResult? =
        uri?.let { StreamResult(it.toString(), "Offline", appLocalMedia = true) }

    val active get() = when (status) {
        DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> true
        else -> false
    }
    val manuallyPaused get() = managed && status == DownloadManager.STATUS_PAUSED
    val canPause get() = managed && active && !manuallyPaused
    val needsPolling get() = active && !manuallyPaused
    val group get() = when {
        item.playbackEpisode == null -> "download:$id"
        item.source == "anilist" -> item.parentPlaybackUrl
        item.tmdbId != null -> "series:${item.tmdbId}"
        item.imdbId != null -> "series:${item.imdbId}"
        else -> {
            val parent = item.parentPlaybackUrl.takeIf { it != item.url }
                ?: item.title.substringBeforeLast(" · ")
            "series:${item.source}:${item.provider}:$parent"
        }
    }
}

internal data class DownloadStorage(val capacity: Long, val available: Long)
internal data class DownloadFile(val extension: String, val size: Long?, val rangeValidator: String? = null)

internal class DownloadRepository(context: Context) {
    private data class Record(val item: MediaItem, val stream: StreamResult?)

    private val app = context.applicationContext
    private val queue = DownloadQueue.get(app)
    private val manager = checkNotNull(app.getSystemService(DownloadManager::class.java))
    private val preferences = app.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val client = AppNetwork.builder().callTimeout(10, TimeUnit.SECONDS).build()
    private val mutations = Mutex()
    private val generation = MutableStateFlow(0)
    val changes = generation.asStateFlow()
    val managedChanges = queue.changes

    fun shouldRequestNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < 33 ||
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ||
            preferences.getBoolean("notification_permission_requested", false)) return false
        preferences.edit().putBoolean("notification_permission_requested", true).apply()
        return true
    }

    suspend fun inspect(stream: StreamResult): DownloadFile {
        val address = downloadAddress(stream)
        val known = extension(address.pathSegments.lastOrNull())
        val request = requestFor(address, stream)
        val head = probe(request.newBuilder().head().build())
        if (head?.extension != null) return DownloadFile(head.extension, head.size, head.validator)
        if (head?.size != null && known != null) return DownloadFile(known, head.size, head.validator)
        val range = probe(request.newBuilder().header("Range", "bytes=0-${SourceProbeBytes - 1}").build())
        val suffix = range?.extension ?: known ?: throw IOException("This source does not expose a downloadable video file")
        return DownloadFile(suffix, range?.size ?: head?.size, range?.validator)
    }

    suspend fun enqueue(item: MediaItem, stream: StreamResult, file: DownloadFile): Long = withContext(Dispatchers.IO) {
        downloadAddress(stream)
        mutations.withLock {
            val sameTitle = readEntries().filter { it.item.url == item.url }
            val existing = sameTitle.firstOrNull { it.active || it.uri != null }
            if (existing != null) return@withLock existing.id
            val id = queue.enqueue(item, stream, file)
            val failed = sameTitle.map(DownloadEntry::id).toSet()
            queue.remove(failed.filter { it < 0 }.toSet())
            removeLegacy(failed.filter { it > 0 }.toSet())
            id
        }
    }

    suspend fun retry(entry: DownloadEntry) {
        if (entry.managed) {
            setPaused(setOf(entry.id), false)
        } else {
            val old = record(entry.id) ?: throw IOException("Download record is missing")
            val stream = old.stream ?: throw IOException("The download source is no longer available")
            enqueue(old.item, stream, inspect(stream))
        }
    }

    suspend fun setPaused(ids: Set<Long>, paused: Boolean) = withContext(Dispatchers.IO) {
        mutations.withLock {
            if (paused) queue.pause(ids) else queue.resume(ids)
        }
    }

    suspend fun recover() = withContext(Dispatchers.IO) { queue.recover() }

    suspend fun entries(): List<DownloadEntry> = withContext(Dispatchers.IO) { mutations.withLock { readEntries() } }

    private fun readEntries(): List<DownloadEntry> = (queue.entries() + readLegacyEntries())
        .sortedWith(compareByDescending<DownloadEntry> { it.createdAt }.thenByDescending { it.id })

    private fun readLegacyEntries(): List<DownloadEntry> {
        val records = preferences.all.keys.mapNotNull { it.toLongOrNull() }
            .mapNotNull { id -> record(id)?.let { id to it } }.toMap()
        if (records.isEmpty()) return emptyList()
        val found = mutableMapOf<Long, DownloadEntry>()
        manager.query(DownloadManager.Query().setFilterById(*records.keys.toLongArray()))?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val bytes = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val total = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val reason = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val local = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
            val time = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP)
            while (cursor.moveToNext()) {
                val downloadId = cursor.getLong(id)
                val record = records[downloadId] ?: continue
                val state = cursor.getInt(status)
                val uri = if (state == DownloadManager.STATUS_SUCCESSFUL) {
                    savedFileUri(cursor.getString(local)) ?: manager.getUriForDownloadedFile(downloadId)
                } else null
                val actual = if (state == DownloadManager.STATUS_SUCCESSFUL && uri == null) DownloadManager.STATUS_FAILED else state
                found[downloadId] = DownloadEntry(downloadId, record.item, actual, cursor.getLong(bytes), cursor.getLong(total),
                    uri, cursor.getInt(reason), record.stream != null, createdAt = cursor.getLong(time))
            }
        }
        return records.map { (id, record) ->
            found[id] ?: DownloadEntry(id, record.item, DownloadManager.STATUS_FAILED, 0, -1, null, null, record.stream != null)
        }.sortedByDescending(DownloadEntry::id)
    }

    private fun savedFileUri(raw: String?): Uri? {
        val local = raw?.let(Uri::parse)?.takeIf { it.scheme == "file" }?.path ?: return null
        val folder = app.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return null
        return try {
            val root = File(folder, "downloads").canonicalFile.toPath()
            val file = File(local).canonicalFile
            if (file.toPath().startsWith(root) && file.isFile && file.canRead()) Uri.fromFile(file) else null
        } catch (_: IOException) {
            null
        }
    }

    suspend fun storage(): DownloadStorage = withContext(Dispatchers.IO) {
        val custom = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getString("download_directory", null)
            ?.takeIf(String::isNotBlank)
        if (custom != null) {
            val tree = Uri.parse(custom)
            val stat = runCatching {
                val docId = android.provider.DocumentsContract.getTreeDocumentId(tree)
                val docUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                app.contentResolver.openFileDescriptor(docUri, "r")?.use { pfd ->
                    val stats = android.system.Os.fstatvfs(pfd.fileDescriptor)
                    DownloadStorage(stats.f_blocks * stats.f_frsize, stats.f_bavail * stats.f_frsize)
                }
            }.getOrNull()
            if (stat != null && stat.capacity > 0) return@withContext stat
        }
        val stat = StatFs(app.filesDir.absolutePath)
        DownloadStorage(stat.totalBytes, stat.availableBytes)
    }

    suspend fun remove(ids: Set<Long>) = withContext(Dispatchers.IO) {
        mutations.withLock {
            queue.remove(ids.filter { it < 0 }.toSet())
            removeLegacy(ids.filter { it > 0 }.toSet())
        }
    }

    private fun removeLegacy(ids: Set<Long>) {
        if (ids.isEmpty()) return
        manager.remove(*ids.toLongArray())
        val editor = preferences.edit()
        ids.forEach { editor.remove(it.toString()) }
        if (!editor.commit()) throw IOException("Couldn't remove the download records")
        generation.value++
    }

    private fun record(id: Long): Record? {
        val raw = preferences.getString(id.toString(), null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val item = MediaItem.from(json.optJSONObject("item") ?: json)
            val stream = json.optJSONObject("stream")?.let(StreamResult::from)
            Record(item, stream)
        }.getOrNull()
    }

    private fun requestFor(url: HttpUrl, stream: StreamResult): Request {
        return Request.Builder().url(url).apply {
            validDownloadHeaders(stream).forEach { (name, value) -> addHeader(name, value) }
            header("Accept-Encoding", "identity")
        }.build()
    }

    private data class Probe(val extension: String?, val size: Long?, val validator: String?)

    private suspend fun probe(request: Request): Probe? {
        return try {
            client.read(request) { response ->
                if (!response.isSuccessful) return@read null
                val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                require(type !in unsupportedTypes) { "This source does not expose a downloadable video file" }
                val named = response.header("Content-Disposition")?.let { content ->
                    dispositionName.find(content)?.groupValues?.get(1)
                }
                val prefix = if (request.method == "HEAD") MediaPrefix.Unknown else response.body.source().inspectMediaPrefix()
                require(!prefix.blocksDirectDownload()) { "The source is a playlist or web page" }
                val extension = type?.let(mediaTypes::get) ?: extension(named) ?:
                    extension(response.request.url.pathSegments.lastOrNull()) ?: "mp4".takeIf { prefix == MediaPrefix.IsoMedia }
                val length = if (response.code == 206) response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    else response.header("Content-Length")?.toLongOrNull()
                val supportsRanges = response.code == 206 || (request.method == "HEAD" &&
                    response.header("Accept-Ranges").equals("bytes", ignoreCase = true))
                val identityEncoding = response.header("Content-Encoding").let {
                    it == null || it.equals("identity", ignoreCase = true)
                }
                Probe(extension, length?.takeIf { it > 0 },
                    downloadValidator(response).takeIf { supportsRanges && identityEncoding })
            }
        } catch (_: IOException) { null }
    }
}

private fun extension(name: String?) = name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
    ?.takeIf { it in videoExtensions }

internal val videoExtensions = setOf("mp4", "mkv", "webm", "mov", "ts", "m4v", "avi", "mpg", "mpeg")
private val mediaTypes = mapOf(
    "video/mp4" to "mp4", "video/x-matroska" to "mkv", "video/webm" to "webm", "video/quicktime" to "mov",
    "video/mp2t" to "ts", "video/x-m4v" to "m4v", "video/x-msvideo" to "avi", "video/mpeg" to "mpeg",
)
private val dispositionName = Regex("""filename\s*=\s*"?([^";]+)""", RegexOption.IGNORE_CASE)

internal fun downloadAddress(stream: StreamResult): HttpUrl {
    require(!isTorrentAddress(stream.url)) { "Torrent metadata is not a downloadable video file" }
    require(stream.isUnencrypted()) { "Encrypted video can't be saved here" }
    val address = stream.url.toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        ?: throw IllegalArgumentException("A direct HTTP video is required to download")
    require(!address.looksLikeHls() && !address.looksLikeDash()) { "This source uses segmented streaming" }
    return address
}

internal fun validDownloadHeaders(stream: StreamResult) = downloadRequestHeaders(stream.headers)
