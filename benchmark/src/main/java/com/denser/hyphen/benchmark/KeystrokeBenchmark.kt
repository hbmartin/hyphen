package com.denser.hyphen.benchmark

import android.content.Intent
import android.view.KeyEvent
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Times the frame that one typed key costs in the e-ink editor screen of the sample.
 *
 * Each case opens a generated note of one kind and size, puts the caret in a sentence near
 * its middle and presses letter keys with a pause between them, so that every key is one
 * frame. The figure to read is `frameDurationCpuMs`: the time the app needed to handle the
 * key and draw the page again. Its P50 is the usual key and its P90 the slow ones.
 *
 * The keys come from a hardware keyboard as far as the app can tell. The pause between
 * two keys is shorter than the pause the screen waits for before it saves, so that no save
 * falls into the timed stretch.
 *
 * Which cases run can be narrowed with instrumentation arguments:
 * `hyphen.kinds` (of `styled,listheavy,tableheavy`) and `hyphen.sizes` (of `10,50,150`).
 */
@RunWith(Parameterized::class)
class KeystrokeBenchmark(private val kind: String, private val kilobytes: Int) {

    @get:Rule
    val benchmark = MacrobenchmarkRule()

    @Test
    fun typeAKey() = benchmark.measureRepeated(
        packageName = SAMPLE,
        metrics = listOf(FrameTimingMetric()),
        // As the app is after some use: compiled from a profile of these very keystrokes.
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 2),
        iterations = ITERATIONS,
        setupBlock = {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                setClassName(SAMPLE, EDITOR)
                putExtra(EXTRA_KIND, kind)
                putExtra(EXTRA_KILOBYTES, kilobytes)
                // The note is written afresh and opened again for every run.
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivityAndWait(intent)
            assertTrue(
                "the $kilobytes KB $kind note did not open within a minute",
                device.wait(Until.hasObject(By.text(READY_TO_TYPE)), OPEN_TIMEOUT_MILLIS),
            )
            // The first keys pay for code that has not run yet; they are not timed.
            repeat(WARM_UP_KEYS) { pressKey(it) }
        },
    ) {
        repeat(TIMED_KEYS) { pressKey(it) }
    }

    private fun androidx.benchmark.macro.MacrobenchmarkScope.pressKey(index: Int) {
        device.pressKeyCode(KeyEvent.KEYCODE_A + index % LETTERS)
        Thread.sleep(PAUSE_BETWEEN_KEYS_MILLIS)
    }

    companion object {
        private const val SAMPLE = "com.denser.hyphen.sample"
        private const val EDITOR = "com.denser.hyphen.sample.android.eink.EinkEditorActivity"

        // The same names as in EinkEditorActivity.
        private const val EXTRA_KIND = "bench.kind"
        private const val EXTRA_KILOBYTES = "bench.kb"
        private const val READY_TO_TYPE = "Ready to type"

        private const val ITERATIONS = 5
        private const val WARM_UP_KEYS = 6
        private const val TIMED_KEYS = 15
        private const val LETTERS = 26

        /** Long enough for an e-ink screen to finish one refresh, shorter than the screen's autosave pause. */
        private const val PAUSE_BETWEEN_KEYS_MILLIS = 400L
        private const val OPEN_TIMEOUT_MILLIS = 60_000L

        private val KINDS = listOf("styled", "listheavy", "tableheavy")
        private val SIZES = listOf(10, 50, 150)

        @JvmStatic
        @Parameterized.Parameters(name = "{0}-{1}kb")
        fun cases(): List<Array<Any>> {
            val arguments = InstrumentationRegistry.getArguments()
            val kinds = arguments.getString("hyphen.kinds")?.split(',')?.map { it.trim().lowercase() }?.filter { it in KINDS }
            val sizes = arguments.getString("hyphen.sizes")?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
            return (kinds?.takeIf { it.isNotEmpty() } ?: KINDS).flatMap { kind ->
                (sizes?.takeIf { it.isNotEmpty() } ?: SIZES).map { size -> arrayOf<Any>(kind, size) }
            }
        }
    }
}
