package app.harvester.companion.core.downloads

import android.util.Base64
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import java.io.ByteArrayOutputStream
import java.util.Locale

// --- Section: SafeDocumentParsers ---

/**
 * Pure Kotlin parsers for Markdown and MHTML/MHT files used by [UhLocalFileViewerActivity].
 * Extracts readable structured blocks and decoded text safely without running HTML or JS.
 */
internal object UhLocalDocumentParser {

    enum class MdKind { H1, H2, H3, CODE, QUOTE, LIST_ITEM, HR, PARAGRAPH }

    data class MdBlock(val kind: MdKind, val text: String, val prefix: String = "")

    private val HEADING_RE = Regex("^(#{1,6})\\s+(.*)$")
    private val ORDERED_RE = Regex("^(\\d+\\.)\\s+(.*)$")
    private val SCRIPT_STYLE_RE = Regex("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>")
    private val BLOCK_BREAK_RE = Regex("(?i)</?(p|div|br|li|tr|h[1-6]|section|article|header|footer|blockquote|pre)[^>]*>")
    private val TAG_RE = Regex("<[^>]+>")
    private val MULTI_NL_RE = Regex("\n{3,}")

    fun parseMarkdownBlocks(raw: String): List<MdBlock> {
        val out = ArrayList<MdBlock>()
        val lines = raw.split('\n')
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            if (trimmed.startsWith("```")) {
                val codeLines = ArrayList<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeLines.add(lines[i])
                    i++
                }
                if (i < lines.size) i++
                out.add(MdBlock(MdKind.CODE, codeLines.joinToString("\n")))
                continue
            }
            if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
                out.add(MdBlock(MdKind.HR, ""))
                i++
                continue
            }
            val heading = HEADING_RE.find(trimmed)
            if (heading != null) {
                val level = heading.groupValues[1].length
                val kind = when (level) {
                    1 -> MdKind.H1
                    2 -> MdKind.H2
                    else -> MdKind.H3
                }
                out.add(MdBlock(kind, heading.groupValues[2].trim()))
                i++
                continue
            }
            if (trimmed.startsWith(">")) {
                out.add(MdBlock(MdKind.QUOTE, trimmed.removePrefix(">").trim()))
                i++
                continue
            }
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ")) {
                out.add(MdBlock(MdKind.LIST_ITEM, trimmed.substring(2).trim(), "•"))
                i++
                continue
            }
            val ordered = ORDERED_RE.find(trimmed)
            if (ordered != null) {
                out.add(MdBlock(MdKind.LIST_ITEM, ordered.groupValues[2].trim(), ordered.groupValues[1]))
                i++
                continue
            }
            val paraLines = ArrayList<String>()
            while (i < lines.size) {
                val cur = lines[i].trim()
                if (cur.isEmpty() || cur.startsWith("```") || cur.startsWith("#") || cur.startsWith(">") ||
                    cur.startsWith("- ") || cur.startsWith("* ") || ORDERED_RE.matches(cur)
                ) break
                paraLines.add(cur)
                i++
            }
            if (paraLines.isNotEmpty()) {
                out.add(MdBlock(MdKind.PARAGRAPH, paraLines.joinToString(" ")))
            }
        }
        return out
    }

    fun formatInlineMarkdown(text: String): AnnotatedString = buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end > i + 2) {
                        pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                        append(text.substring(i + 2, end))
                        pop()
                        i = end + 2
                    } else { append(text[i]); i++ }
                }
                text[i] == '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        pushStyle(SpanStyle(fontFamily = FontFamily.Monospace))
                        append(text.substring(i + 1, end))
                        pop()
                        i = end + 1
                    } else { append(text[i]); i++ }
                }
                text[i] == '*' -> {
                    val end = text.indexOf('*', i + 1)
                    if (end > i + 1) {
                        pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                        append(text.substring(i + 1, end))
                        pop()
                        i = end + 1
                    } else { append(text[i]); i++ }
                }
                text[i] == '[' -> {
                    val closeBracket = text.indexOf("](", i + 1)
                    val closeParen = if (closeBracket > 0) text.indexOf(')', closeBracket + 2) else -1
                    if (closeBracket > i + 1 && closeParen > closeBracket + 2) {
                        pushStyle(SpanStyle(textDecoration = TextDecoration.Underline))
                        append(text.substring(i + 1, closeBracket))
                        pop()
                        i = closeParen + 1
                    } else { append(text[i]); i++ }
                }
                else -> { append(text[i]); i++ }
            }
        }
    }

    fun extractMhtmlText(raw: String): String {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val boundaryMatch = Regex("(?i)boundary=\"?([^\";\\n]+)\"?").find(normalized)
        val decodedHtmlOrText = if (boundaryMatch != null) {
            val sep = "--" + boundaryMatch.groupValues[1].trim()
            val parts = normalized.split(sep)
            val htmlPart = parts.firstOrNull { it.contains("content-type: text/html", ignoreCase = true) }
            val textPart = parts.firstOrNull { it.contains("content-type: text/plain", ignoreCase = true) }
            decodeMimePart(htmlPart ?: textPart ?: normalized)
        } else {
            normalized
        }
        return decodedHtmlOrText
            .replace(SCRIPT_STYLE_RE, "")
            .replace(BLOCK_BREAK_RE, "\n")
            .replace(TAG_RE, "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .lines()
            .joinToString("\n") { it.trim() }
            .replace(MULTI_NL_RE, "\n\n")
            .trim()
    }

    private fun decodeMimePart(part: String): String {
        val splitIdx = part.indexOf("\n\n")
        if (splitIdx < 0) return part
        val headers = part.substring(0, splitIdx).lowercase(Locale.ROOT)
        val body = part.substring(splitIdx + 2)
        return when {
            headers.contains("content-transfer-encoding: base64") ->
                runCatching { String(Base64.decode(body.replace("\n", ""), Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault(body)
            headers.contains("content-transfer-encoding: quoted-printable") ->
                decodeQuotedPrintable(body)
            else -> body
        }
    }

    private fun decodeQuotedPrintable(input: String): String {
        val cleaned = input.replace("=\n", "")
        val out = ByteArrayOutputStream(cleaned.length)
        var i = 0
        while (i < cleaned.length) {
            if (cleaned[i] == '=' && i + 2 < cleaned.length) {
                val hex = cleaned.substring(i + 1, i + 3)
                val b = hex.toIntOrNull(16)
                if (b != null) {
                    out.write(b)
                    i += 3
                    continue
                }
            }
            out.write(cleaned[i].code)
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
