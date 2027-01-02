package com.denser.hyphen.markdown

import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.model.StyleSets
import com.denser.hyphen.model.SpanOrigin
import com.denser.hyphen.model.TriggerConfig
import com.denser.hyphen.state.BlockStyleManager
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

internal object JetBrainsMarkdownEngine {

    private val flavour = HyphenGfmFlavour()
    private val parser = MarkdownParser(flavour, true, CancellationToken.NonCancellable)

    private val PASSTHROUGH_TYPES = setOf(
        MarkdownElementTypes.CODE_FENCE,
        GFMElementTypes.TABLE,
        MarkdownTokenTypes.HORIZONTAL_RULE,
        MarkdownElementTypes.IMAGE,
        MarkdownElementTypes.FULL_REFERENCE_LINK,
        MarkdownElementTypes.SHORT_REFERENCE_LINK,
        MarkdownElementTypes.LINK_DEFINITION,
        MarkdownElementTypes.HTML_BLOCK,
        // Math is kept as it is written and is not drawn: `$a*b*c$`, and `$$` around
        // the lines of a formula.
        GFMElementTypes.INLINE_MATH,
        GFMElementTypes.BLOCK_MATH,
    )

    /** Styles that can be written inside themselves. */
    private val NESTABLE_STYLES: Set<MarkupStyle> get() = StyleSets.nestable

    private val HEADING_STYLE_BY_TYPE = mapOf(
        MarkdownElementTypes.ATX_1 to MarkupStyle.H1,
        MarkdownElementTypes.ATX_2 to MarkupStyle.H2,
        MarkdownElementTypes.ATX_3 to MarkupStyle.H3,
        MarkdownElementTypes.ATX_4 to MarkupStyle.H4,
        MarkdownElementTypes.ATX_5 to MarkupStyle.H5,
        MarkdownElementTypes.ATX_6 to MarkupStyle.H6,
    )

    fun processIncremental(
        rawText: CharSequence,
        cursorPosition: Int,
        triggerConfigs: List<TriggerConfig>,
        parseRange: IntRange?,
        escapes: MarkdownProcessor.Escapes = MarkdownProcessor.Escapes.None,
    ): MarkdownProcessor.IncrementalResult? {
        if (rawText.isEmpty()) return null

        if (parseRange != null) {
            val rangeStart = parseRange.first.coerceIn(0, rawText.length)
            val rangeEnd = if (parseRange.isEmpty()) {
                rangeStart
            } else {
                (parseRange.last + 1).coerceIn(rangeStart, rawText.length)
            }
            val slice = rawText.substring(rangeStart, rangeEnd)
            val localCursor = (cursorPosition - rangeStart).coerceIn(0, slice.length)

            val localResult = process(
                slice, localCursor, triggerConfigs, parseRange = null, escapes.within(rangeStart, rangeEnd),
            ) ?: return null

            val shiftedSpans = localResult.newSpans.map { span ->
                span.copy(start = span.start + rangeStart, end = span.end + rangeStart)
            }
            val shiftedDeletions = localResult.rawDeletions.map { del ->
                (del.first + rangeStart)..(del.last + rangeStart)
            }
            return MarkdownProcessor.IncrementalResult(
                replaceStart = rangeStart,
                replaceEnd = rangeEnd,
                replacementText = localResult.cleanText,
                cleanLength = rawText.length - (rangeEnd - rangeStart) + localResult.cleanText.length,
                newSpans = shiftedSpans,
                newCursorPosition = localResult.newCursorPosition + rangeStart,
                explicitlyClosedStyles = localResult.explicitlyClosedStyles,
                rawDeletions = shiftedDeletions,
            )
        }

        val fullText = if (rawText is String) rawText else rawText.toString()
        val result = process(fullText, cursorPosition, triggerConfigs, parseRange = null, escapes) ?: return null
        return MarkdownProcessor.IncrementalResult(
            replaceStart = 0,
            replaceEnd = fullText.length,
            replacementText = result.cleanText,
            cleanLength = result.cleanText.length,
            newSpans = result.newSpans,
            newCursorPosition = result.newCursorPosition,
            explicitlyClosedStyles = result.explicitlyClosedStyles,
            rawDeletions = result.rawDeletions,
        )
    }

    fun process(
        rawText: String,
        cursorPosition: Int,
        triggerConfigs: List<TriggerConfig>,
        parseRange: IntRange?,
        escapes: MarkdownProcessor.Escapes = MarkdownProcessor.Escapes.None,
    ): MarkdownProcessor.ProcessResult? {
        if (rawText.isEmpty()) return null

        if (parseRange != null) {
            val inc = processIncremental(rawText, cursorPosition, triggerConfigs, parseRange, escapes)
                ?: return null
            return MarkdownProcessor.ProcessResult(
                cleanText = rawText.substring(0, inc.replaceStart) + inc.replacementText + rawText.substring(inc.replaceEnd),
                newSpans = inc.newSpans,
                newCursorPosition = inc.newCursorPosition,
                explicitlyClosedStyles = inc.explicitlyClosedStyles,
                rawDeletions = inc.rawDeletions,
            )
        }

        // The parser reads a copy in which the characters that came from escapes are
        // replaced by one that no rule reads as a marker. Everything else, and so every
        // piece of text that is kept, is taken from [rawText].
        val shieldedInput = shielded(normalizeMarkdownInput(rawText), escapes.shielded)
        // Front matter, wiki-links and comments are no Markdown: the parser reads a copy
        // in which they are text without a marker in it.
        val rawPieces = rawPiecesIn(shieldedInput, escapes)
        val rawRegions = rawPieces.regions
        val normalizedInput = masked(shieldedInput, rawRegions, rawPieces.frontMatter)
        val markers = markersOnTheDeepestLine(normalizedInput)
        if (markers > MAX_MARKERS_ON_A_LINE) throw MarkdownTooDeepException(markers)
        val root = parser.buildMarkdownTreeFromString(normalizedInput as CharSequence)

        val mentionSchemes = triggerConfigs.map { it.scheme }.toHashSet()
        val deletions = mutableListOf<IntRange>()
        val rawSpans = mutableListOf<MarkupStyleRange>()
        val closedStyles = mutableSetOf<MarkupStyle>()
        val excludedTriggerRanges = mutableListOf<IntRange>()

        val ctx = WalkContext(
            rawText = rawText,
            cursorPosition = cursorPosition,
            mentionSchemes = mentionSchemes,
            deletions = deletions,
            rawSpans = rawSpans,
            closedStyles = closedStyles,
            excludedTriggerRanges = excludedTriggerRanges,
            escapes = escapes,
        )

        walkTopLevelBlocks(root, ctx)
        linkEmailAddresses(ctx)
        takeRawRegions(ctx, rawRegions)

        if (triggerConfigs.isNotEmpty()) {
            TriggerMentionScanner.scan(
                rawText = rawText,
                cursorPosition = cursorPosition,
                mentionSchemes = mentionSchemes,
                triggerConfigs = triggerConfigs,
                excludedTriggerRanges = excludedTriggerRanges,
                deletions = deletions,
                rawSpans = rawSpans,
                closedStyles = closedStyles,
            )
        }

        val mergedDeletions = mergeNonOverlappingRanges(deletions)
        if (mergedDeletions.isEmpty() && rawSpans.isEmpty()) {
            return null
        }

        val cleanText = applyDeletions(rawText, mergedDeletions)
        val deletionMapper = MarkdownProcessor.DeletionMapper(mergedDeletions)
        // A style written inside the same style (`*a *b* c*`) is kept as its own span, with
        // its markers, so that it is saved as written. Spans arrive outermost first.
        val reach = HashMap<MarkupStyle, Int>()
        val cleanSpans = rawSpans.mapNotNull { span ->
            val cleanStart = deletionMapper.map(span.start, cleanText.length)
            val cleanEnd = deletionMapper.map(span.end, cleanText.length)
            if (cleanStart >= cleanEnd) return@mapNotNull null
            val origin = span.origin ?: return@mapNotNull span.copy(start = cleanStart, end = cleanEnd)

            val insideSameStyle = span.style in NESTABLE_STYLES && (reach[span.style] ?: -1) >= span.end
            if (span.style in NESTABLE_STYLES) reach[span.style] = maxOf(reach[span.style] ?: -1, span.end)
            // The editor's own markers need no record: a span without one is saved with them.
            // But markers are only written around a line end when the record says the file
            // had them so, and a style that starts or ends with a line end keeps its record.
            val kept = when {
                MarkdownSerializer.hasLineEndAtAnEdge(span.style, cleanText, cleanStart, cleanEnd) ->
                    origin.copy(aroundLineEnds = true)
                !insideSameStyle &&
                    origin == MarkdownSerializer.defaultMarkers(span.style, cleanText, cleanStart, cleanEnd) -> null
                else -> origin
            }
            span.copy(start = cleanStart, end = cleanEnd, origin = kept)
        }
        val cleanCursor = deletionMapper.map(cursorPosition, cleanText.length)

        return MarkdownProcessor.ProcessResult(
            cleanText = cleanText,
            newSpans = cleanSpans,
            newCursorPosition = cleanCursor,
            explicitlyClosedStyles = closedStyles,
            rawDeletions = mergedDeletions,
            blockStarts = topLevelBlockStarts(root),
        )
    }

    private class WalkContext(
        val rawText: String,
        val cursorPosition: Int,
        val mentionSchemes: Set<String>,
        val deletions: MutableList<IntRange>,
        val rawSpans: MutableList<MarkupStyleRange>,
        val closedStyles: MutableSet<MarkupStyle>,
        val excludedTriggerRanges: MutableList<IntRange>,
        /** Where a backslash before a punctuation character is an escape. */
        val escapes: MarkdownProcessor.Escapes = MarkdownProcessor.Escapes.None,
    ) {
        /** How many nodes deep the walk is. */
        var depth: Int = 0

        /** Above zero while the text of a link is being walked. */
        var insideLink: Int = 0

        /** The pieces of text that are only text, where e-mail addresses are looked for. */
        val plain = Stretches()

        /** The markers around the text between [innerStart] and [innerEnd], as written. */
        fun origin(outerStart: Int, innerStart: Int, innerEnd: Int, outerEnd: Int): SpanOrigin =
            SpanOrigin(rawText.substring(outerStart, innerStart), rawText.substring(innerEnd, outerEnd))

        /** Set when the block being walked nests deeper than [MAX_NESTING]. */
        var tooDeep: Boolean = false
    }

    /**
     * How many nodes deep the walk follows the tree. Real documents stay far below this: ten
     * nested lists holding styled text is about forty. A top-level block that nests deeper is
     * left exactly as written, with nothing styled and nothing hidden, so it shows as source
     * and saves unchanged. Without a limit, a line of a few thousand `>` overflows the stack.
     */
    internal const val MAX_NESTING = 100

    /**
     * How many quotes and list items one line may open. The parser keeps an array for
     * every level, each as long as the nesting is deep, so its memory grows with the
     * square of the depth. Measured on the JVM, for the parser alone: 16 MB at 2,000
     * markers, 97 MB at 5,000, 240 MB at 8,000; 25,000 on one line ran a heap of 4 GB
     * out. No note nests like that. A text that does is not given to the parser: the
     * read fails with [MarkdownTooDeepException], and the editor shows the text as it is.
     */
    internal const val MAX_MARKERS_ON_A_LINE = 2000

    /**
     * The largest number of quote and list markers that any line of [text] starts with.
     * Every `>`, every bullet and every number with its dot or bracket counts, with the
     * spaces between them. A rule written `- - -` counts as three, which is more than it
     * opens and does no harm.
     */
    internal fun markersOnTheDeepestLine(text: CharSequence): Int {
        val length = text.length
        var deepest = 0
        var i = 0
        while (i < length) {
            var markers = 0
            while (i < length) {
                val c = text[i]
                if (c == ' ' || c == '\t') {
                    i++
                } else if (c == '>') {
                    markers++
                    i++
                } else if ((c == '-' || c == '+' || c == '*') && endsMarker(text, i + 1)) {
                    markers++
                    i++
                } else if (c in '0'..'9') {
                    var end = i
                    while (end < length && text[end] in '0'..'9') end++
                    if (end >= length || (text[end] != '.' && text[end] != ')') || !endsMarker(text, end + 1)) break
                    markers++
                    i = end + 1
                } else {
                    break
                }
            }
            if (markers > deepest) deepest = markers
            while (i < length && text[i] != '\n') i++
            i++
        }
        return deepest
    }

    /** True when a list marker that ends before [index] has a space, a line end or nothing after it. */
    private fun endsMarker(text: CharSequence, index: Int): Boolean =
        index >= text.length || text[index] == ' ' || text[index] == '\t' || text[index] == '\n'

    /**
     * Walks each top-level block on its own. A block that turns out to nest too deeply is
     * undone as a whole: styling only its outer levels would save text whose nesting differs
     * from the file's, and that text would be read differently the next time it is opened.
     */
    private fun walkTopLevelBlocks(root: ASTNode, ctx: WalkContext) {
        for (block in root.children) {
            val deletionsBefore = ctx.deletions.size
            val spansBefore = ctx.rawSpans.size
            val excludedBefore = ctx.excludedTriggerRanges.size
            val plainBefore = ctx.plain.mark()
            val closedBefore: Set<MarkupStyle> =
                if (ctx.closedStyles.isEmpty()) emptySet() else ctx.closedStyles.toSet()

            ctx.depth = 1
            ctx.tooDeep = false
            walkNode(block, ctx, inBlockQuote = false, parentType = root.type)

            if (ctx.tooDeep) {
                truncate(ctx.deletions, deletionsBefore)
                truncate(ctx.rawSpans, spansBefore)
                truncate(ctx.excludedTriggerRanges, excludedBefore)
                ctx.plain.backTo(plainBefore)
                ctx.closedStyles.retainAll(closedBefore)
                if (block.startOffset < block.endOffset) {
                    ctx.excludedTriggerRanges += block.startOffset until block.endOffset
                }
            }
        }
        ctx.tooDeep = false
    }

    /**
     * Where [text] can be cut between two top-level blocks: the start of every block but
     * the first, left out where the block before it ends in a block that is still open.
     * Only the blocks are read, not the text inside them, which takes a fraction of the
     * time of reading the file.
     *
     * A code fence inside a list item that is never closed ends where the item ends. Read
     * on its own it would go on to the end of the text, so the text after such a block is
     * not offered as a place to cut.
     */
    fun cutPlaces(text: String, opensNote: Boolean = true): List<Int> {
        if (text.isEmpty()) return emptyList()
        val normalized = normalizeMarkdownInput(text)
        val pieces = rawPiecesIn(
            normalized,
            if (opensNote) MarkdownProcessor.Escapes.FromFile.atNoteStart() else MarkdownProcessor.Escapes.FromFile,
        )
        val regions = pieces.regions
        val root = parser.parse(
            MarkdownElementTypes.MARKDOWN_FILE, masked(normalized, regions, pieces.frontMatter), parseInlines = false,
        )
        val places = ArrayList<Int>()
        var previous: ASTNode? = null
        for (child in root.children) {
            val type = child.type
            if (type == MarkdownTokenTypes.EOL || type == MarkdownTokenTypes.WHITE_SPACE) continue
            if (child.startOffset >= child.endOffset) continue
            val before = previous
            if (before != null && !endsInOpenBlock(before, text) && !RawRegions.holdsInside(regions, child.startOffset)) {
                places.add(child.startOffset)
            }
            previous = child
        }
        return places
    }

    private fun endsInOpenBlock(block: ASTNode, text: String): Boolean {
        var node = block
        var depth = 0
        while (depth++ < MAX_NESTING * 2) {
            when (node.type) {
                // A quote ends at the first empty line, and whatever is open inside it with it.
                MarkdownElementTypes.BLOCK_QUOTE -> return false
                MarkdownElementTypes.CODE_FENCE -> return node.children.none { it.type == MarkdownTokenTypes.CODE_FENCE_END }
                MarkdownElementTypes.HTML_BLOCK -> return isOpenHtml(text.substring(node.startOffset, node.endOffset))
            }
            node = node.children.lastOrNull {
                it.type != MarkdownTokenTypes.EOL && it.type != MarkdownTokenTypes.WHITE_SPACE && it.startOffset < it.endOffset
            } ?: return false
        }
        return true
    }

    /** True for an HTML block of a kind that an empty line does not end, with its end missing. */
    private fun isOpenHtml(html: String): Boolean {
        val lower = html.trimStart().lowercase()
        fun opens(tag: String): Boolean =
            lower.startsWith("<$tag") && (lower.length == tag.length + 1 || !lower[tag.length + 1].isLetterOrDigit())
        return when {
            lower.startsWith("<!--") -> "-->" !in lower
            lower.startsWith("<?") -> "?>" !in lower
            lower.startsWith("<![cdata[") -> "]]>" !in lower
            lower.startsWith("<!") -> '>' !in lower
            opens("script") -> "</script>" !in lower
            opens("pre") -> "</pre>" !in lower
            opens("style") -> "</style>" !in lower
            opens("textarea") -> "</textarea>" !in lower
            else -> false
        }
    }

    /** Where each top-level block starts: every child of the file that is not a line end or blank space. */
    private fun topLevelBlockStarts(root: ASTNode): List<Int> {
        val starts = ArrayList<Int>()
        for (child in root.children) {
            val type = child.type
            if (type == MarkdownTokenTypes.EOL || type == MarkdownTokenTypes.WHITE_SPACE) continue
            if (child.startOffset < child.endOffset) starts.add(child.startOffset)
        }
        return starts
    }

    private fun <T> truncate(list: MutableList<T>, size: Int) {
        while (list.size > size) list.removeAt(list.size - 1)
    }

    private fun walkNode(
        node: ASTNode,
        ctx: WalkContext,
        inBlockQuote: Boolean,
        parentType: IElementType?,
    ) {
        if (ctx.tooDeep) return
        if (ctx.depth >= MAX_NESTING) {
            ctx.tooDeep = true
            return
        }
        ctx.depth++
        walkNodeAtDepth(node, ctx, inBlockQuote, parentType)
        ctx.depth--
    }

    private fun walkNodeAtDepth(
        node: ASTNode,
        ctx: WalkContext,
        inBlockQuote: Boolean,
        parentType: IElementType?,
    ) {
        val type = node.type

        if (type in PASSTHROUGH_TYPES) {
            emitPassthrough(ctx, node.startOffset, node.endOffset)
            return
        }

        if (ctx.escapes.readsSomewhere &&
            (type == MarkdownTokenTypes.TEXT || type == MarkdownTokenTypes.ESCAPED_BACKTICKS)
        ) {
            readEscapes(node, ctx)
            return
        }

        when (type) {
            MarkdownElementTypes.STRONG ->
                if (handleDelimited(node, ctx, 2, MarkupStyle.Bold, inBlockQuote, checkUnmatched = true)) return

            MarkdownElementTypes.EMPH ->
                if (handleDelimited(node, ctx, 1, MarkupStyle.Italic, inBlockQuote, checkUnmatched = true)) return

            GFMElementTypes.STRIKETHROUGH -> if (handleStrikethrough(node, ctx, inBlockQuote)) return

            GFMElementTypes.HIGHLIGHT ->
                if (handleDelimited(node, ctx, 2, MarkupStyle.Highlight, inBlockQuote)) return

            MarkdownElementTypes.CODE_SPAN -> {
                handleCodeSpan(node, ctx)
                return
            }

            MarkdownElementTypes.INLINE_LINK -> {
                handleInlineLink(node, ctx, inBlockQuote)
                return
            }

            MarkdownElementTypes.AUTOLINK -> {
                handleExplicitAutolink(node, ctx)
                return
            }

            GFMTokenTypes.GFM_AUTOLINK -> {
                handleGfmAutolink(node, ctx)
                return
            }

            MarkdownTokenTypes.EMAIL_AUTOLINK -> if (handleEmailInBrackets(node, ctx)) return

            // Text, and a `*` or `_` that is no marker here: `a_b@example.com`.
            MarkdownTokenTypes.TEXT, MarkdownTokenTypes.EMPH -> {
                notePlain(ctx, node.startOffset, node.endOffset)
                return
            }

            in HEADING_STYLE_BY_TYPE -> {
                val headingStyle = HEADING_STYLE_BY_TYPE.getValue(type)
                // A heading in a quote is a heading where its line is drawn as a quote,
                // which is where the `>` starts the line. Anywhere else the line is shown
                // as it is written, hashes and all.
                if (!inBlockQuote || isHeadingPlaceInQuote(ctx.rawText, node.startOffset)) {
                    handleAtxHeading(node, headingStyle, ctx, inBlockQuote)
                } else {
                    node.children.forEach { child ->
                        if (child.type == MarkdownTokenTypes.ATX_CONTENT) {
                            pairUnderlineTagsInBlock(child, ctx)
                        }
                        walkNode(child, ctx, inBlockQuote = true, parentType = type)
                    }
                }
                return
            }

            MarkdownElementTypes.BLOCK_QUOTE -> {
                handleBlockQuote(node, ctx)
                return
            }

            MarkdownElementTypes.LIST_ITEM -> {
                handleListItem(node, ctx, inBlockQuote, parentType)
                return
            }

            MarkdownElementTypes.PARAGRAPH -> {
                if (!inBlockQuote && parentType != MarkdownElementTypes.LIST_ITEM) {
                    detectDeepIndentedListLines(node, ctx)
                }
                pairUnderlineTagsInBlock(node, ctx)
            }

            GFMTokenTypes.CELL -> {
                pairUnderlineTagsInBlock(node, ctx)
            }
        }

        for (child in node.children) {
            walkNode(child, ctx, inBlockQuote = inBlockQuote, parentType = type)
        }
    }

    /**
     * Takes the backslash of every escape out of a piece of plain text, and marks the
     * character after it. Only text reaches this: code, addresses, HTML and raw blocks are
     * handled before their text is walked, and a backslash in those is a backslash.
     */
    private fun readEscapes(node: ASTNode, ctx: WalkContext) {
        val text = ctx.rawText
        val end = node.endOffset
        var i = node.startOffset
        var plainFrom = i
        while (i < end - 1) {
            if (text[i] == '\\' && MarkdownProcessor.isEscapable(text[i + 1]) && ctx.escapes.readsAt(i)) {
                addDeletion(ctx, i, i + 1)
                ctx.rawSpans += MarkupStyleRange(MarkupStyle.Escaped, i + 1, i + 2)
                notePlain(ctx, plainFrom, i)
                i += 2
                plainFrom = i
            } else {
                i++
            }
        }
        notePlain(ctx, plainFrom, end)
    }

    /** [text] with the character at each of [places] replaced by one that is never a marker. */
    private fun shielded(text: String, places: IntArray): String {
        if (places.isEmpty()) return text
        val chars = text.toCharArray()
        for (place in places) {
            if (place in chars.indices && chars[place] != '\n') chars[place] = SHIELD
        }
        return chars.concatToString()
    }

    /** Stands in for an escaped character while the editor's own text is read: a letter to every rule. */
    private const val SHIELD = '\uE000'

    /**
     * Stands in for the first and the last character of a raw piece while the text around
     * it is read: punctuation that is no marker, as the brackets of `[[Page]]` and the
     * percent signs of a comment are. Bold that ends right before a wiki-link ends there.
     */
    private const val PIECE_EDGE = ','

    /**
     * @property regions The raw pieces as start and end pairs in rising order.
     * @property frontMatter Whether the first of them is front matter.
     * @property openComment Whether a `%%` is left with no other after it.
     */
    private class RawPieces(val regions: IntArray, val frontMatter: Boolean, val openComment: Boolean)

    private val NO_PIECES = RawPieces(IntArray(0), frontMatter = false, openComment = false)

    private val NO_REGIONS = IntArray(0)

    /** After this many comments of several lines, the blocks are not read again for the next one. */
    private const val MAX_BLOCK_READINGS = 16

    /** The pieces of [text] that are no Markdown and are kept as written (see [RawRegions]). */
    private fun rawPiecesIn(text: String, escapes: MarkdownProcessor.Escapes): RawPieces {
        val frontMatter = if (escapes.opensNote) RawRegions.frontMatterEnd(text) else -1
        val others = RawRegions.mayHoldOne(text)
        if (frontMatter == -1 && !others) return NO_PIECES
        val found = ArrayList<Int>()
        var from = 0
        var current = text
        var open = false
        if (frontMatter != -1) {
            found.add(0)
            found.add(frontMatter)
            from = frontMatter
            if (others) current = masked(text, intArrayOf(0, frontMatter), frontMatter = true)
        }
        if (others) {
            var readings = 0
            while (true) {
                val code = if (RawRegions.mayHoldCodeBlocks(current)) codeBlocksOf(current) else NO_REGIONS
                val before = found.size
                val stopped = RawRegions.scan(current, from, code, escapes::readsAt, found, stopAfterLines = readings < MAX_BLOCK_READINGS)
                if (stopped < 0) {
                    open = stopped == RawRegions.DONE_OPEN
                    break
                }
                current = masked(current, IntArray(found.size - before) { found[before + it] }, frontMatter = false)
                from = stopped
                readings++
            }
        }
        return RawPieces(found.toIntArray(), frontMatter != -1, open)
    }

    /**
     * True when [text] has a `%%` in it that starts a comment as soon as another `%%`
     * follows it: text added after [text] could close it.
     */
    fun hasOpenComment(text: String, escapes: MarkdownProcessor.Escapes): Boolean {
        if (text.indexOf("%%") == -1) return false
        return rawPiecesIn(shielded(normalizeMarkdownInput(text), escapes.shielded), escapes).openComment
    }

    /** The code blocks of [text], fenced and indented, as start and end pairs in rising order. */
    private fun codeBlocksOf(text: String): IntArray {
        val root = parser.parse(MarkdownElementTypes.MARKDOWN_FILE, text, parseInlines = false)
        val blocks = ArrayList<Int>()
        val pending = ArrayDeque<ASTNode>()
        pending.addLast(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            val type = node.type
            if (type == MarkdownElementTypes.CODE_FENCE || type == MarkdownElementTypes.CODE_BLOCK) {
                blocks.add(node.startOffset)
                blocks.add(node.endOffset)
                continue
            }
            if (type == MarkdownElementTypes.MARKDOWN_FILE || type == MarkdownElementTypes.BLOCK_QUOTE ||
                type == MarkdownElementTypes.UNORDERED_LIST || type == MarkdownElementTypes.ORDERED_LIST ||
                type == MarkdownElementTypes.LIST_ITEM
            ) {
                // Last first, so that the blocks come off the stack in the order of the text.
                val children = node.children
                for (index in children.indices.reversed()) pending.addLast(children[index])
            }
        }
        return blocks.toIntArray()
    }

    /**
     * [text] as the parser is to read it around [regions]: nothing inside a region is a
     * marker, its two ends are punctuation, and front matter is a block of its own.
     *
     * Front matter is given to the parser as a code fence, which is the block that ends
     * where it is told to and lets the line after it start a block of its own.
     */
    private fun masked(text: String, regions: IntArray, frontMatter: Boolean): String {
        if (regions.isEmpty()) return text
        val chars = text.toCharArray()
        var i = 0
        if (frontMatter) {
            val end = regions[1].coerceAtMost(chars.size)
            var firstEnd = 0
            while (firstEnd < end && chars[firstEnd] != '\n') firstEnd++
            var lastStart = end
            while (lastStart > 0 && chars[lastStart - 1] != '\n') lastStart--
            for (place in firstEnd until lastStart) if (chars[place] != '\n') chars[place] = SHIELD
            for (place in 0 until 3) {
                chars[place] = '`'
                chars[lastStart + place] = '`'
            }
            i = 2
        }
        while (i < regions.size) {
            val start = regions[i]
            val end = regions[i + 1].coerceAtMost(chars.size)
            for (place in start until end) if (chars[place] != '\n') chars[place] = SHIELD
            if (end - start >= 2) {
                chars[start] = PIECE_EDGE
                chars[end - 1] = PIECE_EDGE
            }
            i += 2
        }
        return chars.concatToString()
    }

    /**
     * Makes each of [regions] a raw block, and drops what reading made of the text inside
     * it. A raw block the parser found that holds a region keeps it; one that only
     * overlaps it is joined with it.
     */
    private fun takeRawRegions(ctx: WalkContext, regions: IntArray) {
        var i = 0
        while (i < regions.size) {
            var start = regions[i]
            var end = regions[i + 1]
            i += 2
            if (ctx.rawSpans.any { it.style is MarkupStyle.Passthrough && it.start <= start && it.end >= end }) continue
            for (span in ctx.rawSpans) {
                if (span.style is MarkupStyle.Passthrough && span.start < end && span.end > start) {
                    start = minOf(start, span.start)
                    end = maxOf(end, span.end)
                }
            }
            // What lies inside it. A style over exactly the region is one around it: the
            // heading of `# [[Page]]`, the bold of `**[[Page]]**`.
            ctx.rawSpans.removeAll {
                it.start >= start && it.end <= end &&
                    (it.style is MarkupStyle.Passthrough || it.start != start || it.end != end)
            }
            ctx.deletions.removeAll { it.first >= start && it.last < end }
            ctx.rawSpans += MarkupStyleRange(MarkupStyle.Passthrough(ctx.rawText.substring(start, end)), start, end)
            ctx.excludedTriggerRanges += start until end
        }
    }

    private fun emitPassthrough(ctx: WalkContext, start: Int, end: Int) {
        if (start >= end) return
        ctx.rawSpans += MarkupStyleRange(
            style = MarkupStyle.Passthrough(ctx.rawText.substring(start, end)),
            start = start,
            end = end,
        )
        ctx.excludedTriggerRanges += start until end
    }

    private fun handleDelimited(
        node: ASTNode,
        ctx: WalkContext,
        markerLen: Int,
        style: MarkupStyle,
        inBlockQuote: Boolean,
        checkUnmatched: Boolean = false,
        requiredMarker: String? = null,
    ): Boolean {
        val start = node.startOffset
        val end = node.endOffset
        if (end - start <= markerLen * 2) return false
        if (checkUnmatched && start > 0 && ctx.rawText[start - 1] == ctx.rawText[start] && ctx.cursorPosition == end) {
            return false
        }
        if (requiredMarker != null &&
            (!ctx.rawText.startsWith(requiredMarker, start) || !ctx.rawText.startsWith(requiredMarker, end - markerLen))
        ) {
            return false
        }

        val innerStart = start + markerLen
        val innerEnd = end - markerLen
        addDeletion(ctx, start, innerStart)
        addDeletion(ctx, innerEnd, end)
        ctx.rawSpans += MarkupStyleRange(style, innerStart, innerEnd, ctx.origin(start, innerStart, innerEnd, end))
        if (ctx.cursorPosition == end) ctx.closedStyles += style
        walkChildrenInRange(node, ctx, innerStart, innerEnd, inBlockQuote)
        return true
    }

    /**
     * Struck text, written with two tildes on each side or, as GitHub also reads it, with
     * one. The two sides must be alike: `~a~~` and `~~a~` are not struck.
     */
    private fun handleStrikethrough(node: ASTNode, ctx: WalkContext, inBlockQuote: Boolean): Boolean {
        val text = ctx.rawText
        val start = node.startOffset
        val end = node.endOffset
        if (text.startsWith("~~", start)) {
            return handleDelimited(node, ctx, 2, MarkupStyle.Strikethrough, inBlockQuote, requiredMarker = "~~")
        }
        if (end - start <= 2 || text[end - 2] == '~') return false
        if ((start > 0 && text[start - 1] == '~') || (end < text.length && text[end] == '~')) return false
        return handleDelimited(node, ctx, 1, MarkupStyle.Strikethrough, inBlockQuote)
    }

    private fun walkChildrenInRange(
        node: ASTNode,
        ctx: WalkContext,
        start: Int,
        end: Int,
        inBlockQuote: Boolean,
        parentType: IElementType = node.type,
    ) {
        for (child in node.children) {
            if (child.endOffset <= start || child.startOffset >= end) continue
            walkNode(child, ctx, inBlockQuote = inBlockQuote, parentType = parentType)
        }
    }

    private fun handleCodeSpan(node: ASTNode, ctx: WalkContext) {
        val start = node.startOffset
        val end = node.endOffset
        ctx.excludedTriggerRanges += start until end

        var openTicks = 0
        while (start + openTicks < end && ctx.rawText[start + openTicks] == '`') {
            openTicks++
        }
        var closeTicks = 0
        while (end - closeTicks - 1 >= start + openTicks && ctx.rawText[end - closeTicks - 1] == '`') {
            closeTicks++
        }
        if (openTicks == 0 || closeTicks != openTicks) return

        var innerStart = start + openTicks
        var innerEnd = end - closeTicks
        if (innerStart >= innerEnd) return

        // CommonMark 6.1: trim single space padding around backtick content
        if (innerEnd - innerStart >= 2 &&
            ctx.rawText[innerStart] == ' ' &&
            ctx.rawText[innerEnd - 1] == ' ' &&
            (innerStart until innerEnd).any { ctx.rawText[it] != ' ' }
        ) {
            innerStart++
            innerEnd--
        }

        addDeletion(ctx, start, innerStart)
        addDeletion(ctx, innerEnd, end)
        ctx.rawSpans += MarkupStyleRange(
            MarkupStyle.InlineCode, innerStart, innerEnd, ctx.origin(start, innerStart, innerEnd, end),
        )
        if (ctx.cursorPosition == end) ctx.closedStyles += MarkupStyle.InlineCode
    }

    /**
     * True when everything before [offset] on its line is quote markers and the spaces
     * that go with them, starting with a `>` the editor draws as a quote.
     */
    private fun startsAfterQuoteMarkers(text: String, offset: Int): Boolean {
        val lineStart = BlockStyleManager.lineStartAt(text, offset)
        val lead = BlockStyleManager.quoteLeadLength(text, lineStart, BlockStyleManager.lineEndAt(text, lineStart))
        return lead > 0 && lineStart + lead + BlockStyleManager.leadingIndentLength(text, lineStart + lead, offset) == offset
    }

    /**
     * True when a heading at [offset] in a quote is where the editor puts one: right after
     * the quote's markers, or right after the marker of a list item that follows them.
     * With spaces before its hashes it is shown as it is written.
     */
    private fun isHeadingPlaceInQuote(text: String, offset: Int): Boolean {
        val lineStart = BlockStyleManager.lineStartAt(text, offset)
        val lineEnd = BlockStyleManager.lineEndAt(text, lineStart)
        val lead = BlockStyleManager.quoteLeadLength(text, lineStart, lineEnd)
        if (lead == 0) return false
        val after = lineStart + lead
        if (after == offset) return true
        val item = after + BlockStyleManager.leadingIndentLength(text, after, offset)
        val prefix = BlockStyleManager.listPrefix(text, item, lineEnd) ?: return false
        return item + prefix.length == offset
    }

    private fun handleAtxHeading(node: ASTNode, headingStyle: MarkupStyle, ctx: WalkContext, inBlockQuote: Boolean = false) {
        val start = node.startOffset
        val end = node.endOffset
        val atxHeader = node.children.firstOrNull { it.type == MarkdownTokenTypes.ATX_HEADER } ?: return

        var firstInk = atxHeader.endOffset
        while (firstInk < end && isHeadingSepChar(ctx.rawText[firstInk])) {
            firstInk++
        }

        var contentEnd = end
        while (contentEnd > firstInk && isHeadingSepChar(ctx.rawText[contentEnd - 1])) {
            contentEnd--
        }

        if (firstInk >= contentEnd) {
            ctx.excludedTriggerRanges += start until end
            return
        }
        // The marker is the hashes and the one space after them. More spaces than that are
        // kept as text, like the spaces at the end of the line: a heading that starts with
        // a space in the editor (one typed there, or left by Enter in the middle of a
        // heading) is then the same heading when the file is opened again.
        val contentStart = minOf(atxHeader.endOffset + 1, firstInk)

        val effectiveEnd = trimTrailingAtxHashes(ctx.rawText, contentStart, end)

        addDeletion(ctx, start, contentStart)
        if (effectiveEnd < end) {
            addDeletion(ctx, effectiveEnd, end)
        }
        ctx.rawSpans += MarkupStyleRange(
            headingStyle, contentStart, effectiveEnd, ctx.origin(start, contentStart, effectiveEnd, end),
        )

        val atxContent = node.children.firstOrNull { it.type == MarkdownTokenTypes.ATX_CONTENT }
        if (atxContent != null) {
            pairUnderlineTagsInBlock(atxContent, ctx)
            walkChildrenInRange(atxContent, ctx, contentStart, effectiveEnd, inBlockQuote, parentType = node.type)
        }
    }

    private fun trimTrailingAtxHashes(text: String, contentStart: Int, lineEnd: Int): Int {
        var pos = lineEnd
        while (pos > contentStart && isHeadingSepChar(text[pos - 1])) {
            pos--
        }
        val hashEnd = pos
        while (pos > contentStart && text[pos - 1] == '#') {
            pos--
        }
        if (pos < hashEnd && (pos == contentStart || isHeadingSepChar(text[pos - 1]))) {
            var beforeHashes = pos
            while (beforeHashes > contentStart && isHeadingSepChar(text[beforeHashes - 1])) {
                beforeHashes--
            }
            if (beforeHashes > contentStart) {
                // One space belongs to the closing hashes; more than that is text, as at
                // the start of the heading.
                return pos - 1
            }
        }
        return lineEnd
    }

    private fun handleInlineLink(node: ASTNode, ctx: WalkContext, inBlockQuote: Boolean) {
        val linkText = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT } ?: return
        if (containsNodeType(linkText, MarkdownElementTypes.IMAGE)) {
            emitPassthrough(ctx, node.startOffset, node.endOffset)
            return
        }

        val innerStart = linkText.startOffset + 1
        val innerEnd = linkText.endOffset - 1
        if (innerStart >= innerEnd) {
            ctx.excludedTriggerRanges += node.startOffset until node.endOffset
            return
        }

        val destNode = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_DESTINATION }
        val rawDest = destNode?.let { ctx.rawText.substring(it.startOffset, it.endOffset) } ?: ""
        val cleanDest = cleanLinkDestination(rawDest)

        ctx.excludedTriggerRanges += node.startOffset until node.endOffset
        addDeletion(ctx, linkText.startOffset, innerStart)
        addDeletion(ctx, innerEnd, node.endOffset)

        val mention = TriggerMentionScanner.parseMentionDestination(
            cleanDest,
            ctx.rawText.substring(innerStart, innerEnd),
            ctx.mentionSchemes,
        )
        if (mention != null) {
            ctx.rawSpans += MarkupStyleRange(mention, innerStart, innerEnd)
            if (ctx.cursorPosition == node.endOffset) ctx.closedStyles += mention
        } else {
            val linkStyle = MarkupStyle.Link(cleanDest)
            ctx.rawSpans += MarkupStyleRange(
                linkStyle, innerStart, innerEnd,
                ctx.origin(linkText.startOffset, innerStart, innerEnd, node.endOffset),
            )
            if (ctx.cursorPosition == node.endOffset) ctx.closedStyles += linkStyle
            ctx.insideLink++
            try {
                walkChildrenInRange(linkText, ctx, innerStart, innerEnd, inBlockQuote)
            } finally {
                ctx.insideLink--
            }
        }
    }

    private fun handleExplicitAutolink(node: ASTNode, ctx: WalkContext) {
        val start = node.startOffset
        val end = node.endOffset
        ctx.excludedTriggerRanges += start until end
        if (end - start <= 2) return

        val url = ctx.rawText.substring(start + 1, end - 1)
        if (!isSupportedUrlScheme(url)) return

        addDeletion(ctx, start, start + 1)
        addDeletion(ctx, end - 1, end)
        val style = MarkupStyle.Link(url)
        ctx.rawSpans += MarkupStyleRange(style, start + 1, end - 1, ctx.origin(start, start + 1, end - 1, end))
        if (ctx.cursorPosition == end) ctx.closedStyles += style
    }

    private fun handleGfmAutolink(node: ASTNode, ctx: WalkContext) {
        val start = node.startOffset
        val end = node.endOffset
        ctx.excludedTriggerRanges += start until end
        // An address inside a link's text is that link's text, not a second link.
        if (ctx.insideLink > 0) return
        // `www.example.com` goes to `http://www.example.com`; the text stays as written.
        // Other schemes (`ftp://`) are text.
        val url = Addresses.bareAddressOf(ctx.rawText, start, end) ?: return
        ctx.rawSpans += MarkupStyleRange(MarkupStyle.Link(url), start, end)
    }

    /** `<user@example.com>`: the address without its brackets, as a link that writes mail. */
    private fun handleEmailInBrackets(node: ASTNode, ctx: WalkContext): Boolean {
        val start = node.startOffset - 1
        val end = node.endOffset + 1
        if (start < 0 || end > ctx.rawText.length || ctx.rawText[start] != '<' || ctx.rawText[end - 1] != '>') return false
        if (ctx.insideLink > 0) return false
        ctx.excludedTriggerRanges += start until end
        addDeletion(ctx, start, start + 1)
        addDeletion(ctx, end - 1, end)
        val style = MarkupStyle.Link("mailto:" + ctx.rawText.substring(node.startOffset, node.endOffset))
        ctx.rawSpans += MarkupStyleRange(style, start + 1, end - 1, ctx.origin(start, start + 1, end - 1, end))
        if (ctx.cursorPosition == end) ctx.closedStyles += style
        return true
    }

    /**
     * Notes a piece of text that is only text: no marker, no code, no address, no raw
     * block. E-mail addresses are looked for in these pieces once the whole text is read.
     * A character that was written with a backslash ends a piece, so it is in no address.
     */
    private fun notePlain(ctx: WalkContext, start: Int, end: Int) {
        if (start >= end || ctx.insideLink > 0) return
        var from = start
        if (ctx.escapes.shielded.isNotEmpty()) {
            for (i in start until end) {
                if (ctx.escapes.isShielded(i)) {
                    ctx.plain.add(from, i)
                    from = i + 1
                }
            }
        }
        ctx.plain.add(from, end)
    }

    /**
     * Makes a link of every e-mail address in the text that is only text, as GitHub does:
     * `user@example.com` goes to `mailto:user@example.com`.
     */
    private fun linkEmailAddresses(ctx: WalkContext) {
        val text = ctx.rawText
        ctx.plain.forEachRun { runStart, runEnd ->
            var from = runStart
            var at = indexOfAt(text, from, runEnd)
            while (at != -1) {
                val found = Addresses.emailAround(text, at, from, runEnd)
                if (found == null) {
                    at = indexOfAt(text, at + 1, runEnd)
                    continue
                }
                val end = found.last + 1
                ctx.excludedTriggerRanges += found.first until end
                ctx.rawSpans += MarkupStyleRange(MarkupStyle.Link("mailto:" + text.substring(found.first, end)), found.first, end)
                from = end
                at = indexOfAt(text, end, runEnd)
            }
        }
    }

    private fun indexOfAt(text: String, from: Int, to: Int): Int {
        for (i in from until to) if (text[i] == '@') return i
        return -1
    }

    /** Stretches of text as start and end pairs; stretches that touch are one. */
    internal class Stretches {
        private var bounds = IntArray(16)
        private var size = 0
        private var sorted = true

        /** Stretches below this place are not made longer: a mark was taken after them. */
        private var closedBelow = 0

        /** How much is held now, to give to [backTo]. */
        fun mark(): Int {
            closedBelow = size
            return size
        }

        /** Forgets what was added after [mark] was taken. */
        fun backTo(mark: Int) {
            if (mark < size) size = mark
        }

        fun add(start: Int, end: Int) {
            if (start >= end) return
            if (size > closedBelow && bounds[size - 1] == start) {
                bounds[size - 1] = end
                return
            }
            if (size > 0 && start < bounds[size - 1]) sorted = false
            if (size + 2 > bounds.size) bounds = bounds.copyOf(bounds.size * 2)
            bounds[size++] = start
            bounds[size++] = end
        }

        /** Calls [use] for each stretch in rising order, with touching stretches joined. */
        fun forEachRun(use: (start: Int, end: Int) -> Unit) {
            if (size == 0) return
            val pairs = if (sorted) {
                bounds
            } else {
                val order = (0 until size / 2).sortedBy { bounds[it * 2] }
                IntArray(size) { bounds[order[it / 2] * 2 + it % 2] }
            }
            var start = pairs[0]
            var end = pairs[1]
            var i = 2
            while (i < size) {
                if (pairs[i] <= end) {
                    if (pairs[i + 1] > end) end = pairs[i + 1]
                } else {
                    use(start, end)
                    start = pairs[i]
                    end = pairs[i + 1]
                }
                i += 2
            }
            use(start, end)
        }
    }

    private fun handleBlockQuote(node: ASTNode, ctx: WalkContext) {
        var lineStart = BlockStyleManager.lineStartAt(ctx.rawText, node.startOffset)
        val blockEnd = node.endOffset

        var quoteActive = false
        while (lineStart < blockEnd) {
            val nextNl = ctx.rawText.indexOf('\n', lineStart)
            val lineEnd = if (nextNl == -1 || nextNl > blockEnd) blockEnd else nextNl

            val hasLeadingQuoteWithSpace = lineStart + 1 < lineEnd &&
                ctx.rawText[lineStart] == '>' &&
                (ctx.rawText[lineStart + 1] == ' ' || ctx.rawText[lineStart + 1] == '\t')
            val isEmptyQuoteContinuation = quoteActive && lineStart < lineEnd &&
                ctx.rawText[lineStart] == '>' &&
                (lineStart + 1 == lineEnd || ctx.rawText.substring(lineStart + 1, lineEnd).all { it == ' ' || it == '\t' })

            if (hasLeadingQuoteWithSpace || isEmptyQuoteContinuation) {
                quoteActive = true
                ctx.rawSpans += MarkupStyleRange(MarkupStyle.Blockquote, lineStart, lineEnd)
            }

            if (nextNl == -1 || nextNl >= blockEnd) break
            lineStart = nextNl + 1
        }

        for (child in node.children) {
            walkNode(child, ctx, inBlockQuote = true, parentType = node.type)
        }
    }

    private fun handleListItem(
        node: ASTNode,
        ctx: WalkContext,
        inBlockQuote: Boolean,
        parentType: IElementType?,
    ) {
        // In a quote, an item starts after the quote markers of its line. Only a line the
        // editor draws as a quote has its items drawn: one that starts with `>`.
        val inDrawnQuote = inBlockQuote && startsAfterQuoteMarkers(ctx.rawText, node.startOffset)
        if (!inBlockQuote || inDrawnQuote) {
            val wholeLineStart = BlockStyleManager.lineStartAt(ctx.rawText, node.startOffset)
            val nextNl = ctx.rawText.indexOf('\n', node.startOffset)
            val firstLineEnd = if (nextNl == -1 || nextNl > node.endOffset) node.endOffset else nextNl
            val lineStart = if (inDrawnQuote) {
                wholeLineStart + BlockStyleManager.quoteLeadLength(ctx.rawText, wholeLineStart, firstLineEnd)
            } else {
                wholeLineStart
            }

            if (lineStart < firstLineEnd) {
                matchListLineSpan(
                    rawText = ctx.rawText,
                    lineStart = lineStart,
                    lineEnd = firstLineEnd,
                    allowOrdered = parentType == MarkdownElementTypes.ORDERED_LIST,
                    allowBullet = parentType == MarkdownElementTypes.UNORDERED_LIST,
                    escapes = ctx.escapes,
                )?.let { ctx.rawSpans += it }
            }
        }

        for (child in node.children) {
            walkNode(child, ctx, inBlockQuote = inBlockQuote, parentType = node.type)
        }
    }

    private fun detectDeepIndentedListLines(node: ASTNode, ctx: WalkContext) {
        var lineStart = BlockStyleManager.lineStartAt(ctx.rawText, node.startOffset)
        val blockEnd = node.endOffset

        while (lineStart < blockEnd) {
            val nextNl = ctx.rawText.indexOf('\n', lineStart)
            val lineEnd = if (nextNl == -1 || nextNl > blockEnd) blockEnd else nextNl

            val indentLen = BlockStyleManager.leadingIndentLength(ctx.rawText, lineStart, lineEnd)
            if (indentLen >= 4) {
                matchListLineSpan(
                    rawText = ctx.rawText,
                    lineStart = lineStart,
                    lineEnd = lineEnd,
                    allowOrdered = true,
                    allowBullet = true,
                    escapes = ctx.escapes,
                )?.let { ctx.rawSpans += it }
            }

            if (nextNl == -1 || nextNl >= blockEnd) break
            lineStart = nextNl + 1
        }
    }

    private fun matchListLineSpan(
        rawText: String,
        lineStart: Int,
        lineEnd: Int,
        allowOrdered: Boolean,
        allowBullet: Boolean,
        escapes: MarkdownProcessor.Escapes,
    ): MarkupStyleRange? {
        val indentLen = BlockStyleManager.leadingIndentLength(rawText, lineStart, lineEnd)
        val from = lineStart + indentLen
        val unindented = rawText.substring(from, lineEnd)
        // The marker is looked for in the text on screen, where the backslash of an escape
        // is gone. A character that came from an escape (`1\.`, `\-` or `- \[ ]` in the
        // file) is text, so a marker that holds one is no marker.
        fun written(prefixLength: Int): Boolean =
            prefixLength > 0 && (from until from + prefixLength).none { escapes.isShielded(it) }
        return when {
            written(BlockStyleManager.matchCheckboxUncheckedPrefixLength(unindented)) ->
                MarkupStyleRange(MarkupStyle.CheckboxUnchecked, from, lineEnd)
            written(BlockStyleManager.matchCheckboxCheckedPrefixLength(unindented)) ->
                MarkupStyleRange(MarkupStyle.CheckboxChecked, from, lineEnd)
            allowOrdered && written(BlockStyleManager.matchOrderedPrefixLength(unindented)) ->
                MarkupStyleRange(MarkupStyle.OrderedList, lineStart, lineEnd)
            allowBullet && written(BlockStyleManager.matchBulletPrefixLength(unindented)) ->
                MarkupStyleRange(MarkupStyle.BulletList, lineStart, lineEnd)
            else -> null
        }
    }

    private fun pairUnderlineTagsInBlock(blockNode: ASTNode, ctx: WalkContext) {
        val openStack = ArrayDeque<ASTNode>()
        val tagLeaves = mutableListOf<ASTNode>()
        collectInlineHtmlTags(blockNode, tagLeaves)

        for (tag in tagLeaves) {
            val rawTag = ctx.rawText.substring(tag.startOffset, tag.endOffset)
            if (rawTag.equals("<u>", ignoreCase = true)) {
                openStack.addLast(tag)
            } else if (rawTag.equals("</u>", ignoreCase = true)) {
                if (openStack.isNotEmpty()) {
                    val opener = openStack.removeLast()
                    val innerStart = opener.endOffset
                    val innerEnd = tag.startOffset
                    if (innerStart < innerEnd) {
                        addDeletion(ctx, opener.startOffset, opener.endOffset)
                        addDeletion(ctx, tag.startOffset, tag.endOffset)
                        ctx.rawSpans += MarkupStyleRange(MarkupStyle.Underline, innerStart, innerEnd)
                        if (ctx.cursorPosition == tag.endOffset) {
                            ctx.closedStyles += MarkupStyle.Underline
                        }
                    }
                }
            }
        }
    }

    /** Collects the HTML tag leaves under [root] in document order, without recursion. */
    private fun collectInlineHtmlTags(root: ASTNode, out: MutableList<ASTNode>) {
        val pending = ArrayDeque<ASTNode>()
        pending.addLast(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            val type = node.type
            if (type in PASSTHROUGH_TYPES ||
                type == MarkdownElementTypes.CODE_SPAN ||
                type == MarkdownElementTypes.INLINE_LINK ||
                type == MarkdownElementTypes.AUTOLINK ||
                type == GFMTokenTypes.GFM_AUTOLINK
            ) {
                continue
            }
            if (type == MarkdownTokenTypes.HTML_TAG) {
                out += node
                continue
            }
            val children = node.children
            for (i in children.indices.reversed()) {
                pending.addLast(children[i])
            }
        }
    }

    private fun addDeletion(ctx: WalkContext, start: Int, endExclusive: Int) {
        if (start < endExclusive) {
            ctx.deletions += start..(endExclusive - 1)
            ctx.excludedTriggerRanges += start until endExclusive
        }
    }

    internal fun mergeNonOverlappingRanges(ranges: List<IntRange>): List<IntRange> {
        if (ranges.isEmpty()) return emptyList()
        val nonEmpty = ranges.filter { !it.isEmpty() }.sortedBy { it.first }
        if (nonEmpty.isEmpty()) return emptyList()
        val merged = mutableListOf(nonEmpty.first())
        for (i in 1 until nonEmpty.size) {
            val next = nonEmpty[i]
            val last = merged.last()
            if (next.first <= last.last + 1) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, next.last)
            } else {
                merged += next
            }
        }
        return merged
    }

    private fun applyDeletions(rawText: String, deletions: List<IntRange>): String {
        if (deletions.isEmpty()) return rawText
        val sb = StringBuilder(rawText.length)
        var pos = 0
        for (del in deletions) {
            if (del.first > pos) {
                sb.appendRange(rawText, pos, del.first)
            }
            pos = del.last + 1
        }
        if (pos < rawText.length) {
            sb.appendRange(rawText, pos, rawText.length)
        }
        return sb.toString()
    }

    private fun cleanLinkDestination(rawDest: String): String {
        val unwrapped = if (rawDest.startsWith('<') && rawDest.endsWith('>') && rawDest.length >= 2) {
            rawDest.substring(1, rawDest.length - 1)
        } else {
            rawDest
        }
        if (!unwrapped.contains('\\')) return unwrapped
        val sb = StringBuilder(unwrapped.length)
        var i = 0
        while (i < unwrapped.length) {
            val ch = unwrapped[i]
            if (ch == '\\' && i + 1 < unwrapped.length) {
                val next = unwrapped[i + 1]
                if (next == '(' || next == ')' || next == '\\' || next == '<' || next == '>') {
                    sb.append(next)
                    i += 2
                    continue
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private fun containsNodeType(root: ASTNode, target: IElementType): Boolean {
        val pending = ArrayDeque<ASTNode>()
        pending.addLast(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            if (node.type == target) return true
            pending.addAll(node.children)
        }
        return false
    }

    private fun isSupportedUrlScheme(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("mailto:", ignoreCase = true)

    private fun isHeadingSepChar(c: Char): Boolean = c == ' ' || c == '\t'
}
