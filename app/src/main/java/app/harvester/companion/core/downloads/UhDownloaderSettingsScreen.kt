package app.harvester.companion.core.downloads

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import app.harvester.companion.theme.uhIconPainter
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
                testTagName = "uh_dl_settings_quality_row",
                onClick = { activePicker = DownloaderPickerDialog.QUALITY },
            )
            UhSettingsDivider()
            SettingsRow(
                title = "Default Container",
                subtitle = "${UhDownloaderPrefs.containerLabel(snapshot.defaultContainer)} • Auto-switches to MKV for multiple tracks",
                iconRes = UhIconId.UH_IC_CAPTURE_EXPLORER_24,
                showChevron = true,
                insideCard = true,
                testTagName = "uh_dl_settings_container_row",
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
                subtitle = UhDownloaderPrefs.subtitleModeLabel(snapshot.subtitleMode),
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

@Composable
private fun ConcurrentFragmentsSettingRow(
    threads: Int,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    onSliderChange: (Int) -> Unit,
    onSliderFinished: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val threadWord = if (threads == 1) "thread" else "threads"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = uhIconPainter(id = UhIconId.UH_IC_THREADS_SPEED_24),
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Concurrent Fragment Downloads",
                    color = scheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Speeds up HLS, DASH & multi-part video downloads",
                    color = scheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = scheme.primaryContainer,
                border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.28f)),
                modifier = Modifier.testTag("uh_dl_threads_badge"),
            ) {
                Text(
                    text = "$threads $threadWord",
                    color = scheme.onPrimaryContainer,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onDecrement,
                enabled = threads > 1,
                modifier = Modifier.testTag("uh_dl_threads_minus"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "−",
                        color = if (threads > 1) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.4f),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Slider(
                value = threads.toFloat(),
                onValueChange = { v -> onSliderChange(v.roundToInt().coerceIn(1, 8)) },
                onValueChangeFinished = onSliderFinished,
                valueRange = 1f..8f,
                steps = 6,
                modifier = Modifier
                    .weight(1f)
                    .testTag("uh_dl_threads_slider"),
            )
            IconButton(
                onClick = onIncrement,
                enabled = threads < 8,
                modifier = Modifier.testTag("uh_dl_threads_plus"),
            ) {
                Icon(
                    painter = uhIconPainter(id = UhIconId.UH_IC_PLUS_24),
                    contentDescription = "Increase concurrent threads",
                    tint = if (threads < 8) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun SearchableSubtitleLangDialog(
    options: List<Pair<String, String>>,
    selected: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(options, query) {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) {
            options
        } else {
            options.filter { (code, label) ->
                code.lowercase(Locale.ROOT).contains(needle) ||
                    label.lowercase(Locale.ROOT).contains(needle)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Preferred Subtitle Language", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search language or ISO code…") },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    painter = uhIconPainter(id = UhIconId.UH_IC_CLOSE_24),
                                    contentDescription = "Clear search",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("subtitle_lang_search_input"),
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 360.dp),
                ) {
                    if (filtered.isEmpty()) {
                        item {
                            Text(
                                text = "No matching language found",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(vertical = 16.dp, horizontal = 8.dp),
                            )
                        }
                    } else {
                        items(filtered, key = { it.first }) { (value, label) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { onSelect(value) }
                                    .testTag("subtitle_lang_option_$value")
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = value == selected, onClick = { onSelect(value) })
                                Text(
                                    text = label,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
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
                            .heightIn(min = 48.dp)
                            .clickable { onSelect(value) }
                            .padding(vertical = 6.dp),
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
