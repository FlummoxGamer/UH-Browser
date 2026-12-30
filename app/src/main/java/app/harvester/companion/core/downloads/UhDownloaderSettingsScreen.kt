package app.harvester.companion.core.downloads

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.settings.components.SettingsCategory
import app.harvester.companion.settings.components.SettingsRow
import app.harvester.companion.settings.components.SettingsSwitchItem
import app.harvester.companion.settings.components.UhSettingsCardGroup
import app.harvester.companion.settings.components.UhSettingsDivider
import app.harvester.companion.settings.components.UhSettingsScaffold
import app.harvester.companion.theme.UhIconId
import java.util.Locale
import kotlin.math.roundToInt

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

    val subtitleLangOptions = listOf(
        "auto" to "Device / Video Default",
        "en" to "English (en)",
        "ja" to "Japanese (ja)",
        "es" to "Spanish (es)",
        "hi" to "Hindi (hi)",
        "fr" to "French (fr)",
        "de" to "German (de)",
        "ko" to "Korean (ko)",
        "zh" to "Chinese (zh)",
        "ar" to "Arabic (ar)",
        "pt" to "Portuguese (pt)",
        "ru" to "Russian (ru)",
    )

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

    fun resolvedSubLangCode(ctx: Context, prefs: UhDownloaderSettingsSnapshot = load(ctx)): String {
        val raw = prefs.preferredSubtitleLang.trim().lowercase(Locale.ROOT)
        if (raw.isBlank() || raw == "auto") {
            return Locale.getDefault().language.lowercase(Locale.ROOT).ifBlank { "en" }
        }
        return raw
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

    fun subtitleLangLabel(code: String): String =
        subtitleLangOptions.firstOrNull { it.first == code }?.second ?: code.uppercase(Locale.ROOT)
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

    UhSettingsScaffold(
        title = "UH Downloader",
        subtitle = "Default video quality, container, audio, subtitles & speed",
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
                onClick = { activePicker = DownloaderPickerDialog.QUALITY },
            )
            UhSettingsDivider()
            SettingsRow(
                title = "Default Container",
                subtitle = "${UhDownloaderPrefs.containerLabel(snapshot.defaultContainer)} • Auto-switches to MKV for multiple tracks",
                iconRes = UhIconId.UH_IC_FILE_DOWNLOAD_24,
                showChevron = true,
                insideCard = true,
                onClick = { activePicker = DownloaderPickerDialog.CONTAINER },
            )
        }

        SettingsCategory("Audio Defaults")
        UhSettingsCardGroup {
            SettingsRow(
                title = "Audio Format",
                subtitle = UhDownloaderPrefs.audioFormatLabel(snapshot.defaultAudioFormat),
                iconRes = UhIconId.UH_IC_VIDEO_AUDIO_24,
                showChevron = true,
                insideCard = true,
                onClick = { activePicker = DownloaderPickerDialog.AUDIO_FORMAT },
            )
            UhSettingsDivider()
            SettingsRow(
                title = "Preferred Audio Bitrate",
                subtitle = UhDownloaderPrefs.audioBitrateLabel(snapshot.defaultAudioBitrateKbps),
                iconRes = UhIconId.UH_IC_VOLUME_ON_24,
                showChevron = true,
                insideCard = true,
                onClick = { activePicker = DownloaderPickerDialog.AUDIO_BITRATE },
            )
        }

        SettingsCategory("Subtitle Tracks")
        UhSettingsCardGroup {
            SettingsRow(
                title = "Subtitle Download Mode",
                subtitle = UhDownloaderPrefs.subtitleModeLabel(snapshot.subtitleMode),
                iconRes = UhIconId.UH_IC_VIDEO_SUBTITLE_24,
                showChevron = true,
                insideCard = true,
                onClick = { activePicker = DownloaderPickerDialog.SUBTITLE_MODE },
            )
            UhSettingsDivider()
            SettingsRow(
                title = "Preferred Subtitle Language",
                subtitle = UhDownloaderPrefs.subtitleLangLabel(snapshot.preferredSubtitleLang),
                iconRes = UhIconId.UH_IC_TRANSLATE_24,
                showChevron = true,
                insideCard = true,
                onClick = { activePicker = DownloaderPickerDialog.SUBTITLE_LANG },
            )
        }

        SettingsCategory("Metadata & Speed")
        UhSettingsCardGroup {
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Concurrent Fragment Downloads",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "$fragSlider threads",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = "Higher values speed up HLS, DASH, and large video downloads",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
                Slider(
                    value = fragSlider.toFloat(),
                    onValueChange = { v -> fragSlider = v.roundToInt().coerceIn(1, 8) },
                    onValueChangeFinished = {
                        val safe = fragSlider.coerceIn(1, 8)
                        SettingsPrefs.setInt(context, SettingsPrefs.K_DL_CONCURRENT_FRAGS, safe)
                        snapshot = snapshot.copy(concurrentFragments = safe)
                    },
                    valueRange = 1f..8f,
                    steps = 6,
                )
            }
        }

        SettingsCategory("Built-in Media Engine")
        UhSettingsCardGroup {
            SettingsRow(
                title = "Media & Solver Engine",
                subtitle = engineState.statusText,
                iconRes = UhIconId.UH_IC_UPDATE_24,
                showChevron = !engineState.checking && !engineState.updating,
                insideCard = true,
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
            title = "Default Audio Format",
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
        DownloaderPickerDialog.SUBTITLE_LANG -> SingleSelectSettingsDialog(
            title = "Preferred Subtitle Language",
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

@Composable
private fun <T> SingleSelectSettingsDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(value) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = { onSelect(value) })
                        Text(
                            text = label,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
