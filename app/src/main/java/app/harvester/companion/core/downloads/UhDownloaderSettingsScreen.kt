package app.harvester.companion.core.downloads

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.settings.components.SettingsCategory
import app.harvester.companion.settings.components.SettingsRow
import app.harvester.companion.settings.components.SettingsSwitchItem
import app.harvester.companion.settings.components.UhSettingsCardGroup
import app.harvester.companion.settings.components.UhSettingsDivider
import app.harvester.companion.settings.components.UhSettingsScaffold
import app.harvester.companion.theme.UhIconId
import java.util.Locale

// --- Section: UhDownloaderPrefs ---

internal data class UhDownloaderSettingsSnapshot(
    val defaultQualityHeight: Int = 0, // 0 = Auto (Best)
    val defaultContainer: String = "auto", // "auto" | "mp4" | "mkv" | "webm"
    val defaultAudioFormat: String = "auto", // "auto" | "m4a" | "opus" | "mp3"
    val defaultAudioBitrateKbps: Int = 0, // 0 = Best, 320, 192, 128, 96
    val subtitleMode: String = "all", // "all" | "preferred" | "off"
    val preferredSubtitleLang: String = "auto", // "auto" | ISO code
    val embedThumbnailAndMetadata: Boolean = true,
    val concurrentFragments: Int = 4, // 1..8
    val downloadAllAudioLanguages: Boolean = true,
    val deepStreamSniffer: Boolean = true,
    val useBrowserCookieFallback: Boolean = true,
)

internal object UhDownloaderPrefs {
    val qualityOptions = listOf(
        0 to "Auto (Best Available)",
        2160 to "2160p (4K)",
        1440 to "1440p (2K)",
        1080 to "1080p (Full HD)",
        720 to "720p (HD)",
        480 to "480p (SD)",
        360 to "360p (Data Saver)",
    )

    val containerOptions = listOf(
        "auto" to "Auto (Recommended)",
        "mp4" to "MP4 (Most compatible)",
        "mkv" to "MKV (Multi-track & subtitles)",
        "webm" to "WebM",
    )

    val audioFormatOptions = listOf(
        "auto" to "Auto (Best native audio)",
        "m4a" to "M4A (AAC)",
        "opus" to "Opus (High efficiency)",
        "mp3" to "MP3 (Universal)",
    )

    val audioBitrateOptions = listOf(
        0 to "Best Available",
        320 to "320 kbps",
        192 to "192 kbps",
        128 to "128 kbps",
        96 to "96 kbps",
    )

    val subtitleModeOptions = listOf(
        "all" to "Download & embed all available",
        "preferred" to "Preferred language only",
        "off" to "Off (Skip subtitles)",
    )

    private val PINNED_SUBTITLE_LANG_CODES = listOf(
        "en", "es", "hi", "ja", "fr", "de", "ko", "zh", "ar", "pt", "ru", "it", "tr", "vi", "id", "th", "pl", "nl", "uk",
    )

    val subtitleLangOptions: List<Pair<String, String>> by lazy {
        val entriesByCode = LinkedHashMap<String, String>()
        Locale.getISOLanguages()
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.length == 2 }
            .forEach { code ->
                val displayName = runCatching {
                    Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).trim()
                }.getOrDefault("")
                if (displayName.isNotBlank() && !displayName.equals(code, ignoreCase = true)) {
                    entriesByCode[code] = "$displayName ($code)"
                }
            }
        val result = ArrayList<Pair<String, String>>(entriesByCode.size + 1)
        result.add("auto" to "Device / Video Default")
        val pinnedSet = HashSet<String>()
        PINNED_SUBTITLE_LANG_CODES.forEach { code ->
            entriesByCode[code]?.let { label ->
                result.add(code to label)
                pinnedSet.add(code)
            }
        }
        entriesByCode.entries
            .asSequence()
            .filter { it.key !in pinnedSet }
            .sortedBy { it.value.lowercase(Locale.ROOT) }
            .forEach { result.add(it.key to it.value) }
        result
    }

    fun load(ctx: Context): UhDownloaderSettingsSnapshot = UhDownloaderSettingsSnapshot(
        defaultQualityHeight = SettingsPrefs.getInt(ctx, SettingsPrefs.K_DL_DEFAULT_QUALITY, 0).coerceAtLeast(0),
        defaultContainer = normalizeContainer(SettingsPrefs.getString(ctx, SettingsPrefs.K_DL_DEFAULT_CONTAINER, "auto")),
        defaultAudioFormat = normalizeAudioFormat(SettingsPrefs.getString(ctx, SettingsPrefs.K_DL_DEFAULT_AUDIO_FORMAT, "auto")),
        defaultAudioBitrateKbps = SettingsPrefs.getInt(ctx, SettingsPrefs.K_DL_DEFAULT_AUDIO_BITRATE, 0).coerceAtLeast(0),
        subtitleMode = normalizeSubMode(SettingsPrefs.getString(ctx, SettingsPrefs.K_DL_SUB_MODE, "all")),
        preferredSubtitleLang = SettingsPrefs.getString(ctx, SettingsPrefs.K_DL_SUB_LANG, "auto")
            .trim().lowercase(Locale.ROOT).ifBlank { "auto" },
        embedThumbnailAndMetadata = SettingsPrefs.getBool(ctx, SettingsPrefs.K_DL_EMBED_THUMB_META, true),
        concurrentFragments = SettingsPrefs.getInt(ctx, SettingsPrefs.K_DL_CONCURRENT_FRAGS, 4).coerceIn(1, 8),
        downloadAllAudioLanguages = SettingsPrefs.getBool(ctx, SettingsPrefs.K_DL_AUDIO_ALL_LANGS, true),
        deepStreamSniffer = SettingsPrefs.getBool(ctx, SettingsPrefs.K_DL_DEEP_SNIFFER, true),
        useBrowserCookieFallback = SettingsPrefs.getBool(ctx, SettingsPrefs.K_DL_COOKIE_FALLBACK, true),
    )

    fun normalizeContainer(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
        "mp4", "mkv", "webm" -> raw.trim().lowercase(Locale.ROOT)
        else -> "auto"
    }

    fun normalizeAudioFormat(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
        "m4a", "opus", "mp3" -> raw.trim().lowercase(Locale.ROOT)
        else -> "auto"
    }

    fun normalizeSubMode(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
        "preferred", "off" -> raw.trim().lowercase(Locale.ROOT)
        else -> "all"
    }

    fun qualityLabel(height: Int): String =
        qualityOptions.firstOrNull { it.first == height }?.second ?: "${height}p"

    fun containerLabel(code: String): String =
        containerOptions.firstOrNull { it.first == code }?.second ?: "Auto (Recommended)"

    fun audioFormatLabel(code: String): String =
        audioFormatOptions.firstOrNull { it.first == code }?.second ?: "Auto (Best native audio)"

    fun audioBitrateLabel(kbps: Int): String =
        audioBitrateOptions.firstOrNull { it.first == kbps }?.second ?: "$kbps kbps"

    fun subtitleModeLabel(mode: String): String =
        subtitleModeOptions.firstOrNull { it.first == mode }?.second ?: "Download & embed all available"

    fun subtitleLangLabel(code: String): String {
        val norm = code.trim().lowercase(Locale.ROOT).ifBlank { "auto" }
        subtitleLangOptions.firstOrNull { it.first == norm }?.let { return it.second }
        val display = runCatching {
            Locale.forLanguageTag(norm).getDisplayLanguage(Locale.ENGLISH).trim()
        }.getOrDefault("")
        return if (display.isNotBlank() && !display.equals(norm, true)) {
            "$display ($norm)"
        } else {
            norm.uppercase(Locale.ROOT)
        }
    }
}

// --- Section: UhDownloaderSettingsScreen ---

private enum class DownloaderPickerDialog {
    NONE,
    QUALITY,
    CONTAINER,
    AUDIO_FORMAT,
    AUDIO_BITRATE,
    SUBTITLE_MODE,
    SUBTITLE_LANG,
}

@Composable
fun UhDownloaderSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf(UhDownloaderPrefs.load(context)) }
    var activePicker by remember { mutableStateOf(DownloaderPickerDialog.NONE) }
    var fragSlider by remember { mutableIntStateOf(snapshot.concurrentFragments) }
    val engineState by UhExtractorUpdater.state.collectAsState()

    BackHandler(onBack = onBack)

    LaunchedEffect(Unit) {
        UhExtractorUpdater.initState(context)
    }

    fun updateConcurrentFragments(nextCount: Int) {
        val safe = nextCount.coerceIn(1, 8)
        fragSlider = safe
        SettingsPrefs.setInt(context, SettingsPrefs.K_DL_CONCURRENT_FRAGS, safe)
        snapshot = snapshot.copy(concurrentFragments = safe)
    }

    UhSettingsScaffold(
        title = "UH Downloader",
        subtitle = "Default quality, audio languages, subtitles & capture engines",
        onBack = onBack,
    ) {
        SettingsCategory("Video Defaults")
        UhSettingsCardGroup {
            SettingsRow(
                title = "Default Video Quality",
                subtitle = "${UhDownloaderPrefs.qualityLabel(snapshot.defaultQualityHeight)} • Uses closest lower if unavailable",
                iconRes = UhIconId.UH_IC_VIDEO_24,
                showChevron = true,
                insideCard = true,
                testTagName = "uh_dl_settings_quality_row",
                onClick = { activePicker = DownloaderPickerDialog.QUALITY },
            )
            UhSettingsDivider()
            SettingsRow(
                title = "Default Container",
                subtitle = "${UhDownloaderPrefs.containerLabel(snapshot.defaultContainer)} • Auto-switches to MKV for subtitles/multi-audio",
                iconRes = UhIconId.UH_IC_CAPTURE_EXPLORER_24,
                showChevron = true,
                insideCard = true,
                testTagName = "uh_dl_settings_container_row",
                onClick = { activePicker = DownloaderPickerDialog.CONTAINER },
            )
        }

        SettingsCategory("Audio Defaults")
        UhSettingsCardGroup {
            SettingsSwitchItem(
                title = "All Audio Languages by Default",
                subtitle = "Keep every unique language track in MKV when a video has multiple languages",
                checked = snapshot.downloadAllAudioLanguages,
                iconRes = UhIconId.UH_IC_VIDEO_TRACKS_24,
                insideCard = true,
                onCheckedChange = { enabled ->
                    SettingsPrefs.setBool(context, SettingsPrefs.K_DL_AUDIO_ALL_LANGS, enabled)
                    snapshot = snapshot.copy(downloadAllAudioLanguages = enabled)
                },
            )
            UhSettingsDivider()
            SettingsRow(
                title = "Audio-Only Output Format",
                subtitle = UhDownloaderPrefs.audioFormatLabel(snapshot.defaultAudioFormat),
                iconRes = UhIconId.UH_IC_VIDEO_AUDIO_24,
                showChevron = true,
                insideCard = true,
                testTagName = "uh_dl_settings_audio_format_row",
                onClick = { activePicker = DownloaderPickerDialog.AUDIO_FORMAT },
            )
            UhSettingsDivider()
            SettingsRow(
                title = "Preferred Audio Bitrate",
                subtitle = UhDownloaderPrefs.audioBitrateLabel(snapshot.defaultAudioBitrateKbps),
                iconRes = UhIconId.UH_IC_VIDEO_EQ_24,
                showChevron = true,
                insideCard = true,
                testTagName = "uh_dl_settings_audio_bitrate_row",
                onClick = { activePicker = DownloaderPickerDialog.AUDIO_BITRATE },
            )
        }

        SettingsCategory("Subtitle Tracks")
        UhSettingsCardGroup {
            SettingsRow(
                title = "Subtitle Download Mode",
                subtitle = "${UhDownloaderPrefs.subtitleModeLabel(snapshot.subtitleMode)} (SRT in MKV)",
                iconRes = UhIconId.UH_IC_VIDEO_SUBTITLE_24,
                showChevron = true,
                insideCard = true,
                testTagName = "uh_dl_settings_subtitle_mode_row",
                onClick = { activePicker = DownloaderPickerDialog.SUBTITLE_MODE },
            )
            UhSettingsDivider()
            SettingsRow(
                title = "Preferred Subtitle Language",
                subtitle = UhDownloaderPrefs.subtitleLangLabel(snapshot.preferredSubtitleLang),
                iconRes = UhIconId.UH_IC_SUBTITLE_LANG_24,
                showChevron = true,
                insideCard = true,
                testTagName = "uh_dl_settings_subtitle_lang_row",
                onClick = { activePicker = DownloaderPickerDialog.SUBTITLE_LANG },
            )
        }

        SettingsCategory("Engines, Capture & Speed")
        UhSettingsCardGroup {
            SettingsSwitchItem(
                title = "Deep Background Stream Sniffer",
                subtitle = "Detect video, audio & caption playlists across frames and players automatically",
                checked = snapshot.deepStreamSniffer,
                iconRes = UhIconId.UH_IC_CAPTURE_DEEP_SCAN_24,
                insideCard = true,
                onCheckedChange = { enabled ->
                    SettingsPrefs.setBool(context, SettingsPrefs.K_DL_DEEP_SNIFFER, enabled)
                    snapshot = snapshot.copy(deepStreamSniffer = enabled)
                },
            )
            UhSettingsDivider()
            SettingsSwitchItem(
                title = "Session Cookie Fallback",
                subtitle = "Allow normal-tab sign-in cookies only when public extraction is blocked (never in Private mode)",
                checked = snapshot.useBrowserCookieFallback,
                iconRes = UhIconId.UH_IC_COOKIES_24,
                insideCard = true,
                onCheckedChange = { enabled ->
                    SettingsPrefs.setBool(context, SettingsPrefs.K_DL_COOKIE_FALLBACK, enabled)
                    snapshot = snapshot.copy(useBrowserCookieFallback = enabled)
                },
            )
            UhSettingsDivider()
            SettingsSwitchItem(
                title = "Embed Thumbnail & Metadata",
                subtitle = "Save cover art, title, and creator tags inside downloaded files",
                checked = snapshot.embedThumbnailAndMetadata,
                iconRes = UhIconId.UH_IC_FILE_IMAGE_24,
                insideCard = true,
                onCheckedChange = { enabled ->
                    SettingsPrefs.setBool(context, SettingsPrefs.K_DL_EMBED_THUMB_META, enabled)
                    snapshot = snapshot.copy(embedThumbnailAndMetadata = enabled)
                },
            )
            UhSettingsDivider()
            ConcurrentFragmentsSettingRow(
                threads = fragSlider,
                onDecrement = { updateConcurrentFragments(fragSlider - 1) },
                onIncrement = { updateConcurrentFragments(fragSlider + 1) },
                onSliderChange = { fragSlider = it },
                onSliderFinished = { updateConcurrentFragments(fragSlider) },
            )
        }

        SettingsCategory("Built-in Media Engine")
        UhSettingsCardGroup {
            SettingsRow(
                title = "Media & Solver Engine",
                subtitle = engineState.statusText,
                iconRes = UhIconId.UH_IC_UPDATE_24,
                showChevron = !engineState.checking && !engineState.updating,
                insideCard = true,
                testTagName = "uh_dl_settings_engine_row",
                onClick = {
                    if (!engineState.checking && !engineState.updating) {
                        UhExtractorUpdater.checkNowAsync(context, force = true)
                    }
                },
            )
        }
        Spacer(modifier = Modifier.height(24.dp))
    }

    when (activePicker) {
        DownloaderPickerDialog.QUALITY -> SingleSelectSettingsDialog(
            title = "Default Video Quality",
            options = UhDownloaderPrefs.qualityOptions,
            selected = snapshot.defaultQualityHeight,
            onDismiss = { activePicker = DownloaderPickerDialog.NONE },
            onSelect = { h ->
                SettingsPrefs.setInt(context, SettingsPrefs.K_DL_DEFAULT_QUALITY, h)
                snapshot = snapshot.copy(defaultQualityHeight = h)
                activePicker = DownloaderPickerDialog.NONE
            },
        )
        DownloaderPickerDialog.CONTAINER -> SingleSelectSettingsDialog(
            title = "Default Video Container",
            options = UhDownloaderPrefs.containerOptions,
            selected = snapshot.defaultContainer,
            onDismiss = { activePicker = DownloaderPickerDialog.NONE },
            onSelect = { c ->
                SettingsPrefs.setString(context, SettingsPrefs.K_DL_DEFAULT_CONTAINER, c)
                snapshot = snapshot.copy(defaultContainer = c)
                activePicker = DownloaderPickerDialog.NONE
            },
        )
        DownloaderPickerDialog.AUDIO_FORMAT -> SingleSelectSettingsDialog(
            title = "Audio-Only Output Format",
            options = UhDownloaderPrefs.audioFormatOptions,
            selected = snapshot.defaultAudioFormat,
            onDismiss = { activePicker = DownloaderPickerDialog.NONE },
            onSelect = { f ->
                SettingsPrefs.setString(context, SettingsPrefs.K_DL_DEFAULT_AUDIO_FORMAT, f)
                snapshot = snapshot.copy(defaultAudioFormat = f)
                activePicker = DownloaderPickerDialog.NONE
            },
        )
        DownloaderPickerDialog.AUDIO_BITRATE -> SingleSelectSettingsDialog(
            title = "Preferred Audio Bitrate",
            options = UhDownloaderPrefs.audioBitrateOptions,
            selected = snapshot.defaultAudioBitrateKbps,
            onDismiss = { activePicker = DownloaderPickerDialog.NONE },
            onSelect = { b ->
                SettingsPrefs.setInt(context, SettingsPrefs.K_DL_DEFAULT_AUDIO_BITRATE, b)
                snapshot = snapshot.copy(defaultAudioBitrateKbps = b)
                activePicker = DownloaderPickerDialog.NONE
            },
        )
        DownloaderPickerDialog.SUBTITLE_MODE -> SingleSelectSettingsDialog(
            title = "Subtitle Download Mode",
            options = UhDownloaderPrefs.subtitleModeOptions,
            selected = snapshot.subtitleMode,
            onDismiss = { activePicker = DownloaderPickerDialog.NONE },
            onSelect = { m ->
                SettingsPrefs.setString(context, SettingsPrefs.K_DL_SUB_MODE, m)
                snapshot = snapshot.copy(subtitleMode = m)
                activePicker = DownloaderPickerDialog.NONE
            },
        )
        DownloaderPickerDialog.SUBTITLE_LANG -> SearchableSubtitleLangDialog(
            options = UhDownloaderPrefs.subtitleLangOptions,
            selected = snapshot.preferredSubtitleLang,
            onDismiss = { activePicker = DownloaderPickerDialog.NONE },
            onSelect = { l ->
                SettingsPrefs.setString(context, SettingsPrefs.K_DL_SUB_LANG, l)
                snapshot = snapshot.copy(preferredSubtitleLang = l)
                activePicker = DownloaderPickerDialog.NONE
            },
        )
        DownloaderPickerDialog.NONE -> Unit
    }
}
