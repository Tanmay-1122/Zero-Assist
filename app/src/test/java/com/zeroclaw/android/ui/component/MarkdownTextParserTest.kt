/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.ui.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("MarkdownParser")
class MarkdownTextParserTest {
    private val linkColor = Color.Blue
    private val codeBg = Color.LightGray

    private fun parse(markdown: String): List<RenderableBlock> =
        MarkdownParser.parse(markdown, linkColor, codeBg)

    @Test
    @DisplayName("parses paragraphs, emphasis, and headings")
    fun `parses paragraphs emphasis and headings`() {
        val blocks = parse("Hello **world**\n\n# Title")

        assertEquals(2, blocks.size)
        val paragraph = blocks[0] as RenderableBlock.Paragraph
        assertEquals("Hello world", paragraph.text.text)
        assertTrue(paragraph.text.spanStyles.any { it.item.fontWeight == FontWeight.Bold })

        val heading = blocks[1] as RenderableBlock.Heading
        assertEquals(1, heading.level)
        assertEquals("Title", heading.text.text)
    }

    @Test
    @DisplayName("preserves inline image order within a paragraph")
    fun `preserves inline image order within a paragraph`() {
        val blocks =
            parse("Before ![alt](https://example.com/a.png) middle ![b](https://example.com/b.png) after")

        assertEquals(5, blocks.size)
        assertEquals("Before", (blocks[0] as RenderableBlock.Paragraph).text.text)
        val firstImage = blocks[1] as RenderableBlock.ImageBlock
        assertEquals("https://example.com/a.png", firstImage.url)
        assertEquals("alt", firstImage.alt)
        assertEquals("middle", (blocks[2] as RenderableBlock.Paragraph).text.text)
        val secondImage = blocks[3] as RenderableBlock.ImageBlock
        assertEquals("https://example.com/b.png", secondImage.url)
        assertEquals("after", (blocks[4] as RenderableBlock.Paragraph).text.text)
    }

    @Test
    @DisplayName("turns bare image URLs into image blocks and trims punctuation")
    fun `turns bare image URLs into image blocks`() {
        val blocks = parse("See https://cdn.example.com/photo.jpg. Then done")

        assertEquals(3, blocks.size)
        assertEquals("See", (blocks[0] as RenderableBlock.Paragraph).text.text)
        val image = blocks[1] as RenderableBlock.ImageBlock
        assertEquals("https://cdn.example.com/photo.jpg", image.url)
        assertEquals("Then done", (blocks[2] as RenderableBlock.Paragraph).text.text)
    }

    @Test
    @DisplayName("parses GFM table alignment and pads missing cells")
    fun `parses GFM table alignment and pads missing cells`() {
        val markdown =
            """
            | Name | Count | Notes |
            | :--- | :---: | ---: |
            | Alpha | 1 | ok |
            | Beta | 2 |
            """.trimIndent()

        val blocks = parse(markdown)
        assertEquals(1, blocks.size)
        val table = blocks[0] as RenderableBlock.Table

        assertEquals(3, table.headers.size)
        assertEquals("Name", table.headers[0].text)
        assertEquals(2, table.rows.size)
        assertEquals(3, table.rows[1].size)
        assertEquals("", table.rows[1][2].text)
        assertEquals(
            listOf(TableAlignment.START, TableAlignment.CENTER, TableAlignment.END),
            table.alignments,
        )
    }

    @Test
    @DisplayName("keeps image alt text inside table cells instead of dropping it")
    fun `keeps image alt text inside table cells`() {
        val markdown =
            """
            | Icon | Link |
            | --- | --- |
            | ![logo](https://example.com/logo.png) | [site](https://example.com) |
            """.trimIndent()

        val table = parse(markdown).single() as RenderableBlock.Table
        assertTrue(table.rows[0][0].text.contains("logo"))
        assertTrue(table.rows[0][1].text.contains("site"))
        assertTrue(
            table.rows[0][1].getStringAnnotations("url", 0, table.rows[0][1].length).isNotEmpty(),
        )
    }

    @Test
    @DisplayName("normalizes fenced code block language and preserves content")
    fun `normalizes fenced code block language and preserves content`() {
        val markdown =
            """
            ```kotlin title="Main.kt"
            fun main() = Unit
            ```
            """.trimIndent()

        val code = parse(markdown).single() as RenderableBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertTrue(code.code.contains("fun main() = Unit"))
    }

    @Test
    @DisplayName("renders task lists and ordered list starting number")
    fun `renders task lists and ordered list starting number`() {
        val markdown =
            """
            - [ ] todo
            - [x] done

            3. third
            4. fourth
            """.trimIndent()

        val blocks = parse(markdown)
        assertEquals(2, blocks.size)
        val bulletList = blocks[0] as RenderableBlock.BulletList
        assertEquals(2, bulletList.items.size)
        val todoText = (bulletList.items[0].single() as RenderableBlock.Paragraph).text.text
        val doneText = (bulletList.items[1].single() as RenderableBlock.Paragraph).text.text
        assertTrue(todoText.contains("todo"))
        assertTrue(todoText.contains("☐"))
        assertTrue(doneText.contains("done"))
        assertTrue(doneText.contains("☑"))

        val orderedList = blocks[1] as RenderableBlock.OrderedList
        assertEquals(3, orderedList.start)
        assertEquals(2, orderedList.items.size)
    }

    @Test
    @DisplayName("renders strikethrough spans")
    fun `renders strikethrough spans`() {
        val paragraph = parse("This is ~~old~~ new").single() as RenderableBlock.Paragraph

        assertEquals("This is old new", paragraph.text.text)
        val strike = paragraph.text.spanStyles.any {
            it.item.textDecoration == TextDecoration.LineThrough && it.start == 8 && it.end == 11
        }
        assertTrue(strike)
    }

    @Test
    @DisplayName("renders inline HTML content without leaking tags")
    fun `renders inline HTML content without leaking tags`() {
        val blocks = parse("<b>bold</b> and <br> next")

        val text = blocks.filterIsInstance<RenderableBlock.Paragraph>().joinToString("") { it.text.text }
        assertTrue(text.contains("bold"))
        assertTrue(text.contains("next"))
        assertTrue(text.contains("\n"))
        assertFalse(text.contains("<b>"))
        assertFalse(text.contains("<br>"))
    }

    @Test
    @DisplayName("renders HTML blocks as readable text")
    fun `renders HTML blocks as readable text`() {
        val blocks = parse("<div>\nHello <b>world</b><br>line2\n</div>")

        val text = blocks.filterIsInstance<RenderableBlock.Paragraph>().joinToString("") { it.text.text }
        assertTrue(text.contains("Hello world"))
        assertTrue(text.contains("line2"))
        assertFalse(text.contains("<div>"))
    }
}
