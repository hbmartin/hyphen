package com.denser.hyphen.screenshot

import com.denser.hyphen.ui.code.CodeHighlighter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.FontHinting
import androidx.compose.ui.text.FontRasterizationSettings
import androidx.compose.ui.text.FontSmoothing
import androidx.compose.ui.text.PlatformParagraphStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.ui.HyphenBasicTextEditor
import com.denser.hyphen.ui.style.BlockquoteStyle
import com.denser.hyphen.ui.style.CheckboxStyle
import com.denser.hyphen.ui.style.CodeStyles
import com.denser.hyphen.ui.style.DividerStyle
import com.denser.hyphen.ui.style.HyphenStyleConfig
import com.denser.hyphen.ui.style.InlineStyles
import com.denser.hyphen.ui.style.ListStyles
import com.denser.hyphen.ui.style.PillStyle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

/** A picture as grey values from 0 (black) to 255 (white), row after row. */
class GreyImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(pixels.size == width * height) { "${pixels.size} pixels for $width x $height" }
    }

    fun write(file: File) {
        val image = BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY)
        for (y in 0 until height) for (x in 0 until width) image.raster.setSample(x, y, 0, pixels[y * width + x])
        file.parentFile.mkdirs()
        check(ImageIO.write(image, "png", file)) { "No PNG writer" }
    }

    /** How much of the picture is not white: the share of pixels darker than [limit]. */
    fun inkShare(limit: Int = 128): Double = pixels.count { it < limit }.toDouble() / pixels.size

    /**
     * The share of pixels that are neither near black nor near white. A picture in black
     * and white only has few: the smoothed edges of its letters and lines.
     */
    fun midGreyShare(dark: Int = 64, light: Int = 192): Double = pixels.count { it in dark..light }.toDouble() / pixels.size

    companion object {
        fun read(file: File): GreyImage {
            val image = ImageIO.read(file) ?: error("${file.path} is no picture")
            val pixels = IntArray(image.width * image.height)
            // A grey picture is read sample by sample: getRGB would pass each value
            // through a colour space and hand back a different grey than was stored.
            val stored = image.type == BufferedImage.TYPE_BYTE_GRAY
            for (y in 0 until image.height) for (x in 0 until image.width) {
                pixels[y * image.width + x] =
                    if (stored) image.raster.getSample(x, y, 0) else grey(image.getRGB(x, y))
            }
            return GreyImage(image.width, image.height, pixels)
        }

        /** The grey value of an ARGB colour drawn on white. */
        fun grey(argb: Int): Int {
            val alpha = argb ushr 24 and 0xFF
            fun onWhite(channel: Int) = (channel * alpha + 255 * (255 - alpha)) / 255
            val r = onWhite(argb shr 16 and 0xFF)
            val g = onWhite(argb shr 8 and 0xFF)
            val b = onWhite(argb and 0xFF)
            return (r * 299 + g * 587 + b * 114 + 500) / 1000
        }
    }
}

/** Where two pictures differ. */
class ImageDifference(
    /** Pixels whose grey values are more than the allowed step apart. */
    val pixels: Int,
    /** The largest step between two pixels in the same place. */
    val largestStep: Int,
    /** The smallest box that holds every differing pixel: left, top, right, bottom. */
    val box: IntArray?,
) {
    val none: Boolean get() = pixels == 0

    override fun toString(): String =
        if (box == null) {
            "no difference (largest step $largestStep)"
        } else {
            "$pixels pixels differ, by up to $largestStep of 255, inside x ${box[0]}..${box[2]}, y ${box[1]}..${box[3]}"
        }
}

object Screenshots {
    /**
     * Two pixels are the same when their grey values are at most this far apart. The edge
     * of a letter may be smoothed a little differently by another processor; a missing
     * mark is the full range away.
     */
    const val ALLOWED_STEP = 24

    fun compare(expected: GreyImage, actual: GreyImage, allowedStep: Int = ALLOWED_STEP): ImageDifference {
        require(expected.width == actual.width && expected.height == actual.height) {
            "The pictures have different sizes: ${expected.width} x ${expected.height} and ${actual.width} x ${actual.height}"
        }
        var count = 0
        var largest = 0
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        for (i in expected.pixels.indices) {
            val step = abs(expected.pixels[i] - actual.pixels[i])
            if (step > largest) largest = step
            if (step > allowedStep) {
                count++
                val x = i % expected.width
                val y = i / expected.width
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        return ImageDifference(count, largest, if (count == 0) null else intArrayOf(left, top, right, bottom))
    }

    /** Both pictures side by side, with the differing pixels black on white to their right. */
    fun sideBySide(expected: GreyImage, actual: GreyImage, allowedStep: Int = ALLOWED_STEP): GreyImage {
        val width = expected.width
        val out = IntArray(width * 3 * expected.height)
        for (y in 0 until expected.height) for (x in 0 until width) {
            val i = y * width + x
            val row = y * width * 3
            out[row + x] = expected.pixels[i]
            out[row + width + x] = actual.pixels[i]
            out[row + 2 * width + x] = if (abs(expected.pixels[i] - actual.pixels[i]) > allowedStep) 0 else 255
        }
        return GreyImage(width * 3, expected.height, out)
    }

    // ---- drawing ----------------------------------------------------------------------

    private val fontsDir: File? by lazy {
        System.getProperty("hyphen.corpus.dir")?.let { File(it, "fonts") }?.takeIf { File(it, "Alef-Regular.ttf").isFile }
    }

    /** False when the pinned fonts were not fetched, as with `-Pcorpus.offline=skip`. */
    val available: Boolean get() = fontsDir != null

    private fun font(name: String): ByteArray = File(fontsDir ?: error("The pinned fonts were not fetched"), name).readBytes()

    private val textFont: FontFamily by lazy {
        FontFamily(
            Font("alef-regular", font("Alef-Regular.ttf"), FontWeight.Normal),
            Font("alef-bold", font("Alef-Bold.ttf"), FontWeight.Bold),
        )
    }

    /**
     * How letters are drawn, said outright. Left to the machine it differs from one
     * desktop to the next, and on one machine from the first field drawn to the next.
     */
    @OptIn(ExperimentalTextApi::class)
    private val LETTERS = FontRasterizationSettings(
        smoothing = FontSmoothing.AntiAlias,
        hinting = FontHinting.None,
        subpixelPositioning = false,
        autoHintingForced = false,
    )

    private val codeFont: FontFamily by lazy { FontFamily(Font("dm-mono-regular", font("DMMono-Regular.ttf"), FontWeight.Normal)) }

    /**
     * Black on white with no colour and no grey text, as an e-ink screen shows it: links
     * are underlined, a quote has a black bar, code stands on light grey in a fixed-width
     * font, and a checkbox is a drawn square.
     */
    private fun monochrome(): HyphenStyleConfig = HyphenStyleConfig(
        inline = InlineStyles(highlightPill = PillStyle(backgroundColor = Color(0xFFD0D0D0))),
        code = CodeStyles(
            inlineStyle = SpanStyle(fontFamily = codeFont),
            inlinePill = PillStyle(backgroundColor = Color(0xFFE8E8E8)),
            blockStyle = SpanStyle(fontFamily = codeFont),
            blockBackground = Color(0xFFEFEFEF),
            fenceMarkerColor = Color.Black,
            showLanguagePicker = false,
            showCopyButton = false,
        ),
        blockquote = BlockquoteStyle(barColor = Color.Black, backgroundColor = Color.Transparent),
        lists = ListStyles(
            checkbox = CheckboxStyle(
                checkedText = SpanStyle(textDecoration = TextDecoration.LineThrough),
                scale = 1f,
                content = { checked, _ -> PlainCheckbox(checked) },
            ),
        ),
        divider = DividerStyle(color = Color.Black, revealedTextColor = Color.Black),
        link = SpanStyle(textDecoration = TextDecoration.Underline),
    )

    @Composable
    private fun PlainCheckbox(checked: Boolean) {
        Canvas(Modifier.size(16.dp)) {
            val line = 1.5.dp.toPx()
            val inset = 2.dp.toPx()
            val side = size.minDimension - 2 * inset
            drawRect(Color.Black, topLeft = Offset(inset, inset), size = Size(side, side), style = Stroke(line))
            if (checked) {
                val a = Offset(inset + side * 0.22f, inset + side * 0.52f)
                val b = Offset(inset + side * 0.44f, inset + side * 0.74f)
                val c = Offset(inset + side * 0.80f, inset + side * 0.26f)
                drawLine(Color.Black, a, b, strokeWidth = line, cap = StrokeCap.Square)
                drawLine(Color.Black, b, c, strokeWidth = line, cap = StrokeCap.Square)
            }
        }
    }

    /**
     * Draws [markdown] in the real editor, off screen, without a caret.
     *
     * @param textScale 1 for the usual text size, 2 for text twice as large.
     */
    @OptIn(ExperimentalTestApi::class, ExperimentalTextApi::class)
    fun draw(
        markdown: String,
        width: Int,
        height: Int,
        textScale: Float = 1f,
        rightToLeft: Boolean = false,
        /** Highlights the code of fenced blocks, when given. */
        highlighter: CodeHighlighter? = null,
        /**
         * Draws with the library's own styles for e-ink and a steady cursor, as an e-ink
         * screen sets the editor up, instead of the test's black-and-white styles.
         */
        eink: Boolean = false,
        /** Done to the editor once it is drawn and before the picture is taken: a tap, a caret. */
        prepare: DesktopComposeUiTest.(HyphenTextState) -> Unit = {},
    ): GreyImage {
        var result: GreyImage? = null
        runDesktopComposeUiTest(width = width, height = height) {
            val state = HyphenTextState(markdown)
            val styles = if (eink) {
                HyphenStyleConfig.eink {
                    code = code.copy(inlineStyle = SpanStyle(fontFamily = codeFont), blockStyle = SpanStyle(fontFamily = codeFont))
                }
            } else {
                monochrome()
            }
            val config = styles.let { if (highlighter == null) it else it.copy(code = it.code.copy(highlighter = highlighter)) }
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = textScale)) {
                    Box(Modifier.fillMaxSize().background(Color.White)) {
                        HyphenBasicTextEditor(
                            state = state,
                            modifier = Modifier.fillMaxSize(),
                            textStyle = TextStyle(
                                fontFamily = textFont,
                                fontSize = 16.sp,
                                color = Color.Black,
                                platformStyle = PlatformTextStyle(null, PlatformParagraphStyle(LETTERS)),
                            ),
                            styleConfig = config,
                            cursorBrush = SolidColor(if (eink) Color.Black else Color.Unspecified),
                            cursorBlink = !eink,
                            layoutDirection = if (rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr,
                        )
                    }
                }
            }
            waitForIdle()
            prepare(state)
            waitForIdle()
            val map = onRoot().captureToImage().toPixelMap()
            result = GreyImage(map.width, map.height, IntArray(map.width * map.height) { GreyImage.grey(map.buffer[it]) })
        }
        return result ?: error("Nothing was drawn")
    }

    // ---- golden pictures --------------------------------------------------------------

    private fun goldenDir(): File =
        File(System.getProperty("hyphen.screenshots.dir") ?: error("hyphen.screenshots.dir is not set"))

    private fun reportsDir(): File =
        File(System.getProperty("hyphen.reports.dir") ?: error("hyphen.reports.dir is not set"), "screenshots")

    /**
     * Compares [actual] with the stored picture [name]. Returns `null` when they agree, or
     * the message to fail with. With `-Pratchet.update=true` the stored picture is
     * replaced instead, which is only right after the new one has been looked at.
     */
    fun verify(name: String, actual: GreyImage): String? {
        val golden = File(goldenDir(), "$name.png")
        val update = System.getProperty("hyphen.ratchet.update") == "true"
        val expected = if (golden.isFile) GreyImage.read(golden) else null
        val sameSize = expected != null && expected.width == actual.width && expected.height == actual.height
        val difference = if (sameSize) compare(expected!!, actual) else null
        if (difference != null && difference.none) return null

        if (update) {
            actual.write(golden)
            return null
        }
        val shown = File(reportsDir(), "$name.actual.png")
        actual.write(shown)
        val message = when {
            expected == null -> "No stored picture for \"$name\". This run's picture: ${shown.path}"
            difference == null ->
                "\"$name\" is ${actual.width} x ${actual.height}, the stored picture is ${expected.width} x ${expected.height}. " +
                    "This run's picture: ${shown.path}"
            else -> {
                val compared = File(reportsDir(), "$name.compared.png")
                sideBySide(expected, actual).write(compared)
                "\"$name\" is not drawn as stored: $difference. Stored, drawn and the difference side by side: ${compared.path}"
            }
        }
        return message + "\nLook at the picture, and if it is right store it: " +
            "./gradlew :hyphen:desktopTest --tests '*ScreenshotTest*' -Pratchet.update=true"
    }
}
