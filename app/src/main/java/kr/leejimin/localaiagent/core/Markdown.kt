package kr.leejimin.localaiagent.core

/**
 * A small Markdown parser for chat bubbles.
 *
 * Scope is what free models actually emit: ATX headings, bold/italic/strike/inline code, bullet and
 * numbered lists (nested by indentation), quotes, horizontal rules, fenced code, links, autolinks and
 * pipe tables. Anything it does not understand stays literal text, and [parse] never throws — a
 * renderer can always fall back to the raw string.
 *
 * The parser is line based and single pass over the input; inline parsing is bounded by a nesting
 * depth so a pathological string cannot blow up the UI thread while a response streams in.
 */
object MarkdownParser {

    fun parse(source: String): List<MdBlock> = runCatching { parseOrThrow(source) }.getOrElse { emptyList() }

    // ------------------------------------------------------------------ blocks

    private fun parseOrThrow(source: String): List<MdBlock> {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = ArrayList<MdBlock>()
        val paragraph = StringBuilder()
        var i = 0

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks += MdBlock.Paragraph(parseInline(paragraph.toString().trim()))
                paragraph.setLength(0)
            }
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            // Fenced code: keeps the raw body, and an unterminated fence still renders as code
            // so a streaming answer does not flicker between code and prose.
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                flushParagraph()
                val fence = trimmed.take(3)
                val language = trimmed.removePrefix(fence).trim().ifBlank { null }
                val body = StringBuilder()
                var closed = false
                i++
                while (i < lines.size) {
                    val candidate = lines[i]
                    if (candidate.trim().startsWith(fence)) {
                        closed = true
                        break
                    }
                    if (body.isNotEmpty()) body.append('\n')
                    body.append(candidate)
                    i++
                }
                blocks += MdBlock.CodeBlock(language = language, code = body.toString(), closed = closed)
                if (i < lines.size) i++ // skip the closing fence
                continue
            }

            if (trimmed.isEmpty()) {
                flushParagraph()
                i++
                continue
            }

            // Horizontal rule: ---, ***, ___ (three or more, optional spaces).
            if (trimmed.length >= 3 && trimmed.all { it == '-' || it == '*' || it == '_' } &&
                trimmed.toSet().size == 1
            ) {
                flushParagraph()
                blocks += MdBlock.Divider
                i++
                continue
            }

            // ATX heading.
            val headingMatch = HEADING.find(trimmed)
            if (headingMatch != null) {
                flushParagraph()
                val level = headingMatch.groupValues[1].length
                val text = headingMatch.groupValues[2].trim().trimEnd('#').trim()
                blocks += MdBlock.Heading(level, parseInline(text))
                i++
                continue
            }

            // Pipe table: header row followed by a delimiter row.
            if (trimmed.contains('|') && i + 1 < lines.size && isTableDelimiter(lines[i + 1])) {
                flushParagraph()
                val header = splitRow(trimmed)
                val alignments = splitRow(lines[i + 1].trim()).map { alignmentOf(it) }
                val rows = ArrayList<List<List<MdInline>>>()
                i += 2
                while (i < lines.size && lines[i].trim().contains('|') && lines[i].trim().isNotEmpty()) {
                    rows += splitRow(lines[i].trim()).map { parseInline(it) }
                    i++
                }
                blocks += MdBlock.Table(
                    header = header.map { parseInline(it) },
                    rows = rows,
                    alignments = alignments,
                )
                continue
            }

            // Quote: consecutive '>' lines, parsed recursively.
            if (trimmed.startsWith(">")) {
                flushParagraph()
                val inner = StringBuilder()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    if (inner.isNotEmpty()) inner.append('\n')
                    inner.append(lines[i].trim().removePrefix(">").removePrefix(" "))
                    i++
                }
                blocks += MdBlock.Quote(parseOrThrow(inner.toString()))
                continue
            }

            // Lists (bullet / numbered), merged into one block while the kind stays the same.
            val bullet = BULLET.find(line)
            if (bullet != null) {
                flushParagraph()
                val items = ArrayList<MdListItem>()
                while (i < lines.size) {
                    val match = BULLET.find(lines[i]) ?: break
                    val level = indentLevel(match.groupValues[1])
                    items += MdListItem(parseInline(match.groupValues[3].trim()), level)
                    i++
                }
                blocks += MdBlock.BulletList(items)
                continue
            }
            val numbered = NUMBERED.find(line)
            if (numbered != null) {
                flushParagraph()
                val items = ArrayList<MdListItem>()
                var start = numbered.groupValues[2].toIntOrNull() ?: 1
                while (i < lines.size) {
                    val match = NUMBERED.find(lines[i]) ?: break
                    val level = indentLevel(match.groupValues[1])
                    val number = match.groupValues[2].toIntOrNull() ?: 1
                    items += MdListItem(parseInline(match.groupValues[3].trim()), level, number)
                    i++
                }
                blocks += MdBlock.NumberedList(items, start)
                continue
            }

            // Plain paragraph line; soft breaks are preserved as newlines.
            if (paragraph.isNotEmpty()) paragraph.append('\n')
            paragraph.append(trimmed)
            i++
        }
        flushParagraph()
        return blocks
    }

    private fun indentLevel(prefix: String): Int {
        val width = prefix.replace("\t", "    ").length
        return (width / 2).coerceIn(0, 5)
    }

    private fun isTableDelimiter(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.contains('-')) return false
        val cells = splitRow(trimmed)
        if (cells.isEmpty()) return false
        return cells.all { CELL_ALIGN.matches(it) }
    }

    private fun alignmentOf(cell: String): MdAlign {
        val text = cell.trim()
        val left = text.startsWith(":")
        val right = text.endsWith(":")
        return when {
            left && right -> MdAlign.CENTER
            right -> MdAlign.RIGHT
            else -> MdAlign.LEFT
        }
    }

    /** Splits a pipe row, ignoring a leading/trailing pipe and escaped pipes. */
    private fun splitRow(line: String): List<String> {
        var text = line.trim()
        if (text.startsWith("|")) text = text.substring(1)
        if (text.endsWith("|") && !text.endsWith("\\|")) text = text.dropLast(1)
        val cells = ArrayList<String>()
        val cell = StringBuilder()
        var escaped = false
        for (ch in text) {
            when {
                escaped -> {
                    cell.append(ch)
                    escaped = false
                }
                ch == '\\' -> escaped = true
                ch == '|' -> {
                    cells += cell.toString().trim()
                    cell.setLength(0)
                }
                else -> cell.append(ch)
            }
        }
        cells += cell.toString().trim()
        return cells
    }

    // ------------------------------------------------------------------ inline

    fun parseInline(text: String): List<MdInline> = parseInline(text, depth = 0)

    private fun parseInline(text: String, depth: Int): List<MdInline> {
        if (text.isEmpty()) return emptyList()
        if (depth > 6) return listOf(MdInline.Text(text))
        val out = ArrayList<MdInline>()
        val literal = StringBuilder()
        var i = 0

        fun flush() {
            if (literal.isNotEmpty()) {
                out += MdInline.Text(literal.toString())
                literal.setLength(0)
            }
        }

        while (i < text.length) {
            val ch = text[i]

            if (ch == '\\' && i + 1 < text.length) {
                literal.append(text[i + 1])
                i += 2
                continue
            }

            // Inline code wins over every other marker.
            if (ch == '`') {
                val run = countRun(text, i, '`')
                val fence = "`".repeat(run)
                val close = text.indexOf(fence, i + run)
                if (close >= 0) {
                    flush()
                    out += MdInline.Code(text.substring(i + run, close).trim())
                    i = close + run
                    continue
                }
            }

            if (ch == '*' && i + 1 < text.length && text[i + 1] == '*') {
                val close = text.indexOf("**", i + 2)
                if (close > i + 2) {
                    flush()
                    out += MdInline.Bold(parseInline(text.substring(i + 2, close), depth + 1))
                    i = close + 2
                    continue
                }
            }

            if (ch == '~' && i + 1 < text.length && text[i + 1] == '~') {
                val close = text.indexOf("~~", i + 2)
                if (close > i + 2) {
                    flush()
                    out += MdInline.Strike(parseInline(text.substring(i + 2, close), depth + 1))
                    i = close + 2
                    continue
                }
            }

            if (ch == '*' || ch == '_') {
                val close = text.indexOf(ch, i + 1)
                if (close > i + 1 && !text[i + 1].isWhitespace()) {
                    flush()
                    out += MdInline.Italic(parseInline(text.substring(i + 1, close), depth + 1))
                    i = close + 1
                    continue
                }
            }

            if (ch == '[') {
                val link = LINK.find(text, i)
                if (link != null && link.range.first == i) {
                    flush()
                    val label = link.groupValues[1]
                    val url = link.groupValues[2].trim()
                    out += MdInline.Link(parseInline(label, depth + 1), url)
                    i = link.range.last + 1
                    continue
                }
            }

            if (ch == 'h' && (text.startsWith("http://", i) || text.startsWith("https://", i)) &&
                (i == 0 || text[i - 1].isWhitespace() || text[i - 1] == '(')
            ) {
                val end = text.indexOfFirstEnd(i)
                val url = text.substring(i, end).trimEnd('.', ',', ')', '"', '\'')
                if (url.length > "https://".length) {
                    flush()
                    out += MdInline.Link(listOf(MdInline.Text(url)), url)
                    i += url.length
                    continue
                }
            }

            literal.append(ch)
            i++
        }
        flush()
        return out
    }

    private fun countRun(text: String, start: Int, ch: Char): Int {
        var count = 0
        while (start + count < text.length && text[start + count] == ch) count++
        return count
    }

    private fun String.indexOfFirstEnd(start: Int): Int {
        var index = start
        while (index < length && !this[index].isWhitespace()) index++
        return index
    }

    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val BULLET = Regex("^(\\s*)([-*+])\\s+(.*)$")
    private val NUMBERED = Regex("^(\\s*)(\\d{1,3})[.)]\\s+(.*)$")
    private val CELL_ALIGN = Regex("^:?-{1,}:?$")
    private val LINK = Regex("\\[([^\\]]*)]\\(\\s*([^)\\s]+)\\s*\\)")
}

// ---------------------------------------------------------------------- model

sealed class MdBlock {
    data class Heading(val level: Int, val inline: List<MdInline>) : MdBlock()
    data class Paragraph(val inline: List<MdInline>) : MdBlock()
    data class BulletList(val items: List<MdListItem>) : MdBlock()
    data class NumberedList(val items: List<MdListItem>, val start: Int = 1) : MdBlock()
    data class Quote(val blocks: List<MdBlock>) : MdBlock()
    data class CodeBlock(val language: String?, val code: String, val closed: Boolean = true) : MdBlock()
    data object Divider : MdBlock()
    data class Table(
        val header: List<List<MdInline>>,
        val rows: List<List<List<MdInline>>>,
        val alignments: List<MdAlign> = emptyList(),
    ) : MdBlock()
}

data class MdListItem(val inline: List<MdInline>, val level: Int = 0, val number: Int = 0)

enum class MdAlign { LEFT, CENTER, RIGHT }

sealed class MdInline {
    data class Text(val text: String) : MdInline()
    data class Bold(val children: List<MdInline>) : MdInline()
    data class Italic(val children: List<MdInline>) : MdInline()
    data class Strike(val children: List<MdInline>) : MdInline()
    data class Code(val text: String) : MdInline()
    data class Link(val label: List<MdInline>, val url: String) : MdInline()
}

/** Plain-text flattening, used for copy and TTS where styles do not apply. */
fun List<MdInline>.flatten(): String = joinToString("") { inline ->
    when (inline) {
        is MdInline.Text -> inline.text
        is MdInline.Bold -> inline.children.flatten()
        is MdInline.Italic -> inline.children.flatten()
        is MdInline.Strike -> inline.children.flatten()
        is MdInline.Code -> inline.text
        is MdInline.Link -> inline.label.flatten()
    }
}
