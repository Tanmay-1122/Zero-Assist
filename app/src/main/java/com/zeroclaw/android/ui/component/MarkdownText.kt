/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

@file:Suppress("TooManyFunctions")

package com.zeroclaw.android.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import com.zeroclaw.android.ui.theme.JetBrainsMonoFamily
import com.zeroclaw.android.util.MessageUrlDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

private const val BLOCK_GAP_DP = 6
private const val LIST_ITEM_GAP_DP = 2
private const val LIST_MARKER_MIN_WIDTH_DP = 20
private const val LIST_MARKER_CHAR_WIDTH_DP = 8
private const val LIST_MARKER_TRAILING_DP = 6
private const val CODE_CORNER_DP = 8
private const val CODE_PADDING_DP = 12
private const val CODE_FONT_SIZE_SP = 13
private const val CODE_LINE_HEIGHT_SP = 19
private const val QUOTE_BAR_WIDTH_DP = 3
private const val QUOTE_PADDING_DP = 12
private const val TABLE_CELL_HPAD_DP = 8
private const val TABLE_CELL_VPAD_DP = 6
private const val TABLE_MIN_COLUMN_DP = 56
private const val TABLE_MAX_COLUMN_DP = 260
private const val TABLE_CORNER_DP = 8
private const val TABLE_DIVIDER_WIDTH_DP = 0.5f
private const val URL_TAG = "url"
private const val STREAMING_CURSOR = "█"
private const val LIST_NEST_INDENT_DP = 12
private const val TASK_DONE_GLYPH = "☑ "
private const val TASK_TODO_GLYPH = "☐ "

/** Minimum gap between off-main-thread streaming markdown parses. */
private const val STREAMING_PARSE_INTERVAL_MS = 80L

/** Entry/character caps for the parsed-markdown LRU cache. */
private const val PARSE_CACHE_MAX_ENTRIES = 48
private const val PARSE_CACHE_MAX_CHARS = 180_000

/** Entry/character caps for the linkified-annotated-string LRU cache. */
private const val LINKIFY_CACHE_MAX_ENTRIES = 256
private const val LINKIFY_CACHE_MAX_CHARS = 96_000

/** Cap on rendered image height so a huge photo doesn't dominate the scrollback. */
private const val IMAGE_MAX_HEIGHT_DP = 280
private const val IMAGE_LOADING_HEIGHT_DP = 120
private const val IMAGE_LOADING_INDICATOR_DP = 24
private const val IMAGE_ERROR_PADDING_DP = 12

internal enum class TableAlignment {
    START,
    CENTER,
    END,
}

internal sealed interface RenderableBlock {
    data class Paragraph(val text: AnnotatedString) : RenderableBlock
    data class Heading(val level: Int, val text: AnnotatedString) : RenderableBlock
    data class CodeBlock(val language: String?, val code: String) : RenderableBlock
    data class BlockQuote(val children: List<RenderableBlock>) : RenderableBlock
    data class BulletList(val items: List<List<RenderableBlock>>) : RenderableBlock
    data class OrderedList(val items: List<List<RenderableBlock>>, val start: Int) : RenderableBlock
    data object ThematicBreak : RenderableBlock
    data class Table(
        val headers: List<AnnotatedString>,
        val rows: List<List<AnnotatedString>>,
        val alignments: List<TableAlignment>,
    ) : RenderableBlock

    /** An image to render as a block — from markdown `![]()` syntax or a bare image URL in text. */
    data class ImageBlock(val url: String, val alt: String) : RenderableBlock
}

private sealed interface InlineChunk {
    data class Text(val text: AnnotatedString) : InlineChunk
    data class Image(val url: String, val alt: String) : InlineChunk
}

private data class MarkdownParseKey(
    val markdown: String,
    val linkColor: Color,
    val inlineCodeBg: Color,
)

private data class LinkifyCacheKey(
    val text: AnnotatedString,
    val linkColor: Color,
)

/**
 * Small synchronized LRU cache for parsed markdown and linkified strings.
 *
 * Parsing the same blocks repeatedly (scrollback recycling, streaming
 * recompositions, theme switches) is a common source of main-thread jank;
 * retaining the parsed tree avoids re-running commonmark and URL detection.
 */
private class BoundedLruCache<K, V>(
    private val maxEntries: Int,
    private val weightOf: (K) -> Int,
    private val maxWeight: Int,
) {
    private val map =
        object : LinkedHashMap<K, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = false
        }
    private var totalWeight = 0

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun put(key: K, value: V) {
        map.remove(key)?.let { totalWeight -= weightOf(key) }
        map[key] = value
        totalWeight += weightOf(key)
        val iterator = map.entries.iterator()
        while (iterator.hasNext() && (map.size > maxEntries || totalWeight > maxWeight)) {
            if (map.size <= 1) break
            val entry = iterator.next()
            iterator.remove()
            totalWeight -= weightOf(entry.key)
        }
    }
}

private val markdownParseCache =
    BoundedLruCache<MarkdownParseKey, List<RenderableBlock>>(
        maxEntries = PARSE_CACHE_MAX_ENTRIES,
        weightOf = { it.markdown.length + 64 },
        maxWeight = PARSE_CACHE_MAX_CHARS,
    )

private val linkifyCache =
    BoundedLruCache<LinkifyCacheKey, AnnotatedString>(
        maxEntries = LINKIFY_CACHE_MAX_ENTRIES,
        weightOf = { it.text.length + 32 },
        maxWeight = LINKIFY_CACHE_MAX_CHARS,
    )

internal object MarkdownParser {
    private val parser: Parser =
        Parser.builder()
            .extensions(listOf(TablesExtension.create()))
            .build()

    fun parse(
        markdown: String,
        linkColor: Color,
        inlineCodeBg: Color,
    ): List<RenderableBlock> {
        val key = MarkdownParseKey(markdown, linkColor, inlineCodeBg)
        markdownParseCache.get(key)?.let { return it }
        val parsed = parseBlocks(parser.parse(markdown), linkColor, inlineCodeBg)
        markdownParseCache.put(key, parsed)
        return parsed
    }
}

@Composable
fun MarkdownText(
    markdown: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    showStreamingCursor: Boolean = false,
) {
    val displayMarkdown =
        remember(markdown, showStreamingCursor) {
            if (!showStreamingCursor) {
                markdown
            } else if (markdown.isEmpty()) {
                STREAMING_CURSOR
            } else if (markdown.endsWith("\n")) {
                "$markdown$STREAMING_CURSOR"
            } else {
                "$markdown $STREAMING_CURSOR"
            }
        }
    if (displayMarkdown.isBlank()) return

    val linkColor = MaterialTheme.colorScheme.primary
    val inlineCodeBg = MaterialTheme.colorScheme.surfaceVariant
    val parseKey =
        remember(displayMarkdown, linkColor, inlineCodeBg) {
            MarkdownParseKey(displayMarkdown, linkColor, inlineCodeBg)
        }
    val blocks =
        if (showStreamingCursor) {
            rememberStreamingMarkdownBlocks(parseKey)
        } else {
            remember(parseKey) { MarkdownParser.parse(parseKey.markdown, parseKey.linkColor, parseKey.inlineCodeBg) }
        }

    RenderBlocks(
        blocks = blocks,
        style = style,
        color = color,
        linkColor = linkColor,
        onLongClick = onLongClick,
        modifier = modifier,
        listDepth = 0,
    )
}

/**
 * Returns parsed blocks for a streaming message without parsing every token
 * on the main thread.
 *
 * The first parse happens synchronously (streaming starts with a tiny buffer)
 * so the opening frame is never blank. Subsequent updates are conflated and
 * parsed on [Dispatchers.Default] at most once per
 * [STREAMING_PARSE_INTERVAL_MS], so a fast token stream causes a bounded,
 * off-main-thread workload and the UI renders progressive snapshots.
 */
@Composable
private fun rememberStreamingMarkdownBlocks(initialKey: MarkdownParseKey): List<RenderableBlock> {
    val requests = remember { MutableStateFlow(initialKey) }
    if (requests.value != initialKey) {
        requests.value = initialKey
    }
    val initialBlocks =
        remember(requests) {
            MarkdownParser.parse(
                markdown = initialKey.markdown,
                linkColor = initialKey.linkColor,
                inlineCodeBg = initialKey.inlineCodeBg,
            )
        }
    // Keep the latest parsed snapshot in a MutableState instead of produceState
    // so the off-main parser reads StateFlow.value directly without snapshot
    // writes from a background dispatcher.
    val parsedState = remember(requests) { mutableStateOf(initialBlocks) }
    LaunchedEffect(requests) {
        var lastProcessed = initialKey
        requests.collect { request ->
            if (request == lastProcessed) return@collect
            val parsed =
                withContext(Dispatchers.Default) {
                    MarkdownParser.parse(
                        markdown = request.markdown,
                        linkColor = request.linkColor,
                        inlineCodeBg = request.inlineCodeBg,
                    )
                }
            lastProcessed = request
            parsedState.value = parsed
            delay(STREAMING_PARSE_INTERVAL_MS)
        }
    }
    return parsedState.value
}

@Composable
private fun RenderBlocks(
    blocks: List<RenderableBlock>,
    style: TextStyle,
    color: Color,
    linkColor: Color,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    listDepth: Int = 0,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(BLOCK_GAP_DP.dp),
    ) {
        for (block in blocks) {
            when (block) {
                is RenderableBlock.Paragraph -> ParagraphBlock(block.text, style, color, linkColor, onLongClick)
                is RenderableBlock.Heading -> HeadingBlock(block.level, block.text, style, color, linkColor, onLongClick)
                is RenderableBlock.CodeBlock -> CodeBlockCard(block.language, block.code)
                is RenderableBlock.BlockQuote -> {
                    BlockQuoteBlock(block.children, style, color, linkColor, onLongClick, listDepth)
                }
                is RenderableBlock.BulletList -> {
                    BulletListBlock(block.items, style, color, linkColor, onLongClick, listDepth)
                }
                is RenderableBlock.OrderedList -> {
                    OrderedListBlock(block.items, block.start, style, color, linkColor, onLongClick, listDepth)
                }
                is RenderableBlock.ThematicBreak -> ThematicBreakBlock()
                is RenderableBlock.Table -> {
                    TableBlock(block.headers, block.rows, block.alignments, style, color, linkColor, onLongClick)
                }
                is RenderableBlock.ImageBlock -> ImageBlockView(block.url, block.alt)
            }
        }
    }
}

@Composable
private fun ParagraphBlock(
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    linkColor: Color,
    onLongClick: (() -> Unit)? = null,
) {
    val uriHandler = LocalUriHandler.current
    val annotated = remember(text, linkColor) { text.toLinkified(linkColor) }

    ClickableText(
        text = annotated,
        style = style,
        color = color,
        onUrlClick = { url -> runCatching { uriHandler.openUri(url) } },
        onLongClick = onLongClick,
    )
}

@Composable
private fun HeadingBlock(
    level: Int,
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    linkColor: Color,
    onLongClick: (() -> Unit)? = null,
) {
    val headingStyle =
        remember(style, level) {
            when (level) {
                1 -> style.copy(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
                2 -> style.copy(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                3 -> style.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
                else -> style.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
            }
        }
    val uriHandler = LocalUriHandler.current
    val annotated = remember(text, linkColor) { text.toLinkified(linkColor) }

    ClickableText(
        text = annotated,
        style = headingStyle,
        color = color,
        onUrlClick = { url -> runCatching { uriHandler.openUri(url) } },
        onLongClick = onLongClick,
    )
}

@Composable
private fun CodeBlockCard(
    language: String?,
    code: String,
) {
    val bg = MaterialTheme.colorScheme.surfaceVariant
    val headerBg = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f)
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val scrollState = rememberScrollState()

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(CODE_CORNER_DP.dp))
                .background(bg),
    ) {
        if (!language.isNullOrBlank()) {
            Text(
                text = language,
                color = textColor.copy(alpha = 0.65f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.5.sp,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(headerBg)
                        .padding(horizontal = CODE_PADDING_DP.dp, vertical = 6.dp),
            )
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(CODE_PADDING_DP.dp)
                    .horizontalScroll(scrollState),
        ) {
            SelectionContainer {
                Text(
                    text = code.trimEnd('\n'),
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = CODE_FONT_SIZE_SP.sp,
                    lineHeight = CODE_LINE_HEIGHT_SP.sp,
                    color = textColor,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun BlockQuoteBlock(
    children: List<RenderableBlock>,
    style: TextStyle,
    color: Color,
    linkColor: Color,
    onLongClick: (() -> Unit)? = null,
    listDepth: Int = 0,
) {
    val accentColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .drawBehind {
                    val barWidth = QUOTE_BAR_WIDTH_DP.dp.toPx()
                    drawRoundRect(
                        color = accentColor,
                        topLeft = Offset.Zero,
                        size = Size(barWidth, size.height),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                    )
                }
                .padding(start = QUOTE_PADDING_DP.dp),
    ) {
        RenderBlocks(
            blocks = children,
            style = style,
            color = color.copy(alpha = 0.82f),
            linkColor = linkColor,
            onLongClick = onLongClick,
            listDepth = listDepth,
        )
    }
}

@Composable
private fun BulletListBlock(
    items: List<List<RenderableBlock>>,
    style: TextStyle,
    color: Color,
    linkColor: Color,
    onLongClick: (() -> Unit)? = null,
    listDepth: Int = 0,
) {
    val nestModifier =
        if (listDepth > 0) {
            Modifier.padding(start = (LIST_NEST_INDENT_DP * listDepth).dp)
        } else {
            Modifier
        }
    Column(
        modifier = nestModifier,
        verticalArrangement = Arrangement.spacedBy(LIST_ITEM_GAP_DP.dp),
    ) {
        for (itemBlocks in items) {
            Row(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "\u2022",
                    style = style,
                    color = color,
                    modifier = Modifier.width(LIST_MARKER_MIN_WIDTH_DP.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    RenderBlocks(
                        blocks = itemBlocks,
                        style = style,
                        color = color,
                        linkColor = linkColor,
                        onLongClick = onLongClick,
                        listDepth = listDepth + 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun OrderedListBlock(
    items: List<List<RenderableBlock>>,
    start: Int,
    style: TextStyle,
    color: Color,
    linkColor: Color,
    onLongClick: (() -> Unit)? = null,
    listDepth: Int = 0,
) {
    val maxNumber = start + items.size - 1
    val digits = maxOf(1, maxNumber.toString().length)
    val markerWidth =
        maxOf(
            LIST_MARKER_MIN_WIDTH_DP,
            digits * LIST_MARKER_CHAR_WIDTH_DP + LIST_MARKER_TRAILING_DP,
        ).dp
    val nestModifier =
        if (listDepth > 0) {
            Modifier.padding(start = (LIST_NEST_INDENT_DP * listDepth).dp)
        } else {
            Modifier
        }

    Column(
        modifier = nestModifier,
        verticalArrangement = Arrangement.spacedBy(LIST_ITEM_GAP_DP.dp),
    ) {
        for ((index, itemBlocks) in items.withIndex()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${start + index}.",
                    style = style,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(markerWidth),
                )
                Column(modifier = Modifier.weight(1f)) {
                    RenderBlocks(
                        blocks = itemBlocks,
                        style = style,
                        color = color,
                        linkColor = linkColor,
                        onLongClick = onLongClick,
                        listDepth = listDepth + 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThematicBreakBlock() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        thickness = 1.dp,
    )
}

/**
 * Renders an inline image loaded from [url] via Coil.
 *
 * Shows a loading indicator while downloading and a readable fallback on
 * failure so broken URLs never disappear silently. Tapping the image (or the
 * fallback) opens the full-resolution URL in the system browser.
 *
 * @param url The image URL to load.
 * @param alt Alt text used as the accessibility content description.
 */
@Composable
private fun ImageBlockView(
    url: String,
    alt: String,
) {
    val uriHandler = LocalUriHandler.current
    val description = alt.ifBlank { "Image" }
    val shape = RoundedCornerShape(CODE_CORNER_DP.dp)
    val placeholderBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .clickable { runCatching { uriHandler.openUri(url) } },
        contentAlignment = Alignment.Center,
    ) {
        SubcomposeAsyncImage(
            model = url,
            contentDescription = description,
            contentScale = ContentScale.Fit,
            alignment = Alignment.Center,
            modifier = Modifier.heightIn(max = IMAGE_MAX_HEIGHT_DP.dp),
            loading = {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(IMAGE_LOADING_HEIGHT_DP.dp)
                            .background(placeholderBg),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(IMAGE_LOADING_INDICATOR_DP.dp),
                    )
                }
            },
            error = {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(placeholderBg)
                            .padding(IMAGE_ERROR_PADDING_DP.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (alt.isNotBlank()) alt else "Image preview unavailable",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = url,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Tap to open in browser",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                }
            },
        )
    }
}

@Composable
private fun TableBlock(
    headers: List<AnnotatedString>,
    rows: List<List<AnnotatedString>>,
    alignments: List<TableAlignment>,
    style: TextStyle,
    color: Color,
    linkColor: Color,
    onLongClick: (() -> Unit)? = null,
) {
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val headerBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f)
    val bodyBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
    val uriHandler = LocalUriHandler.current
    val cellStyle = remember(style) { style.copy(fontSize = 13.sp, lineHeight = 18.sp) }
    val columnCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    if (columnCount == 0) return

    val headerCells =
        remember(headers, columnCount, linkColor) {
            List(columnCount) { index ->
                val raw = headers.getOrNull(index) ?: AnnotatedString("")
                val linked = raw.toLinkified(linkColor)
                buildAnnotatedString {
                    append(linked)
                    if (linked.text.isNotEmpty()) {
                        addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), 0, linked.length)
                    }
                }
            }
        }
    val bodyCells =
        remember(rows, columnCount, linkColor) {
            rows.map { row ->
                List(columnCount) { index ->
                    row.getOrNull(index)?.toLinkified(linkColor) ?: AnnotatedString("")
                }
            }
        }
    val columnAlignments =
        remember(alignments, columnCount) {
            List(columnCount) { index -> alignments.getOrElse(index) { TableAlignment.START } }
        }

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val minColumnWidth = TABLE_MIN_COLUMN_DP.dp
    val maxColumnWidth = TABLE_MAX_COLUMN_DP.dp
    val cellHorizontalPadding = TABLE_CELL_HPAD_DP.dp
    val openUrl: (String) -> Unit = { url -> runCatching { uriHandler.openUri(url) } }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        val maxColumnWidthPx = with(density) { maxColumnWidth.roundToPx() }
        val columnWidths =
            remember(
                availableWidth,
                headerCells,
                bodyCells,
                cellStyle,
                textMeasurer,
                density,
                minColumnWidth,
                maxColumnWidthPx,
            ) {
                val desiredWidths =
                    List(columnCount) { col ->
                        val headerWidthPx =
                            measureCellWidth(textMeasurer, headerCells[col], cellStyle, maxColumnWidthPx)
                        val bodyWidthPx =
                            bodyCells.maxOfOrNull { row ->
                                measureCellWidth(textMeasurer, row[col], cellStyle, maxColumnWidthPx)
                            } ?: 0
                        val contentWidth = with(density) { maxOf(headerWidthPx, bodyWidthPx).toDp() }
                        (contentWidth + cellHorizontalPadding + cellHorizontalPadding)
                            .coerceIn(minColumnWidth, maxColumnWidth)
                    }
                val totalDesired = desiredWidths.fold(0.dp) { acc, width -> acc + width }
                if (
                    availableWidth.value.isFinite() &&
                    totalDesired > 0.dp &&
                    totalDesired < availableWidth
                ) {
                    val extra = availableWidth.value - totalDesired.value
                    desiredWidths.map { width ->
                        (width.value + extra * (width.value / totalDesired.value)).dp
                    }
                } else {
                    desiredWidths
                }
            }
        val totalWidth = columnWidths.fold(0.dp) { acc, width -> acc + width }
        val scrollState = rememberScrollState()

        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(TABLE_CORNER_DP.dp))
                    .background(bodyBg),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState),
            ) {
                Column(modifier = Modifier.width(totalWidth)) {
                    TableCellsRow(
                        cells = headerCells,
                        columnWidths = columnWidths,
                        alignments = columnAlignments,
                        cellStyle = cellStyle,
                        color = color,
                        borderColor = borderColor,
                        onUrlClick = openUrl,
                        onLongClick = onLongClick,
                        modifier = Modifier.background(headerBg),
                    )
                    if (bodyCells.isNotEmpty()) {
                        HorizontalDivider(color = borderColor, thickness = 1.dp)
                    }
                    for ((rowIndex, row) in bodyCells.withIndex()) {
                        TableCellsRow(
                            cells = row,
                            columnWidths = columnWidths,
                            alignments = columnAlignments,
                            cellStyle = cellStyle,
                            color = color,
                            borderColor = borderColor,
                            onUrlClick = openUrl,
                            onLongClick = onLongClick,
                        )
                        if (rowIndex < bodyCells.lastIndex) {
                            HorizontalDivider(color = borderColor, thickness = TABLE_DIVIDER_WIDTH_DP.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableCellsRow(
    cells: List<AnnotatedString>,
    columnWidths: List<Dp>,
    alignments: List<TableAlignment>,
    cellStyle: TextStyle,
    color: Color,
    borderColor: Color,
    onUrlClick: (String) -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
    ) {
        for ((colIndex, cell) in cells.withIndex()) {
            val cellAlignment = alignments.getOrElse(colIndex) { TableAlignment.START }
            val alignedStyle = cellStyle.copy(textAlign = cellAlignment.toTextAlign())
            Box(
                modifier =
                    Modifier
                        .width(columnWidths[colIndex])
                        .fillMaxHeight()
                        .drawBehind {
                            if (colIndex < cells.lastIndex) {
                                val strokePx = TABLE_DIVIDER_WIDTH_DP.dp.toPx()
                                val x = size.width - strokePx / 2f
                                drawLine(
                                    color = borderColor,
                                    start = Offset(x, 0f),
                                    end = Offset(x, size.height),
                                    strokeWidth = strokePx,
                                )
                            }
                        }
                        .padding(
                            horizontal = TABLE_CELL_HPAD_DP.dp,
                            vertical = TABLE_CELL_VPAD_DP.dp,
                        ),
            ) {
                ClickableText(
                    text = cell,
                    style = alignedStyle,
                    color = color,
                    onUrlClick = onUrlClick,
                    onLongClick = onLongClick,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun measureCellWidth(
    measurer: TextMeasurer,
    text: AnnotatedString,
    style: TextStyle,
    maxWidthPx: Int,
): Int {
    if (text.text.isEmpty() || maxWidthPx <= 0) return 0
    val layout =
        measurer.measure(
            text = text,
            style = style,
            softWrap = false,
            maxLines = 1,
            constraints = Constraints(maxWidth = maxWidthPx),
        )
    return layout.size.width
}

private fun TableAlignment.toTextAlign(): TextAlign =
    when (this) {
        TableAlignment.START -> TextAlign.Start
        TableAlignment.CENTER -> TextAlign.Center
        TableAlignment.END -> TextAlign.End
    }

@Composable
private fun ClickableText(
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    onUrlClick: (String) -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val layoutRef = remember { arrayOfNulls<TextLayoutResult>(1) }
    val currentText by rememberUpdatedState(text)
    val currentOnUrlClick by rememberUpdatedState(onUrlClick)
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val resolvedStyle = remember(style, color) { style.copy(color = color) }

    BasicText(
        text = text,
        modifier =
            modifier.pointerInput(Unit) {
                detectTapGestures(
                    onTap = { position ->
                        val layout = layoutRef[0]
                        if (layout != null) {
                            val offset = layout.getOffsetForPosition(position)
                            val annotation =
                                currentText.getStringAnnotations(URL_TAG, offset, offset).firstOrNull()
                            if (annotation != null) {
                                currentOnUrlClick(annotation.item)
                            }
                        }
                    },
                    onLongPress = {
                        currentOnLongClick?.invoke()
                    },
                )
            },
        style = resolvedStyle,
        onTextLayout = { layoutRef[0] = it },
    )
}

private fun AnnotatedString.toLinkified(linkColor: Color): AnnotatedString {
    val key = LinkifyCacheKey(this, linkColor)
    linkifyCache.get(key)?.let { return it }
    val rawText = text
    val links = MessageUrlDetector.detect(rawText)
    val result =
        if (links.isEmpty()) {
            this
        } else {
            buildAnnotatedString {
                append(this@toLinkified)
                for (link in links) {
                    addStyle(
                        style = SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                        ),
                        start = link.start,
                        end = link.end,
                    )
                    addStringAnnotation(
                        tag = URL_TAG,
                        annotation = link.openUrl,
                        start = link.start,
                        end = link.end,
                    )
                }
            }
        }
    linkifyCache.put(key, result)
    return result
}

private fun childrenOf(node: Node): List<Node> {
    val list = mutableListOf<Node>()
    var child: Node? = node.firstChild
    while (child != null) {
        list.add(child)
        child = child.next
    }
    return list
}

/** File extensions that mark a URL as an image, regardless of host. */
private val IMAGE_EXTENSION_REGEX = Regex(
    """\.(jpe?g|png|gif|webp|avif|bmp|heic)(?:[?#].*)?$""",
    RegexOption.IGNORE_CASE,
)

/**
 * Hosts known to serve images from extension-less paths (placeholder/stock-photo
 * services and image-generation CDNs the model commonly reaches for, e.g.
 * `https://picsum.photos/id/0/1920/1080`).
 */
private val IMAGE_URL_HOST_HINTS = listOf(
    "picsum.photos",
    "source.unsplash.com",
    "images.unsplash.com",
    "plus.unsplash.com",
    "i.imgur.com",
    "images.pexels.com",
    "cdn.pixabay.com",
    "placehold.co",
    "placekitten.com",
    "loremflickr.com",
    "dummyimage.com",
    "fal.media",
    "cdn.fal.ai",
    "replicate.delivery",
    "pbxt.replicate.delivery",
    "oaidalleapiprodscus.blob.core.windows.net",
    "generativelanguage.googleapis.com",
    "images.openai.com",
    "cdn.openai.com",
    "image.pollinations.ai",
    "pbs.twimg.com",
    "media.discordapp.net",
    "cdn.discordapp.com",
    "upload.wikimedia.org",
    "media.giphy.com",
    "i.ibb.co",
)

/** Matches a bare `http(s)://...` URL embedded in plain text. */
private val BARE_URL_REGEX = Regex("""https?://[^\s<>()\[\]{}"']+""")

/** Matches `~~strikethrough~~` spans when no GFM strikethrough extension is available. */
private val STRIKETHROUGH_REGEX = Regex("""~~(?=\S)(.+?)(?<=\S)~~""")

/** Matches a task-list marker at the start of a list item's first paragraph. */
private val TASK_LIST_MARKER_REGEX = Regex("""^\[([ xX])\]\s+""")

private val HTML_BREAK_REGEX = Regex("""<\s*br\s*/?\s*>""", RegexOption.IGNORE_CASE)
private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
private val HTML_IMAGE_REGEX =
    Regex(
        """<\s*img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>""",
        RegexOption.IGNORE_CASE,
    )
private val HTML_ALT_REGEX =
    Regex(
        """\balt\s*=\s*["']([^"']*)["']""",
        RegexOption.IGNORE_CASE,
    )

/**
 * Heuristically decides whether [url] points at an image, so the renderer
 * can show it inline instead of as plain clickable text.
 *
 * Matches on file extension first (cheap, unambiguous), then falls back to
 * a short list of known image-serving hosts for extension-less URLs.
 */
private fun isLikelyImageUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (!isHttpUrl(trimmed)) {
        return false
    }
    if (IMAGE_EXTENSION_REGEX.containsMatchIn(trimmed)) return true
    return IMAGE_URL_HOST_HINTS.any { host -> trimmed.contains(host, ignoreCase = true) }
}

private fun isHttpUrl(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

private fun parseBlocks(
    node: Node,
    linkColor: Color,
    inlineCodeBg: Color,
): List<RenderableBlock> {
    val blocks = mutableListOf<RenderableBlock>()

    for (child in childrenOf(node)) {
        when (child) {
            is Paragraph -> {
                val chunks =
                    collectInlineChunks(
                        node = child,
                        linkColor = linkColor,
                        inlineCodeBg = inlineCodeBg,
                        baseStyle = SpanStyle(),
                        embedImages = true,
                    )
                blocks.addAll(chunks.toParagraphBlocks())
            }

            is Heading -> {
                val chunks =
                    collectInlineChunks(
                        node = child,
                        linkColor = linkColor,
                        inlineCodeBg = inlineCodeBg,
                        baseStyle = SpanStyle(),
                        embedImages = false,
                    )
                val text = chunks.toAnnotatedText()
                if (text.text.isNotBlank()) {
                    blocks.add(RenderableBlock.Heading(child.level, text))
                }
            }

            is FencedCodeBlock -> {
                blocks.add(RenderableBlock.CodeBlock(normalizedCodeLanguage(child.info), child.literal))
            }

            is IndentedCodeBlock -> {
                blocks.add(RenderableBlock.CodeBlock(null, child.literal))
            }

            is BlockQuote -> {
                val children = parseBlocks(child, linkColor, inlineCodeBg)
                if (children.isNotEmpty()) {
                    blocks.add(RenderableBlock.BlockQuote(children))
                }
            }

            is HtmlBlock -> {
                val plain = htmlToPlainText(child.literal).trim()
                if (plain.isNotEmpty()) {
                    blocks.addAll(textChunks(plain, SpanStyle(), embedImages = true).toParagraphBlocks())
                }
            }

            is BulletList -> {
                val items = mutableListOf<List<RenderableBlock>>()
                for (item in childrenOf(child)) {
                    if (item is ListItem) {
                        items.add(parseListItem(item, linkColor, inlineCodeBg))
                    }
                }
                if (items.isNotEmpty()) {
                    blocks.add(RenderableBlock.BulletList(items))
                }
            }

            is OrderedList -> {
                val items = mutableListOf<List<RenderableBlock>>()
                for (item in childrenOf(child)) {
                    if (item is ListItem) {
                        items.add(parseListItem(item, linkColor, inlineCodeBg))
                    }
                }
                if (items.isNotEmpty()) {
                    blocks.add(RenderableBlock.OrderedList(items, child.startNumber))
                }
            }

            is ThematicBreak -> {
                blocks.add(RenderableBlock.ThematicBreak)
            }

            is TableBlock -> {
                parseTableBlock(child, linkColor, inlineCodeBg)?.let { blocks.add(it) }
            }
        }
    }

    return blocks
}

/**
 * Parses a list item, turning a leading GFM-style task marker (`[ ]` / `[x]`)
 * into a visible checkbox glyph. The temporary literal rewrite is reverted so
 * the shared parsed AST stays unmodified.
 */
private fun parseListItem(
    item: ListItem,
    linkColor: Color,
    inlineCodeBg: Color,
): List<RenderableBlock> {
    val firstParagraph = item.firstChild as? Paragraph
    val firstText = firstParagraph?.firstChild as? Text
    val literal = firstText?.literal
    val match = literal?.let { TASK_LIST_MARKER_REGEX.find(it) }
    if (firstText == null || literal == null || match == null) {
        return parseBlocks(item, linkColor, inlineCodeBg)
    }
    val checkbox =
        if (match.groupValues[1].equals("x", ignoreCase = true)) {
            TASK_DONE_GLYPH
        } else {
            TASK_TODO_GLYPH
        }
    firstText.literal = checkbox + literal.substring(match.range.last + 1)
    return try {
        parseBlocks(item, linkColor, inlineCodeBg)
    } finally {
        firstText.literal = literal
    }
}

private fun parseTableBlock(
    tableBlock: Node,
    linkColor: Color,
    inlineCodeBg: Color,
): RenderableBlock.Table? {
    var headerNodes: List<TableCell>? = null
    var alignments: List<TableAlignment> = emptyList()
    val rows = mutableListOf<List<AnnotatedString>>()

    for (part in childrenOf(tableBlock)) {
        when (part) {
            is TableHead -> {
                for (row in childrenOf(part)) {
                    if (row is TableRow && headerNodes == null) {
                        val cells = childrenOf(row).filterIsInstance<TableCell>()
                        headerNodes = cells
                        alignments = cells.map { cell -> cell.alignment.toTableAlignment() }
                    }
                }
            }

            is TableBody -> {
                for (row in childrenOf(part)) {
                    if (row is TableRow) {
                        val cells =
                            childrenOf(row)
                                .filterIsInstance<TableCell>()
                                .map { cell -> buildTableCellText(cell, linkColor, inlineCodeBg) }
                        if (cells.isNotEmpty()) {
                            rows.add(cells)
                        }
                    }
                }
            }
        }
    }

    val headerCells = headerNodes ?: return null
    if (headerCells.isEmpty() && rows.isEmpty()) return null

    val headerText = headerCells.map { cell -> buildTableCellText(cell, linkColor, inlineCodeBg) }
    val columnCount = maxOf(headerText.size, rows.maxOfOrNull { it.size } ?: 0)
    if (columnCount == 0) return null

    val normalizedHeaders =
        List(columnCount) { index ->
            headerText.getOrElse(index) { AnnotatedString("") }
        }
    val normalizedRows =
        rows.map { row ->
            List(columnCount) { index ->
                row.getOrElse(index) { AnnotatedString("") }
            }
        }
    val normalizedAlignments =
        List(columnCount) { index ->
            alignments.getOrElse(index) { TableAlignment.START }
        }

    return RenderableBlock.Table(normalizedHeaders, normalizedRows, normalizedAlignments)
}

private fun buildTableCellText(
    cell: TableCell,
    linkColor: Color,
    inlineCodeBg: Color,
): AnnotatedString =
    collectInlineChunks(
        node = cell,
        linkColor = linkColor,
        inlineCodeBg = inlineCodeBg,
        baseStyle = SpanStyle(),
        embedImages = false,
    ).toAnnotatedText()

private fun TableCell.Alignment?.toTableAlignment(): TableAlignment =
    when (this) {
        TableCell.Alignment.CENTER -> TableAlignment.CENTER
        TableCell.Alignment.RIGHT -> TableAlignment.END
        else -> TableAlignment.START
    }

private fun normalizedCodeLanguage(info: String?): String? {
    val trimmed = info?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return trimmed.substringBefore(' ').substringBefore('\t').takeIf { it.isNotEmpty() }
}

private fun collectInlineChunks(
    node: Node,
    linkColor: Color,
    inlineCodeBg: Color,
    baseStyle: SpanStyle,
    embedImages: Boolean,
): List<InlineChunk> {
    val chunks = mutableListOf<InlineChunk>()
    var child = node.firstChild
    while (child != null) {
        chunks.addAll(collectInlineChunk(child, linkColor, inlineCodeBg, baseStyle, embedImages))
        child = child.next
    }
    return chunks
}

private fun collectInlineChunk(
    node: Node,
    linkColor: Color,
    inlineCodeBg: Color,
    baseStyle: SpanStyle,
    embedImages: Boolean,
): List<InlineChunk> =
    when (node) {
        is Text -> textChunks(node.literal, baseStyle, embedImages)

        is Code -> {
            val codeStyle =
                baseStyle.merge(
                    SpanStyle(
                        background = inlineCodeBg,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = CODE_FONT_SIZE_SP.sp,
                    ),
                )
            listOf(
                InlineChunk.Text(
                    buildAnnotatedString {
                        withStyle(codeStyle) {
                            append(node.literal)
                        }
                    },
                ),
            )
        }

        is Emphasis -> {
            collectInlineChunks(
                node = node,
                linkColor = linkColor,
                inlineCodeBg = inlineCodeBg,
                baseStyle = baseStyle.merge(SpanStyle(fontStyle = FontStyle.Italic)),
                embedImages = embedImages,
            )
        }

        is StrongEmphasis -> {
            collectInlineChunks(
                node = node,
                linkColor = linkColor,
                inlineCodeBg = inlineCodeBg,
                baseStyle = baseStyle.merge(SpanStyle(fontWeight = FontWeight.Bold)),
                embedImages = embedImages,
            )
        }

        is Link -> linkChunks(node, linkColor, inlineCodeBg, baseStyle, embedImages)

        is Image -> imageChunks(node, linkColor, baseStyle, embedImages)

        is SoftLineBreak -> listOf(styledText(" ", baseStyle))

        is HardLineBreak -> listOf(styledText("\n", baseStyle))

        is HtmlInline -> htmlInlineChunks(node.literal, baseStyle, linkColor, embedImages)

        else -> emptyList()
    }

/**
 * Renders inline raw HTML without dropping its visible content:
 * `<br>` becomes a newline, `<img src>` becomes an inline image/link,
 * and other tags are stripped while their surrounding text remains.
 */
private fun htmlInlineChunks(
    literal: String,
    baseStyle: SpanStyle,
    linkColor: Color,
    embedImages: Boolean,
): List<InlineChunk> {
    val imageMatch = HTML_IMAGE_REGEX.find(literal)
    if (imageMatch != null) {
        val src = imageMatch.groupValues[1].trim()
        val alt = HTML_ALT_REGEX.find(imageMatch.value)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (isHttpUrl(src)) {
            return if (embedImages) {
                listOf(InlineChunk.Image(url = src, alt = alt))
            } else {
                listOf(styledLinkChunk(alt.ifBlank { src }, src, baseStyle, linkColor))
            }
        }
    }
    if (HTML_BREAK_REGEX.matches(literal.trim())) {
        return listOf(styledText("\n", baseStyle))
    }
    if (HTML_TAG_REGEX.matches(literal.trim())) {
        return emptyList()
    }
    return listOf(styledText(htmlToPlainText(literal), baseStyle))
}

private fun htmlToPlainText(raw: String): String =
    raw
        .replace(HTML_IMAGE_REGEX) { match ->
            val src = match.groupValues[1].trim()
            val alt = HTML_ALT_REGEX.find(match.value)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            alt.ifBlank { src }
        }.replace(HTML_BREAK_REGEX, "\n")
        .replace(HTML_TAG_REGEX, "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")

private fun textChunks(
    literal: String,
    baseStyle: SpanStyle,
    embedImages: Boolean,
): List<InlineChunk> {
    if (literal.isEmpty()) return emptyList()

    val chunks = mutableListOf<InlineChunk>()
    var cursor = 0
    for (match in STRIKETHROUGH_REGEX.findAll(literal)) {
        if (match.range.first > cursor) {
            chunks.addAll(
                plainTextChunks(literal.substring(cursor, match.range.first), baseStyle, embedImages),
            )
        }
        chunks.add(
            styledText(
                match.groupValues[1],
                baseStyle.merge(SpanStyle(textDecoration = TextDecoration.LineThrough)),
            ),
        )
        cursor = match.range.last + 1
    }
    if (cursor < literal.length) {
        chunks.addAll(plainTextChunks(literal.substring(cursor), baseStyle, embedImages))
    }
    return chunks
}

private fun plainTextChunks(
    literal: String,
    baseStyle: SpanStyle,
    embedImages: Boolean,
): List<InlineChunk> {
    if (!embedImages) {
        return if (literal.isEmpty()) emptyList() else listOf(styledText(literal, baseStyle))
    }

    val chunks = mutableListOf<InlineChunk>()
    var cursor = 0
    for (match in BARE_URL_REGEX.findAll(literal)) {
        val candidate = match.value.trimEnd('.', ',', ')', ']', '>', '!', '?', ';', ':')
        if (!isLikelyImageUrl(candidate)) continue

        val matchStart = match.range.first
        if (matchStart > cursor) {
            chunks.add(styledText(literal.substring(cursor, matchStart), baseStyle))
        }
        chunks.add(InlineChunk.Image(url = candidate, alt = ""))
        cursor = match.range.last + 1
    }
    if (cursor < literal.length) {
        chunks.add(styledText(literal.substring(cursor), baseStyle))
    }
    return chunks
}

private fun imageChunks(
    node: Image,
    linkColor: Color,
    baseStyle: SpanStyle,
    embedImages: Boolean,
): List<InlineChunk> {
    val alt = plainText(node).trim()
    val destination = node.destination
    if (isHttpUrl(destination)) {
        if (embedImages) {
            return listOf(InlineChunk.Image(url = destination, alt = alt))
        }
        return listOf(styledLinkChunk(alt.ifBlank { destination }, destination, baseStyle, linkColor))
    }
    val label = if (alt.isBlank()) "[image]" else "[image: $alt]"
    return listOf(styledText(label, baseStyle))
}

private fun linkChunks(
    node: Link,
    linkColor: Color,
    inlineCodeBg: Color,
    baseStyle: SpanStyle,
    embedImages: Boolean,
): List<InlineChunk> {
    val destination = node.destination
    if (embedImages && isLikelyImageUrl(destination)) {
        return listOf(InlineChunk.Image(url = destination, alt = plainText(node).trim()))
    }

    val linkStyle =
        baseStyle.merge(
            SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline,
            ),
        )
    var children =
        collectInlineChunks(
            node = node,
            linkColor = linkColor,
            inlineCodeBg = inlineCodeBg,
            baseStyle = linkStyle,
            embedImages = embedImages,
        )
    children =
        children.map { chunk ->
            if (chunk is InlineChunk.Text && destination.isNotBlank()) {
                chunk.copy(text = chunk.text.withUrlAnnotation(destination))
            } else {
                chunk
            }
        }
    val hasContent =
        children.any { chunk ->
            chunk is InlineChunk.Image || (chunk is InlineChunk.Text && chunk.text.text.isNotEmpty())
        }
    if (!hasContent && destination.isNotBlank()) {
        children = children + styledLinkChunk(destination, destination, baseStyle, linkColor)
    }
    return children
}

private fun styledLinkChunk(
    label: String,
    destination: String,
    baseStyle: SpanStyle,
    linkColor: Color,
): InlineChunk.Text {
    val text =
        buildAnnotatedString {
            withStyle(
                baseStyle.merge(
                    SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                    ),
                ),
            ) {
                append(label)
            }
            addStringAnnotation(URL_TAG, destination, 0, length)
        }
    return InlineChunk.Text(text)
}

private fun styledText(
    text: String,
    style: SpanStyle,
): InlineChunk.Text =
    InlineChunk.Text(
        buildAnnotatedString {
            withStyle(style) {
                append(text)
            }
        },
    )

private fun AnnotatedString.withUrlAnnotation(url: String): AnnotatedString =
    buildAnnotatedString {
        append(this@withUrlAnnotation)
        if (length > 0) {
            addStringAnnotation(URL_TAG, url, 0, length)
        }
    }

private fun plainText(node: Node): String =
    buildString {
        appendPlainText(node)
    }

private fun StringBuilder.appendPlainText(node: Node) {
    var child = node.firstChild
    while (child != null) {
        when (child) {
            is Text -> append(child.literal)
            is Code -> append(child.literal)
            is SoftLineBreak -> append(' ')
            is HardLineBreak -> append('\n')
            else -> appendPlainText(child)
        }
        child = child.next
    }
}

private fun List<InlineChunk>.toParagraphBlocks(): List<RenderableBlock> {
    val blocks = mutableListOf<RenderableBlock>()
    var builder: AnnotatedString.Builder? = null
    var sawImage = false

    fun flush(trim: Boolean) {
        val current = builder ?: return
        builder = null
        var annotated = current.toAnnotatedString()
        if (trim && annotated.text.isNotEmpty()) {
            annotated = annotated.trimWhitespace()
        }
        if (annotated.text.isNotEmpty()) {
            blocks.add(RenderableBlock.Paragraph(annotated))
        }
    }

    for (chunk in this) {
        when (chunk) {
            is InlineChunk.Text -> {
                if (chunk.text.text.isNotEmpty()) {
                    val current = builder ?: AnnotatedString.Builder().also { builder = it }
                    current.append(chunk.text)
                }
            }

            is InlineChunk.Image -> {
                flush(trim = true)
                blocks.add(RenderableBlock.ImageBlock(chunk.url, chunk.alt))
                sawImage = true
            }
        }
    }
    flush(trim = sawImage)
    return blocks
}

private fun List<InlineChunk>.toAnnotatedText(): AnnotatedString =
    buildAnnotatedString {
        for (chunk in this@toAnnotatedText) {
            if (chunk is InlineChunk.Text) {
                append(chunk.text)
            }
        }
    }

private fun AnnotatedString.trimWhitespace(): AnnotatedString {
    val start = text.indexOfFirst { !it.isWhitespace() }
    if (start < 0) return AnnotatedString("")
    val end = text.indexOfLast { !it.isWhitespace() } + 1
    if (start == 0 && end == text.length) return this
    return subSequence(start, end)
}
