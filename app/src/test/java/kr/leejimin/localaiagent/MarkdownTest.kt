package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.MarkdownParser
import kr.leejimin.localaiagent.core.MdAlign
import kr.leejimin.localaiagent.core.MdBlock
import kr.leejimin.localaiagent.core.MdInline
import kr.leejimin.localaiagent.core.flatten
import org.junit.Assert.*
import org.junit.Test

/** Unit tests for the chat bubble Markdown parser (v1.0.2). */
class MarkdownTest {

    @Test
    fun headingsKeepTheirLevelAndText() {
        val blocks = MarkdownParser.parse("# 제목\n\n### 소제목 **강조**")
        assertEquals(2, blocks.size)
        val first = blocks[0] as MdBlock.Heading
        assertEquals(1, first.level)
        assertEquals("제목", first.inline.flatten())
        val second = blocks[1] as MdBlock.Heading
        assertEquals(3, second.level)
        assertEquals("소제목 강조", second.inline.flatten())
    }

    @Test
    fun inlineStylesBoldItalicStrikeAndCode() {
        val paragraph = MarkdownParser.parse("**굵게** 그리고 *기울임* 그리고 ~~취소~~ 그리고 `code()`")
            .first() as MdBlock.Paragraph
        val kinds = paragraph.inline
        assertTrue(kinds.any { it is MdInline.Bold && it.children.flatten() == "굵게" })
        assertTrue(kinds.any { it is MdInline.Italic && it.children.flatten() == "기울임" })
        assertTrue(kinds.any { it is MdInline.Strike && it.children.flatten() == "취소" })
        assertTrue(kinds.any { it is MdInline.Code && it.text == "code()" })
    }

    @Test
    fun boldCanContainItalic() {
        val paragraph = MarkdownParser.parse("**굵게 *안쪽* 끝**").first() as MdBlock.Paragraph
        val bold = paragraph.inline.filterIsInstance<MdInline.Bold>().first()
        assertTrue(bold.children.any { it is MdInline.Italic })
        assertEquals("굵게 안쪽 끝", bold.children.flatten())
    }

    @Test
    fun bulletListKeepsNestingDepth() {
        val block = MarkdownParser.parse("- 하나\n  - 둘\n    - 셋\n- 다시 하나").first() as MdBlock.BulletList
        assertEquals(4, block.items.size)
        assertEquals(listOf(0, 1, 2, 0), block.items.map { it.level })
        assertEquals("둘", block.items[1].inline.flatten())
    }

    @Test
    fun numberedListKeepsNumbers() {
        val block = MarkdownParser.parse("1. 첫째\n2. 둘째\n   1. 하위").first() as MdBlock.NumberedList
        assertEquals(3, block.items.size)
        assertEquals(listOf(1, 2, 1), block.items.map { it.number })
        assertEquals(1, block.items[2].level)
    }

    @Test
    fun closedAndUnterminatedFencesBecomeCodeBlocks() {
        val closed = MarkdownParser.parse("```kotlin\nval a = 1\n```").first() as MdBlock.CodeBlock
        assertEquals("kotlin", closed.language)
        assertEquals("val a = 1", closed.code)
        assertTrue(closed.closed)

        // A streaming answer still has the opener but not the closer yet.
        val streaming = MarkdownParser.parse("설명\n```python\nprint(1)").let { blocks ->
            blocks.filterIsInstance<MdBlock.CodeBlock>().first()
        }
        assertEquals("python", streaming.language)
        assertEquals("print(1)", streaming.code)
        assertFalse(streaming.closed)
    }

    @Test
    fun tableParsesHeaderRowsAndAlignment() {
        val table = MarkdownParser.parse(
            "| 이름 | 수량 | 비고 |\n|:---|:---:|---:|\n| 사과 | 3 | 좋음 |\n| 배 | 5 | - |",
        ).first() as MdBlock.Table
        assertEquals(3, table.header.size)
        assertEquals("이름", table.header[0].flatten())
        assertEquals(2, table.rows.size)
        assertEquals("사과", table.rows[0][0].flatten())
        assertEquals(MdAlign.LEFT, table.alignments[0])
        assertEquals(MdAlign.CENTER, table.alignments[1])
        assertEquals(MdAlign.RIGHT, table.alignments[2])
    }

    @Test
    fun linksAndAutolinksAreDetected() {
        val paragraph = MarkdownParser.parse("[네이버](https://naver.com) 그리고 https://github.com/x/y 끝")
            .first() as MdBlock.Paragraph
        val links = paragraph.inline.filterIsInstance<MdInline.Link>()
        assertEquals(2, links.size)
        assertEquals("https://naver.com", links[0].url)
        assertEquals("네이버", links[0].label.flatten())
        assertEquals("https://github.com/x/y", links[1].url)
    }

    @Test
    fun escapesAndQuotesAndDividers() {
        val escaped = MarkdownParser.parse("\\*별표\\* 그대로").first() as MdBlock.Paragraph
        assertEquals("*별표* 그대로", escaped.inline.flatten())

        val quote = MarkdownParser.parse("> 인용 **강조**").first() as MdBlock.Quote
        assertTrue(quote.blocks.first() is MdBlock.Paragraph)

        assertTrue(MarkdownParser.parse("---").first() is MdBlock.Divider)
        assertTrue(MarkdownParser.parse("***").first() is MdBlock.Divider)
    }

    @Test
    fun malformedInputNeverThrows() {
        val samples = listOf("**닫히지 않은 굵게", "```", "| a |", "[](", "`code", "> > >", "****")
        samples.forEach { sample ->
            val parsed = MarkdownParser.parse(sample)
            assertNotNull(parsed)
            if (sample == "**닫히지 않은 굵게") {
                assertEquals("**닫히지 않은 굵게", parsed.first().let { (it as MdBlock.Paragraph).inline.flatten() })
            }
        }
    }
}
