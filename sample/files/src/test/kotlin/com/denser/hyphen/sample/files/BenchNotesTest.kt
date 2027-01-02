package com.denser.hyphen.sample.files

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BenchNotesTest {

    @Test
    fun aNoteIsAsLargeAsAskedForAndNoLarger() {
        for (kind in BenchNotes.Kind.entries) for (kb in listOf(10, 50, 150)) {
            val note = BenchNotes.make(kind, kb * 1024)
            assertTrue(note.length >= kb * 1024, "$kind at $kb KB is ${note.length}")
            assertTrue(note.length < kb * 1024 + 1024, "$kind at $kb KB is ${note.length}")
            // The notes are plain ASCII, so their size in bytes is their length.
            assertEquals(note.length, note.toByteArray().size)
        }
    }

    @Test
    fun theSameArgumentsGiveTheSameNote() {
        for (kind in BenchNotes.Kind.entries) {
            assertEquals(BenchNotes.make(kind, 20_000), BenchNotes.make(kind, 20_000))
        }
        val notes = BenchNotes.Kind.entries.map { BenchNotes.make(it, 20_000) }
        assertEquals(notes.size, notes.toSet().size, "each kind is its own note")
    }

    @Test
    fun eachKindHoldsWhatItIsNamedFor() {
        val styled = BenchNotes.make(BenchNotes.Kind.Styled, 10_000)
        assertTrue("**" in styled && "](https://" in styled && "`" in styled && "~~" in styled && "\n## " in styled)
        val lists = BenchNotes.make(BenchNotes.Kind.ListHeavy, 10_000)
        assertTrue("\n- [ ] " in lists && "\n- [x] " in lists && "\n1. " in lists && "\n> " in lists)
        val tables = BenchNotes.make(BenchNotes.Kind.TableHeavy, 10_000)
        assertTrue("| --- | :---: | ---: | --- |" in tables)
    }

    @Test
    fun typingHappensInASentenceNearTheMiddle() {
        for (kind in BenchNotes.Kind.entries) {
            val note = BenchNotes.make(kind, 50_000)
            val place = BenchNotes.typingPlace(note)
            assertEquals(BenchNotes.ANCHOR, note.substring(place - BenchNotes.ANCHOR.length, place), "$kind")
            assertTrue(place in note.length / 2..note.length * 3 / 4, "$kind types at $place of ${note.length}")
        }
        assertEquals(2, BenchNotes.typingPlace("abcd"), "a text without the sentence is typed into at its middle")
        val early = BenchNotes.ANCHOR + " and a long tail without it ".repeat(10)
        assertEquals(BenchNotes.ANCHOR.length, BenchNotes.typingPlace(early), "the last such sentence when none follows the middle")
    }

    @Test
    fun aKindIsFoundByItsNameInAnyCase() {
        assertEquals(BenchNotes.Kind.Styled, BenchNotes.kindOf("styled"))
        assertEquals(BenchNotes.Kind.ListHeavy, BenchNotes.kindOf("LISTHEAVY"))
        assertEquals(BenchNotes.Kind.TableHeavy, BenchNotes.kindOf("TableHeavy"))
        assertNull(BenchNotes.kindOf("poems"))
    }
}
