package app.harvester.companion.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import app.harvester.companion.GeckoWebExtensionBridge
import app.harvester.companion.SettingsPrefs
import kotlin.math.roundToInt

// --- Section: WebSubtitleStyleModal ---

/**
 * Monochrome web subtitle customization sheet (off by default).
 * Allows optional global web subtitle styling across sites with one-tap per-site bypass.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UhWebSubtitleStyleSheet(
    pageUrl: String,
    isPrivate: Boolean = false,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val media by UhMediaController.state.collectAsState()
    val host = remember(pageUrl) { UhWebVideoPrefs.normalizeHost(pageUrl) }
    val activeSubTrack = media.subtitles.firstOrNull { it.active }

    var overrideEnabled by remember {
        mutableStateOf(SettingsPrefs.getBool(context, SettingsPrefs.K_WEB_SUB_OVERRIDE_ENABLED, false))
    }
    var fontScale by remember {
        mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, 100).coerceIn(70, 200))
    }
    var textColor by remember {
        mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, "white"))
    }
    var bgStyle by remember {
        mutableStateOf(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, "pill"))
    }
    var bottomOffset by remember {
        mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_WEB_SUB_BOTTOM_OFFSET, 8).coerceIn(0, 35))
    }
    var delayMs by remember {
        mutableIntStateOf(SettingsPrefs.getInt(context, SettingsPrefs.K_WEB_SUB_DELAY_MS, 0).coerceIn(-5000, 5000))
    }
    var bypassHosts by remember {
        mutableStateOf(parseWebSubBypassHosts(SettingsPrefs.getString(context, SettingsPrefs.K_WEB_SUB_BYPASS_HOSTS, "")))
    }

    val isBypassedHere = host.isNotBlank() && host in bypassHosts
    val sliderColors = SliderDefaults.colors(
        thumbColor = Color.White,
        activeTrackColor = Color.White,
        inactiveTrackColor = Color.White.copy(alpha = 0.24f),
    )
    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = Color.Black,
        checkedTrackColor = Color.White,
        uncheckedThumbColor = Color.White.copy(alpha = 0.85f),
        uncheckedTrackColor = Color.White.copy(alpha = 0.16f),
    )

    PlayerPickerModal(title = "Subtitles", onDismiss = onDismiss) {
        Text("CAPTION TRACKS", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MonochromeActionChip(label = "Off", active = media.subtitles.isNotEmpty() && activeSubTrack == null) {
                UhMediaController.selectSubtitleTrack(-1)
            }
            if (media.subtitles.isEmpty()) {
                MonochromeActionChip(label = "Toggle CC", active = false) {
                    UhMediaController.selectSubtitleTrack(0)
                }
            } else {
                media.subtitles.forEach { track ->
                    val label = track.label.ifBlank { track.language.uppercase().ifBlank { "Track ${track.index + 1}" } }
                    MonochromeActionChip(label = label, active = track.active) {
                        UhMediaController.selectSubtitleTrack(track.index)
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "Override website subtitle style",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Off by default — uses each site's built-in style until enabled",
                    color = Color.White.copy(alpha = 0.62f),
                    fontSize = 11.sp,
                )
            }
            Switch(
                checked = overrideEnabled,
                onCheckedChange = { enabled ->
                    overrideEnabled = enabled
                    SettingsPrefs.setBool(context, SettingsPrefs.K_WEB_SUB_OVERRIDE_ENABLED, enabled)
                    GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                },
                colors = switchColors,
            )
        }

        if (!isPrivate && host.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = "Use original style on $host",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Keep custom style active everywhere else",
                        color = Color.White.copy(alpha = 0.56f),
                        fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = isBypassedHere,
                    enabled = overrideEnabled,
                    onCheckedChange = { bypass ->
                        val updated = if (bypass) bypassHosts + host else bypassHosts - host
                        bypassHosts = updated
                        SettingsPrefs.setString(
                            context,
                            SettingsPrefs.K_WEB_SUB_BYPASS_HOSTS,
                            updated.sorted().joinToString(","),
                        )
                        GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                    },
                    colors = switchColors,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        // Compact preview stage reflecting live size, text color, background, and bottom height
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(82.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF28303B), Color(0xFF101318)))),
        ) {
            SubtitleOverlayText(
                text = if (!overrideEnabled || isBypassedHere) {
                    "Site original subtitle style"
                } else {
                    "Custom web subtitle preview"
                },
                config = PlayerSubtitleConfig(
                    fontScalePercent = if (!overrideEnabled || isBypassedHere) 100 else fontScale,
                    bgStyle = if (!overrideEnabled || isBypassedHere) "pill" else bgStyle,
                    textColor = if (!overrideEnabled || isBypassedHere) "white" else textColor,
                    bottomOffsetPercent = if (!overrideEnabled || isBypassedHere) 8 else bottomOffset,
                ),
                inPip = false,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 10.dp, vertical = (6 + (bottomOffset * 0.45f).roundToInt()).dp),
            )
        }

        Spacer(Modifier.height(14.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("FONT SIZE", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("$fontScale%", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = fontScale.toFloat(),
            enabled = overrideEnabled && !isBypassedHere,
            onValueChange = { raw ->
                val snapped = (raw.roundToInt() / 5 * 5).coerceIn(70, 200)
                fontScale = snapped
                SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, snapped)
                GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
            },
            valueRange = 70f..200f,
            colors = sliderColors,
        )

        Spacer(Modifier.height(6.dp))
        Text("TEXT COLOR", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("white" to "White", "yellow" to "Yellow", "cyan" to "Cyan", "green" to "Green").forEach { (id, lbl) ->
                MonochromeActionChip(label = lbl, active = textColor == id) {
                    textColor = id
                    SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, id)
                    GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("BACKGROUND STYLE", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("none" to "None", "shadow" to "Shadow", "pill" to "Soft Pill", "solid" to "Solid Bar").forEach { (id, lbl) ->
                MonochromeActionChip(label = lbl, active = bgStyle == id) {
                    bgStyle = id
                    SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, id)
                    GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("BOTTOM POSITION", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text("$bottomOffset%", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = bottomOffset.toFloat(),
            enabled = overrideEnabled && !isBypassedHere,
            onValueChange = { raw ->
                val clamped = raw.roundToInt().coerceIn(0, 35)
                bottomOffset = clamped
                SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_BOTTOM_OFFSET, clamped)
                GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
            },
            valueRange = 0f..35f,
            colors = sliderColors,
        )

        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("SUBTITLE DELAY SYNC", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = if (delayMs > 0) "+${delayMs}ms" else "${delayMs}ms",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(-500 to "-500ms", -100 to "-100ms", 0 to "0ms", 100 to "+100ms", 500 to "+500ms").forEach { (delta, lbl) ->
                MonochromeActionChip(label = lbl, active = delta == 0 && delayMs == 0) {
                    val next = if (delta == 0) 0 else (delayMs + delta).coerceIn(-5000, 5000)
                    delayMs = next
                    SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_DELAY_MS, next)
                    UhMediaController.setWebSubtitleDelay(next)
                }
            }
        }
        Slider(
            value = delayMs.toFloat(),
            onValueChange = { raw ->
                val snapped = (raw.roundToInt() / 50 * 50).coerceIn(-5000, 5000)
                delayMs = snapped
                SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_DELAY_MS, snapped)
                UhMediaController.setWebSubtitleDelay(snapped)
            },
            valueRange = -5000f..5000f,
            colors = sliderColors,
        )

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.White.copy(alpha = 0.08f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
            ) {
                MonochromeActionChip(label = "Reset All") {
                    fontScale = 100
                    textColor = "white"
                    bgStyle = "pill"
                    bottomOffset = 8
                    delayMs = 0
                    SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_FONT_SCALE, 100)
                    SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_TEXT_COLOR, "white")
                    SettingsPrefs.setString(context, SettingsPrefs.K_WEB_SUB_BG_STYLE, "pill")
                    SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_BOTTOM_OFFSET, 8)
                    SettingsPrefs.setInt(context, SettingsPrefs.K_WEB_SUB_DELAY_MS, 0)
                    UhMediaController.setWebSubtitleDelay(0)
                    GeckoWebExtensionBridge.pushWebSubtitleStyleConfig(context)
                }
            }
            MonochromeActionChip(label = "Done", active = true, onClick = onDismiss)
        }
    }
}

private fun parseWebSubBypassHosts(raw: String): Set<String> =
    raw.split(',')
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .toSet()
