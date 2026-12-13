package app.harvester.companion.media

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import app.harvester.companion.SettingsPrefs
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

// --- Section: PlayerModels ---

internal data class NativeTrackChoice(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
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

internal data class PlayerSubtitleConfig(
    val fontScalePercent: Int = 100,
    val bgStyle: String = "pill", // "pill" | "shadow" | "solid" | "none"
    val offsetMs: Long = 0L,
    val localLabel: String = "",
)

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

// --- Section: AudioBoostController ---

internal class UhAudioBoostController {
    private var enhancer: LoudnessEnhancer? = null
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var currentPercent: Int = 100

    fun attach(audioSessionId: Int) {
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) return
        if (attachedSessionId == audioSessionId && enhancer != null) {
            applyPercent(currentPercent)
            return
        }
        release()
        attachedSessionId = audioSessionId
        runCatching {
            enhancer = LoudnessEnhancer(audioSessionId).also {
                it.setTargetGain(percentToMillibels(currentPercent))
                it.enabled = currentPercent > 100
            }
        }.onFailure {
            enhancer = null
        }
    }

    fun applyPercent(percent: Int) {
        currentPercent = percent.coerceIn(100, 200)
        val fx = enhancer ?: return
        runCatching {
            val mb = percentToMillibels(currentPercent)
            fx.setTargetGain(mb)
            fx.enabled = currentPercent > 100
        }
    }

    fun release() {
        runCatching { enhancer?.release() }
        enhancer = null
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    companion object {
        fun percentToMillibels(percent: Int): Int {
            val clamped = percent.coerceIn(100, 200)
            return ((clamped - 100) * 10) // 100% -> 0 mB, 200% -> 1000 mB (+10 dB)
        }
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

    fun formatZoomScale(scale: Float): String {
        val rounded = (scale * 10f).roundToInt() / 10f
        return String.format(java.util.Locale.US, "%.1fx", rounded)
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
                        val lang = fmt.language?.uppercase().orEmpty()
                        val ch = when (fmt.channelCount) {
                            6 -> "5.1"
                            8 -> "7.1"
                            2 -> "Stereo"
                            1 -> "Mono"
                            else -> ""
                        }
                        val base = fmt.label?.takeIf { it.isNotBlank() }
                            ?: if (lang.isNotBlank()) lang else "Audio ${audio.size + 1}"
                        val label = if (ch.isNotBlank() && !base.contains(ch, ignoreCase = true)) "$base • $ch" else base
                        audio.add(NativeTrackChoice(gIdx, tIdx, label, group.isTrackSelected(tIdx)))
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (tIdx in 0 until group.length) {
                        if (!group.isTrackSupported(tIdx)) continue
                        val fmt = group.getTrackFormat(tIdx)
                        val lang = fmt.language?.uppercase().orEmpty()
                        val label = fmt.label?.takeIf { it.isNotBlank() }
                            ?: if (lang.isNotBlank()) lang else "Subtitle ${subs.size + 1}"
                        subs.add(NativeTrackChoice(gIdx, tIdx, label, group.isTrackSelected(tIdx)))
                    }
                }
            }
        }

        val sortedQualities = qualities
            .sortedWith(compareByDescending<NativeQualityChoice> { it.height }.thenByDescending { it.bitrate })
            .distinctBy { "${it.height}_${it.bitrate}" }
        return ExtractedTracks(sortedQualities, audio, subs)
    }
}

internal fun formatPlayerTime(ms: Long): String = UhPlayerMathHelper.formatPlayerTime(ms)
