package com.denser.hyphen.ui.style

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The styles for a screen that shows black and white only and is slow to change. */
class EinkStyleTest {

    private val eink = HyphenStyleConfig.eink()

    /** Every colour a text style of the preset names. There should be none. */
    private fun colours(style: SpanStyle?): List<Color> =
        if (style == null) emptyList() else listOf(style.color, style.background).filter { it != Color.Unspecified }

    @Test
    fun noTextStyleNamesAColour() {
        val styles = listOf(
            eink.inline.bold, eink.inline.italic, eink.inline.underline, eink.inline.strikethrough, eink.inline.highlight,
            eink.headings.h1, eink.headings.h2, eink.headings.h3, eink.headings.h4, eink.headings.h5, eink.headings.h6,
            eink.code.inlineStyle, eink.code.blockStyle, eink.blockquote.textStyle, eink.link,
            eink.lists.bullet.prefixStyle, eink.lists.bullet.contentStyle,
            eink.lists.ordered.prefixStyle, eink.lists.ordered.contentStyle,
            eink.lists.checkbox.checkedText, eink.lists.checkbox.uncheckedText,
            eink.mentions.default, eink.alerts.default.labelStyle, eink.tables.headerStyle,
            eink.footnotes.reference, eink.footnotes.definitionLabel,
        )
        assertEquals(emptyList(), styles.flatMap(::colours), "text takes the colour of the editor's text style")
    }

    @Test
    fun nothingIsFilledWithGrey() {
        assertEquals(Color.Transparent, eink.inline.highlightPill?.backgroundColor)
        assertEquals(Color.Transparent, eink.code.inlinePill?.backgroundColor)
        assertEquals(Color.Transparent, eink.code.blockBackground)
        assertEquals(Color.Transparent, eink.blockquote.backgroundColor)
        assertNull(eink.mentions.defaultPill)
    }

    @Test
    fun whatGreyShowedIsShownByALine() {
        assertEquals(Color.Black, eink.inline.highlightPill?.borderColor, "highlighted text has an outline")
        assertEquals(2.dp, eink.inline.highlightPill?.borderWidth, "a heavier one than code, to tell them apart")
        assertEquals(Color.Black, eink.code.inlinePill?.borderColor, "inline code has an outline")
        assertEquals(Color.Black, eink.code.blockBorderColor, "a code block has a border")
        assertTrue(eink.code.hasCard)
        assertEquals(Color.Black, eink.blockquote.barColor, "a quote has a bar")
        assertEquals(Color.Black, eink.divider.color)
        assertEquals(Color.Black, eink.code.fenceMarkerColor)
        assertEquals(TextDecoration.Underline, eink.link.textDecoration, "a link is underlined")
        assertEquals(TextDecoration.LineThrough, eink.lists.checkbox.checkedText?.textDecoration, "a done task is struck through")
    }

    @Test
    fun theCheckboxIsDrawnPlainAndNotAnimated() {
        val checkbox = eink.lists.checkbox
        assertNotNull(checkbox.content, "drawn by the library's plain checkbox")
        assertFalse(checkbox.pressIndicator)
        assertNull(checkbox.colors)
        assertEquals(1f, checkbox.scale)
        // The default keeps its press indicator.
        assertTrue(CheckboxStyle().pressIndicator)
        assertNull(CheckboxStyle().content)
    }

    @Test
    fun codeBlocksHaveNoButtons() {
        assertFalse(eink.code.showLanguagePicker)
        assertFalse(eink.code.showCopyButton)
    }

    @Test
    fun anotherInkColoursEveryLine() {
        val white = HyphenStyleConfig.eink(ink = Color.White)
        assertEquals(Color.White, white.inline.highlightPill?.borderColor)
        assertEquals(Color.White, white.code.inlinePill?.borderColor)
        assertEquals(Color.White, white.code.blockBorderColor)
        assertEquals(Color.White, white.blockquote.barColor)
        assertEquals(Color.White, white.divider.color)
        assertEquals(Color.White, white.tables.lineColor)
        assertEquals(Color.White, white.alerts.default.iconColor)
    }

    @Test
    fun overridesAreAppliedOnTop() {
        val changed = HyphenStyleConfig.eink { code = code.copy(showCopyButton = true) }
        assertTrue(changed.code.showCopyButton)
        assertEquals(Color.Black, changed.code.blockBorderColor, "the rest of the preset stays")
    }

    @Test
    fun aCodeBlockStandsOnACardWhenItHasAFillOrABorder() {
        assertFalse(CodeStyles().hasCard, "neither")
        assertTrue(CodeStyles(blockBackground = Color.LightGray).hasCard, "a fill")
        assertTrue(CodeStyles(blockBorderColor = Color.Black).hasCard, "a border")
        assertFalse(CodeStyles(blockBorderColor = Color.Transparent).hasCard, "a border that cannot be seen")
        assertTrue(HyphenStyleConfig.light().code.hasCard)
    }

    @Test
    fun aPillHasNoBorderUnlessAskedFor() {
        assertEquals(Color.Unspecified, PillStyle(backgroundColor = Color.Yellow).borderColor)
        assertEquals(Color.Unspecified, HyphenStyleConfig.light().inline.highlightPill?.borderColor)
    }
}
