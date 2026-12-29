package app.harvester.companion.media

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Rational
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.UhSystemIconHelper
import java.util.Locale
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

// --- Section: PlayerModels ---

internal data class NativeTrackChoice(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
    val language: String = "",
    val detail: String = "",
)

internal data class NativeQualityChoice(
    val groupIndex: Int,
    val trackIndex: Int,
    val height: Int,
    val bitrate: Int,
    val label: String,
    val selected: Boolean,
)

internal data class AbLoopState(
    val pointAMs: Long? = null,
    val pointBMs: Long? = null,
) {
    val isActive: Boolean get() = pointAMs != null && pointBMs != null && pointBMs > pointAMs + 500L
}

internal enum class SleepTimerOption(val label: String, val minutes: Int) {
    OFF("Off", 0),
    MIN_15("15 min", 15),
    MIN_30("30 min", 30),
    MIN_45("45 min", 45),
    MIN_60("60 min", 60),
    END_OF_VIDEO("End of video", -1),
}

data class SubtitleCueItem(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

data class PlayerSubtitleConfig(
    val fontScalePercent: Int = 125,
    val bgStyle: String = "shadow", // "none" | "shadow" | "pill" | "solid"
    val textColor: String = "white", // "white" | "yellow" | "cyan" | "green"
    val bottomOffsetPercent: Int = 8, // 0..35
    val offsetMs: Long = 0L,
    val localLabel: String = "",
)

internal data class ResolvedPlayerSource(
    val uri: Uri,
    val sourceKey: String,
    val title: String,
    val hasExplicitTitle: Boolean,
    val isLocalFile: Boolean,
    val headersJson: String,
    val subtitleUrls: List<String>,
    val startPositionMs: Long,
    val syncBackOnClose: Boolean,
    val isPrivate: Boolean,
    val autoEnterPip: Boolean,
    val isAudioOnly: Boolean = false,
)

// --- Section: PlayerIntentAndPipHelpers ---

internal object UhVideoPlayerIntentHelper {
    private val ALLOWED_SCHEMES = setOf("content", "file", "http", "https")
    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav",
        "weba", "amr", "mka", "wma", "mid", "midi",
    )

    fun resolveFromIntent(intent: Intent?): ResolvedPlayerSource? {
        if (intent == null) return null
        val extraUrl = intent.getStringExtra(UhVideoPlayerActivity.EXTRA_URL).orEmpty().trim()
        val rawUri: Uri = when {
            extraUrl.isNotBlank() -> runCatching { Uri.parse(extraUrl) }.getOrNull() ?: return null
            intent.data != null -> intent.data ?: return null
            else -> return null
        }
        val scheme = rawUri.scheme?.lowercase().orEmpty()
        if (scheme !in ALLOWED_SCHEMES) return null

        val isLocal = scheme == "content" || scheme == "file"
        val explicitTitle = intent.getStringExtra(UhVideoPlayerActivity.EXTRA_TITLE).orEmpty().trim()
        // Instant non-blocking title fallback; ContentResolver DISPLAY_NAME resolves asynchronously on IO.
        val quickTitle = explicitTitle.ifBlank {
            rawUri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
        }.ifBlank { "UH Player" }
        val mimeLower = intent.type?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val titleExt = explicitTitle.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val pathExt = rawUri.lastPathSegment?.substringBefore('?')?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT).orEmpty()
        val isAudioOnly = mimeLower.startsWith("audio/") ||
            titleExt in AUDIO_EXTENSIONS ||
            pathExt in AUDIO_EXTENSIONS
        return ResolvedPlayerSource(
            uri = rawUri,
            sourceKey = rawUri.toString(),
            title = quickTitle,
            hasExplicitTitle = explicitTitle.isNotBlank(),
            isLocalFile = isLocal,
            headersJson = intent.getStringExtra(UhVideoPlayerActivity.EXTRA_HEADERS_JSON).orEmpty(),
            subtitleUrls = intent.getStringArrayListExtra(UhVideoPlayerActivity.EXTRA_SUBTITLE_URLS).orEmpty(),
            startPositionMs = intent.getLongExtra(UhVideoPlayerActivity.EXTRA_START_POS_MS, 0L).coerceAtLeast(0L),
            syncBackOnClose = intent.getBooleanExtra(UhVideoPlayerActivity.EXTRA_SYNC_BACK_ON_CLOSE, false),
            isPrivate = intent.getBooleanExtra(UhVideoPlayerActivity.EXTRA_IS_PRIVATE, false),
            autoEnterPip = if (isAudioOnly) false else intent.getBooleanExtra(UhVideoPlayerActivity.EXTRA_AUTO_ENTER_PIP, false),
            isAudioOnly = isAudioOnly,
        )
    }

    fun resolveDisplayTitleAsync(context: Context, uri: Uri): String {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            val queried = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.trim() else null
                }
            }.getOrNull()
            if (!queried.isNullOrBlank()) return queried
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
    }

    fun buildNativePipParams(
        activity: Activity,
        isPlaying: Boolean,
        isMuted: Boolean,
        videoWidth: Int,
        videoHeight: Int,
        sourceRect: Rect?,
    ): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val w = videoWidth.coerceAtLeast(16)
        val h = videoHeight.coerceAtLeast(9)
        val clamped = (w.toFloat() / h.toFloat()).coerceIn(0.45f, 2.35f)
        val ratio = Rational((clamped * 1000f).roundToInt(), 1000)

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pkg = activity.packageName
        val replayPi = PendingIntent.getBroadcast(activity, 71, Intent(UhVideoPlayerActivity.ACTION_PIP_REPLAY).setPackage(pkg), flags)
        val togglePi = PendingIntent.getBroadcast(activity, 72, Intent(UhVideoPlayerActivity.ACTION_PIP_TOGGLE).setPackage(pkg), flags)
        val forwardPi = PendingIntent.getBroadcast(activity, 73, Intent(UhVideoPlayerActivity.ACTION_PIP_FORWARD).setPackage(pkg), flags)
        val mutePi = PendingIntent.getBroadcast(activity, 74, Intent(UhVideoPlayerActivity.ACTION_PIP_MUTE).setPackage(pkg), flags)

        val maxActions = runCatching { activity.maxNumPictureInPictureActions }.getOrDefault(3).coerceAtLeast(1)
        val allActions = buildList {
            add(
                RemoteAction(
                    UhSystemIconHelper.platformIcon(activity, UhIconId.UH_IC_MEDIA_REPLAY10_24),
                    "Rewind 10s",
                    "Rewind 10 seconds",
                    replayPi,
                ),
            )
            add(
                RemoteAction(
                    UhSystemIconHelper.platformIcon(
                        activity,
                        if (isPlaying) UhIconId.UH_IC_MEDIA_PAUSE_24 else UhIconId.UH_IC_MEDIA_PLAY_24,
                    ),
                    if (isPlaying) "Pause" else "Play",
                    if (isPlaying) "Pause playback" else "Resume playback",
                    togglePi,
                ),
            )
            add(
                RemoteAction(
                    UhSystemIconHelper.platformIcon(activity, UhIconId.UH_IC_MEDIA_FORWARD10_24),
                    "Forward 10s",
                    "Forward 10 seconds",
                    forwardPi,
                ),
            )
            add(
                RemoteAction(
                    UhSystemIconHelper.platformIcon(
                        activity,
                        if (isMuted) UhIconId.UH_IC_VOLUME_OFF_24 else UhIconId.UH_IC_VOLUME_ON_24,
                    ),
                    if (isMuted) "Unmute" else "Mute",
                    if (isMuted) "Unmute video" else "Mute video",
                    mutePi,
                ),
            )
        }
        val actions = if (maxActions >= 4) allActions else allActions.take(maxActions)

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .setActions(actions)
        sourceRect?.let { rect ->
            if (rect.width() > 16 && rect.height() > 16) builder.setSourceRectHint(rect)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val allowAuto = isPlaying && SettingsPrefs.getBool(activity, SettingsPrefs.K_PIP_ENABLED, true)
            builder.setAutoEnterEnabled(allowAuto)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }
}

// --- Section: SubtitleParser ---

object UhSubtitleParser {

    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val ASS_TAG_REGEX = Regex("\\{[^}]*\\}")
    private val TIMESTAMP_REGEX = Regex(
        """(\d{1,2}:)?(\d{1,2}):(\d{2})[.,](\d{1,3})\s*-->\s*(\d{1,2}:)?(\d{1,2}):(\d{2})[.,](\d{1,3})""",
    )

    fun parseSrtOrVtt(rawText: String): List<SubtitleCueItem> {
        if (rawText.isBlank()) return emptyList()
        val normalized = rawText
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        val lines = normalized.split('\n')
        val out = ArrayList<SubtitleCueItem>(64)
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val match = TIMESTAMP_REGEX.find(line)
            if (match != null) {
                val startMs = parseTimestampParts(
                    hours = match.groupValues[1].trimEnd(':'),
                    minutes = match.groupValues[2],
                    seconds = match.groupValues[3],
                    millis = match.groupValues[4],
                )
                val endMs = parseTimestampParts(
                    hours = match.groupValues[5].trimEnd(':'),
                    minutes = match.groupValues[6],
                    seconds = match.groupValues[7],
                    millis = match.groupValues[8],
                )
                i++
                val textLines = ArrayList<String>(3)
                while (i < lines.size && lines[i].isNotBlank()) {
                    val cleaned = lines[i]
                        .replace(HTML_TAG_REGEX, "")
                        .replace(ASS_TAG_REGEX, "")
                        .trim()
                    if (cleaned.isNotEmpty()) textLines.add(cleaned)
                    i++
                }
                if (endMs > startMs && textLines.isNotEmpty()) {
                    out.add(SubtitleCueItem(startMs, endMs, textLines.joinToString("\n")))
                }
            } else {
                i++
            }
        }
        return out.sortedBy { it.startMs }
    }

    fun findActiveCueText(cues: List<SubtitleCueItem>, positionMs: Long, offsetMs: Long = 0L): String {
        if (cues.isEmpty()) return ""
        val effectivePos = positionMs - offsetMs
        if (effectivePos < 0L) return ""
        var lo = 0
        var hi = cues.size - 1
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= effectivePos) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (candidate < 0) return ""
        val active = ArrayList<String>(2)
        var idx = candidate
        while (idx >= 0 && candidate - idx <= 4) {
            val cue = cues[idx]
            if (effectivePos in cue.startMs..cue.endMs) {
                active.add(0, cue.text)
            } else if (effectivePos - cue.endMs > 60_000L) {
                break
            }
            idx--
        }
        return active.joinToString("\n")
    }

    private fun parseTimestampParts(hours: String, minutes: String, seconds: String, millis: String): Long {
        val h = hours.toLongOrNull() ?: 0L
        val m = minutes.toLongOrNull() ?: 0L
        val s = seconds.toLongOrNull() ?: 0L
        val msPadded = when (millis.length) {
            1 -> (millis.toLongOrNull() ?: 0L) * 100L
            2 -> (millis.toLongOrNull() ?: 0L) * 10L
            else -> millis.take(3).toLongOrNull() ?: 0L
        }
        return ((h * 3600L) + (m * 60L) + s) * 1000L + msPadded
    }
}

// --- Section: PlaybackResumeStore ---

object UhPlaybackResumeStore {
    const val MAX_ENTRIES = 60
    private const val MIN_SAVE_POS_MS = 5_000L
    private const val COMPLETE_RATIO = 0.95

    fun normalizeKey(streamUrl: String): String {
        val trimmed = streamUrl.trim()
        if (trimmed.isBlank()) return ""
        return trimmed.substringBefore('#').take(260)
    }

    fun readPositionFromJson(rawJson: String, streamUrl: String): Long {
        val key = normalizeKey(streamUrl)
        if (key.isBlank() || rawJson.isBlank()) return 0L
        return runCatching {
            val root = JSONObject(rawJson)
            root.optJSONObject(key)?.optLong("pos", 0L)?.coerceAtLeast(0L) ?: 0L
        }.getOrDefault(0L)
    }

    fun upsertResumeJson(
        rawJson: String,
        streamUrl: String,
        positionMs: Long,
        durationMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        maxEntries: Int = MAX_ENTRIES,
    ): String {
        val key = normalizeKey(streamUrl)
        if (key.isBlank()) return rawJson
        val root = runCatching {
            if (rawJson.isBlank()) JSONObject() else JSONObject(rawJson)
        }.getOrDefault(JSONObject())

        val finished = durationMs > 0L && (positionMs.toDouble() / durationMs.toDouble()) >= COMPLETE_RATIO
        if (positionMs < MIN_SAVE_POS_MS || finished) {
            root.remove(key)
        } else {
            val entry = JSONObject()
                .put("pos", positionMs)
                .put("dur", durationMs.coerceAtLeast(0L))
                .put("ts", nowMs)
            root.put(key, entry)
        }

        if (root.length() > maxEntries) {
            val entries = ArrayList<Pair<String, Long>>(root.length())
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val ts = root.optJSONObject(k)?.optLong("ts", 0L) ?: 0L
                entries.add(k to ts)
            }
            entries.sortBy { it.second }
            val toDrop = entries.size - maxEntries
            for (i in 0 until toDrop) {
                root.remove(entries[i].first)
            }
        }
        return root.toString()
    }

    fun loadPosition(context: Context, streamUrl: String): Long {
        if (!SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_RESUME_MEMORY, true)) return 0L
        val raw = SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_RESUME_MAP_JSON, "")
        return readPositionFromJson(raw, streamUrl)
    }

    fun savePosition(context: Context, streamUrl: String, positionMs: Long, durationMs: Long, isPrivate: Boolean) {
        if (isPrivate) return
        if (!SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_RESUME_MEMORY, true)) return
        val raw = SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_RESUME_MAP_JSON, "")
        val updated = upsertResumeJson(raw, streamUrl, positionMs, durationMs)
        SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_RESUME_MAP_JSON, updated)
    }

    fun clearAll(context: Context) {
        SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_RESUME_MAP_JSON, "")
    }
}

// --- Section: PlayerTrackAndMathHelpers ---

object UhPlayerMathHelper {

    fun computeAbLoopSeekTarget(positionMs: Long, pointAMs: Long?, pointBMs: Long?): Long? {
        if (pointAMs == null || pointBMs == null) return null
        if (pointBMs <= pointAMs + 500L) return null
        return if (positionMs >= pointBMs) pointAMs else null
    }

    fun formatPlayerTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun formatSeekDelta(deltaMs: Long): String {
        val sign = if (deltaMs >= 0L) "+" else "-"
        val absSec = (abs(deltaMs) / 1000L)
        val m = absSec / 60L
        val s = absSec % 60L
        return if (m > 0L) "$sign%d:%02d".format(m, s) else "$sign${s}s"
    }

    fun formatOffsetSeconds(offsetMs: Long): String {
        val sec = offsetMs / 1000.0
        val sign = if (offsetMs > 0L) "+" else ""
        return String.format(java.util.Locale.US, "%s%.1fs", sign, sec)
    }

    fun formatDelayMs(delayMs: Long): String {
        val sign = if (delayMs > 0L) "+" else ""
        return "${sign}${delayMs} ms"
    }

    fun formatZoomScale(scale: Float): String {
        val rounded = (scale * 10f).roundToInt() / 10f
        return String.format(java.util.Locale.US, "%.1fx", rounded)
    }

    fun formatSpeed(speed: Float): String {
        val rounded = (speed * 100f).roundToInt() / 100f
        val num = String.format(java.util.Locale.US, "%.2f", rounded).trimEnd('0').trimEnd('.')
        return if (num.contains('.')) "${num}x" else "${num}.0x"
    }
}

@UnstableApi
internal object UhPlayerTrackHelper {

    data class ExtractedTracks(
        val qualities: List<NativeQualityChoice>,
        val audioTracks: List<NativeTrackChoice>,
        val subtitleTracks: List<NativeTrackChoice>,
    )

    fun extract(tracks: Tracks, isAutoQualitySelected: Boolean): ExtractedTracks {
        val qualities = ArrayList<NativeQualityChoice>()
        val audio = ArrayList<NativeTrackChoice>()
        val subs = ArrayList<NativeTrackChoice>()

        tracks.groups.forEachIndexed { gIdx, group ->
            when (group.type) {
                C.TRACK_TYPE_VIDEO -> {
                    for (tIdx in 0 until group.length) {
                        if (!group.isTrackSupported(tIdx)) continue
                        val fmt = group.getTrackFormat(tIdx)
                        val h = fmt.height.coerceAtLeast(0)
                        val br = fmt.bitrate.coerceAtLeast(0)
                        val fps = fmt.frameRate.takeIf { it > 35f }?.roundToInt()
                        val resLabel = when {
                            h > 0 && fps != null -> "${h}p${fps}"
                            h > 0 -> "${h}p"
                            br > 0 -> "${(br / 1000)} kbps"
                            else -> "Variant ${tIdx + 1}"
                        }
                        val brSuffix = if (h > 0 && br > 0) {
                            val mbps = br / 1_000_000f
                            if (mbps >= 1f) String.format(java.util.Locale.US, " • %.1f Mbps", mbps)
                            else " • ${br / 1000} kbps"
                        } else ""
                        qualities.add(
                            NativeQualityChoice(
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                height = h,
                                bitrate = br,
                                label = resLabel + brSuffix,
                                selected = !isAutoQualitySelected && group.isTrackSelected(tIdx),
                            ),
                        )
                    }
                }
                C.TRACK_TYPE_AUDIO -> {
                    for (tIdx in 0 until group.length) {
                        if (!group.isTrackSupported(tIdx)) continue
                        val fmt = group.getTrackFormat(tIdx)
                        val langName = formatLanguageDisplayName(fmt.language)
                        val rawLabel = fmt.label?.trim().orEmpty()
                        val title = when {
                            langName.isNotBlank() && rawLabel.isNotBlank() && !rawLabel.equals(langName, ignoreCase = true) && !rawLabel.equals(fmt.language, ignoreCase = true) ->
                                "$langName ($rawLabel)"
                            langName.isNotBlank() -> langName
                            rawLabel.isNotBlank() -> rawLabel
                            else -> "Audio Track ${audio.size + 1}"
                        }
                        val ch = when (fmt.channelCount) {
                            6 -> "5.1"
                            8 -> "7.1"
                            2 -> "Stereo"
                            1 -> "Mono"
                            else -> if (fmt.channelCount > 2) "${fmt.channelCount}ch" else ""
                        }
                        val codec = formatAudioCodec(fmt.sampleMimeType, fmt.codecs)
                        val detail = listOf(ch, codec).filter { it.isNotBlank() }.joinToString(" • ")
                        audio.add(
                            NativeTrackChoice(
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                label = title,
                                selected = group.isTrackSelected(tIdx),
                                language = fmt.language.orEmpty(),
                                detail = detail,
                            ),
                        )
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (tIdx in 0 until group.length) {
                        if (!group.isTrackSupported(tIdx)) continue
                        val fmt = group.getTrackFormat(tIdx)
                        val langName = formatLanguageDisplayName(fmt.language)
                        val rawLabel = fmt.label?.trim().orEmpty()
                        val title = when {
                            langName.isNotBlank() && rawLabel.isNotBlank() && !rawLabel.equals(langName, ignoreCase = true) && !rawLabel.equals(fmt.language, ignoreCase = true) ->
                                "$langName ($rawLabel)"
                            langName.isNotBlank() -> langName
                            rawLabel.isNotBlank() -> rawLabel
                            else -> "Subtitle ${subs.size + 1}"
                        }
                        val formatTag = formatSubtitleCodec(fmt.sampleMimeType)
                        subs.add(
                            NativeTrackChoice(
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                label = title,
                                selected = group.isTrackSelected(tIdx),
                                language = fmt.language.orEmpty(),
                                detail = formatTag,
                            ),
                        )
                    }
                }
            }
        }

        val sortedQualities = qualities
            .sortedWith(compareByDescending<NativeQualityChoice> { it.height }.thenByDescending { it.bitrate })
            .distinctBy { "${it.height}_${it.bitrate}" }
        return ExtractedTracks(sortedQualities, audio, subs)
    }

    fun formatLanguageDisplayName(rawLang: String?): String {
        val tag = rawLang?.trim().orEmpty()
        if (tag.isBlank() || tag.equals("und", ignoreCase = true) || tag.equals("unknown", ignoreCase = true)) {
            return ""
        }
        val normalized = tag.replace('_', '-')
        val locale = runCatching { Locale.forLanguageTag(normalized) }.getOrNull() ?: return tag.uppercase(Locale.ROOT)
        val langDisplay = locale.getDisplayLanguage(Locale.getDefault()).trim()
        if (langDisplay.isBlank() || langDisplay.equals("und", ignoreCase = true)) {
            return tag.uppercase(Locale.ROOT)
        }
        val prettyLang = langDisplay.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
        }
        val countryDisplay = locale.getDisplayCountry(Locale.getDefault()).trim()
        return if (countryDisplay.isNotBlank() && normalized.contains('-')) {
            "$prettyLang ($countryDisplay)"
        } else {
            prettyLang
        }
    }

    private fun formatAudioCodec(mime: String?, codecs: String?): String {
        val m = mime?.lowercase(Locale.ROOT).orEmpty()
        val c = codecs?.lowercase(Locale.ROOT).orEmpty()
        return when {
            m.contains("eac3") || c.startsWith("ec-3") -> "EAC-3"
            m.contains("ac3") || c.startsWith("ac-3") -> "AC-3"
            m.contains("opus") || c.contains("opus") -> "Opus"
            m.contains("vorbis") -> "Vorbis"
            m.contains("flac") -> "FLAC"
            m.contains("mp4a") || m.contains("aac") || c.startsWith("mp4a") -> "AAC"
            m.contains("mpeg") || m.contains("mp3") -> "MP3"
            m.contains("dts") -> "DTS"
            m.contains("truehd") -> "TrueHD"
            else -> ""
        }
    }

    private fun formatSubtitleCodec(mime: String?): String {
        val m = mime?.lowercase(Locale.ROOT).orEmpty()
        return when {
            m.contains("vtt") -> "WebVTT"
            m.contains("subrip") || m.contains("srt") -> "SRT"
            m.contains("ssa") || m.contains("ass") -> "ASS"
            m.contains("ttml") -> "TTML"
            m.contains("cea-608") || m.contains("cea-708") -> "CC"
            else -> ""
        }
    }
}

/**
 * Delegates to Media3's TextRenderer while applying a live bidirectional subtitle sync offset.
 * Positive offset delays subtitles; negative offset advances subtitles earlier.
 */
@UnstableApi
internal class UhOffsetTextRenderer(
    private val delegate: Renderer,
    private val offsetUsProvider: () -> Long,
) : Renderer by delegate {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        val shifted = (positionUs - offsetUsProvider()).coerceAtLeast(0L)
        delegate.render(shifted, elapsedRealtimeUs)
    }
}

internal fun formatPlayerTime(ms: Long): String = UhPlayerMathHelper.formatPlayerTime(ms)
