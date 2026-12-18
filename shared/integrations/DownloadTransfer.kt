package com.devxrohan.nuvora

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

internal const val DEFAULT_DOWNLOAD_CONNECTIONS = 3

internal data class DownloadTransferInput(val job: Int, val address: HttpUrl, val headers: Map<String, String>, val chunks: Int)
internal data class DownloadCheckpoint(val total: Long, val validator: String?)

internal class DownloadTransfer {
    internal class InvalidResponse(message: String) : IOException(message)
    private class RestartChunkedException(message: String) : IOException(message)
    private data class Range(val start: Long, val end: Long, val total: Long)
    private data class Plan(val offset: Long, val validator: String?)
    private data class ChunkSpec(val index: Int, val start: Long, val end: Long) {
        val expectedLength get() = end - start + 1
    }

    suspend fun fetch(
        client: OkHttpClient,
        task: DownloadTransferInput,
        partial: File,
        destination: File,
        lock: Any,
        current: () -> DownloadCheckpoint?,
        checkpoint: (Long, String?) -> Unit,
        progress: (Long, Long) -> Unit,
        finish: (File, File) -> Unit,
    ) {
        if (task.chunks > 1) {
            fetchChunked(client, task, partial, destination, lock, current, checkpoint, progress, finish)
        } else {
            fetchSingle(client, task, partial, destination, lock, current, checkpoint, progress, finish)
        }
    }

    private suspend fun fetchChunked(
        client: OkHttpClient,
        task: DownloadTransferInput,
        partial: File,
        destination: File,
        lock: Any,
        current: () -> DownloadCheckpoint?,
        checkpoint: (Long, String?) -> Unit,
        progress: (Long, Long) -> Unit,
        finish: (File, File) -> Unit,
    ) {
        val address = task.address
        var restarted = false
        while (true) {
            val active = withContext(Dispatchers.IO) {
                synchronized(lock) {
                    val active = current() ?: throw CancellationException()
                    val folder = checkNotNull(partial.parentFile)
                    if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) {
                        throw IOException("Couldn't create the downloads folder")
                    }
                    if (destination.isFile && destination.length() == 0L && !destination.delete()) {
                        throw IOException("Couldn't replace the empty download file")
                    }
                    if (destination.isFile || (active.total > 0 && partial.length() == active.total)) {
                        clearChunkFiles(partial, task.job)
                        finish(partial, destination)
                        return@synchronized null
                    }
                    active
                }
            } ?: return
            if (partial.length() > 0L && !chunkFile(partial, task.job, 0).exists() &&
                (1 until task.chunks).none { chunkFile(partial, task.job, it).exists() }) {
                fetchSingle(client, task, partial, destination, lock, current, checkpoint, progress, finish)
                return
            }

            var total = active.total
            var validator = active.validator
            if (total <= 0 || validator == null) {
                withContext(Dispatchers.IO) {
                    synchronized(lock) {
                        clearPartialAndChunks(partial, task.job, checkpoint)
                    }
                }
                val probeRequest = request(address, task.headers, rangeHeader = "bytes=0-0", ifRange = null)
                val probed = client.read(probeRequest) { response ->
                    validateHeaders(response)
                    if (response.code != 206) return@read null
                    val range = readRange(response)
                    val v = downloadValidator(response) ?: return@read null
                    if (range.start != 0L || range.end != 0L) return@read null
                    range.total to v
                }
                if (probed == null || probed.first < MIN_CHUNKED_BYTES) {
                    withContext(Dispatchers.IO) {
                        synchronized(lock) { clearPartialAndChunks(partial, task.job, checkpoint) }
                    }
                    fetchSingle(client, task, partial, destination, lock, current, checkpoint, progress, finish)
                    return
                }
                total = probed.first
                validator = probed.second
                withContext(Dispatchers.IO) {
                    synchronized(lock) { checkpoint(total, validator) }
                }
            }

            if (total < MIN_CHUNKED_BYTES) {
                fetchSingle(client, task, partial, destination, lock, current, checkpoint, progress, finish)
                return
            }

            val specs = chunkSpecs(total, task.chunks)
            val totalWritten = AtomicLong(specs.sumOf { chunkFile(partial, task.job, it.index).length() })
            val lastReportMs = AtomicLong(0L)

            try {
                coroutineScope {
                    specs.map { spec ->
                        async(Dispatchers.IO) {
                            downloadChunk(
                                client = client,
                                address = address,
                                task = task,
                                partial = partial,
                                spec = spec,
                                expectedTotal = total,
                                expectedValidator = validator,
                                current = current,
                                onBytes = { delta ->
                                    val written = totalWritten.addAndGet(delta)
                                    val now = System.nanoTime() / 1_000_000L
                                    val prev = lastReportMs.get()
                                    if (now - prev >= 2000 && lastReportMs.compareAndSet(prev, now)) {
                                        progress(written, total)
                                    }
                                },
                            )
                        }
                    }.awaitAll()
                }
            } catch (restart: RestartChunkedException) {
                withContext(Dispatchers.IO) {
                    synchronized(lock) { clearPartialAndChunks(partial, task.job, checkpoint) }
                }
                if (restarted) {
                    fetchSingle(client, task, partial, destination, lock, current, checkpoint, progress, finish)
                    return
                }
                restarted = true
                continue
            }

            val completed = withContext(Dispatchers.IO) {
                synchronized(lock) {
                    if (current() == null) throw CancellationException()
                    val allReady = specs.all { chunkFile(partial, task.job, it.index).length() == it.expectedLength }
                    if (!allReady) return@synchronized false
                    if (partial.exists() && !partial.delete()) throw IOException("Couldn't replace the partial download")
                    FileOutputStream(partial, false).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        try {
                            for (spec in specs) {
                                val part = chunkFile(partial, task.job, spec.index)
                                FileInputStream(part).use { input ->
                                    while (true) {
                                        if (current() == null) throw CancellationException()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        output.write(buffer, 0, count)
                                    }
                                }
                            }
                        } finally {
                            output.fd.sync()
                        }
                    }
                    if (partial.length() != total) throw IOException("Assembled download size mismatch")
                    clearChunkFiles(partial, task.job)
                    finish(partial, destination)
                    true
                }
            }
            if (completed) return
        }
    }

    private suspend fun downloadChunk(
        client: OkHttpClient,
        address: HttpUrl,
        task: DownloadTransferInput,
        partial: File,
        spec: ChunkSpec,
        expectedTotal: Long,
        expectedValidator: String,
        current: () -> DownloadCheckpoint?,
        onBytes: (Long) -> Unit,
    ) {
        val context = currentCoroutineContext()
        val file = chunkFile(partial, task.job, spec.index)
        while (true) {
            if (current() == null) throw CancellationException()
            val existing = file.length()
            if (existing > spec.expectedLength) throw RestartChunkedException("Chunk exceeded expected range")
            if (existing == spec.expectedLength) return

            val reqStart = spec.start + existing
            val req = request(address, task.headers, rangeHeader = "bytes=$reqStart-${spec.end}", ifRange = expectedValidator)
            client.read(req) { response ->
                val active = current() ?: throw CancellationException()
                if (response.code == 416 || response.code == 200) {
                    throw RestartChunkedException("Server ignored chunk range")
                }
                validateHeaders(response)
                if (response.code != 206) throw IOException("Download server returned HTTP ${response.code}")

                val range = readRange(response)
                val serverValidator = downloadValidator(response)
                if (range.start != reqStart || range.end > spec.end) {
                    throw InvalidResponse("The server returned the wrong file range")
                }
                if (active.validator != expectedValidator ||
                    (serverValidator != null && serverValidator != expectedValidator) ||
                    range.total != expectedTotal
                ) {
                    throw RestartChunkedException("Remote file changed during chunked transfer")
                }

                if (range.start == 0L) validateFileStart(response)
                val expectedBytes = range.end - range.start + 1
                FileOutputStream(file, existing > 0).use { output ->
                    val buffered = BufferedOutputStream(output, 128 * 1024)
                    var lastCheck = 0L
                    try {
                        val input = response.body.byteStream()
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            context.ensureActive()
                            val checkAt = System.nanoTime()
                            if (checkAt - lastCheck >= 200_000_000L) {
                                if (current() == null) throw CancellationException()
                                lastCheck = checkAt
                            }
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count > expectedBytes - copied) {
                                throw InvalidResponse("The server sent more data than expected")
                            }
                            buffered.write(buffer, 0, count)
                            copied += count
                            onBytes(count.toLong())
                        }
                        if (copied != expectedBytes) throw IOException("Chunk transfer ended early")
                    } finally {
                        buffered.flush()
                        output.fd.sync()
                    }
                }
            }
        }
    }

    private suspend fun fetchSingle(
        client: OkHttpClient,
        task: DownloadTransferInput,
        partial: File,
        destination: File,
        lock: Any,
        current: () -> DownloadCheckpoint?,
        checkpoint: (Long, String?) -> Unit,
        progress: (Long, Long) -> Unit,
        finish: (File, File) -> Unit,
    ) {
        val address = task.address
        val context = currentCoroutineContext()
        var lastProgress = 0L
        while (true) {
            val plan = withContext(Dispatchers.IO) {
                synchronized(lock) {
                    val active = current() ?: throw CancellationException()
                    val folder = checkNotNull(partial.parentFile)
                    if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) {
                        throw IOException("Couldn't create the downloads folder")
                    }
                    val bytes = partial.length()
                    if (destination.isFile && destination.length() == 0L && !destination.delete()) {
                        throw IOException("Couldn't replace the empty download file")
                    }
                    if (destination.isFile || (active.total > 0 && bytes == active.total)) {
                        finish(partial, destination)
                        return@synchronized null
                    }
                    val validator = active.validator
                    if (bytes > 0 && validator != null && (active.total < 0 || bytes < active.total)) {
                        Plan(bytes, validator)
                    } else Plan(0, null)
                }
            } ?: return
            val request = request(
                address,
                task.headers,
                rangeHeader = if (plan.offset > 0 && plan.validator != null) "bytes=${plan.offset}-" else null,
                ifRange = plan.validator.takeIf { plan.offset > 0 },
            )
            val done = client.read(request) { response ->
                synchronized(lock) {
                    val active = current() ?: throw CancellationException()
                    if (plan.offset > 0 && response.code == 416) {
                        clearPartial(partial, checkpoint)
                        return@read false
                    }
                    validateHeaders(response)
                    val validator = downloadValidator(response)
                    val range = if (response.code == 206) readRange(response) else null
                    val offset = range?.start ?: 0L
                    val total = range?.total ?: response.body.contentLength()
                    if (range != null) {
                        if (range.start != plan.offset || (plan.offset > 0 && partial.length() != plan.offset)) {
                            throw InvalidResponse("The server returned the wrong file range")
                        }
                        if (plan.offset > 0 && (active.validator != plan.validator ||
                                (validator != null && validator != plan.validator) ||
                                (active.total > 0 && active.total != total))) {
                            clearPartial(partial, checkpoint)
                            return@read false
                        }
                    }
                    val responseBytes = range?.let { it.end - it.start + 1 } ?: total
                    val savedValidator = validator ?: plan.validator.takeIf { offset > 0 }
                    if (offset == 0L) {
                        validateFileStart(response)
                        clearPartial(partial, checkpoint)
                    }
                    checkpoint(total, savedValidator)

                    FileOutputStream(partial, offset > 0).use { output ->
                        val buffered = BufferedOutputStream(output, 128 * 1024)
                        var lastCheck = 0L
                        try {
                            val input = response.body.byteStream()
                            val buffer = ByteArray(64 * 1024)
                            var copied = 0L
                            while (true) {
                                context.ensureActive()
                                val checkAt = System.nanoTime()
                                if (checkAt - lastCheck >= 200_000_000L) {
                                    if (current() == null) throw CancellationException()
                                    lastCheck = checkAt
                                }
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (responseBytes >= 0 && count > responseBytes - copied) {
                                    throw InvalidResponse("The server sent more data than expected")
                                }
                                buffered.write(buffer, 0, count)
                                copied += count
                                val now = System.nanoTime() / 1_000_000L
                                if (now - lastProgress >= 2000) {
                                    progress(offset + copied, total)
                                    lastProgress = now
                                }
                            }
                            if (responseBytes >= 0 && copied != responseBytes) throw IOException("The transfer ended early")
                            if (copied == 0L) throw IOException("The server returned an empty video")
                        } finally {
                            buffered.flush()
                            output.fd.sync()
                        }
                    }
                    if (range != null && partial.length() < total) {
                        if (savedValidator == null) throw InvalidResponse("The server cannot verify a resumed transfer")
                        return@read false
                    }
                    finish(partial, destination)
                    true
                }
            }
            if (done) return
        }
    }

    private fun validateFileStart(response: Response) {
        if (response.body.source().inspectMediaPrefix().blocksDirectDownload()) {
            throw InvalidResponse("The source is a playlist or web page")
        }
    }

    private fun validateHeaders(response: Response) {
        if (!response.isSuccessful) {
            val reason = "Download server returned HTTP ${response.code}"
            if (response.code in 400..499 && response.code !in listOf(408, 425, 429)) throw InvalidResponse(reason)
            throw IOException(reason)
        }
        val contentType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (contentType in unsupportedTypes) throw InvalidResponse("The source is not a downloadable video")
        val encoding = response.header("Content-Encoding")
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
            throw InvalidResponse("The server changed the download encoding")
        }
    }

    private fun request(address: HttpUrl, headers: Map<String, String>, rangeHeader: String?, ifRange: String?): Request {
        return Request.Builder().url(address).apply {
            headers.forEach { (name, value) -> addHeader(name, value) }
            header("Accept-Encoding", "identity")
            if (rangeHeader != null) header("Range", rangeHeader)
            if (ifRange != null) header("If-Range", ifRange)
        }.build()
    }

    private fun chunkSpecs(total: Long, chunks: Int): List<ChunkSpec> {
        val count = chunks.coerceIn(1, 8)
        val size = total / count
        return (0 until count).map { idx ->
            val start = idx * size
            val end = if (idx == count - 1) total - 1 else (idx + 1) * size - 1
            ChunkSpec(idx, start, end)
        }
    }

    private fun chunkFile(partial: File, job: Int, index: Int): File =
        File(partial.parentFile, "video-$job.part.$index")

    private fun clearChunkFiles(partial: File, job: Int) {
        val prefix = "video-$job.part."
        partial.parentFile?.listFiles { file -> file.name.startsWith(prefix) }?.forEach { file ->
            if (file.exists() && !file.delete()) throw IOException("Couldn't replace the chunk download")
        }
    }

    private fun clearPartialAndChunks(partial: File, job: Int, checkpoint: (Long, String?) -> Unit) {
        clearChunkFiles(partial, job)
        clearPartial(partial, checkpoint)
    }

    private fun clearPartial(partial: File, checkpoint: (Long, String?) -> Unit) {
        if (partial.exists() && !partial.delete()) throw IOException("Couldn't replace the partial download")
        checkpoint(-1, null)
    }

    private fun readRange(response: Response): Range {
        val header = response.header("Content-Range") ?: throw InvalidResponse("The server omitted Content-Range")
        val match = contentRange.matchEntire(header) ?: throw InvalidResponse("Invalid file range")
        val values = match.groupValues.drop(1).map { it.toLongOrNull() }
        val start = values[0] ?: throw InvalidResponse("Invalid range start")
        val end = values[1] ?: throw InvalidResponse("Invalid range end")
        val total = values[2] ?: throw InvalidResponse("Invalid video length")
        if (start < 0 || end < start || end >= total) throw InvalidResponse("Invalid file range")
        val length = response.body.contentLength()
        if (length >= 0 && length != end - start + 1) throw InvalidResponse("Inconsistent video length")
        return Range(start, end, total)
    }

    companion object {
        private const val MIN_CHUNKED_BYTES = 512L * 1024L
    }
}

private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

internal fun downloadValidator(response: Response): String? =
    response.header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') && it.length >= 2 }
        ?: response.header("Last-Modified")?.takeIf { it.isNotBlank() }
