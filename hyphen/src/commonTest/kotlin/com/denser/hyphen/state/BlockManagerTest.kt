package com.denser.hyphen.state

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class BlockStyleManagerTest {

    // --- isBlockStyle Tests ---
    @Test
    fun `isBlockStyle identifies correct block styles`() {
        assertTrue(BlockStyleManager.isBlockStyle(MarkupStyle.BulletList))
        assertTrue(BlockStyleManager.isBlockStyle(MarkupStyle.OrderedList))
        assertTrue(BlockStyleManager.isBlockStyle(MarkupStyle.Blockquote))

        assertFalse(BlockStyleManager.isBlockStyle(MarkupStyle.Bold))
        assertFalse(BlockStyleManager.isBlockStyle(MarkupStyle.Italic))
    }

    // --- hasBlockStyle Tests ---
    @Test
    fun `hasBlockStyle detects styles based on text prefixes`() {
        val text = "- Item 1\n1. Item 2\n> Quote\nPlain text"

        // Cursor on line 1 (- Item 1)
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(2), MarkupStyle.BulletList))
        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(2), MarkupStyle.OrderedList))

        // Cursor on line 2 (1. Item 2)
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(12), MarkupStyle.OrderedList))

        // Cursor on line 3 (> Quote)
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(22), MarkupStyle.Blockquote))

        // Cursor on line 4 (Plain text)
        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(30), MarkupStyle.BulletList))
    }

    @Test
    fun `hasBlockStyle distinguishes checkboxes from bullet lists`() {
        val text = "- [ ] Task 1\n- Regular bullet\n- [x] Task 2"

        // Line 1: Unchecked task
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(2), MarkupStyle.CheckboxUnchecked))
        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(2), MarkupStyle.BulletList))

        // Line 2: Regular bullet
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(15), MarkupStyle.BulletList))
        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(15), MarkupStyle.CheckboxUnchecked))

        // Line 3: Checked task
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(35), MarkupStyle.CheckboxChecked))
        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(35), MarkupStyle.BulletList))
    }

    // --- handleSmartEnter Tests ---
    @Test
    fun `handleSmartEnter continues bullet list`() {
        val state = HyphenTextState("- First Item")

        state.textFieldState.edit {
            this.selection = TextRange(12) // Cursor at the end
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertTrue(handled)
        }

        // Assert it inserted a newline and the bullet prefix
        assertEquals("- First Item\n- ", state.textFieldState.text.toString())
    }

    @Test
    fun `handleSmartEnter continues alternate bullet styles`() {
        val state = HyphenTextState("• First Item")

        state.textFieldState.edit {
            this.selection = TextRange(12)
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertTrue(handled)
        }

        // Assert it respected the exact alternate prefix character used
        assertEquals("• First Item\n• ", state.textFieldState.text.toString())
    }

    @Test
    fun `handleSmartEnter increments ordered list number`() {
        val state = HyphenTextState("5. Fifth Item")

        state.textFieldState.edit {
            this.selection = TextRange(13)
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertTrue(handled)
        }

        assertEquals("5. Fifth Item\n6. ", state.textFieldState.text.toString())
    }

    @Test
    fun `handleSmartEnter continues checkboxes as unchecked`() {
        val state = HyphenTextState("- [x] Finished Task")

        state.textFieldState.edit {
            this.selection = TextRange(19)
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertTrue(handled)
        }

        assertEquals("- [x] Finished Task\n- [ ] ", state.textFieldState.text.toString())
    }

    @Test
    fun `handleSmartEnter clears empty list item`() {
        val state = HyphenTextState("- ") // User hit enter on an empty bullet

        state.textFieldState.edit {
            this.selection = TextRange(2)
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertTrue(handled)
        }

        // Assert the empty prefix is removed completely
        assertEquals("", state.textFieldState.text.toString())
    }

    @Test
    fun `handleSmartEnter clears empty checkbox`() {
        val state = HyphenTextState("- [ ] ")

        state.textFieldState.edit {
            this.selection = TextRange(6)
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertTrue(handled)
        }

        assertEquals("", state.textFieldState.text.toString())
    }

    @Test
    fun `handleSmartEnter ignores when cursor is before prefix`() {
        val state = HyphenTextState("1. Item 1")

        state.textFieldState.edit {
            this.selection = TextRange(0) // Before "1. "
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertFalse(handled)
        }
    }

    // --- applyBlockStyle Tests ---
    @Test
    fun `applyBlockStyle adds prefix to a plain line`() {
        val state = TextFieldState("Hello World")

        state.edit {
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(5), MarkupStyle.BulletList)
        }

        assertEquals("- Hello World", state.text.toString())
    }

    @Test
    fun `applyBlockStyle applies checkbox prefix`() {
        val state = TextFieldState("Buy groceries")

        state.edit {
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(5), MarkupStyle.CheckboxUnchecked)
        }

        assertEquals("- [ ] Buy groceries", state.text.toString())
    }

    @Test
    fun `applyBlockStyle removes prefix if already applied`() {
        val state = TextFieldState("> Blockquote text")

        state.edit {
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(5), MarkupStyle.Blockquote)
        }

        assertEquals("Blockquote text", state.text.toString())
    }

    @Test
    fun `applyBlockStyle converts between list types seamlessly including checkboxes`() {
        val state = TextFieldState("- Bullet point")

        state.edit {
            // Apply OrderedList over a BulletList
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(5), MarkupStyle.OrderedList)
        }
        assertEquals("1. Bullet point", state.text.toString())

        state.edit {
            // Apply Checkbox over OrderedList
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(5), MarkupStyle.CheckboxUnchecked)
        }
        assertEquals("- [ ] Bullet point", state.text.toString())
    }

    @Test
    fun `applyBlockStyle applies to multiple selected lines`() {
        val text = "Line 1\nLine 2\nLine 3"
        val state = TextFieldState(text)

        state.edit {
            // Select all text
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(0, text.length), MarkupStyle.BulletList)
        }

        assertEquals("- Line 1\n- Line 2\n- Line 3", state.text.toString())
    }

    @Test
    fun `applyBlockStyle heals and auto-renumbers ordered lists`() {
        val text = "1. First\nSecond\n1. Third"
        val state = TextFieldState(text)

        state.edit {
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(10), MarkupStyle.OrderedList)
        }

        assertEquals("1. First\n2. Second\n3. Third", state.text.toString())
    }

    @Test
    fun `applyBlockStyle resets auto-renumbering when list breaks`() {
        val text = "1. Item\nPlain Text\nItem"
        val state = TextFieldState(text)

        state.edit {
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(text.length - 1), MarkupStyle.OrderedList)
        }

        assertEquals("1. Item\nPlain Text\n1. Item", state.text.toString())
    }

    // --- toggleCheckbox Tests ---
    @Test
    fun `toggleCheckbox flips between checked and unchecked states`() {
        val state = TextFieldState("- [ ] Task")

        state.edit {
            val (toggled, _) = BlockStyleManager.toggleCheckbox(this, emptyList(), 0, strictPrefixCheck = false)
            assertTrue(toggled)
        }
        assertEquals("- [x] Task", state.text.toString())

        state.edit {
            val (toggled, _) = BlockStyleManager.toggleCheckbox(this, emptyList(), 0, strictPrefixCheck = false)
            assertTrue(toggled)
        }
        assertEquals("- [ ] Task", state.text.toString())
    }

    @Test
    fun `toggleCheckbox respects strictPrefixCheck bounds`() {
        val state = TextFieldState("- [ ] Task")

        state.edit {
            // Offset 8 is inside the word "Task". strictPrefixCheck = true should ignore it.
            val (toggled, _) = BlockStyleManager.toggleCheckbox(this, emptyList(), 8, strictPrefixCheck = true)
            assertFalse(toggled)
        }
        assertEquals("- [ ] Task", state.text.toString())

        state.edit {
            // strictPrefixCheck = false allows toggling from anywhere on the line
            val (toggled, _) = BlockStyleManager.toggleCheckbox(this, emptyList(), 8, strictPrefixCheck = false)
            assertTrue(toggled)
        }
        assertEquals("- [x] Task", state.text.toString())
    }

    @Test
    fun `toggleCheckbox allows clicking inside prefix with strictPrefixCheck true`() {
        val state = TextFieldState("- [ ] Task")

        state.edit {
            // Offset 3 is inside the "- [ ] " prefix
            val (toggled, _) = BlockStyleManager.toggleCheckbox(this, emptyList(), 3, strictPrefixCheck = true)
            assertTrue(toggled)
        }
        assertEquals("- [x] Task", state.text.toString())
    }

    // --- Indented List Item Tests ---
    @Test
    fun `hasBlockStyle detects indented block styles`() {
        val text = "  - Indented item 1\n    1. Indented item 2"

        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(5), MarkupStyle.BulletList))
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(25), MarkupStyle.OrderedList))
    }

    @Test
    fun `handleSmartEnter preserves indentation for bullet list`() {
        val state = HyphenTextState("  - First Item")

        state.textFieldState.edit {
            this.selection = TextRange(state.textFieldState.text.length)
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertTrue(handled)
        }

        assertEquals("  - First Item\n  - ", state.textFieldState.text.toString())
    }

    @Test
    fun `handleSmartEnter preserves indentation for ordered list`() {
        val state = HyphenTextState("    1. First Subitem")

        state.textFieldState.edit {
            this.selection = TextRange(state.textFieldState.text.length)
            val handled = BlockStyleManager.handleSmartEnter(state, this)
            assertTrue(handled)
        }

        assertEquals("    1. First Subitem\n    2. ", state.textFieldState.text.toString())
    }

    @Test
    fun `applyBlockStyle preserves line indentation when toggling list`() {
        val state = TextFieldState("  Some indented text")

        state.edit {
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(5), MarkupStyle.BulletList)
        }

        assertEquals("  - Some indented text", state.text.toString())
    }

    @Test
    fun `hasBlockStyle and prefix helpers support alternate bullets and 1) paren lists`() {
        // Upstream refused `1)`; it is a numbered list in Markdown, and is one here now.
        val text = "• Unicode bullet\n* [x] Checked star\n> Plain quote\n1) Paren ordered"

        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(3), MarkupStyle.BulletList))
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(20), MarkupStyle.CheckboxChecked))
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(40), MarkupStyle.Blockquote))
        assertTrue(BlockStyleManager.hasBlockStyle(text, TextRange(55), MarkupStyle.OrderedList))
    }

    @Test
    fun `a non-breaking space after a marker does not make a list`() {
        // Markdown asks for a space or a tab after a list marker. A non-breaking space is
        // text: the editor no longer puts one there itself, so one in a file is the file's.
        val text = "-\u00A0not a bullet\n*\u00A0[x]\u00A0not a task\n1.\u00A0not ordered"

        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(3), MarkupStyle.BulletList))
        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(20), MarkupStyle.CheckboxChecked))
        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(20), MarkupStyle.BulletList))
        assertFalse(BlockStyleManager.hasBlockStyle(text, TextRange(40), MarkupStyle.OrderedList))
    }

    @Test
    fun `applyBlockStyle converts checkbox to bullet instead of deleting it`() {
        val state = TextFieldState("- [ ] Task")
        // A task item is one the file opened as a task item: it has the style.
        val task = listOf(MarkupStyleRange(MarkupStyle.CheckboxUnchecked, 0, 10))

        state.edit {
            BlockStyleManager.applyBlockStyle(this, task, TextRange(5), MarkupStyle.BulletList)
        }

        assertEquals("- Task", state.text.toString())
    }

    @Test
    fun `applyBlockStyle takes brackets without the task style for text`() {
        // As in `- **[ ] Task**`: a bullet whose text starts with brackets.
        val state = TextFieldState("- [ ] Task")
        val bullet = listOf(MarkupStyleRange(MarkupStyle.BulletList, 0, 10))

        state.edit {
            BlockStyleManager.applyBlockStyle(this, bullet, TextRange(5), MarkupStyle.BulletList)
        }

        assertEquals("[ ] Task", state.text.toString())
    }

    @Test
    fun `applyBlockStyle preserves parent ordered list numbering across nested bullet items`() {
        val text = "1. First\n  - Nested bullet\nSecond"
        val state = TextFieldState(text)

        state.edit {
            BlockStyleManager.applyBlockStyle(this, emptyList(), TextRange(text.length - 1), MarkupStyle.OrderedList)
        }

        assertEquals("1. First\n  - Nested bullet\n2. Second", state.text.toString())
    }

    // ---- numbering stays in the list that was toggled ----------------------------------

    private fun toggled(text: String, at: Int, style: MarkupStyle, end: Int = at): String {
        val state = HyphenTextState(text)
        val spans = state.spans.toList()
        state.textFieldState.edit {
            BlockStyleManager.applyBlockStyle(this, spans, TextRange(at, end), style)
        }
        return state.text
    }

    @Test
    fun `numbering a line leaves other lists alone`() {
        val text = "5. five\n6. six\n\npara\n\n3. three\n9. nine"
        assertEquals(
            "5. five\n6. six\n\n1. para\n\n3. three\n9. nine",
            toggled(text, text.indexOf("para"), MarkupStyle.OrderedList),
        )
    }

    @Test
    fun `a list keeps the number it starts with`() {
        val text = "5. five\n6. six\nseven"
        assertEquals("5. five\n6. six\n7. seven", toggled(text, text.length, MarkupStyle.OrderedList))
        // A line numbered at the top of a list takes the list's first number.
        val top = "zero\n5. five\n6. six"
        assertEquals("5. zero\n6. five\n7. six", toggled(top, 0, MarkupStyle.OrderedList))
        // So do several lines numbered at once.
        val several = "a\nb\n5. five"
        assertEquals("5. a\n6. b\n7. five", toggled(several, 0, MarkupStyle.OrderedList, end = 3))
    }

    @Test
    fun `numbers inside a fenced block are not touched`() {
        val text = "1. one\n```\n7. in a fence\n```\npara"
        assertEquals("1. one\n```\n7. in a fence\n```\n1. para", toggled(text, text.length, MarkupStyle.OrderedList))
    }

    @Test
    fun `taking a number away leaves the items after it as they are`() {
        val text = "1. one\n2. two\n3. three"
        assertEquals("1. one\ntwo\n3. three", toggled(text, text.indexOf("two"), MarkupStyle.OrderedList))
    }

    @Test
    fun `other block styles number nothing`() {
        val text = "3. three\n9. nine\n\npara"
        assertEquals("3. three\n9. nine\n\n- para", toggled(text, text.length, MarkupStyle.BulletList))
        assertEquals("3. three\n9. nine\n\n> para", toggled(text, text.length, MarkupStyle.Blockquote))
    }

    @Test
    fun `nested items count on their own`() {
        val text = "4. a\n  1. x\n  y\n5. b"
        assertEquals("4. a\n  1. x\n  2. y\n5. b", toggled(text, text.indexOf("y"), MarkupStyle.OrderedList))
    }

    @Test
    fun `a bullet item turned into a numbered one joins the list above it`() {
        val text = "2. a\n- b\n8. c"
        assertEquals("2. a\n3. b\n4. c", toggled(text, text.indexOf("b"), MarkupStyle.OrderedList))
    }

    @Test
    fun `ticking a box keeps the marker and spacing of the item`() {
        fun ticked(text: String): String {
            val state = HyphenTextState(text)
            state.textFieldState.edit { BlockStyleManager.toggleCheckbox(this, emptyList(), 0, strictPrefixCheck = false) }
            return state.text
        }
        assertEquals("* [x] a", ticked("* [ ] a"))
        assertEquals("* [ ] a", ticked("* [x] a"))
        assertEquals("- [ ] a", ticked("- [X] a"))
        assertEquals("  - [x] a", ticked("  - [ ] a"))
    }
}