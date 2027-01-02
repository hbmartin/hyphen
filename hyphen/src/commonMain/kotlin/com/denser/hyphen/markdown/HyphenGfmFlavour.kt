package com.denser.hyphen.markdown

import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.flavours.commonmark.CommonMarkMarkerProcessor
import org.intellij.markdown.flavours.gfm.GFMElementTypes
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
import org.intellij.markdown.parser.sequentialparsers.DelimiterParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParser
import org.intellij.markdown.parser.sequentialparsers.TokensCache
import org.intellij.markdown.parser.sequentialparsers.SequentialParserManager
import org.intellij.markdown.parser.sequentialparsers.impl.AutolinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.BacktickParser
import org.intellij.markdown.parser.sequentialparsers.impl.EmphStrongDelimiterParser
import org.intellij.markdown.parser.sequentialparsers.impl.ImageParser
import org.intellij.markdown.parser.sequentialparsers.impl.InlineLinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.MathParser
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
            // Math before emphasis: the stars and underscores of `$a*b*c$` and `$x_i$`
            // are part of the formula, which is kept as it is written.
            MathParser(),
            ImageParser(),
            InlineLinkParser(),
            ReferenceLinkParser(),
            AutolinkParser(listOf(MarkdownTokenTypes.AUTOLINK, GFMTokenTypes.GFM_AUTOLINK)),
            EmphasisLikeParser(
                ClosesAfterEscapedMarker(EmphStrongDelimiterParser()) { marker -> marker == '*' },
                ClosesAfterEscapedMarker(WithFirstTilde(StrikeThroughDelimiterParser())) { true },
                ClosesAfterEscapedMarker(HighlightDelimiterParser()) { true },
            ),
        )
    }

    /**
     * The library's strikethrough parser, which never looks at the first marker of a
     * paragraph: `~~two~~` is found from its second tilde, and `~one~` at the start of a
     * paragraph is not found at all. This looks at that marker too.
     */
    private class WithFirstTilde(private val parser: DelimiterParser) : DelimiterParser() {
        override fun scan(tokens: TokensCache, iterator: TokensCache.Iterator, delimiters: MutableList<Info>): Int =
            parser.scan(tokens, iterator, delimiters)

        override fun process(
            tokens: TokensCache,
            iterator: TokensCache.Iterator,
            delimiters: MutableList<Info>,
            result: SequentialParser.ParsingResultBuilder,
        ) {
            parser.process(tokens, iterator, delimiters, result)
            val first = delimiters.firstOrNull() ?: return
            if (first.tokenType != GFMTokenTypes.TILDE || first.closerIndex == -1) return
            // Already part of a pair of tildes found from the second one.
            val second = delimiters.getOrNull(1)
            if (second != null && second.tokenType == GFMTokenTypes.TILDE && second.closerIndex != -1 &&
                EmphStrongDelimiterParser.areAdjacentSameMarkers(delimiters, 1, second.closerIndex)
            ) {
                return
            }
            val closer = delimiters[first.closerIndex]
            result.withNode(SequentialParser.Node(first.position..closer.position + 1, GFMElementTypes.STRIKETHROUGH))
        }
    }

    /**
     * A delimiter parser with one rule of the library put right.
     *
     * The library does not let a run of markers close a style when the character before
     * the run is the marker's own character. Markers that touch are one run, so that
     * character can only be one written with a backslash, and it is text: `**b\***` is
     * bold `b*`. The library read no bold in it at all, in a file and in what this editor
     * saves for a star typed at the end of bold text. Once the library has looked at such
     * a run, whether it opens and closes is worked out again by the rules of the
     * specification.
     *
     * @param splitsWords True for a marker that also works inside a word (`*`, not `_`).
     */
    private class ClosesAfterEscapedMarker(
        private val parser: DelimiterParser,
        private val splitsWords: (marker: Char) -> Boolean,
    ) : DelimiterParser() {
        override fun scan(tokens: TokensCache, iterator: TokensCache.Iterator, delimiters: MutableList<Info>): Int {
            val first = delimiters.size
            val steps = parser.scan(tokens, iterator, delimiters)
            if (steps == 0 || delimiters.size == first) return steps
            val marker = getType(iterator)
            // Only a run right after its own character, where that character is no marker.
            if (iterator.charLookup(-1) != marker || iterator.rawLookup(-1) == iterator.type) return steps

            var last = iterator
            repeat(steps - 1) { last = last.advance() }
            val leftFlanking = parser.isLeftFlankingRun(iterator, last)
            val rightFlanking = !parser.isWhitespace(iterator, -1) &&
                (!parser.isPunctuation(iterator, -1) || parser.isWhitespace(last, 1) || parser.isPunctuation(last, 1))
            val splits = splitsWords(marker)
            val canOpen = leftFlanking && (splits || !rightFlanking || parser.isPunctuation(iterator, -1))
            val canClose = rightFlanking && (splits || !leftFlanking || parser.isPunctuation(last, 1))
            for (index in first until delimiters.size) {
                delimiters[index].canOpen = canOpen
                delimiters[index].canClose = canClose
            }
            return steps
        }

        override fun process(
            tokens: TokensCache,
            iterator: TokensCache.Iterator,
            delimiters: MutableList<Info>,
            result: SequentialParser.ParsingResultBuilder,
        ) = parser.process(tokens, iterator, delimiters, result)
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

/**
 * The text the parser reads: a line that starts with the bullet character the editor draws
 * ("• ") is read as a list item. Every other character is the file's own and is left alone,
 * so the result has the same length and the same offsets as [source].
 */
internal fun normalizeMarkdownInput(source: String): String {
    if (source.indexOf('•') == -1) return source
    var chars: CharArray? = null
    var i = 0
    while (i < source.length) {
        var j = i
        while (j < source.length && (source[j] == ' ' || source[j] == '\t')) j++
        if (j + 1 < source.length && source[j] == '•' && source[j + 1] == ' ') {
            val array = chars ?: source.toCharArray().also { chars = it }
            array[j] = '-'
        }
        val lineEnd = source.indexOf('\n', j)
        i = if (lineEnd == -1) source.length else lineEnd + 1
    }
    return chars?.concatToString() ?: source
}
