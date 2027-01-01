package app.harvester.companion.media

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter

// --- Section: PlayerCustomizationModels ---

enum class PlayerPreset(
    val id: String,
    val label: String,
    val description: String,
    val hiddenButtons: Set<String>,
    val hudTimeoutMs: Long,
) {
    STANDARD(
        id = "standard",
        label = "Standard",
        description = "Clean everyday player HUD; extra tools stay one tap away in More",
        hiddenButtons = setOf(
            PlayerBtnId.QUALITY,
            PlayerBtnId.EQUALIZER,
            PlayerBtnId.AB_LOOP,
            PlayerBtnId.REPEAT,
            PlayerBtnId.AUDIO_ONLY,
            PlayerBtnId.SLEEP_TIMER,
        ),
        hudTimeoutMs = 3000L,
    ),
    PRO(
        id = "pro",
        label = "Pro",
        description = "Power-user HUD with Speed, Equalizer, A-B Loop, Repeat, Bg Audio, and Sleep shortcuts on screen",
        hiddenButtons = emptySet(),
        hudTimeoutMs = 5000L,
    ),
    CUSTOM(
        id = "custom",
        label = "Custom",
        description = "Your own visible button layout and auto-hide delay",
        hiddenButtons = emptySet(),
        hudTimeoutMs = 3000L,
    );

    companion object {
        fun fromId(id: String): PlayerPreset = when (id.trim().lowercase()) {
            "standard", "cinema", "minimal" -> STANDARD
            "pro", "power" -> PRO
            "custom" -> CUSTOM
            else -> STANDARD
        }
    }
}

object PlayerBtnId {
    const val ROTATE = "rotate"
    const val PIP = "pip"
    const val TRACKS = "tracks"
    const val QUALITY = "quality"
    const val ASPECT = "aspect"
    const val SPEED = "speed"
    const val EQUALIZER = "equalizer"
    const val AB_LOOP = "ab_loop"
    const val REPEAT = "repeat"
    const val AUDIO_ONLY = "audio_only"
    const val SLEEP_TIMER = "sleep_timer"
    const val MUTE = "mute"
    const val LOCK = "lock"
}

data class PlayerButtonOption(
    val id: String,
    val label: String,
)

data class PlayerUiCustomConfig(
    val preset: PlayerPreset = PlayerPreset.STANDARD,
    val hiddenButtons: Set<String> = PlayerPreset.STANDARD.hiddenButtons,
    val hudTimeoutMs: Long = PlayerPreset.STANDARD.hudTimeoutMs,
    val doubleTapEnabled: Boolean = true,
    val holdBoostEnabled: Boolean = true,
    val swipeSeekEnabled: Boolean = false,
    val swipeBrVolEnabled: Boolean = true,
) {
    fun isVisible(buttonId: String): Boolean = buttonId !in hiddenButtons
}

// --- Section: PlayerCustomizationPrefsStore ---

object UhPlayerCustomStore {

    val allButtonOptions = listOf(
        PlayerButtonOption(PlayerBtnId.ROTATE, "Rotate screen"),
        PlayerButtonOption(PlayerBtnId.PIP, "Picture-in-Picture"),
        PlayerButtonOption(PlayerBtnId.TRACKS, "Tracks (Audio & Subtitles)"),
        PlayerButtonOption(PlayerBtnId.QUALITY, "Video quality"),
        PlayerButtonOption(PlayerBtnId.ASPECT, "Aspect ratio"),
        PlayerButtonOption(PlayerBtnId.SPEED, "Playback speed"),
        PlayerButtonOption(PlayerBtnId.EQUALIZER, "Equalizer & boost"),
        PlayerButtonOption(PlayerBtnId.AB_LOOP, "A-B repeat loop"),
        PlayerButtonOption(PlayerBtnId.REPEAT, "Repeat video"),
        PlayerButtonOption(PlayerBtnId.AUDIO_ONLY, "Bg Audio"),
        PlayerButtonOption(PlayerBtnId.SLEEP_TIMER, "Sleep timer"),
        PlayerButtonOption(PlayerBtnId.MUTE, "Mute audio"),
        PlayerButtonOption(PlayerBtnId.LOCK, "Screen lock"),
    )

    val timeoutChoices = listOf(
        2000L to "2s",
        3000L to "3s",
        4000L to "4s",
        5000L to "5s",
        0L to "Never",
    )

    fun load(context: Context): PlayerUiCustomConfig {
        SettingsPrefs.runDefaultsMigrationIfNeeded(context)
        val presetId = SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_PLAYER_PRESET, PlayerPreset.STANDARD.id)
        val preset = PlayerPreset.fromId(presetId)
        val storedHidden = SettingsPrefs.getStringSet(context, SettingsPrefs.K_VIDEO_PLAYER_HIDDEN_BTNS) - "share"
        val hidden = if (preset == PlayerPreset.CUSTOM) {
            storedHidden
        } else {
            preset.hiddenButtons
        }
        val rawTimeout = SettingsPrefs.getInt(context, SettingsPrefs.K_VIDEO_HUD_TIMEOUT_MS, preset.hudTimeoutMs.toInt()).toLong()
        val timeout = if (rawTimeout <= 0L) 0L else rawTimeout.coerceIn(2000L, 5000L)
        return PlayerUiCustomConfig(
            preset = preset,
            hiddenButtons = hidden,
            hudTimeoutMs = timeout,
            doubleTapEnabled = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURE_DOUBLE_TAP, true),
            holdBoostEnabled = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURE_HOLD_BOOST, true),
            swipeSeekEnabled = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_SEEK, false),
            swipeBrVolEnabled = SettingsPrefs.getBool(context, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_BR_VOL, true),
        )
    }

    fun save(context: Context, config: PlayerUiCustomConfig) {
        val safeTimeout = if (config.hudTimeoutMs <= 0L) 0 else config.hudTimeoutMs.toInt().coerceIn(2000, 5000)
        SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_PLAYER_PRESET, config.preset.id)
        SettingsPrefs.setStringSet(context, SettingsPrefs.K_VIDEO_PLAYER_HIDDEN_BTNS, config.hiddenButtons)
        SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_HUD_TIMEOUT_MS, safeTimeout)
        SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_DOUBLE_TAP, config.doubleTapEnabled)
        SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_HOLD_BOOST, config.holdBoostEnabled)
        SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_SEEK, config.swipeSeekEnabled)
        SettingsPrefs.setBool(context, SettingsPrefs.K_VIDEO_GESTURE_SWIPE_BR_VOL, config.swipeBrVolEnabled)
    }

    fun formatTimeoutLabel(ms: Long): String {
        if (ms <= 0L) return "Never (stay open)"
        val sec = ms / 1000L
        return if (sec == 1L) "1 second" else "$sec seconds"
    }
}

// --- Section: SharedPlayerCustomizeDialog ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerCustomizeDialog(
    initialConfig: PlayerUiCustomConfig,
    onSave: (PlayerUiCustomConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var preset by remember(initialConfig) { mutableStateOf(initialConfig.preset) }
    var hiddenButtons by remember(initialConfig) { mutableStateOf(initialConfig.hiddenButtons) }
    var hudTimeoutMs by remember(initialConfig) { mutableLongStateOf(initialConfig.hudTimeoutMs) }

    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        labelColor = MaterialTheme.colorScheme.onSurface,
        selectedContainerColor = MaterialTheme.colorScheme.primary,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
    )
    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
        checkedTrackColor = MaterialTheme.colorScheme.primary,
        uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
        uncheckedBorderColor = MaterialTheme.colorScheme.outline,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        icon = {
            Icon(
                painter = uhIconPainter(UhIconId.UH_IC_VIDEO_CUSTOMIZE_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(26.dp),
            )
        },
        title = { Text("Customize UH Player") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "LAYOUT PRESET",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PlayerPreset.entries.forEach { option ->
                        FilterChip(
                            selected = preset == option,
                            colors = chipColors,
                            onClick = {
                                preset = option
                                if (option != PlayerPreset.CUSTOM) {
                                    hiddenButtons = option.hiddenButtons
                                    hudTimeoutMs = option.hudTimeoutMs
                                }
                            },
                            label = { Text(option.label) },
                        )
                    }
                }
                Text(
                    text = preset.description,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = "HUD AUTO-HIDE DELAY",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    UhPlayerCustomStore.timeoutChoices.forEach { (ms, label) ->
                        FilterChip(
                            selected = hudTimeoutMs == ms,
                            colors = chipColors,
                            onClick = {
                                hudTimeoutMs = ms
                                if (preset != PlayerPreset.CUSTOM && ms != preset.hudTimeoutMs) {
                                    preset = PlayerPreset.CUSTOM
                                }
                            },
                            label = { Text(label) },
                        )
                    }
                }

                Text(
                    text = "ON-SCREEN HUD CONTROLS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        UhPlayerCustomStore.allButtonOptions.forEach { btn ->
                            val isShown = btn.id !in hiddenButtons
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        val nextHidden = hiddenButtons.toMutableSet()
                                        if (isShown) nextHidden.add(btn.id) else nextHidden.remove(btn.id)
                                        hiddenButtons = nextHidden
                                        preset = PlayerPreset.CUSTOM
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(btn.label, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = isShown,
                                    colors = switchColors,
                                    onCheckedChange = { checked ->
                                        val nextHidden = hiddenButtons.toMutableSet()
                                        if (checked) nextHidden.remove(btn.id) else nextHidden.add(btn.id)
                                        hiddenButtons = nextHidden
                                        preset = PlayerPreset.CUSTOM
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
            ) {
                Text("Cancel")
            }
        },
        confirmButton = {
            TextButton(
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                onClick = {
                    onSave(
                        initialConfig.copy(
                            preset = preset,
                            hiddenButtons = hiddenButtons,
                            hudTimeoutMs = hudTimeoutMs,
                        ),
                    )
                },
            ) {
                Text("Save Layout", fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

// --- Section: WebAndNativeVideoSettingsStore ---

data class NativePlayerSavedPrefs(
    val aspectMode: String = "fit",
    val playbackSpeed: Float = 1.0f,
    val repeatOne: Boolean = false,
    val isMuted: Boolean = false,
    val audioBoostPercent: Int = 100,
    val audioDelayMs: Long = 0L,
    val monoDownmix: Boolean = false,
    val dialogueBoost: Boolean = false,
    val eqEnabled: Boolean = false,
    val eqPreset: String = "Flat",
    val eqBands: List<Int> = listOf(0, 0, 0, 0, 0),
    val subtitleOffsetMs: Long = 0L,
    val subtitleTextColor: String = "white",
    val subtitleBottomOffsetPct: Int = 8,
    val preferredAudioLang: String = "",
    val preferredSubtitleLang: String = "",
)

/**
 * Persists all user-chosen UH Native Player settings across sessions.
 */
object UhNativePlayerPrefs {
    private const val PREFS_NAME = "uh_native_player_state"
    private const val K_ASPECT = "aspect_mode"
    private const val K_SPEED = "playback_speed"
    private const val K_REPEAT = "repeat_one"
    private const val K_MUTED = "is_muted"
    private const val K_BOOST = "audio_boost_pct"
    private const val K_AUDIO_DELAY = "audio_delay_ms"
    private const val K_MONO_DOWNMIX = "audio_mono_downmix"
    private const val K_DIALOGUE_BOOST = "audio_dialogue_boost"
    private const val K_EQ_ENABLED = "eq_enabled"
    private const val K_EQ_PRESET = "eq_preset"
    private const val K_EQ_BANDS = "eq_bands_csv"
    private const val K_SUB_OFFSET = "sub_offset_ms"
    private const val K_SUB_COLOR = "sub_text_color"
    private const val K_SUB_BOTTOM_OFFSET = "sub_bottom_offset_pct"
    private const val K_AUDIO_LANG = "pref_audio_lang"
    private const val K_SUB_LANG = "pref_sub_lang"

    fun normalizeAspect(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "fill", "cover" -> "fill"
        "stretch" -> "stretch"
        else -> "fit"
    }

    fun normalizeSubtitleColor(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "yellow", "cyan", "green" -> raw.trim().lowercase()
        else -> "white"
    }

    fun load(context: Context): NativePlayerSavedPrefs {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val fallbackAspect = normalizeAspect(SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, "fit"))
        val rawBands = sp.getString(K_EQ_BANDS, null).orEmpty()
        val parsedBands = rawBands.split(',')
            .mapNotNull { it.trim().toIntOrNull()?.coerceIn(-1500, 1500) }
            .take(5)
            .let { if (it.size == 5) it else listOf(0, 0, 0, 0, 0) }
        val fallbackSubColor = SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_SUB_TEXT_COLOR, "white")
        val fallbackSubBottom = SettingsPrefs.getInt(context, SettingsPrefs.K_VIDEO_SUB_BOTTOM_OFFSET, 8)
        return NativePlayerSavedPrefs(
            aspectMode = normalizeAspect(sp.getString(K_ASPECT, fallbackAspect)),
            playbackSpeed = sp.getFloat(K_SPEED, 1.0f).coerceIn(0.25f, 4.0f),
            repeatOne = sp.getBoolean(K_REPEAT, false),
            isMuted = sp.getBoolean(K_MUTED, false),
            audioBoostPercent = sp.getInt(K_BOOST, 100).coerceIn(100, 200),
            audioDelayMs = sp.getLong(K_AUDIO_DELAY, 0L).coerceIn(-2000L, 2000L),
            monoDownmix = sp.getBoolean(K_MONO_DOWNMIX, false),
            dialogueBoost = sp.getBoolean(K_DIALOGUE_BOOST, false),
            eqEnabled = sp.getBoolean(K_EQ_ENABLED, false),
            eqPreset = sp.getString(K_EQ_PRESET, "Flat").orEmpty().ifBlank { "Flat" },
            eqBands = parsedBands,
            subtitleOffsetMs = sp.getLong(K_SUB_OFFSET, 0L).coerceIn(-5000L, 5000L),
            subtitleTextColor = normalizeSubtitleColor(sp.getString(K_SUB_COLOR, fallbackSubColor)),
            subtitleBottomOffsetPct = sp.getInt(K_SUB_BOTTOM_OFFSET, fallbackSubBottom).coerceIn(0, 35),
            preferredAudioLang = sp.getString(K_AUDIO_LANG, "").orEmpty(),
            preferredSubtitleLang = sp.getString(K_SUB_LANG, "").orEmpty(),
        )
    }

    fun save(context: Context, prefs: NativePlayerSavedPrefs) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val bandsCsv = prefs.eqBands.take(5).joinToString(",") { it.coerceIn(-1500, 1500).toString() }
        val safeColor = normalizeSubtitleColor(prefs.subtitleTextColor)
        val safeBottom = prefs.subtitleBottomOffsetPct.coerceIn(0, 35)
        sp.edit()
            .putString(K_ASPECT, normalizeAspect(prefs.aspectMode))
            .putFloat(K_SPEED, prefs.playbackSpeed.coerceIn(0.25f, 4.0f))
            .putBoolean(K_REPEAT, prefs.repeatOne)
            .putBoolean(K_MUTED, prefs.isMuted)
            .putInt(K_BOOST, prefs.audioBoostPercent.coerceIn(100, 200))
            .putLong(K_AUDIO_DELAY, prefs.audioDelayMs.coerceIn(-2000L, 2000L))
            .putBoolean(K_MONO_DOWNMIX, prefs.monoDownmix)
            .putBoolean(K_DIALOGUE_BOOST, prefs.dialogueBoost)
            .putBoolean(K_EQ_ENABLED, prefs.eqEnabled)
            .putString(K_EQ_PRESET, prefs.eqPreset.ifBlank { "Flat" })
            .putString(K_EQ_BANDS, bandsCsv)
            .putLong(K_SUB_OFFSET, prefs.subtitleOffsetMs.coerceIn(-5000L, 5000L))
            .putString(K_SUB_COLOR, safeColor)
            .putInt(K_SUB_BOTTOM_OFFSET, safeBottom)
            .putString(K_AUDIO_LANG, prefs.preferredAudioLang)
            .putString(K_SUB_LANG, prefs.preferredSubtitleLang)
            .apply()
        SettingsPrefs.setString(context, SettingsPrefs.K_VIDEO_SUB_TEXT_COLOR, safeColor)
        SettingsPrefs.setInt(context, SettingsPrefs.K_VIDEO_SUB_BOTTOM_OFFSET, safeBottom)
    }
}

/**
 * Global default + per-site override preferences for webpage video playback speed & aspect mode.
 * Private browsing overrides stay strictly in memory and are never persisted to disk.
 */
object UhWebVideoPrefs {
    private const val PREFS_NAME = "uh_web_video_prefs"
    private const val K_GLOBAL_ASPECT = "global_aspect"
    private const val K_GLOBAL_SPEED = "global_speed"
    private const val K_SITE_ASPECT_JSON = "site_aspect_json"
    private const val K_SITE_SPEED_JSON = "site_speed_json"
    private const val MAX_HOSTS = 80

    private val lock = Any()
    private val privateAspects = HashMap<String, String>()
    private val privateSpeeds = HashMap<String, Float>()

    fun normalizeAspect(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "fill", "cover" -> "fill"
        else -> "fit"
    }

    fun normalizeHost(rawUrlOrHost: String): String {
        val trimmed = rawUrlOrHost.trim()
        if (trimmed.isBlank()) return ""
        val host = if (trimmed.contains("://")) {
            runCatching { java.net.URI(trimmed).host.orEmpty() }.getOrDefault("")
        } else {
            trimmed.substringBefore('/')
        }
        return host.lowercase().removePrefix("www.").removePrefix("m.")
    }

    fun getGlobalAspect(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val fallback = SettingsPrefs.getString(context, SettingsPrefs.K_VIDEO_DEFAULT_ASPECT, "fit")
        return normalizeAspect(sp.getString(K_GLOBAL_ASPECT, fallback))
    }

    fun setGlobalAspect(context: Context, mode: String) {
        val safe = normalizeAspect(mode)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(K_GLOBAL_ASPECT, safe).apply()
    }

    fun getGlobalSpeed(context: Context): Float {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getFloat(K_GLOBAL_SPEED, 1.0f).coerceIn(0.25f, 3.0f)
    }

    fun setGlobalSpeed(context: Context, rate: Float) {
        val safe = rate.coerceIn(0.25f, 3.0f)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putFloat(K_GLOBAL_SPEED, safe).apply()
    }

    fun resolveAspect(context: Context, rawUrlOrHost: String, isPrivate: Boolean): String {
        val host = normalizeHost(rawUrlOrHost)
        if (host.isNotBlank()) {
            if (isPrivate) {
                synchronized(lock) { privateAspects[host] }?.let { return normalizeAspect(it) }
            } else {
                readStringMap(context, K_SITE_ASPECT_JSON)[host]?.let { return normalizeAspect(it) }
            }
        }
        return getGlobalAspect(context)
    }

    fun resolveSpeed(context: Context, rawUrlOrHost: String, isPrivate: Boolean): Float {
        val host = normalizeHost(rawUrlOrHost)
        if (host.isNotBlank()) {
            if (isPrivate) {
                synchronized(lock) { privateSpeeds[host] }?.let { return it }
            } else {
                readStringMap(context, K_SITE_SPEED_JSON)[host]?.toFloatOrNull()?.let { return it.coerceIn(0.25f, 3.0f) }
            }
        }
        return getGlobalSpeed(context)
    }

    fun setSiteAspect(context: Context, rawUrlOrHost: String, mode: String, isPrivate: Boolean) {
        val host = normalizeHost(rawUrlOrHost)
        val safe = normalizeAspect(mode)
        if (host.isBlank()) {
            if (!isPrivate) setGlobalAspect(context, safe)
            return
        }
        if (isPrivate) {
            synchronized(lock) { privateAspects[host] = safe }
            return
        }
        writeStringMapEntry(context, K_SITE_ASPECT_JSON, host, safe)
    }

    fun setSiteSpeed(context: Context, rawUrlOrHost: String, rate: Float, isPrivate: Boolean) {
        val host = normalizeHost(rawUrlOrHost)
        val safe = rate.coerceIn(0.25f, 3.0f)
        if (host.isBlank()) {
            if (!isPrivate) setGlobalSpeed(context, safe)
            return
        }
        if (isPrivate) {
            synchronized(lock) { privateSpeeds[host] = safe }
            return
        }
        writeStringMapEntry(context, K_SITE_SPEED_JSON, host, safe.toString())
    }

    fun clearPrivateMemory() {
        synchronized(lock) {
            privateAspects.clear()
            privateSpeeds.clear()
        }
    }

    private fun readStringMap(context: Context, key: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(key, null).orEmpty()
        if (raw.isBlank()) return out
        runCatching {
            val obj = org.json.JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "").trim()
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
        }
        return out
    }

    private fun writeStringMapEntry(context: Context, key: String, host: String, value: String) {
        synchronized(lock) {
            val map = readStringMap(context, key)
            map.remove(host)
            map[host] = value
            while (map.size > MAX_HOSTS) {
                val oldest = map.keys.firstOrNull() ?: break
                map.remove(oldest)
            }
            val obj = org.json.JSONObject()
            map.forEach { (k, v) -> obj.put(k, v) }
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(key, obj.toString()).apply()
        }
    }
}
