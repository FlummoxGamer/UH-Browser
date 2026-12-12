package app.harvester.companion.capture

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// --- Section: HooksAndScriptsTab ---

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CaptureHooksTab(
    state: CaptureSessionState,
    onOpenUnpacker: (String, String) -> Unit,
    onOpenSourceMap: (CapturedSourceMap) -> Unit,
) {
    val context = LocalContext.current
    var subFilter by remember { mutableStateOf("All") }
    val scriptEntries = remember(state.networkEntries) {
        state.networkEntries.filter { "Script" in it.tags && it.bodyBlobId != null }
    }
    val hooks = remember(state.hookEvents, subFilter) {
        when (subFilter) {
            "All" -> state.hookEvents
            "postMessage" -> state.hookEvents.filter { it.category == "postmessage" }
            "JSON.parse" -> state.hookEvents.filter { it.category == "json_parse" }
            "Crypto" -> state.hookEvents.filter { it.category == "crypto" }
            "WASM" -> state.hookEvents.filter { it.category.startsWith("wasm") }
            "WebSocket" -> state.hookEvents.filter { it.category == "websocket" }
            "Decode" -> state.hookEvents.filter { it.category in setOf("atob", "textdecoder", "eval_unpack", "blob_download") }
            else -> emptyList()
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "Scripts", "postMessage", "JSON.parse", "Crypto", "WASM", "WebSocket", "Decode").forEach { f ->
                FilterChipBox(label = f, selected = subFilter == f, onClick = { subFilter = f })
            }
        }
        Spacer(modifier = Modifier.height(8.dp))

        if (scriptEntries.isEmpty() && hooks.isEmpty()) {
            EmptyTabNotice("No scripts or runtime postMessage / JSON.parse / Crypto / WASM hooks recorded yet.")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 20.dp),
            ) {
                if (subFilter == "All" || subFilter == "Scripts") {
                    items(scriptEntries, key = { "js_${it.id}" }) { e ->
                        val unpacked = state.deobfuscatedByBlob[e.bodyBlobId]
                        val sourceMap = state.sourceMapsByUrl[e.url]
                        StudioCard {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    StatusPill(if (unpacked != null) "UNPACKED" else "JS", Color(0xFFA78BFA))
                                    if (sourceMap != null) StatusPill(".MAP", Color(0xFF4ADE80))
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (sourceMap != null) {
                                        OutlinedButton(shape = RoundedCornerShape(8.dp), onClick = { onOpenSourceMap(sourceMap) }) {
                                            Text("View .map", fontSize = 11.sp)
                                        }
                                    }
                                    Button(
                                        shape = RoundedCornerShape(8.dp),
                                        onClick = {
                                            e.bodyBlobId?.let { id ->
                                                onOpenUnpacker(id, e.url.substringAfterLast('/').substringBefore('?'))
                                            }
                                        },
                                    ) { Text("Unpack", fontSize = 11.sp) }
                                }
                            }
                            Text(e.url, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${formatByteCount(e.bodySizeBytes)} · ${e.host}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (subFilter != "Scripts") {
                    items(hooks, key = { it.id }) { h ->
                        val pillColor = when (h.category) {
                            "postmessage" -> Color(0xFF4ADE80)
                            "json_parse" -> Color(0xFFF59E0B)
                            "crypto" -> Color(0xFFFB7185)
                            else -> Color(0xFF38BDF8)
                        }
                        StudioCard(modifier = Modifier.clickable {
                            if (h.category == "eval_unpack" && h.blobId != null) {
                                onOpenUnpacker(h.blobId, "Dynamic eval()")
                            } else {
                                copyToClipboard(context, h.summary, h.preview)
                            }
                        }) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(h.category.uppercase(), pillColor)
                                Text(h.summary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            h.metadata["stack"]?.takeIf { it.isNotBlank() }?.let { st ->
                                Text("Stack: $st", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (h.preview.isNotBlank()) {
                                Text(h.preview, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

// --- Section: DomAndStorageTab ---

@Composable
internal fun CaptureDomAndStorageTab(state: CaptureSessionState) {
    val context = LocalContext.current
    if (state.domSnapshots.isEmpty() && state.cookiesByHost.isEmpty() && state.pickedSelectors.isEmpty()) {
        EmptyTabNotice("Tap Snapshot or Pick Element while viewing a page to inspect DOM selectors, forms, data-* attributes, file-hosters, cookies, IndexedDB, and CacheStorage.")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 20.dp),
    ) {
        if (state.pickedSelectors.isNotEmpty()) {
            item { Text("Picked CSS Selectors (${state.pickedSelectors.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            items(state.pickedSelectors, key = { it.id }) { sel ->
                StudioCard {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusPill(sel.role.uppercase(), Color(0xFFFB7185))
                            StatusPill("${sel.matchCount} match", Color(0xFF38BDF8))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(shape = RoundedCornerShape(8.dp), onClick = { copyToClipboard(context, "CSS Selector", sel.cssSelector) }) { Text("Copy", fontSize = 11.sp) }
                            OutlinedButton(
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                onClick = { CaptureStudioEngine.removePickedSelector(sel.id) },
                            ) { Text("Remove", fontSize = 11.sp) }
                        }
                    }
                    Text(sel.cssSelector, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface)
                    if (sel.sampleText.isNotBlank() || sel.sampleAttr.isNotBlank()) {
                        Text(listOf(sel.sampleText, sel.sampleAttr).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (state.cookiesByHost.isNotEmpty()) {
            item { Text("Cookies & Challenge Tokens", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            state.cookiesByHost.forEach { (host, cookies) ->
                item(key = "ck_$host") {
                    StudioCard {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("$host (${cookies.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                            OutlinedButton(
                                shape = RoundedCornerShape(8.dp),
                                onClick = { copyToClipboard(context, "Cookie header", cookies.joinToString("; ") { "${it.name}=${it.value}" }) },
                            ) { Text("Copy Header", fontSize = 11.sp) }
                        }
                        cookies.take(12).forEach { c ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (c.isAuthOrChallenge) StatusPill("AUTH", Color(0xFFF59E0B))
                                if (c.httpOnly) StatusPill("HttpOnly", Color(0xFF38BDF8))
                                Text("${c.name}=${c.value.take(36)}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        if (state.domSnapshots.isNotEmpty()) {
            item { Text("DOM, Forms, Hosters & Storage (${state.domSnapshots.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            items(state.domSnapshots, key = { it.id }) { snap ->
                StudioCard {
                    Text(snap.title.ifBlank { snap.origin }, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                    Text(snap.url, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (snap.playersDetected.isNotEmpty()) Text("Players: ${snap.playersDetected.joinToString(", ")}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    if (snap.iframeUrls.isNotEmpty()) Text("Iframes (${snap.iframeUrls.size}): ${snap.iframeUrls.take(3).joinToString(" · ")}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                    if (snap.classifiedDownloads.isNotEmpty()) {
                        Text("Downloads / Hosters / Magnets (${snap.classifiedDownloads.size}):", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF4ADE80))
                        snap.classifiedDownloads.take(6).forEach { dl ->
                            Row(modifier = Modifier.clickable { copyToClipboard(context, dl.category, dl.href) }, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(dl.category.uppercase(), Color(0xFF4ADE80))
                                Text(dl.text.ifBlank { dl.href }, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (snap.forms.isNotEmpty()) {
                        Text("Forms (${snap.forms.size}): " + snap.forms.take(3).joinToString(" | ") { "${it.method} ${it.action.take(38)} (${it.hiddenInputs.size} hidden)" }, fontSize = 11.sp, color = Color(0xFFF59E0B))
                    }
                    if (snap.countdownHints.isNotEmpty()) {
                        Text("Countdown Gate: ${snap.countdownHints.first()}", fontSize = 11.sp, color = Color(0xFFFB7185))
                    }
                    if (snap.dataAttributes.isNotEmpty()) {
                        Text("data-* Server/Episode Attrs: ${snap.dataAttributes.size} elements captured", fontSize = 11.sp, color = Color(0xFF38BDF8))
                    }
                    val storageParts = buildList {
                        if (snap.localStorage.isNotEmpty()) add("${snap.localStorage.size} local")
                        if (snap.sessionStorage.isNotEmpty()) add("${snap.sessionStorage.size} session")
                        if (snap.indexedDb.isNotEmpty()) add("${snap.indexedDb.size} IndexedDB")
                        if (snap.cacheStorage.isNotEmpty()) add("${snap.cacheStorage.size} CacheStorage")
                    }
                    if (storageParts.isNotEmpty()) {
                        Text("Storage: ${storageParts.joinToString(" · ")}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

// --- Section: ReplayLabTab ---

@Composable
internal fun CaptureReplayLabTab(
    state: CaptureSessionState,
    onOpenExport: () -> Unit,
    onOpenCustomReplay: (CustomReplayRequest) -> Unit,
) {
    val context = LocalContext.current
    val candidates = remember(state.networkEntries) {
        state.networkEntries.filter { "API" in it.tags || "HLS" in it.tags || "DASH" in it.tags || "JSON" in it.tags || "Download" in it.tags }.take(15)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 20.dp),
    ) {
        item {
            StudioCard {
                Text("OkHttp Replay & Request Builder", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                Text("Tests captured endpoints with native OkHttp, isolates minimum required headers, or edits & replays custom requests live.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onOpenCustomReplay(CustomReplayRequest()) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("Custom Request") }
                    OutlinedButton(
                        onClick = onOpenExport,
                        enabled = state.totalCapturedCount > 0,
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("Export") }
                }
            }
        }

        if (state.replayResults.isNotEmpty()) {
            item { Text("Completed Diagnostics", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            items(state.replayResults.values.toList(), key = { "rep_${it.entryId}" }) { diag ->
                ReplayDiagnosticCard(diag, context)
            }
        }

        if (candidates.isNotEmpty()) {
            item { Text("Quick Test Candidates", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            items(candidates, key = { "cand_${it.id}" }) { e ->
                StudioCard {
                    Text("${e.method} ${e.statusCode} · ${e.url}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            shape = RoundedCornerShape(8.dp),
                            onClick = { CaptureStudioEngine.runReplayComparison(e.id, detectMinimalHeaders = false) },
                        ) { Text("Compare", fontSize = 11.sp) }
                        OutlinedButton(
                            shape = RoundedCornerShape(8.dp),
                            onClick = { CaptureStudioEngine.runReplayComparison(e.id, detectMinimalHeaders = true) },
                        ) { Text("Min Headers", fontSize = 11.sp) }
                        OutlinedButton(
                            shape = RoundedCornerShape(8.dp),
                            onClick = { onOpenCustomReplay(customRequestFromEntry(e)) },
                        ) { Text("Edit", fontSize = 11.sp) }
                    }
                }
            }
        }
    }
}
