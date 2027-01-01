package app.harvester.companion.core.downloads

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.harvester.companion.UHLog
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import okhttp3.OkHttpClient
import okhttp3.Request

// --- Section: SubtitleAndCoverFacadess ---

internal data class MuxResult(
    val outputFile: File,
    val actualExt: String,
    val actualMime: String,
)

/**
 * Shared local FFmpeg muxing pipeline for [UhMediaExtractorEngine] and [UhStreamDownloadEngine].
 * Guarantees every selected subtitle converts to UTF-8 SRT inside `.mkv`, supports clip trimming
 * with aligned offset seeking, embeds chapters & artwork, and preserves multi-language audio tracks.
 */
internal object UhMediaMuxHelper {

    fun downloadSubtitleFiles(
        workDir: File,
        tracks: List<UhExtractedSubtitleTrack>,
        defaultHeaders: Map<String, String>,
        client: OkHttpClient,
        isCancelledOrPaused: () -> Boolean,
        clipStartSec: Long? = null,
        clipEndSec: Long? = null,
    ): List<LocalSubtitleArtifact> = UhSubtitleConverter.downloadSubtitleFiles(
        workDir = workDir,
        tracks = tracks,
        defaultHeaders = defaultHeaders,
        client = client,
        isCancelledOrPaused = isCancelledOrPaused,
        clipStartSec = clipStartSec,
        clipEndSec = clipEndSec,
    )

    fun convertSubtitleTextToSrt(rawText: String, rawExt: String): String =
        UhSubtitleConverter.convertSubtitleTextToSrt(rawText, rawExt)

    fun downloadCoverArtwork(
        workDir: File,
        thumbnailUrl: String,
        headers: Map<String, String>,
        client: OkHttpClient,
    ): File? {
        if (!thumbnailUrl.startsWith("http", true)) return null
        val cachedCover = File(workDir, "cover.jpg")
        if (cachedCover.isFile && cachedCover.length() > 512L) return cachedCover

        return runCatching {
            val req = Request.Builder().url(thumbnailUrl).get().apply {
                headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value?.let {
                    if (it.isNotBlank()) header("Referer", it)
                }
            }.build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val bytes = resp.body?.bytes() ?: return@runCatching null
                if (bytes.size < 256) return@runCatching null
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
                FileOutputStream(cachedCover).use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    out.flush()
                }
                bmp.recycle()
                cachedCover.takeIf { it.isFile && it.length() > 512L }
            }
        }.getOrNull()
    }

    // --- Section: UnifiedFfmpegMkvAndMp4Muxing ---

    fun muxMediaWithTracksAndMetadata(
        videoFile: File,
        audioFiles: List<Pair<File, String>>, // file to "lang|label" or label
        subtitleFiles: List<LocalSubtitleArtifact>,
        coverFile: File?,
        title: String,
        artist: String,
        outputFile: File,
        outputExt: String,
        primaryIsTs: Boolean = false,
        chapters: List<UhChapterItem> = emptyList(),
        embedChapters: Boolean = true,
        clipStartSec: Long? = null,
        clipEndSec: Long? = null,
        mediaSeekStartSec: Long? = clipStartSec,
        mediaSeekEndSec: Long? = clipEndSec,
    ): MuxResult {
        val extLower = outputExt.lowercase(Locale.ROOT)
        // Selected subtitles or multiple audio tracks always use MKV with UTF-8 SRT for 100% playback support.
        val initialTargetExt = if ((subtitleFiles.isNotEmpty() || audioFiles.size > 1) && extLower != "mkv") {
            "mkv"
        } else {
            extLower
        }
        val initialTargetFile = if (initialTargetExt == extLower) {
            outputFile
        } else {
            File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.$initialTargetExt")
        }

        val mediaStartSec = mediaSeekStartSec?.takeIf { it > 0L }
        val absStartSec = clipStartSec?.takeIf { it > 0L }
        val absEndSec = clipEndSec?.takeIf { it > (absStartSec ?: 0L) }
        val trimDurSec = when {
            absEndSec != null -> absEndSec - (absStartSec ?: 0L)
            mediaSeekEndSec != null && mediaSeekEndSec > (mediaStartSec ?: 0L) -> mediaSeekEndSec - (mediaStartSec ?: 0L)
            else -> null
        }

        val ffMetaFile = if (embedChapters && chapters.isNotEmpty()) {
            writeChaptersMetadataFile(outputFile.parentFile ?: videoFile.parentFile, chapters, absStartSec, absEndSec)
        } else null

        var lastFfmpegLog = ""

        fun tryExecute(
            includeSubs: Boolean,
            includeCover: Boolean,
            audioCodec: String?,
            videoCodec: String? = null,
            targetFile: File = initialTargetFile,
            targetExt: String = initialTargetExt,
        ): Boolean {
            if (targetFile.exists()) targetFile.delete()
            val targetIsMkv = targetExt == "mkv"
            val targetIsMp4 = targetExt == "mp4"
            val targetFastStart = targetExt == "mp4" || targetExt == "m4a"
            val args = ArrayList<String>().apply {
                add("-y"); add("-protocol_whitelist"); add("file")
                if (mediaStartSec != null) { add("-ss"); add(mediaStartSec.toString()) }
                add("-i"); add(videoFile.absolutePath)

                var nextInput = 1
                val audioStartIdx = nextInput
                audioFiles.forEach { (af, _) ->
                    if (mediaStartSec != null) { add("-ss"); add(mediaStartSec.toString()) }
                    add("-i"); add(af.absolutePath); nextInput++
                }

                val subsToUse = if (includeSubs) subtitleFiles else emptyList()
                val chosenSubFiles = subsToUse.map { sub -> sub.srtFallbackFile ?: sub.file }
                val subStartIdx = nextInput
                subsToUse.forEachIndexed { idx, sub ->
                    if (!sub.isPreShifted && absStartSec != null) {
                        add("-ss"); add(absStartSec.toString())
                    }
                    add("-i"); add(chosenSubFiles[idx].absolutePath); nextInput++
                }

                val coverInputIdx = if (includeCover && coverFile != null && coverFile.isFile && targetIsMp4) {
                    add("-i"); add(coverFile.absolutePath)
                    nextInput++
                } else {
                    -1
                }

                val metaInputIdx = if (ffMetaFile != null && ffMetaFile.isFile) {
                    add("-i"); add(ffMetaFile.absolutePath)
                    nextInput++
                } else {
                    -1
                }

                add("-map"); add("0:v:0")
                if (audioFiles.isEmpty()) {
                    add("-map"); add("0:a?")
                } else {
                    audioFiles.forEachIndexed { idx, (_, tag) ->
                        add("-map"); add("${audioStartIdx + idx}:a:0")
                        val parts = tag.split('|', limit = 2)
                        val lang = if (parts.size == 2) parts[0].trim() else ""
                        val aLabel = (if (parts.size == 2) parts[1] else parts[0]).trim()
                        if (lang.isNotBlank()) { add("-metadata:s:a:$idx"); add("language=${iso6392OrRaw(lang)}") }
                        if (aLabel.isNotBlank()) { add("-metadata:s:a:$idx"); add("title=$aLabel") }
                        add("-disposition:a:$idx"); add(if (idx == 0) "default" else "0")
                    }
                }

                subsToUse.forEachIndexed { idx, sub ->
                    add("-map"); add("${subStartIdx + idx}:0")
                    if (sub.langCode.isNotBlank()) {
                        add("-metadata:s:s:$idx"); add("language=${iso6392OrRaw(sub.langCode)}")
                    }
                    if (sub.label.isNotBlank()) {
                        add("-metadata:s:s:$idx"); add("title=${sub.label}")
                    }
                    add("-disposition:s:$idx"); add(if (idx == 0) "default" else "0")
                }

                if (coverInputIdx >= 0) {
                    add("-map"); add("$coverInputIdx:v:0")
                    add("-disposition:v:1"); add("attached_pic")
                }

                if (metaInputIdx >= 0) {
                    add("-map_metadata"); add("$metaInputIdx")
                    add("-map_chapters"); add("$metaInputIdx")
                }

                if (videoCodec == null) {
                    add("-c:v:0"); add("copy")
                } else {
                    add("-c:v:0"); add(videoCodec)
                    if (videoCodec == "libx264") { add("-preset"); add("veryfast"); add("-crf"); add("23") }
                }
                if (coverInputIdx >= 0) {
                    add("-c:v:1"); add("copy")
                }

                if (audioCodec == null) {
                    add("-c:a"); add("copy")
                    if (primaryIsTs && audioFiles.isEmpty()) {
                        add("-bsf:a"); add("aac_adtstoasc")
                    }
                } else {
                    add("-c:a"); add(audioCodec); add("-b:a"); add("192k")
                }

                chosenSubFiles.forEachIndexed { idx, _ ->
                    add("-c:s:$idx")
                    add(if (targetIsMp4) "mov_text" else "srt")
                }

                if (includeCover && coverFile != null && coverFile.isFile && targetIsMkv) {
                    add("-attach"); add(coverFile.absolutePath)
                    add("-metadata:s:t"); add("mimetype=image/jpeg")
                    add("-metadata:s:t"); add("filename=cover.jpg")
                }

                if (title.isNotBlank()) { add("-metadata"); add("title=$title") }
                if (artist.isNotBlank()) { add("-metadata"); add("artist=$artist") }

                if (trimDurSec != null && trimDurSec > 0L) {
                    add("-t"); add(trimDurSec.toString())
                } else if (audioFiles.isNotEmpty() && subsToUse.isEmpty()) {
                    add("-shortest")
                }
                if (targetFastStart) {
                    add("-movflags"); add("+faststart")
                }
                add(targetFile.absolutePath)
            }.toTypedArray()

            val sess = FFmpegKit.executeWithArguments(args)
            val success = ReturnCode.isSuccess(sess.returnCode) && targetFile.isFile && targetFile.length() > 0L
            if (!success) {
                lastFfmpegLog = sess.allLogsAsString.orEmpty().takeLast(500)
            }
            return success
        }

        val fallbackCodec = if (initialTargetExt == "webm") "libopus" else "aac"
        var finalFile = initialTargetFile
        var finalExt = initialTargetExt
        var ok = tryExecute(includeSubs = true, includeCover = true, audioCodec = null)
            || tryExecute(includeSubs = true, includeCover = true, audioCodec = fallbackCodec)
            || (coverFile != null && tryExecute(includeSubs = true, includeCover = false, audioCodec = null))
            || (coverFile != null && tryExecute(includeSubs = true, includeCover = false, audioCodec = fallbackCodec))

        if (!ok && subtitleFiles.isNotEmpty() && finalExt != "mkv") {
            val mkvOut = File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.mkv")
            val mkvOk = tryExecute(includeSubs = true, includeCover = true, audioCodec = null, targetFile = mkvOut, targetExt = "mkv")
                || tryExecute(includeSubs = true, includeCover = false, audioCodec = null, targetFile = mkvOut, targetExt = "mkv")
                || tryExecute(includeSubs = true, includeCover = false, audioCodec = fallbackCodec, targetFile = mkvOut, targetExt = "mkv")
            if (mkvOk && mkvOut.isFile && mkvOut.length() > 0L) {
                if (initialTargetFile != mkvOut && initialTargetFile.exists()) initialTargetFile.delete()
                finalFile = mkvOut
                finalExt = "mkv"
                ok = true
            }
        }

        if (!ok && (mediaStartSec != null || trimDurSec != null)) {
            ok = tryExecute(
                includeSubs = subtitleFiles.isNotEmpty(),
                includeCover = false,
                audioCodec = fallbackCodec,
                videoCodec = "libx264",
                targetFile = finalFile,
                targetExt = finalExt,
            )
        }

        if (!ok && subtitleFiles.isEmpty()) {
            ok = tryExecute(includeSubs = false, includeCover = false, audioCodec = fallbackCodec, targetFile = finalFile, targetExt = finalExt)
        }

        runCatching { ffMetaFile?.delete() }
        if (!ok) {
            UHLog.w("download_warn", "Local FFmpeg mux failed for ${outputFile.name} (subs=${subtitleFiles.size}): $lastFfmpegLog")
            throw IllegalStateException(
                if (subtitleFiles.isNotEmpty()) {
                    "Could not embed selected subtitles into $finalExt cleanly"
                } else {
                    "Could not combine media streams cleanly"
                },
            )
        }
        return MuxResult(
            outputFile = finalFile,
            actualExt = finalExt,
            actualMime = UhMediaSelectionHelpers.mimeForExt(finalExt),
        )
    }

    fun applyCoverAndMetadataToAudio(
        inputAudio: File,
        coverFile: File?,
        title: String,
        artist: String,
        outputFile: File,
        targetExt: String,
        clipStartSec: Long? = null,
        clipEndSec: Long? = null,
    ) {
        val extLower = targetExt.lowercase(Locale.ROOT)
        val canAttachPic = coverFile != null && coverFile.isFile && (extLower == "m4a" || extLower == "mp3")
        val trimStartSec = clipStartSec?.takeIf { it > 0L }
        val trimEndSec = clipEndSec?.takeIf { it > (trimStartSec ?: 0L) }
        val trimDurSec = trimEndSec?.let { it - (trimStartSec ?: 0L) }
        val codecArgs = when (extLower) {
            "opus" -> listOf("-c:a", "libopus", "-b:a", "160k")
            "mp3" -> listOf("-c:a", "libmp3lame", "-b:a", "192k")
            else -> listOf("-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart")
        }

        fun runPass(withCover: Boolean, copyAudio: Boolean): Boolean {
            if (outputFile.exists()) outputFile.delete()
            val args = ArrayList<String>().apply {
                add("-y"); add("-protocol_whitelist"); add("file")
                if (trimStartSec != null) { add("-ss"); add(trimStartSec.toString()) }
                add("-i"); add(inputAudio.absolutePath)
                if (withCover && canAttachPic) {
                    add("-i"); add(coverFile.absolutePath)
                    add("-map"); add("0:a:0")
                    add("-map"); add("1:v:0")
                    add("-c:v"); add("copy")
                    add("-disposition:v:0"); add("attached_pic")
                } else {
                    add("-vn")
                }
                if (copyAudio) {
                    add("-c:a"); add("copy")
                    if (extLower == "m4a") { add("-movflags"); add("+faststart") }
                } else {
                    addAll(codecArgs)
                }
                if (trimDurSec != null && trimDurSec > 0L) {
                    add("-t"); add(trimDurSec.toString())
                }
                if (title.isNotBlank()) { add("-metadata"); add("title=$title") }
                if (artist.isNotBlank()) { add("-metadata"); add("artist=$artist") }
                add(outputFile.absolutePath)
            }.toTypedArray()
            val sess = FFmpegKit.executeWithArguments(args)
            return ReturnCode.isSuccess(sess.returnCode) && outputFile.isFile && outputFile.length() > 0L
        }

        val ok = runPass(withCover = canAttachPic, copyAudio = true)
            || (canAttachPic && runPass(withCover = false, copyAudio = true))
            || runPass(withCover = canAttachPic, copyAudio = false)
            || runPass(withCover = false, copyAudio = false)

        if (!ok) throw IllegalStateException("Could not save audio-only file")
    }

    private fun writeChaptersMetadataFile(
        dir: File?,
        chapters: List<UhChapterItem>,
        clipStartSec: Long?,
        clipEndSec: Long?,
    ): File? {
        if (dir == null || chapters.isEmpty()) return null
        val shiftMs = (clipStartSec ?: 0L).coerceAtLeast(0L) * 1000L
        val limitMs = clipEndSec?.takeIf { it > 0L }?.times(1000L)
        val filtered = chapters.mapNotNull { ch ->
            val rawEnd = ch.endMs.coerceAtLeast(ch.startMs + 500L)
            if (rawEnd <= shiftMs) return@mapNotNull null
            if (limitMs != null && ch.startMs >= limitMs) return@mapNotNull null
            val adjStart = (ch.startMs - shiftMs).coerceAtLeast(0L)
            val adjEnd = (limitMs?.let { minOf(rawEnd, it) } ?: rawEnd) - shiftMs
            if (adjEnd <= adjStart) return@mapNotNull null
            UhChapterItem(title = ch.title, startMs = adjStart, endMs = adjEnd)
        }
        if (filtered.isEmpty()) return null
        return runCatching {
            val f = File(dir, "chapters_${System.nanoTime()}.ffmeta")
            val sb = StringBuilder(";FFMETADATA1\n")
            filtered.forEach { ch ->
                sb.append("[CHAPTER]\n")
                    .append("TIMEBASE=1/1000\n")
                    .append("START=").append(ch.startMs).append('\n')
                    .append("END=").append(ch.endMs).append('\n')
                    .append("title=").append(escapeFfMetadata(ch.title)).append('\n')
            }
            f.writeText(sb.toString(), Charsets.UTF_8)
            f
        }.getOrNull()
    }

    private fun escapeFfMetadata(raw: String): String = raw
        .replace("\\", "\\\\")
        .replace("=", "\\=")
        .replace(";", "\\;")
        .replace("#", "\\#")
        .replace("\r", "")
        .replace("\n", "\\\n")

    private fun iso6392OrRaw(code: String): String {
        val base = code.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        return when (base) {
            "en" -> "eng"; "ja" -> "jpn"; "es" -> "spa"; "hi" -> "hin"
            "fr" -> "fre"; "de" -> "ger"; "ko" -> "kor"; "zh" -> "chi"
            "ar" -> "ara"; "pt" -> "por"; "ru" -> "rus"; "it" -> "ita"
            "id" -> "ind"; "tr" -> "tur"; "vi" -> "vie"; "th" -> "tha"
            "pl" -> "pol"; "nl" -> "dut"; "uk" -> "ukr"
            else -> base.take(3).ifBlank { "und" }
        }
    }
}
