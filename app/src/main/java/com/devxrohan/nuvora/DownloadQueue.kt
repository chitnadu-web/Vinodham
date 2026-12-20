package com.devxrohan.nuvora

import android.app.DownloadManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class DownloadQueue private constructor(context: Context) {
    internal data class Task(
        val job: Int,
        val item: MediaItem,
        val stream: StreamResult,
        val extension: String,
        val status: Int = DownloadManager.STATUS_PENDING,
        val revision: Int = 0,
        val attempts: Int = 0,
        val total: Long = -1,
        val validator: String? = null,
        val createdAt: Long = System.currentTimeMillis(),
        val error: String? = null,
        val chunks: Int = 1,
        val directoryUri: String? = null,
        val outputUri: String? = null,
    ) {
        val id get() = -job.toLong()
        val queued get() = status == DownloadManager.STATUS_PENDING
        fun json(): String = JSONObject().put("item", item.json()).put("stream", stream.json())
            .put("extension", extension).put("status", status).put("revision", revision).put("attempts", attempts)
            .put("total", total).put("validator", validator).put("createdAt", createdAt).put("error", error)
            .put("chunks", chunks).put("directoryUri", directoryUri).put("outputUri", outputUri).toString()
    }

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("resumable_downloads", Context.MODE_PRIVATE)
    private val settingsPrefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val scheduler = checkNotNull(app.getSystemService(JobScheduler::class.java))
    private data class Slots(val active: Int, val total: Int)

    private val alterations = Any()
    private val slots = MutableStateFlow(Slots(0, settingsPrefs.getInt("download_concurrency", 3).coerceIn(1, 10)))
    private val files = Array(16) { Any() }
    private val running = mutableSetOf<Int>()
    private val updates = MutableStateFlow(0)
    val changes = updates.asStateFlow()
    private val transport = DownloadTransfer()
    private val galleryMigrationStarted = AtomicBoolean()
    private val notifications = DownloadNotifications(app)
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS).build()

    fun enqueue(item: MediaItem, stream: StreamResult, file: DownloadFile): Long = synchronized(alterations) {
        val number = prefs.getInt("next_job", FIRST_JOB)
        require(number <= LAST_JOB) { "The download queue has exhausted its IDs" }
        val summary = item.copy(episodes = emptyList(), streams = emptyList(), recommendations = emptyList())
        val metered = app.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false
        val chunks = if (metered) 1 else settingsPrefs.getInt("download_chunks", DEFAULT_DOWNLOAD_CONNECTIONS).coerceIn(1, 8)
        val directoryUri = settingsPrefs.getString("download_directory", null)?.takeIf(String::isNotBlank)
        val task = Task(
            job = number,
            item = summary,
            stream = stream,
            extension = file.extension,
            total = file.size ?: -1,
            validator = file.rangeValidator,
            chunks = chunks,
            directoryUri = directoryUri,
        )
        val editor = prefs.edit().putInt("next_job", number + 1).putString(number.toString(), task.json())
        if (!editor.commit()) throw IOException("Couldn't save the download")
        try {
            schedule(task, userInitiated = true)
            notifications.queued(task)
        } catch (error: Exception) {
            prefs.edit().remove(number.toString()).commit()
            throw error
        }
        updates.value++
        task.id
    }

    fun entries(): List<DownloadEntry> = synchronized(alterations) {
        val folder = folder()
        tasks().map { task ->
            if (task.outputUri != null) {
                val exportedSize = safFileSize(task.outputUri)
                val savedUri = if (exportedSize > 0) Uri.parse(task.outputUri) else null
                val state = if (savedUri != null) DownloadManager.STATUS_SUCCESSFUL else DownloadManager.STATUS_FAILED
                DownloadEntry(
                    task.id, task.item, state, if (savedUri != null) exportedSize else 0L, task.total,
                    savedUri, null, canRetry = true, managed = true,
                    createdAt = task.createdAt, error = if (savedUri != null) task.error else "Downloaded file unavailable",
                )
            } else {
                val complete = File(folder, filename(task))
                val saved = complete.takeIf { it.isFile && it.length() > 0 }
                val state = when {
                    saved != null -> DownloadManager.STATUS_SUCCESSFUL
                    task.status == DownloadManager.STATUS_SUCCESSFUL -> DownloadManager.STATUS_FAILED
                    task.queued && task.job in running -> DownloadManager.STATUS_RUNNING
                    else -> task.status
                }
                val bytes = saved?.length() ?: transferredBytes(folder, task)
                DownloadEntry(task.id, task.item, state, bytes, task.total,
                    saved?.let(Uri::fromFile), null, canRetry = true, managed = true,
                    createdAt = task.createdAt, error = task.error)
            }
        }
    }

    fun pause(ids: Set<Long>) = synchronized(alterations) {
        ids.forEach { id ->
            val task = readTask(jobId(id))?.takeIf(Task::queued) ?: return@forEach
            pauseTask(task)
        }
    }

    fun pauseFromNotification(job: Int, revision: Int) = synchronized(alterations) {
        if (job !in FIRST_JOB..LAST_JOB) return@synchronized
        val task = readTask(job) ?: return@synchronized
        if (isCurrentDownloadPause(task.queued, task.revision, revision)) pauseTask(task)
    }

    private fun pauseTask(task: Task) {
        if (finalFileExists(task)) return
        write(task.copy(status = DownloadManager.STATUS_PAUSED, revision = task.revision + 1))
        scheduler.cancel(task.job)
        notifications.dismiss(task.job)
    }

    fun resume(ids: Set<Long>) = synchronized(alterations) {
        ids.forEach { id ->
            val task = readTask(jobId(id)) ?: return@forEach
            if (task.status !in setOf(DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_FAILED, DownloadManager.STATUS_SUCCESSFUL)) return@forEach
            if (finalFileExists(task)) return@forEach
            val next = task.copy(
                status = DownloadManager.STATUS_PENDING,
                revision = task.revision + 1,
                attempts = 0,
                outputUri = null,
                error = null,
            )
            write(next)
            try {
                schedule(next, userInitiated = true)
                notifications.queued(next)
            } catch (error: Exception) {
                write(task)
                throw error
            }
        }
    }

    fun recover() {
        synchronized(alterations) {
            tasks().filter(Task::queued).forEach { task ->
                if (scheduler.getPendingJob(task.job) == null) schedule(task)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            galleryMigrationStarted.compareAndSet(false, true)
        ) {
            CoroutineScope(Dispatchers.IO).launch { migratePrivateDownloads() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun migratePrivateDownloads() {
        val completed = synchronized(alterations) {
            tasks().filter { it.status == DownloadManager.STATUS_SUCCESSFUL && it.outputUri == null && it.directoryUri == null }
        }
        for (task in completed) {
            synchronized(fileLock(task.job)) {
                val local = File(folder(), filename(task))
                fun unchanged() = readTask(task.job)?.takeIf {
                    it.status == DownloadManager.STATUS_SUCCESSFUL && it.revision == task.revision && it.outputUri == null
                }
                if (!local.isFile || local.length() <= 0 || unchanged() == null) return@synchronized
                try {
                    val uri = exportToGallery(task, local) { unchanged() != null }
                    saveExport(uri, local, ::unchanged)
                } catch (_: CancellationException) {
                    // The download was removed while its copy was being written.
                } catch (_: Exception) {
                    // The original download remains available for a later attempt.
                }
            }
        }
    }

    fun remove(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val removing = synchronized(alterations) {
            ids.mapNotNull { readTask(jobId(it)) }.map { task ->
                val paused = task.copy(status = DownloadManager.STATUS_PAUSED, revision = task.revision + 1)
                write(paused)
                scheduler.cancel(task.job)
                notifications.dismiss(task.job)
                paused
            }
        }
        removing.forEach { task ->
            synchronized(fileLock(task.job)) {
                val folder = folder()
                val targets = buildList {
                    add(File(folder, partName(task)))
                    add(File(folder, filename(task)))
                    val chunkPrefix = "video-${task.job}.part."
                    folder.listFiles { file -> file.name.startsWith(chunkPrefix) }?.forEach(::add)
                }
                targets.forEach { file ->
                    if (file.exists() && !file.delete()) throw IOException("Couldn't delete the download file")
                }
                task.outputUri?.let { raw ->
                    val uri = Uri.parse(raw)
                    try {
                        deleteExport(uri)
                    } catch (error: Exception) {
                        if (safFileSize(raw) > 0) throw error
                    }
                }
                synchronized(alterations) {
                    if (!prefs.edit().remove(task.job.toString()).commit()) throw IOException("Couldn't remove the download record")
                    updates.value++
                }
            }
        }
    }

    fun setConcurrency(value: Int) {
        slots.update { it.copy(total = value.coerceIn(1, 10)) }
    }

    suspend fun <T> withSlot(block: suspend () -> T): T {
        while (true) {
            val free = slots.first { it.active < it.total }
            if (slots.compareAndSet(free, free.copy(active = free.active + 1))) break
        }
        try { return block() }
        finally { slots.update { it.copy(active = it.active - 1) } }
    }

    suspend fun transfer(job: Int, network: Network?): Boolean = withContext(Dispatchers.IO) {
        val task = synchronized(alterations) {
            val next = readTask(job)?.takeIf(Task::queued) ?: return@withContext false
            if (!running.add(job)) return@withContext true
            updates.value++
            next
        }
        try {
            val directory = folder()
            val http = if (network == null) client else client.newBuilder()
                .socketFactory(network.socketFactory).dns { host -> network.getAllByName(host).toList() }.build()
            synchronized(alterations) {
                if (current(task) != null) notifications.progress(task, transferredBytes(directory, task), task.total)
            }
            val transferContext = coroutineContext
            transport.fetch(
                http, DownloadTransferInput(task.job, downloadAddress(task.stream), validDownloadHeaders(task.stream), task.chunks),
                File(directory, partName(task)), File(directory, filename(task)), fileLock(job),
                current = { current(task)?.let { DownloadCheckpoint(it.total, it.validator) } },
                checkpoint = { total, validator -> rememberTransfer(task, total, validator) },
                progress = { bytes, total ->
                    synchronized(alterations) {
                        if (current(task) != null) notifications.progress(task, bytes, total)
                    }
                },
                finish = { partial, destination ->
                    complete(task, partial, destination) { transferContext.ensureActive() }
                },
            )
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            synchronized(alterations) {
                val current = readTask(job)?.takeIf { it.queued && it.revision == task.revision } ?: return@synchronized false
                val retry = error !is DownloadTransfer.InvalidResponse && current.attempts < 3
                write(current.copy(attempts = current.attempts + 1,
                    status = if (retry) DownloadManager.STATUS_PENDING else DownloadManager.STATUS_FAILED,
                    error = error.message ?: "Download failed"))
                retry
            }
        } finally {
            synchronized(alterations) {
                running.remove(job)
                val remaining = readTask(job)
                if (remaining?.queued == true) notifications.queued(remaining)
                else if (remaining?.status != DownloadManager.STATUS_SUCCESSFUL) notifications.dismiss(job)
                updates.value++
            }
        }
    }

    private fun current(task: Task): Task? = synchronized(alterations) {
        readTask(task.job)?.takeIf { it.queued && it.revision == task.revision }
    }

    private fun rememberTransfer(task: Task, total: Long, validator: String?) = synchronized(alterations) {
        val active = current(task) ?: throw CancellationException()
        write(active.copy(total = total, validator = validator, error = null))
    }

    private fun complete(task: Task, partial: File, destination: File, checkActive: () -> Unit) {
        checkActive()
        fun activeTask(): Task? {
            checkActive()
            return current(task)
        }
        val active = current(task) ?: throw CancellationException()
        val customDir = active.directoryUri
        if (customDir != null) {
            val uri = exportToSafDirectory(active, partial, customDir) { activeTask() != null }
            notifications.complete(saveExport(uri, partial, ::activeTask))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val local = if (destination.isFile) destination else partial
            val uri = try {
                exportToGallery(active, local) { activeTask() != null }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (uri != null) {
                notifications.complete(saveExport(uri, local, ::activeTask))
                return
            }
        }
        synchronized(alterations) {
            val latest = activeTask() ?: throw CancellationException()
            if (!destination.isFile && !partial.renameTo(destination)) throw IOException("Couldn't save the completed video")
            val saved = latest.copy(status = DownloadManager.STATUS_SUCCESSFUL, total = destination.length(), error = null)
            write(saved)
            notifications.complete(saved)
        }
    }

    private fun deleteExport(uri: Uri) {
        if (uri.authority == MediaStore.AUTHORITY) app.contentResolver.delete(uri, null, null)
        else DocumentsContract.deleteDocument(app.contentResolver, uri)
    }

    private fun saveExport(uri: Uri, local: File, currentTask: () -> Task?): Task {
        try {
            val saved = synchronized(alterations) {
                val active = currentTask() ?: throw CancellationException()
                val completed = active.copy(
                    status = DownloadManager.STATUS_SUCCESSFUL,
                    total = local.length(),
                    outputUri = uri.toString(),
                    error = null,
                )
                write(completed)
                completed
            }
            local.delete()
            return saved
        } catch (error: Exception) {
            runCatching { deleteExport(uri) }
            throw error
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun exportToGallery(task: Task, local: File, isCurrent: () -> Boolean): Uri {
        val resolver = app.contentResolver
        val fileBase = sanitizeSegment(task.item.title).ifBlank { "video-${task.job}" }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$fileBase.${task.extension}")
            put(MediaStore.MediaColumns.MIME_TYPE, videoMime(task.extension))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Vinodham")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Couldn't create a video in the gallery")
        try {
            copyExport(local, uri, isCurrent)
            if (!isCurrent()) throw CancellationException()
            val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, published, null, null) != 1) throw IOException("Couldn't publish video to the gallery")
            return uri
        } catch (error: Exception) {
            runCatching { deleteExport(uri) }
            throw error
        }
    }

    private fun exportToSafDirectory(task: Task, partial: File, treeUriRaw: String, isCurrent: () -> Boolean): Uri {
        val resolver = app.contentResolver
        val treeUri = Uri.parse(treeUriRaw)
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val baseTitle = sanitizeSegment(task.item.title.substringBeforeLast(" · "))
        val segments = buildList {
            add("Vinodham")
            add(baseTitle.ifBlank { "Downloads" })
            val season = task.item.playbackSeason
            if (season != null && task.item.kind != MediaKind.movie) {
                add("Season $season")
            }
        }
        for (segment in segments) {
            folderUri = ensureSafSubdir(treeUri, folderUri, segment)
        }
        val fileBase = sanitizeSegment(task.item.title).ifBlank { "video-${task.job}" }
        val mime = videoMime(task.extension)
        val docUri = DocumentsContract.createDocument(resolver, folderUri, mime, "$fileBase.${task.extension}")
            ?: throw IOException("Couldn't create file in the selected download folder")
        try {
            copyExport(partial, docUri, isCurrent)
            return docUri
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, docUri) }
            throw error
        }
    }

    private fun videoMime(extension: String) = when (extension) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "ts" -> "video/mp2t"
        "mpg", "mpeg" -> "video/mpeg"
        else -> "video/*"
    }

    private fun copyExport(local: File, uri: Uri, isCurrent: () -> Boolean) {
        app.contentResolver.openOutputStream(uri, "w")?.use { out ->
            FileInputStream(local).use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    if (!isCurrent()) throw CancellationException()
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                }
            }
        } ?: throw IOException("Couldn't write the downloaded video")
    }

    private fun ensureSafSubdir(treeUri: Uri, parentUri: Uri, name: String): Uri {
        val resolver = app.contentResolver
        val parentDocId = DocumentsContract.getDocumentId(parentUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                if (idIdx >= 0 && nameIdx >= 0 && mimeIdx >= 0) {
                    if (cursor.getString(nameIdx) == name && cursor.getString(mimeIdx) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(idIdx))
                    }
                }
            }
        }
        return DocumentsContract.createDocument(resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw IOException("Couldn't create subfolder '$name' in the download folder")
    }

    private fun safFileSize(rawUri: String): Long {
        return runCatching {
            val uri = Uri.parse(rawUri)
            app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) return@use cursor.getLong(idx)
                }
                -1L
            }?.takeIf { it > 0 } ?: app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("""[^\w\s.\-]"""), "").trim().replace(Regex("""\s+"""), " ")

    private fun transferredBytes(folder: File, task: Task): Long {
        val partialBytes = File(folder, partName(task)).length()
        if (task.chunks <= 1) return partialBytes
        val chunkBytes = (0 until task.chunks).sumOf { idx -> File(folder, "video-${task.job}.part.$idx").length() }
        return maxOf(partialBytes, chunkBytes)
    }

    private fun finalFileExists(task: Task): Boolean =
        if (task.outputUri != null) safFileSize(task.outputUri) > 0
        else File(folder(), filename(task)).isFile

    fun queuedNotification(job: Int): android.app.Notification? = synchronized(alterations) {
        readTask(job)?.takeIf(Task::queued)?.let(notifications::queuedNotification)
    }

    private fun schedule(task: Task, userInitiated: Boolean = false) {
        val network = if (settingsPrefs.getBoolean("downloads_unmetered_only", false))
            JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        fun builder() = JobInfo.Builder(task.job, ComponentName(app, VideoDownloadJob::class.java))
            .setRequiredNetworkType(network)
        if (userInitiated && android.os.Build.VERSION.SDK_INT >= 34) {
            val scheduled = try {
                scheduler.schedule(builder().setUserInitiated(true).apply {
                    if (task.total > 0) setEstimatedNetworkBytes(task.total, 0)
                }.build()) == JobScheduler.RESULT_SUCCESS
            } catch (_: IllegalStateException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (scheduled) return
        }
        val info = builder().setPersisted(true).setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        if (scheduler.schedule(info) != JobScheduler.RESULT_SUCCESS) throw IOException("Android couldn't schedule the download")
    }

    private fun write(task: Task) {
        if (!prefs.edit().putString(task.job.toString(), task.json()).commit()) throw IOException("Couldn't update the download")
        updates.value++
    }

    private fun tasks(): List<Task> = prefs.all.keys.mapNotNull { it.toIntOrNull()?.let(::readTask) }

    private fun readTask(job: Int): Task? {
        val raw = prefs.getString(job.toString(), null) ?: return null
        return runCatching {
            val value = JSONObject(raw)
            val extension = value.getString("extension").takeIf { it in videoExtensions } ?: return null
            Task(
                job = job,
                item = MediaItem.from(value.getJSONObject("item")),
                stream = StreamResult.from(value.getJSONObject("stream")),
                extension = extension,
                status = value.getInt("status"),
                revision = value.optInt("revision"),
                attempts = value.optInt("attempts"),
                total = value.optLong("total", -1L),
                validator = value.text("validator"),
                createdAt = value.optLong("createdAt"),
                error = value.text("error"),
                chunks = value.optInt("chunks", 1).coerceIn(1, 8),
                directoryUri = value.text("directoryUri"),
                outputUri = value.text("outputUri"),
            )
        }.getOrNull()
    }

    private fun jobId(id: Long) = (-id).takeIf { it in FIRST_JOB.toLong()..LAST_JOB.toLong() }?.toInt() ?: -1
    private fun fileLock(job: Int) = files[job % files.size]
    private fun filename(task: Task) = "video-${task.job}.${task.extension}"
    private fun partName(task: Task) = "video-${task.job}.partial"

    private fun folder() = File(app.filesDir, "resumable_downloads")

    companion object {
        private const val FIRST_JOB = 0x53000000
        private const val LAST_JOB = 0x53ffffff
        @Volatile private var instance: DownloadQueue? = null

        fun get(context: Context): DownloadQueue = instance ?: synchronized(this) {
            instance ?: DownloadQueue(context).also { instance = it }
        }
    }
}
