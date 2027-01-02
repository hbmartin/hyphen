package com.denser.hyphen.state

import com.denser.hyphen.markdown.MarkdownProcessor
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The background load keeps a parser failure the same way the direct load does. */
class SaveGuardAsyncTest {

    @AfterTest
    fun restoreParser() {
        MarkdownProcessor.beforeRead = null
    }

    @Test
    fun setMarkdownAsyncFallsBackToPlainText() = runBlocking {
        MarkdownProcessor.beforeRead = { text ->
            if (text.contains('\u2620')) throw IllegalStateException("cannot read")
        }
        val state = HyphenTextState()

        state.setMarkdownAsync("**bold** \u2620")
        assertEquals("**bold** \u2620", state.text)
        assertEquals("**bold** \u2620", state.toMarkdown())
        assertNotNull(state.parseFailure)

        state.setMarkdownAsync("**bold**")
        assertEquals("bold", state.text)
        assertNull(state.parseFailure)
    }
}
