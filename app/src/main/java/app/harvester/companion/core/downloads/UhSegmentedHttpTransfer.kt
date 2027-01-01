package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLongArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import mozilla.components.browser.state.state.content.DownloadState
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

// --- Section: SegmentedChunkTransfer ---

internal class SegmentedNetworkDropException(val copiedBytes: Long) : IOException("Network lost during chunk transfer")

/**
 * Multi-connection byte-range HTTP transfer coordinator for regular large files (>= 4 MB).
 * Probes byte 0..0 cleanly without wasting requests on servers that ignore Range, splits
 * verified Range-capable transfers into 2..4 resumable checkpointed `.part` files, and
 * reassembles them sequentially into [UhDownloadFileWriter].
 */
internal object UhSegmentedHttpTransfer {

    private const val MIN_SEGMENTED_BYTES = 4L * 1024L * 1024L
    private const val MAX_CHUNKS = 4
    private const val CHUNK_META_FILE = "segmented_plan.json"

    private data class ChunkSpec(
        val index: Int,
        val start: Long,
        val end: Long,
    ) {
        val expectedLength: Long get() = (end - start + 1L).coerceAtLeast(0L)
    }

    private data class SegmentedPlan(
        val totalBytes: Long,
        val etag: String,
        val lastModified: String,
        val chunks: List<ChunkSpec>,
    )

    sealed class StartOutcome {
        data class InlineResponse(val response: Response) : StartOutcome()
        object FallbackSingleStream : StartOutcome()
        data class SegmentedCompleted(val copiedBytes: Long, val totalBytes: Long) : StartOutcome()
    }

    fun hasSavedPlan(context: Context, downloadId: String, isPrivate: Boolean): Boolean {
        val workDir = UhMediaProbeCacheAndCheckpoints.checkpointWorkDir(context, downloadId, isPrivate)
        return File(workDir, CHUNK_META_FILE).isFile
    }

    suspend fun trySegmentedOrOpenProbe(
        context: Context,
        client: OkHttpClient,
        download: DownloadState,
        threads: Int,
        headers: Map<String, String>,
        shouldScoped: Boolean,
        uhWriter: UhDownloadFileWriter,
        uhEstimator: UhDownloadEstimator,
        isCancelledOrPaused: () -> Boolean,
        isNetworkAvailable: () -> Boolean,
        onProgress: (DownloadState, Long, Long) -> Unit,
    ): StartOutcome {
        val workDir = UhMediaProbeCacheAndCheckpoints.checkpointWorkDir(context, download.id, download.private)
        val existingPlan = loadPlan(workDir)
        if (existingPlan != null) {
            val doneBytes = executePlan(
                context = context,
                client = client,
                url = download.url,
                headers = headers,
                workDir = workDir,
                plan = existingPlan,
                download = download,
                shouldScoped = shouldScoped,
                uhWriter = uhWriter,
                uhEstimator = uhEstimator,
                isCancelledOrPaused = isCancelledOrPaused,
                isNetworkAvailable = isNetworkAvailable,
                onProgress = onProgress,
            )
            return StartOutcome.SegmentedCompleted(doneBytes, existingPlan.totalBytes)
        }

        val probeReq = buildRequest(download.url, headers, rangeHeader = "bytes=0-0")
        val resp = client.newCall(probeReq).execute()
        if (!resp.isSuccessful) {
            return StartOutcome.InlineResponse(resp)
        }

        if (resp.code == 200) {
            // Server ignored Range and returned the full stream inline — reuse immediately without a second call.
            return StartOutcome.InlineResponse(resp)
        }

        val contentRangeTotal = parseTotalFromContentRange(resp.header("Content-Range"))
        val acceptRanges = resp.header("Accept-Ranges")?.trim().orEmpty()
        val etag = resp.header("ETag")?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("W/", true) }.orEmpty()
        val lastMod = resp.header("Last-Modified")?.trim().orEmpty()
        val safeThreads = threads.coerceIn(1, MAX_CHUNKS)

        val supportsParallel = safeThreads >= 2 &&
            resp.code == 206 &&
            contentRangeTotal != null &&
            contentRangeTotal >= MIN_SEGMENTED_BYTES &&
            !acceptRanges.equals("none", ignoreCase = true)

        if (!supportsParallel) {
            resp.close()
            return StartOutcome.FallbackSingleStream
        }

        // Persist the already-received byte 0 into chunk 0 so nothing is wasted or double-fetched.
        val firstBytes = resp.use { r -> r.body?.bytes() }
        if (firstBytes == null || firstBytes.isEmpty()) {
            return StartOutcome.FallbackSingleStream
        }
        val chunk0File = File(workDir, "seg_0.part")
        if (!chunk0File.exists() || chunk0File.length() == 0L) {
            FileOutputStream(chunk0File, false).use { it.write(firstBytes) }
        }

        val plan = buildPlan(
            totalBytes = contentRangeTotal ?: 0L,
            chunkCount = safeThreads,
            etag = etag,
            lastModified = lastMod,
        )
        savePlan(workDir, plan)

        val copied = executePlan(
            context = context,
            client = client,
            url = download.url,
            headers = headers,
            workDir = workDir,
            plan = plan,
            download = download,
            shouldScoped = shouldScoped,
            uhWriter = uhWriter,
            uhEstimator = uhEstimator,
            isCancelledOrPaused = isCancelledOrPaused,
            isNetworkAvailable = isNetworkAvailable,
            onProgress = onProgress,
        )
        return StartOutcome.SegmentedCompleted(copied, plan.totalBytes)
    }

    private suspend fun executePlan(
        context: Context,
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        workDir: File,
        plan: SegmentedPlan,
        download: DownloadState,
        shouldScoped: Boolean,
        uhWriter: UhDownloadFileWriter,
        uhEstimator: UhDownloadEstimator,
        isCancelledOrPaused: () -> Boolean,
        isNetworkAvailable: () -> Boolean,
        onProgress: (DownloadState, Long, Long) -> Unit,
    ): Long {
        val progressPerChunk = AtomicLongArray(plan.chunks.size)
        plan.chunks.forEach { spec ->
            val f = File(workDir, "seg_${spec.index}.part")
            if (f.isFile) progressPerChunk.set(spec.index, f.length().coerceAtMost(spec.expectedLength))
        }

        val progressLock = Any()
        var lastEmitMs = 0L
        var latestDownload = download.copy(contentLength = plan.totalBytes)

        fun reportProgress(force: Boolean = false) {
            val totalCopied = (0 until progressPerChunk.length()).sumOf { progressPerChunk.get(it) }
            val now = System.currentTimeMillis()
            val shouldEmit = synchronized(progressLock) {
                if (force || now - lastEmitMs >= 350L) {
                    lastEmitMs = now
                    true
                } else false
            }
            if (shouldEmit) {
                uhEstimator.recordProgress(download.id, totalCopied)
                val updated = latestDownload.copy(
                    currentBytesCopied = totalCopied,
                    contentLength = plan.totalBytes,
                    status = DownloadState.Status.DOWNLOADING,
                )
                latestDownload = updated
                onProgress(updated, totalCopied, plan.totalBytes)
            }
        }

        reportProgress(force = true)

        try {
            coroutineScope {
                plan.chunks.map { spec ->
                    async(Dispatchers.IO) {
                        fetchChunk(
                            client = client,
                            url = url,
                            headers = headers,
                            etag = plan.etag,
                            lastModified = plan.lastModified,
                            partFile = File(workDir, "seg_${spec.index}.part"),
                            spec = spec,
                            isCancelledOrPaused = isCancelledOrPaused,
                            isNetworkAvailable = isNetworkAvailable,
                            onChunkBytes = { written ->
                                progressPerChunk.set(spec.index, written)
                                reportProgress(force = false)
                            },
                            currentTotalProvider = {
                                (0 until progressPerChunk.length()).sumOf { progressPerChunk.get(it) }
                            },
                        )
                    }
                }.awaitAll()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (drop: SegmentedNetworkDropException) {
            throw drop
        } catch (io: IOException) {
            if (io.message?.contains("validator", ignoreCase = true) == true ||
                io.message?.contains("did not return 206", ignoreCase = true) == true
            ) {
                UhMediaProbeCacheAndCheckpoints.clearCheckpoint(context, download.id)
            }
            throw io
        }

        val missingChunk = plan.chunks.firstOrNull { spec ->
            val f = File(workDir, "seg_${spec.index}.part")
            !f.isFile || f.length() != spec.expectedLength
        }
        if (missingChunk != null) {
            throw IOException("Incomplete chunk ${missingChunk.index}")
        }

        val totalWritten = assembleChunksIntoFinalFile(
            workDir = workDir,
            plan = plan,
            download = latestDownload,
            shouldScoped = shouldScoped,
            uhWriter = uhWriter,
            isCancelledOrPaused = isCancelledOrPaused,
            onUpdateState = { latestDownload = it },
        )
        if (!download.private) {
            UHLog.d("download", "Segmented ${plan.chunks.size}-conn download complete: ${download.fileName} ($totalWritten bytes)")
        }
        UhMediaProbeCacheAndCheckpoints.clearCheckpoint(context, download.id)
        return totalWritten
    }

    private fun fetchChunk(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        etag: String,
        lastModified: String,
        partFile: File,
        spec: ChunkSpec,
        isCancelledOrPaused: () -> Boolean,
        isNetworkAvailable: () -> Boolean,
        onChunkBytes: (Long) -> Unit,
        currentTotalProvider: () -> Long,
    ) {
        val existing = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
        if (existing >= spec.expectedLength) {
            if (existing > spec.expectedLength) {
                FileOutputStream(partFile, true).channel.use { it.truncate(spec.expectedLength) }
            }
            onChunkBytes(spec.expectedLength)
            return
        }

        val startAt = spec.start + existing
        val validator = etag.ifBlank { lastModified }.ifBlank { null }
        val req = buildRequest(url, headers, rangeHeader = "bytes=$startAt-${spec.end}", ifRange = validator)
        client.newCall(req).execute().use { resp ->
            if (resp.code == 412 || resp.code == 416) {
                partFile.delete()
                throw IOException("Range validator changed (HTTP ${resp.code})")
            }
            if (resp.code != 206) {
                throw IOException("Server did not return 206 for chunk ${spec.index} (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IOException("Empty chunk body ${spec.index}")
            var written = existing
            body.byteStream().use { input ->
                FileOutputStream(partFile, existing > 0L).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelledOrPaused()) throw CancellationException("Download paused or cancelled")
                        if (!isNetworkAvailable()) throw SegmentedNetworkDropException(currentTotalProvider())
                        val maxWant = (spec.expectedLength - written).coerceAtMost(buf.size.toLong()).toInt()
                        if (maxWant <= 0) break
                        val n = input.read(buf, 0, maxWant)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        written += n
                        onChunkBytes(written)
                    }
                    output.flush()
                }
            }
            if (written < spec.expectedLength) {
                throw IOException("Chunk ${spec.index} truncated at $written/${spec.expectedLength}")
            }
        }
    }

    private fun assembleChunksIntoFinalFile(
        workDir: File,
        plan: SegmentedPlan,
        download: DownloadState,
        shouldScoped: Boolean,
        uhWriter: UhDownloadFileWriter,
        isCancelledOrPaused: () -> Boolean,
        onUpdateState: (DownloadState) -> Unit,
    ): Long {
        var total = 0L
        uhWriter.useFileStream(
            download = download,
            append = false,
            shouldUseScopedStorage = shouldScoped,
            onUpdateState = onUpdateState,
        ) { outStream ->
            val buf = ByteArray(64 * 1024)
            plan.chunks.forEach { spec ->
                val partFile = File(workDir, "seg_${spec.index}.part")
                partFile.inputStream().use { input ->
                    while (true) {
                        if (isCancelledOrPaused()) throw CancellationException("Download stopped")
                        val n = input.read(buf)
                        if (n <= 0) break
                        outStream.write(buf, 0, n)
                        total += n
                    }
                }
            }
            outStream.flush()
        }
        return total
    }

    private fun buildRequest(
        url: String,
        headers: Map<String, String>,
        rangeHeader: String? = null,
        ifRange: String? = null,
    ): Request = Request.Builder().url(url).get().apply {
        var hasUa = false
        headers.forEach { (k, v) ->
            if (v.isBlank() || k.equals("Range", true) || k.equals("If-Range", true)) return@forEach
            if (k.equals("User-Agent", true)) hasUa = true
            header(k, v)
        }
        if (!hasUa) header("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
        if (!rangeHeader.isNullOrBlank()) header("Range", rangeHeader)
        if (!ifRange.isNullOrBlank()) header("If-Range", ifRange)
    }.build()

    private fun buildPlan(
        totalBytes: Long,
        chunkCount: Int,
        etag: String,
        lastModified: String,
    ): SegmentedPlan {
        val count = chunkCount.coerceIn(2, MAX_CHUNKS)
        val perChunk = totalBytes / count
        val chunks = ArrayList<ChunkSpec>(count)
        var cursor = 0L
        for (i in 0 until count) {
            val end = if (i == count - 1) totalBytes - 1L else (cursor + perChunk - 1L)
            chunks.add(ChunkSpec(index = i, start = cursor, end = end))
            cursor = end + 1L
        }
        return SegmentedPlan(totalBytes, etag, lastModified, chunks)
    }

    private fun savePlan(workDir: File, plan: SegmentedPlan) {
        runCatching {
            val arr = JSONArray().apply {
                plan.chunks.forEach { c ->
                    put(JSONObject().put("i", c.index).put("s", c.start).put("e", c.end))
                }
            }
            val root = JSONObject()
                .put("total", plan.totalBytes)
                .put("etag", plan.etag)
                .put("lastMod", plan.lastModified)
                .put("chunks", arr)
            File(workDir, CHUNK_META_FILE).writeText(root.toString())
        }
    }

    private fun loadPlan(workDir: File): SegmentedPlan? {
        val f = File(workDir, CHUNK_META_FILE)
        if (!f.isFile) return null
        return runCatching {
            val root = JSONObject(f.readText())
            val total = root.optLong("total", 0L)
            val arr = root.optJSONArray("chunks") ?: return null
            if (total <= 0L || arr.length() < 2) return null
            val chunks = ArrayList<ChunkSpec>(arr.length())
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: return null
                chunks.add(ChunkSpec(c.getInt("i"), c.getLong("s"), c.getLong("e")))
            }
            SegmentedPlan(
                totalBytes = total,
                etag = root.optString("etag", ""),
                lastModified = root.optString("lastMod", ""),
                chunks = chunks,
            )
        }.getOrNull()
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash >= header.length - 1) return null
        return header.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L }
    }
}
