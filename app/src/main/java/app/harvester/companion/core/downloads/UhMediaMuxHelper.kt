package app.harvester.companion.core.downloads

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.harvester.companion.UHLog
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request

// --- Section: SubtitleAndCoverFetchers ---

internal data class LocalSubtitleArtifact(
    val file: File,
    val langCode: String,
    val label: String,
)

/**
 * Shared local FFmpeg muxing pipeline for [UhMediaExtractorEngine] and [UhStreamDownloadEngine].
 * Downloads & normalizes subtitle tracks, converts thumbnail cover art to JPEG when needed,
 * and safely muxes video + audio + subtitles + metadata + artwork with non-fatal fallbacks.
 */
internal object UhMediaMuxHelper {

    fun downloadSubtitleFiles(
        workDir: File,
        tracks: List<UhExtractedSubtitleTrack>,
        defaultHeaders: Map<String, String>,
        client: OkHttpClient,
        isCancelledOrPaused: () -> Boolean,
    ): List<LocalSubtitleArtifact> {
        if (tracks.isEmpty()) return emptyList()
        val out = ArrayList<LocalSubtitleArtifact>(tracks.size)
        tracks.forEachIndexed { idx, track ->
            if (isCancelledOrPaused()) throw CancellationException("Download stopped")
            if (track.url.isBlank()) return@forEachIndexed

            val cachedSrt = File(workDir, "sub_$idx.srt")
            if (cachedSrt.isFile && cachedSrt.length() > 8L) {
                out.add(LocalSubtitleArtifact(cachedSrt, track.langCode, track.label))
                return@forEachIndexed
            }

            val rawExt = track.ext.lowercase(Locale.ROOT).ifBlank { "vtt" }.take(6)
            val rawFile = File(workDir, "sub_${idx}_raw.$rawExt")
            val downloaded = runCatching {
                val hdrs = track.httpHeaders.ifEmpty { defaultHeaders }
                val req = Request.Builder().url(track.url).get().apply {
                    val ua = hdrs.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                    if (!ua.isNullOrBlank()) header("User-Agent", ua)
                    hdrs.forEach { (k, v) ->
                        if (!k.equals("User-Agent", true) && !k.equals("Range", true) && v.isNotBlank()) {
                            header(k, v)
                        }
                    }
                }.build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching false
                    val bytes = resp.body?.bytes() ?: return@runCatching false
                    if (bytes.size < 8) return@runCatching false
                    rawFile.writeBytes(bytes)
                    true
                }
            }.getOrDefault(false)

            if (!downloaded || !rawFile.isFile || rawFile.length() < 8L) return@forEachIndexed

            if (rawExt == "srt" || rawExt == "ass" || rawExt == "ssa") {
                if (rawFile.renameTo(cachedSrt) || rawFile.copyTo(cachedSrt, overwrite = true).isFile) {
                    out.add(LocalSubtitleArtifact(cachedSrt, track.langCode, track.label))
                }
                return@forEachIndexed
            }

            // Normalize VTT / TTML / XML captions into clean SRT via FFmpegKit so MP4 (mov_text) and MKV mux cleanly
            val convCmd = arrayOf(
                "-y", "-protocol_whitelist", "file",
                "-i", rawFile.absolutePath,
                "-c:s", "srt",
                cachedSrt.absolutePath,
            )
            val convSession = FFmpegKit.executeWithArguments(convCmd)
            if (ReturnCode.isSuccess(convSession.returnCode) && cachedSrt.isFile && cachedSrt.length() > 8L) {
                out.add(LocalSubtitleArtifact(cachedSrt, track.langCode, track.label))
            } else if (rawExt == "vtt") {
                out.add(LocalSubtitleArtifact(rawFile, track.langCode, track.label))
            }
        }
        return out
    }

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

    // --- Section: UnifiedFfmpegMuxing ---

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
    ) {
        val extLower = outputExt.lowercase(Locale.ROOT)
        val useFastStart = extLower == "mp4" || extLower == "m4a"
        val isMkv = extLower == "mkv"
        val isMp4 = extLower == "mp4"

        fun tryExecute(
            includeSubs: Boolean,
            includeCover: Boolean,
            audioCodec: String?,
        ): Boolean {
            if (outputFile.exists()) outputFile.delete()
            val args = ArrayList<String>().apply {
                add("-y"); add("-protocol_whitelist"); add("file")
                add("-i"); add(videoFile.absolutePath)

                var nextInput = 1
                val audioStartIdx = nextInput
                audioFiles.forEach { (af, _) -> add("-i"); add(af.absolutePath); nextInput++ }

                val subsToUse = if (includeSubs) subtitleFiles else emptyList()
                val subStartIdx = nextInput
                subsToUse.forEach { sub -> add("-i"); add(sub.file.absolutePath); nextInput++ }

                val coverInputIdx = if (includeCover && coverFile != null && coverFile.isFile && isMp4) {
                    add("-i"); add(coverFile.absolutePath)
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
                    }
                }

                subsToUse.forEachIndexed { idx, sub ->
                    add("-map"); add("${subStartIdx + idx}:s:0")
                    if (sub.langCode.isNotBlank()) {
                        add("-metadata:s:s:$idx"); add("language=${iso6392OrRaw(sub.langCode)}")
                    }
                    if (sub.label.isNotBlank()) {
                        add("-metadata:s:s:$idx"); add("title=${sub.label}")
                    }
                }

                if (coverInputIdx >= 0) {
                    add("-map"); add("$coverInputIdx:v:0")
                    add("-disposition:v:1"); add("attached_pic")
                }

                add("-c:v:0"); add("copy")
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

                if (subsToUse.isNotEmpty()) {
                    add("-c:s")
                    add(if (isMp4) "mov_text" else "srt")
                }

                if (includeCover && coverFile != null && coverFile.isFile && isMkv) {
                    add("-attach"); add(coverFile.absolutePath)
                    add("-metadata:s:t"); add("mimetype=image/jpeg")
                    add("-metadata:s:t"); add("filename=cover.jpg")
                }

                if (title.isNotBlank()) { add("-metadata"); add("title=$title") }
                if (artist.isNotBlank()) { add("-metadata"); add("artist=$artist") }

                if (audioFiles.isNotEmpty()) add("-shortest")
                if (useFastStart) {
                    add("-movflags"); add("+faststart")
                }
                add(outputFile.absolutePath)
            }.toTypedArray()

            val sess = FFmpegKit.executeWithArguments(args)
            return ReturnCode.isSuccess(sess.returnCode) && outputFile.isFile && outputFile.length() > 0L
        }

        val fallbackCodec = if (extLower == "webm") "libopus" else "aac"
        val ok = tryExecute(includeSubs = true, includeCover = true, audioCodec = null)
            || tryExecute(includeSubs = true, includeCover = true, audioCodec = fallbackCodec)
            || (coverFile != null && tryExecute(includeSubs = true, includeCover = false, audioCodec = null))
            || (coverFile != null && tryExecute(includeSubs = true, includeCover = false, audioCodec = fallbackCodec))
            || (subtitleFiles.isNotEmpty() && tryExecute(includeSubs = false, includeCover = false, audioCodec = fallbackCodec))
            || tryExecute(includeSubs = false, includeCover = false, audioCodec = fallbackCodec)

        if (!ok) {
            UHLog.w("download_warn", "Local FFmpeg mux failed for ${outputFile.name}")
            throw IllegalStateException("Could not combine media streams cleanly")
        }
    }

    fun applyCoverAndMetadataToAudio(
        inputAudio: File,
        coverFile: File?,
        title: String,
        artist: String,
        outputFile: File,
        targetExt: String,
    ) {
        val extLower = targetExt.lowercase(Locale.ROOT)
        val canAttachPic = coverFile != null && coverFile.isFile && (extLower == "m4a" || extLower == "mp3")
        val codecArgs = when (extLower) {
            "opus" -> listOf("-c:a", "libopus", "-b:a", "160k")
            "mp3" -> listOf("-c:a", "libmp3lame", "-b:a", "192k")
            else -> listOf("-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart")
        }

        fun runPass(withCover: Boolean, copyAudio: Boolean): Boolean {
            if (outputFile.exists()) outputFile.delete()
            val args = ArrayList<String>().apply {
                add("-y"); add("-protocol_whitelist"); add("file")
                add("-i"); add(inputAudio.absolutePath)
                if (withCover && canAttachPic && coverFile != null) {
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
                if (title.isNotBlank()) { add("-metadata"); add("title=$title") }
                if (artist.isNotBlank()) { add("-metadata"); add("artist=$artist") }
                add(outputFile.absolutePath)
            }.toTypedArray()
            val sess = FFmpegKit.executeWithArguments(args)
            return ReturnCode.isSuccess(sess.returnCode) && outputFile.isFile && outputFile.length() > 0L
        }

        val ok = runPass(withCover = canAttachPic, copyAudio = true)
            || runPass(withCover = canAttachPic, copyAudio = false)
            || (canAttachPic && runPass(withCover = false, copyAudio = true))
            || runPass(withCover = false, copyAudio = false)

        if (!ok) {
            throw IllegalStateException("Could not save audio-only file")
        }
    }

    private fun iso6392OrRaw(code: String): String {
        val base = code.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        return when (base) {
            "en" -> "eng"
            "ja" -> "jpn"
            "es" -> "spa"
            "hi" -> "hin"
            "fr" -> "fre"
            "de" -> "ger"
            "ko" -> "kor"
            "zh" -> "chi"
            "ar" -> "ara"
            "pt" -> "por"
            "ru" -> "rus"
            "it" -> "ita"
            "id" -> "ind"
            else -> base.take(3).ifBlank { "und" }
        }
    }
}
