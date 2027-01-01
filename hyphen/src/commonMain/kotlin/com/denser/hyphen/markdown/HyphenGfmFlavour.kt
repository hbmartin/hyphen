package com.denser.hyphen.markdown

import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.flavours.commonmark.CommonMarkMarkerProcessor
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.flavours.gfm.HighlightDelimiterParser
import org.intellij.markdown.flavours.gfm.StrikeThroughDelimiterParser
import org.intellij.markdown.flavours.gfm.table.GitHubTableMarkerProvider
import org.intellij.markdown.parser.LookaheadText
import org.intellij.markdown.parser.MarkerProcessor
import org.intellij.markdown.parser.MarkerProcessorFactory
import org.intellij.markdown.parser.ProductionHolder
import org.intellij.markdown.parser.constraints.CommonMarkdownConstraints
import org.intellij.markdown.parser.constraints.MarkdownConstraints
import org.intellij.markdown.parser.constraints.getCharsEaten
import org.intellij.markdown.parser.markerblocks.MarkerBlockProvider
import org.intellij.markdown.parser.markerblocks.providers.CodeBlockProvider
import org.intellij.markdown.parser.markerblocks.providers.SetextHeaderProvider
import org.intellij.markdown.parser.sequentialparsers.EmphasisLikeParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParserManager
import org.intellij.markdown.parser.sequentialparsers.impl.AutolinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.BacktickParser
import org.intellij.markdown.parser.sequentialparsers.impl.EmphStrongDelimiterParser
import org.intellij.markdown.parser.sequentialparsers.impl.ImageParser
import org.intellij.markdown.parser.sequentialparsers.impl.InlineLinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.ReferenceLinkParser

internal class HyphenGfmFlavour : GFMFlavourDescriptor(
    useSafeLinks = false,
    absolutizeAnchorLinks = false,
) {
    override val markerProcessorFactory: MarkerProcessorFactory = object : MarkerProcessorFactory {
        override fun createMarkerProcessor(productionHolder: ProductionHolder): MarkerProcessor<*> {
            return HyphenMarkerProcessor(productionHolder)
        }
    }

    override val sequentialParserManager: SequentialParserManager = object : SequentialParserManager() {
        override fun getParserSequence(): List<SequentialParser> = listOf(
            BacktickParser(),
            ImageParser(),
            InlineLinkParser(),
            ReferenceLinkParser(),
            AutolinkParser(listOf(MarkdownTokenTypes.AUTOLINK, GFMTokenTypes.GFM_AUTOLINK)),
            EmphasisLikeParser(
                EmphStrongDelimiterParser(),
                StrikeThroughDelimiterParser(),
                HighlightDelimiterParser(),
            ),
        )
    }

    private class HyphenMarkerProcessor(
        productionHolder: ProductionHolder,
    ) : CommonMarkMarkerProcessor(productionHolder, HyphenConstraints.BASE) {

        private val providers: List<MarkerBlockProvider<StateInfo>> =
            super.getMarkerBlockProviders()
                .filterNot { it is CodeBlockProvider || it is SetextHeaderProvider } +
                GitHubTableMarkerProvider()

        override fun getMarkerBlockProviders(): List<MarkerBlockProvider<StateInfo>> = providers

        override fun populateConstraintsTokens(
            pos: LookaheadText.Position,
            constraints: MarkdownConstraints,
            productionHolder: ProductionHolder,
        ) {
            if (constraints !is HyphenConstraints || !constraints.hasCheckbox) {
                super.populateConstraintsTokens(pos, constraints, productionHolder)
                return
            }

            val line = pos.currentLine
            val eatenInLine = constraints.getCharsEaten(line)
            var bracketOffsetInLine = pos.offsetInCurrentLine
            while (bracketOffsetInLine < eatenInLine && line[bracketOffsetInLine] != '[') {
                bracketOffsetInLine++
            }

            val lineStartAbs = pos.offset - pos.offsetInCurrentLine
            val bracketAbs = lineStartAbs + bracketOffsetInLine
            val eatenEnd = minOf(lineStartAbs + eatenInLine, pos.nextLineOrEofOffset)

            // The tree builder throws on an empty node, so both tokens must cover at least one
            // character. A bracket outside the eaten range is not this item's checkbox.
            val markerToken = pos.offset until bracketAbs
            val checkboxToken = bracketAbs until eatenEnd
            if (bracketOffsetInLine >= eatenInLine ||
                markerToken.first >= markerToken.last ||
                checkboxToken.first >= checkboxToken.last
            ) {
                super.populateConstraintsTokens(pos, constraints, productionHolder)
                return
            }

            val markerTokenType = when (constraints.types.lastOrNull()) {
                '>' -> MarkdownTokenTypes.BLOCK_QUOTE
                '.', ')' -> MarkdownTokenTypes.LIST_NUMBER
                else -> MarkdownTokenTypes.LIST_BULLET
            }

            productionHolder.addProduction(
                listOf(
                    SequentialParser.Node(markerToken, markerTokenType),
                    SequentialParser.Node(checkboxToken, GFMTokenTypes.CHECK_BOX),
                )
            )
        }
    }
}

/**
 * List and quote markers, with GFM task list checkboxes.
 *
 * The parser library's own GFM constraints accept a checkbox that touches the list marker
 * (`-[ ] milk`). GFM reads that line as a paragraph, and the tokens the library then builds
 * for it are empty, which makes its tree builder throw. Here a checkbox counts only when
 * spaces separate it from the list marker and a space or the end of the line follows it.
 */
internal class HyphenConstraints private constructor(
    indents: IntArray,
    types: CharArray,
    isExplicit: BooleanArray,
    charsEaten: Int,
    val hasCheckbox: Boolean,
) : CommonMarkdownConstraints(indents, types, isExplicit, charsEaten) {

    override val base: CommonMarkdownConstraints
        get() = BASE

    override fun createNewConstraints(
        indents: IntArray,
        types: CharArray,
        isExplicit: BooleanArray,
        charsEaten: Int,
    ): CommonMarkdownConstraints {
        val last = types.size - 1
        val marked = types[last]
        val original = if (marked.code >= CHECKBOX_TYPE_SHIFT) (marked.code - CHECKBOX_TYPE_SHIFT).toChar() else marked
        types[last] = original
        return HyphenConstraints(indents, types, isExplicit, charsEaten, marked != original)
    }

    override fun fetchListMarker(pos: LookaheadText.Position): ListMarkerInfo? {
        val marker = super.fetchListMarker(pos) ?: return null

        val line = pos.currentLine
        val markerEnd = pos.offsetInCurrentLine + marker.markerLength
        var offset = markerEnd
        var columns = 0
        while (offset < line.length && (line[offset] == ' ' || line[offset] == '\t')) {
            columns += if (line[offset] == '\t') 4 - columns % 4 else 1
            offset++
        }

        val isCheckbox = columns in 1..4 &&
            offset + 3 <= line.length &&
            line[offset] == '[' &&
            line[offset + 2] == ']' &&
            (line[offset + 1] == 'x' || line[offset + 1] == 'X' || line[offset + 1] == ' ') &&
            (offset + 3 == line.length || line[offset + 3] == ' ' || line[offset + 3] == '\t')
        if (!isCheckbox) return marker

        return ListMarkerInfo(
            markerLength = offset + 3 - pos.offsetInCurrentLine,
            markerType = (marker.markerType.code + CHECKBOX_TYPE_SHIFT).toChar(),
            markerIndent = marker.markerLength,
        )
    }

    companion object {
        val BASE: HyphenConstraints = HyphenConstraints(IntArray(0), CharArray(0), BooleanArray(0), 0, false)

        // Marker types are ASCII punctuation, so a shifted type can never be mistaken for one.
        private const val CHECKBOX_TYPE_SHIFT = 100
    }
}

internal fun normalizeMarkdownInput(source: String): String {
    var needsNormalization = false
    var i = 0
    while (i < source.length) {
        var j = i
        while (j < source.length && (source[j] == ' ' || source[j] == '\t')) {
            j++
        }
        if (j + 1 < source.length &&
            source[j] == '•' &&
            (source[j + 1] == ' ' || source[j + 1] == '\u00A0')
        ) {
            needsNormalization = true
            break
        }
        while (i < source.length && source[i] != '\n') {
            if (source[i] == '\u00A0') {
                needsNormalization = true
                break
            }
            i++
        }
        if (needsNormalization) break
        i++
    }
    if (!needsNormalization) return source

    val chars = source.toCharArray()
    i = 0
    while (i < chars.size) {
        var j = i
        while (j < chars.size && (chars[j] == ' ' || chars[j] == '\t')) {
            j++
        }
        if (j + 1 < chars.size &&
            chars[j] == '•' &&
            (chars[j + 1] == ' ' || chars[j + 1] == '\u00A0')
        ) {
            chars[j] = '-'
        }
        while (i < chars.size && chars[i] != '\n') {
            if (chars[i] == '\u00A0') chars[i] = ' '
            i++
        }
        i++
    }
    return chars.concatToString()
}
