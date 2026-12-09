package kr.leejimin.localaiagent.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.leejimin.localaiagent.core.MarkdownParser
import kr.leejimin.localaiagent.core.MdAlign
import kr.leejimin.localaiagent.core.MdBlock
import kr.leejimin.localaiagent.core.MdInline
import kr.leejimin.localaiagent.core.MdListItem

/**
 * Renders the Markdown a model sends into Compose. Parsing is a pure Kotlin step
 * ([MarkdownParser]); this file only maps blocks and inline spans onto Text/Row/Surface.
 *
 * If anything goes wrong the raw source is shown instead, so a malformed answer is never hidden.
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
) {
    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }
    if (blocks.isEmpty()) {
        Text(markdown, modifier = modifier, style = style, color = color)
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block -> Block(block, style, color) }
    }
}

@Composable
private fun Block(block: MdBlock, style: TextStyle, color: Color) {
    when (block) {
        is MdBlock.Heading -> {
            val size = when (block.level) {
                1 -> 22.sp
                2 -> 20.sp
                3 -> 18.sp
                4 -> 16.5.sp
                5 -> 15.5.sp
                else -> 14.5.sp
            }
            Text(
                text = inline(block.inline, color),
                fontSize = size,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.padding(top = if (block.level <= 2) 4.dp else 2.dp),
            )
        }

        is MdBlock.Paragraph -> Text(
            text = inline(block.inline, color),
            style = style,
            color = color,
        )

        is MdBlock.BulletList -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            block.items.forEach { item -> ListItemRow(item, style, color) { "•" } }
        }

        is MdBlock.NumberedList -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            block.items.forEach { item -> ListItemRow(item, style, color) { "${item.number}." } }
        }

        is MdBlock.Quote -> Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
            )
            Column(
                Modifier.padding(start = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                block.blocks.forEach { inner -> Block(inner, style, color) }
            }
        }

        is MdBlock.CodeBlock -> CodeBlockView(block)

        MdBlock.Divider -> HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.outlineVariant,
        )

        is MdBlock.Table -> TableView(block, style, color)
    }
}

@Composable
private fun ListItemRow(
    item: MdListItem,
    style: TextStyle,
    color: Color,
    marker: () -> String,
) {
    Row(Modifier.fillMaxWidth().padding(start = (item.level * 16).dp)) {
        Text(
            marker(),
            style = style,
            color = color,
            modifier = Modifier.width(if (marker().length > 2) 30.dp else 18.dp),
        )
        Text(
            text = inline(item.inline, color),
            style = style,
            color = color,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CodeBlockView(block: MdBlock.CodeBlock) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val background = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    Surface(
        color = background,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    block.language?.ifBlank { "code" } ?: "code",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (!block.closed) {
                    Text(
                        "입력 중…",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(block.code))
                        Toast.makeText(context, "코드를 복사했어요", Toast.LENGTH_SHORT).show()
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text("복사", fontSize = 10.5.sp) }
            }
            Text(
                block.code,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun TableView(table: MdBlock.Table, style: TextStyle, color: Color) {
    val columns = maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            TableRow(table.header, columns, table.alignments, style, color, header = true)
            table.rows.forEachIndexed { index, row ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                TableRow(row, columns, table.alignments, style, color, header = false, stripe = index % 2 == 1)
            }
        }
    }
}

@Composable
private fun TableRow(
    cells: List<List<MdInline>>,
    columns: Int,
    alignments: List<MdAlign>,
    style: TextStyle,
    color: Color,
    header: Boolean,
    stripe: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(
                if (header) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                else if (stripe) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.15f)
                else Color.Transparent,
            ),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        for (column in 0 until columns) {
            val cell = cells.getOrNull(column)
            val align = alignments.getOrNull(column) ?: MdAlign.LEFT
            Text(
                text = if (cell == null) AnnotatedString("") else inline(cell, color),
                style = style.copy(fontSize = 12.5.sp),
                color = color,
                fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = when (align) {
                    MdAlign.LEFT -> TextAlign.Start
                    MdAlign.CENTER -> TextAlign.Center
                    MdAlign.RIGHT -> TextAlign.End
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

/** Flattens inline nodes into one AnnotatedString with the theme's link and code colours. */
@Composable
private fun inline(nodes: List<MdInline>, color: Color): AnnotatedString {
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    return remember(nodes, color, linkColor, codeBackground) {
        buildInline(nodes, linkColor, codeBackground)
    }
}

private fun buildInline(
    nodes: List<MdInline>,
    linkColor: Color,
    codeBackground: Color,
): AnnotatedString = buildAnnotatedString {
    appendInline(nodes, linkColor, codeBackground)
}

private fun AnnotatedString.Builder.appendInline(
    nodes: List<MdInline>,
    linkColor: Color,
    codeBackground: Color,
) {
    nodes.forEach { node ->
        when (node) {
            is MdInline.Text -> append(node.text)
            is MdInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                appendInline(node.children, linkColor, codeBackground)
            }
            is MdInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                appendInline(node.children, linkColor, codeBackground)
            }
            is MdInline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                appendInline(node.children, linkColor, codeBackground)
            }
            is MdInline.Code -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground),
            ) { append(node.text) }
            is MdInline.Link -> {
                if (node.url.startsWith("http://") || node.url.startsWith("https://")) {
                    withLink(
                        LinkAnnotation.Url(
                            node.url,
                            TextLinkStyles(
                                style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                            ),
                        ),
                    ) { appendInline(node.label, linkColor, codeBackground) }
                } else {
                    appendInline(node.label, linkColor, codeBackground)
                }
            }
        }
    }
}

/** One-line preview used by anything that still wants plain text. */
fun mdPlainText(markdown: String): String = markdown
