package com.denser.hyphen.corpus

import com.denser.hyphen.testing.Rule
import com.denser.hyphen.testing.SaveMode
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * The list of known failures is what lets the build stay green while faults are open, so
 * every way it can drift from what the tests find has to fail the build.
 */
class RatchetTest {

    @TempDir
    lateinit var dir: File

    private val list: File get() = File(dir, "suite.tsv")

    private fun finding(id: String, kind: String = "same-meaning", hash: String = "h1") =
        Finding(id, Rule.OpenSaveIdentical, SaveMode.Forced, kind, hash)

    private fun check(findings: List<Finding>, ran: Set<String>, complete: Boolean = true) =
        Ratchet(list, update = false).verify(findings, ran, complete)

    private fun rewrite(findings: List<Finding>, ran: Set<String>, complete: Boolean = true) =
        Ratchet(list, update = true).verify(findings, ran, complete)

    private fun lines(): List<String> = list.readLines().filterNot { it.startsWith("#") }

    @Test
    fun noListAndNoFailuresPasses() {
        check(emptyList(), setOf("a", "b"))
        assertFalse(list.exists(), "checking never writes the list")
    }

    @Test
    fun aFailureThatIsNotListedFailsTheBuild() {
        val error = assertFailsWith<AssertionError> { check(listOf(finding("a")), setOf("a")) }
        assertContains(error.message!!, "1 new failure(s), not on the list")
        assertContains(error.message!!, "a OpenSaveIdentical Forced  same-meaning")
    }

    @Test
    fun aListedFailurePasses() {
        rewrite(listOf(finding("a")), setOf("a", "b"))
        assertEquals(listOf("a\tOpenSaveIdentical\tForced\tsame-meaning\th1\ttodo"), lines())
        check(listOf(finding("a")), setOf("a", "b"))
    }

    @Test
    fun aListedFailureThatNowPassesFailsTheBuild() {
        rewrite(listOf(finding("a")), setOf("a"))
        val error = assertFailsWith<AssertionError> { check(emptyList(), setOf("a")) }
        assertContains(error.message!!, "1 listed failure(s) now pass")
    }

    @Test
    fun aListedFailureThatFailsInAnotherWayFailsTheBuild() {
        rewrite(listOf(finding("a")), setOf("a"))
        val otherKind = assertFailsWith<AssertionError> { check(listOf(finding("a", kind = "different-meaning")), setOf("a")) }
        assertContains(otherKind.message!!, "same-meaning -> different-meaning")
        assertFailsWith<AssertionError>("the input itself changed") { check(listOf(finding("a", hash = "h2")), setOf("a")) }
    }

    @Test
    fun theSameInputCanFailMoreThanOneCheck() {
        val both = listOf(finding("a"), Finding("a", Rule.SaveReopenSaveStable, SaveMode.Forced, "second-save", "h1"))
        rewrite(both, setOf("a"))
        assertEquals(2, lines().size)
        check(both, setOf("a"))
        val error = assertFailsWith<AssertionError> { check(both.take(1), setOf("a")) }
        assertContains(error.message!!, "a SaveReopenSaveStable Forced")
    }

    @Test
    fun aListedInputThatWasNotCheckedFailsACompleteRun() {
        rewrite(listOf(finding("doc@10")), setOf("doc@10"))
        // The input's place moved, so the run now checks doc@12 and never doc@10.
        val error = assertFailsWith<AssertionError> { check(emptyList(), setOf("doc@12")) }
        assertContains(error.message!!, "1 listed failure(s) are for inputs that were not checked")
        assertContains(error.message!!, "doc@10 OpenSaveIdentical Forced")
    }

    @Test
    fun aSampledRunLeavesTheRestOfTheListAlone() {
        rewrite(listOf(finding("a"), finding("b")), setOf("a", "b"))
        check(listOf(finding("a")), setOf("a"), complete = false)
        rewrite(listOf(finding("a", kind = "different-meaning")), setOf("a"), complete = false)
        assertEquals(
            listOf(
                "a\tOpenSaveIdentical\tForced\tdifferent-meaning\th1\ttodo",
                "b\tOpenSaveIdentical\tForced\tsame-meaning\th1\ttodo",
            ),
            lines(),
        )
    }

    @Test
    fun rewritingACompleteRunDropsInputsThatWereNotChecked() {
        rewrite(listOf(finding("doc@10"), finding("b")), setOf("doc@10", "b"))
        rewrite(listOf(finding("b")), setOf("doc@12", "b"))
        assertEquals(listOf("b\tOpenSaveIdentical\tForced\tsame-meaning\th1\ttodo"), lines())
    }

    @Test
    fun rewritingKeepsAnAcceptedStatusAndItsNoteWhileTheFailureIsTheSame() {
        rewrite(listOf(finding("a"), finding("b")), setOf("a", "b"))
        list.writeText(
            list.readText()
                .replace("a\tOpenSaveIdentical\tForced\tsame-meaning\th1\ttodo", "a\tOpenSaveIdentical\tForced\tsame-meaning\th1\taccepted\twhy")
                .replace("b\tOpenSaveIdentical\tForced\tsame-meaning\th1\ttodo", "b\tOpenSaveIdentical\tForced\tsame-meaning\th1\taccepted\twhy"),
        )
        assertEquals(mapOf("accepted" to 2), Ratchet(list, update = false).statusCounts())
        // a fails as before; b now fails in a worse way, which nobody has agreed to.
        rewrite(listOf(finding("a"), finding("b", kind = "different-meaning")), setOf("a", "b"))
        assertEquals(
            listOf(
                "a\tOpenSaveIdentical\tForced\tsame-meaning\th1\taccepted\twhy",
                "b\tOpenSaveIdentical\tForced\tdifferent-meaning\th1\ttodo\twhy",
            ),
            lines(),
        )
    }

    @Test
    fun aBadLineIsRefused() {
        list.writeText("a\tOpenSaveIdentical\tForced\n")
        assertFailsWith<IllegalArgumentException> { check(emptyList(), setOf("a")) }
    }
}
