package app.harvester.companion.core.downloads

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// --- Section: ViewerActivity ---

/**
 * Safe, theme-adaptive in-app file viewer for local Markdown, MHTML/MHT archives,
 * plain text, code, config, CSV/TSV, logs, and subtitle files (.srt, .vtt, .ass).
 * Renders without executing any embedded JavaScript or raw HTML.
 */
class UhLocalFileViewerActivity : AppCompatActivity() {

    private enum class DocMode { PLAIN, MARKDOWN, MHTML }

    private data class LoadedFile(
        val displayName: String,
        val content: String,
        val mode: DocMode,
        val truncated: Boolean,
        val mimeType: String,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )

        val fileUri = intent?.data
        if (fileUri == null) {
            Toast.makeText(this, "Cannot open this file", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val explicitTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().trim()
        val rawMime = intent.type.orEmpty().trim()

        setContent {
            UHTheme {
                val context = LocalContext.current
                var loaded by remember { mutableStateOf<LoadedFile?>(null) }
                var errorText by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(fileUri, explicitTitle, rawMime) {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { loadLocalDocument(context, fileUri, explicitTitle, rawMime) }
                    }
                    result.onSuccess { loaded = it }
                        .onFailure { errorText = it.localizedMessage ?: "Unable to read this file" }
                }

                LocalFileViewerScreen(
                    loaded = loaded,
                    errorText = errorText,
                    onBack = { finish() },
                    onCopyAll = { text ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(loaded?.displayName ?: "Document", text))
                        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                    },
                    onShare = {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = loaded?.mimeType?.ifBlank { "text/plain" } ?: "text/plain"
                            putExtra(Intent.EXTRA_STREAM, fileUri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { context.startActivity(Intent.createChooser(share, loaded?.displayName ?: "Share file")) }
                            .onFailure { Toast.makeText(context, "Cannot share this file", Toast.LENGTH_SHORT).show() }
                    },
                    onOpenExternal = {
                        val external = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(fileUri, rawMime.ifBlank { loaded?.mimeType ?: "text/plain" })
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { context.startActivity(Intent.createChooser(external, "Open with")) }
                            .onFailure { Toast.makeText(context, "No compatible app found", Toast.LENGTH_SHORT).show() }
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_TITLE = "extra_title"
        private const val MAX_PREVIEW_BYTES = 4 * 1024 * 1024 // 4 MB safety bound

        fun createIntent(context: Context, uri: Uri, title: String, mimeType: String): Intent =
            Intent(context, UhLocalFileViewerActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(uri, mimeType.ifBlank { "text/plain" })
                if (title.isNotBlank()) putExtra(EXTRA_TITLE, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        private fun loadLocalDocument(
            context: Context,
            uri: Uri,
            explicitTitle: String,
            rawMime: String,
        ): LoadedFile {
            val queriedName = if (explicitTitle.isBlank() && uri.scheme.equals("content", ignoreCase = true)) {
                runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0)?.trim() else null }
                }.getOrNull()
            } else null

            val displayName = explicitTitle
                .ifBlank { queriedName.orEmpty() }
                .ifBlank { uri.lastPathSegment?.substringAfterLast('/').orEmpty() }
                .ifBlank { "Document" }

            val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mimeLower = rawMime.lowercase(Locale.ROOT)
            val mode = when {
                ext in setOf("md", "markdown", "mdx") || mimeLower.contains("markdown") -> DocMode.MARKDOWN
                ext in setOf("mhtml", "mht") || mimeLower == "multipart/related" || mimeLower == "message/rfc822" -> DocMode.MHTML
                else -> DocMode.PLAIN
            }

            var truncated = false
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    val remaining = MAX_PREVIEW_BYTES - total
                    if (read > remaining) {
                        out.write(buf, 0, remaining)
                        truncated = true
                        break
                    }
                    out.write(buf, 0, read)
                    total += read
                }
                out.toByteArray()
            } ?: error("Unable to open file stream")

            val rawText = decodeUtf8OrLatin1(rawBytes)
            val body = if (mode == DocMode.MHTML) {
                UhLocalDocumentParser.extractMhtmlText(rawText)
            } else {
                rawText.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
            }
            return LoadedFile(
                displayName = displayName,
                content = body,
                mode = mode,
                truncated = truncated,
                mimeType = rawMime.ifBlank { "text/plain" },
            )
        }

        private fun decodeUtf8OrLatin1(bytes: ByteArray): String {
            if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charset.forName("UTF-16LE"))
            }
            if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charset.forName("UTF-16BE"))
            }
            return String(bytes, Charsets.UTF_8)
        }
    }

    // --- Section: ViewerScreen ---

    @Composable
    private fun LocalFileViewerScreen(
        loaded: LoadedFile?,
        errorText: String?,
        onBack: () -> Unit,
        onCopyAll: (String) -> Unit,
        onShare: () -> Unit,
        onOpenExternal: () -> Unit,
    ) {
        var searchOpen by remember { mutableStateOf(false) }
        var searchQuery by remember { mutableStateOf("") }
        var wrapLines by remember { mutableStateOf(true) }
        var showRawMarkdown by remember { mutableStateOf(false) }
        val lines = remember(loaded?.content) { loaded?.content?.split('\n').orEmpty() }
        val matchCount = remember(lines, searchQuery) {
            if (searchQuery.isBlank()) 0
            else lines.count { it.contains(searchQuery, ignoreCase = true) }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_BACK_24), contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground)
                }
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = loaded?.displayName ?: "Opening file…",
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (loaded != null) {
                        val kind = when (loaded.mode) {
                            DocMode.MARKDOWN -> if (showRawMarkdown) "Markdown source" else "Markdown reader"
                            DocMode.MHTML -> "Saved web page"
                            DocMode.PLAIN -> "${lines.size} lines"
                        }
                        Text(kind, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    }
                }
                if (loaded?.mode == DocMode.MARKDOWN) {
                    Surface(
                        onClick = { showRawMarkdown = !showRawMarkdown },
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = if (showRawMarkdown) "Read" else "Raw",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                } else if (loaded != null) {
                    Surface(
                        onClick = { wrapLines = !wrapLines },
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = if (wrapLines) "Wrap" else "Scroll",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        uhIconPainter(if (searchOpen) UhIconId.UH_IC_CLOSE_24 else UhIconId.UH_IC_SEARCH_24),
                        contentDescription = "Search",
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    enabled = loaded != null,
                    onClick = { loaded?.let { onCopyAll(it.content) } },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(uhIconPainter(UhIconId.UH_IC_COPY_24), contentDescription = "Copy all", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(19.dp))
                }
                IconButton(enabled = loaded != null, onClick = onShare, modifier = Modifier.size(40.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_SHARE_24), contentDescription = "Share", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(19.dp))
                }
                IconButton(onClick = onOpenExternal, modifier = Modifier.size(40.dp)) {
                    Icon(uhIconPainter(UhIconId.UH_IC_OPEN_IN_APP_24), contentDescription = "Open with", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(19.dp))
                }
            }

            if (searchOpen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Find in file…",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        },
                    )
                    if (searchQuery.isNotBlank()) {
                        Text(
                            text = "$matchCount lines",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }

            if (loaded?.truncated == true) {
                Text(
                    text = "Showing the first 4 MB of this large file.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            when {
                errorText != null -> {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(errorText, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                    }
                }
                loaded == null -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(32.dp))
                    }
                }
                loaded.mode == DocMode.MARKDOWN && !showRawMarkdown -> {
                    val blocks = remember(loaded.content) { UhLocalDocumentParser.parseMarkdownBlocks(loaded.content) }
                    val visibleBlocks = remember(blocks, searchQuery) {
                        if (searchQuery.isBlank()) blocks
                        else blocks.filter { it.text.contains(searchQuery, ignoreCase = true) }
                    }
                    SelectionContainer {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(visibleBlocks) { _, block ->
                                MarkdownBlockRow(block)
                            }
                            item { Spacer(Modifier.height(24.dp)) }
                        }
                    }
                }
                else -> {
                    val hScroll = rememberScrollState()
                    val codeModifier = if (wrapLines) {
                        Modifier.fillMaxSize()
                    } else {
                        Modifier.fillMaxSize().horizontalScroll(hScroll)
                    }
                    val visibleLines = remember(lines, searchQuery) {
                        if (searchQuery.isBlank()) lines.mapIndexed { idx, s -> (idx + 1) to s }
                        else lines.mapIndexedNotNull { idx, s ->
                            if (s.contains(searchQuery, ignoreCase = true)) (idx + 1) to s else null
                        }
                    }
                    SelectionContainer {
                        LazyColumn(
                            modifier = codeModifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(visibleLines) { _, (lineNo, lineText) ->
                                Row(verticalAlignment = Alignment.Top) {
                                    Text(
                                        text = lineNo.toString().padStart(4, ' '),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.padding(end = 10.dp),
                                    )
                                    Text(
                                        text = lineText.ifEmpty { " " },
                                        color = MaterialTheme.colorScheme.onBackground,
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                        fontFamily = if (loaded.mode == DocMode.MHTML) FontFamily.Default else FontFamily.Monospace,
                                        softWrap = wrapLines,
                                    )
                                }
                            }
                            item { Spacer(Modifier.height(24.dp)) }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MarkdownBlockRow(block: UhLocalDocumentParser.MdBlock) {
        val textColor = MaterialTheme.colorScheme.onBackground
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        when (block.kind) {
            UhLocalDocumentParser.MdKind.H1 -> Text(block.text, color = textColor, fontSize = 23.sp, fontWeight = FontWeight.Bold, lineHeight = 29.sp)
            UhLocalDocumentParser.MdKind.H2 -> Text(block.text, color = textColor, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, lineHeight = 25.sp)
            UhLocalDocumentParser.MdKind.H3 -> Text(block.text, color = textColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp)
            UhLocalDocumentParser.MdKind.HR -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
            UhLocalDocumentParser.MdKind.CODE -> Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = block.text,
                    color = textColor,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
                )
            }
            UhLocalDocumentParser.MdKind.QUOTE -> Row(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(20.dp)
                        .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = UhLocalDocumentParser.formatInlineMarkdown(block.text),
                    color = muted,
                    fontSize = 14.5.sp,
                    lineHeight = 21.sp,
                    fontStyle = FontStyle.Italic,
                )
            }
            UhLocalDocumentParser.MdKind.LIST_ITEM -> Row(modifier = Modifier.fillMaxWidth()) {
                Text(block.prefix.ifBlank { "•" }, color = muted, fontSize = 14.5.sp, modifier = Modifier.padding(end = 8.dp))
                Text(
                    text = UhLocalDocumentParser.formatInlineMarkdown(block.text),
                    color = textColor,
                    fontSize = 14.5.sp,
                    lineHeight = 21.sp,
                )
            }
            UhLocalDocumentParser.MdKind.PARAGRAPH -> Text(
                text = UhLocalDocumentParser.formatInlineMarkdown(block.text),
                color = textColor,
                fontSize = 14.5.sp,
                lineHeight = 22.sp,
            )
        }
    }
}
