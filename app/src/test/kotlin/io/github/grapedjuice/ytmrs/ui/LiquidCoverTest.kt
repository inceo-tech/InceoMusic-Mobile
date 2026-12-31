package io.github.grapedjuice.ytmrs.ui

import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import io.github.grapedjuice.ytmrs.screens.PHONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The swipe on a full-screen cover: where its front is, and the plain drawing of it, which has to be
 * the resting picture at both ends. The refraction is a shader and can only be seen on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class LiquidCoverTest {
    @get:Rule
    val screen = createComposeRule()

    private val width = 390f
    private val half = 13f

    /** The part of the front that is on the screen. */
    private fun shown(x: Float) = x.coerceIn(-half, width + half)

    @Test
    fun theLeadReachesBothEndsAndNeverGoesBack() {
        assertEquals(0f, liquidLead(0f), 0f)
        assertEquals(1f, liquidLead(1f), 0f)
        assertEquals(0f, liquidLead(-1f), 0f)
        assertEquals(1f, liquidLead(2f), 0f)
        var last = 0f
        for (i in 1..1000) {
            val led = liquidLead(i / 1000f)
            assertTrue("at $i", led > last)
            assertEquals(1f - led, liquidLead(1f - i / 1000f), 1e-5f)
            last = led
        }
        // Ahead of the finger at the start.
        assertTrue(liquidLead(0.05f) > 0.05f)
    }

    @Test
    fun theFrontStartsAndEndsOffTheScreen() {
        for (y in listOf(0f, 100f, 240f, 468f)) {
            assertEquals(width + half + 4f, liquidFront(0f, -1, width, y, 240f), 1e-3f)
            assertEquals(-half - 4f, liquidFront(1f, -1, width, y, 240f), 1e-3f)
            assertEquals(-half - 4f, liquidFront(0f, 1, width, y, 240f), 1e-3f)
            assertEquals(width + half + 4f, liquidFront(1f, 1, width, y, 240f), 1e-3f)
        }
    }

    @Test
    fun whatShowsOfTheFrontOnlyGoesOneWay() {
        for (y in listOf(0f, 240f, 468f)) {
            var last = shown(liquidFront(0f, -1, width, y, 240f))
            for (i in 1..1000) {
                val x = shown(liquidFront(i / 1000f, -1, width, y, 240f))
                assertTrue("at $i, row $y", x <= last + 1e-3f)
                last = x
            }
        }
    }

    @Test
    fun theOtherDirectionIsTheMirrorImage() {
        for (i in 0..20) for (y in listOf(0f, 180f, 400f)) {
            val next = liquidFront(i / 20f, -1, width, y, 240f)
            val previous = liquidFront(i / 20f, 1, width, y, 240f)
            assertEquals(width - next, previous, 1e-3f)
        }
    }

    @Test
    fun itBulgesAtTheFingerTowardTheCoverThatLeaves() {
        for (finger in listOf(100f, 300f)) {
            val rows = (0..468).map { liquidFront(0.5f, -1, width, it.toFloat(), finger) }
            assertEquals(finger.toInt(), rows.indices.minBy { rows[it] })
            val other = (0..468).map { liquidFront(0.5f, 1, width, it.toFloat(), finger) }
            assertEquals(finger.toInt(), other.indices.maxBy { other[it] })
        }
    }

    @Test
    fun theDissolveGoesFromAllToNothing() {
        screen.setContent {
            Canvas(Modifier.size(100.dp, 100.dp).background(Color.Black).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                drawRect(Color.White)
                drawCoverEnds(size.height, Color.Transparent, 0f, 1f)
            }
        }
        val map = screen.onRoot().captureToImage().toPixelMap()
        val height = map.height
        fun left(at: Float) = map[map.width / 2, (height * at).toInt().coerceAtMost(height - 1)].red
        assertEquals(1f, left(0f), 1e-2f)
        assertEquals(1f, left(0.57f), 1e-2f)
        assertEquals(0.5f, left(0.79f), 0.04f)
        assertEquals(0f, left(1f), 1e-2f)
    }

    private fun picture(w: Int, h: Int, from: Int, to: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), from, to, Shader.TileMode.CLAMP) }
        android.graphics.Canvas(bitmap).drawPaint(paint)
        return bitmap
    }

    private val red = picture(400, 400, 0xFFE04030.toInt(), 0xFF601020.toInt())
    private val blue = picture(400, 400, 0xFF3060E0.toInt(), 0xFF102060.toInt())
    private val redBack = picture(24, 160, 0xFF701810.toInt(), 0xFF200808.toInt())
    private val blueBack = picture(24, 160, 0xFF182870.toInt(), 0xFF080C20.toInt())
    private val redShade = Color(0f, 0f, 0f, 0.5f)
    private val blueShade = Color(0f, 0f, 0f, 0.3f)

    /** Which picture is on the screen: 0 and 1 the two at rest, 2 the swipe. */
    private var what by mutableIntStateOf(0)
    private var progress by mutableFloatStateOf(0f)
    private var direction by mutableIntStateOf(-1)
    private var amount by mutableFloatStateOf(1f)
    private var artHeight = 0

    private fun open() {
        screen.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val w = constraints.maxWidth
                val h = (w * 1.2f).toInt()
                artHeight = h
                // Between two rows of pixels, as a real screen's often is.
                val art = Size(w.toFloat(), h + 0.6f)
                if (what == 2) {
                    PlainLiquidCover(
                        red, blue, redBack, blueBack, redShade, blueShade, art,
                        progress = { progress }, direction = { direction }, fingerY = { h / 2f },
                    )
                } else {
                    Resting(if (what == 0) red else blue, if (what == 0) redBack else blueBack, if (what == 0) redShade else blueShade, w, h)
                }
            }
        }
    }

    /** The cover as it rests: its background stretched, the dissolved cover, the shade. */
    @Composable
    private fun Resting(cover: Bitmap, back: Bitmap, shade: Color, w: Int, h: Int) {
        val density = LocalDensity.current
        Box(Modifier.fillMaxSize()) {
            Canvas(Modifier.fillMaxSize()) {
                drawIntoCanvas { it.nativeCanvas.drawBitmap(back, null, RectF(0f, 0f, size.width, size.height), Paint(Paint.FILTER_BITMAP_FLAG)) }
            }
            Image(
                cover.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = with(density) { Modifier.size(w.toDp(), (h + 1).toDp()) }
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        // Just as the stage draws it: cut to the art area, which the layer's clip does there.
                        val end = h + 0.6f
                        clipRect(bottom = end) {
                            this@drawWithContent.drawContent()
                            drawCoverEnds(end, shade, TOP_SHADE_HEIGHT.toPx(), amount)
                        }
                    },
            )
        }
    }

    private fun pixels(of: Int, at: Float = 0f): PixelMap {
        what = of
        progress = at
        screen.waitForIdle()
        return screen.onRoot().captureToImage().toPixelMap()
    }

    private fun apart(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    /** How far apart the two are at their worst, every fourth pixel. */
    private fun worst(a: PixelMap, b: PixelMap): Float {
        var worst = 0f
        for (y in 0 until a.height step 4) for (x in 0 until a.width step 4) worst = maxOf(worst, apart(a[x, y], b[x, y]))
        return worst
    }

    private val close = 4f / 255f

    @Test
    fun atBothEndsItIsTheRestingPicture() {
        open()
        val first = pixels(0)
        val second = pixels(1)
        assertTrue(worst(first, second) > 0.2f)
        for (way in listOf(-1, 1)) {
            direction = way
            assertTrue(worst(first, pixels(2, 0f)) <= close)
            assertTrue(worst(second, pixels(2, 1f)) <= close)
            // Past the ends is the ends.
            assertTrue(worst(first, pixels(2, -0.3f)) <= close)
            assertTrue(worst(second, pixels(2, 1.3f)) <= close)
        }
    }

    @Test
    fun halfWayEachSideHasItsOwnCover() {
        open()
        val first = pixels(0)
        val second = pixels(1)
        for (way in listOf(-1, 1)) {
            direction = way
            val between = pixels(2, 0.5f)
            val y = artHeight / 4
            val (left, right) = if (way < 0) first to second else second to first
            assertTrue(apart(between[2, y], left[2, y]) <= close)
            val x = between.width - 3
            assertTrue(apart(between[x, y], right[x, y]) <= close)
        }
    }

    @Test
    fun withNoDissolveTheCoverIsLeftAlone() {
        open()
        val whole = pixels(0)
        amount = 0f
        screen.waitForIdle()
        val kept = screen.onRoot().captureToImage().toPixelMap()
        val y = artHeight - 2
        assertTrue(apart(kept[kept.width / 2, y], whole[whole.width / 2, y]) > 0.1f)
        // Above where the dissolve starts, nothing changes.
        assertTrue(apart(kept[kept.width / 2, artHeight / 3], whole[whole.width / 2, artHeight / 3]) <= close)
    }

    @Test
    fun tinyGoneAndMissingPicturesDoNotStopIt() {
        val tiny = picture(1, 1, 0xFF808080.toInt(), 0xFF808080.toInt())
        val gone = picture(8, 8, 0xFF808080.toInt(), 0xFF808080.toInt()).apply { recycle() }
        var at by mutableFloatStateOf(0.5f)
        screen.setContent {
            PlainLiquidCover(
                tiny, gone, null, gone, redShade, blueShade, Size(300f, 360f),
                progress = { at }, direction = { 1 }, fingerY = { -50f },
            )
        }
        for (p in listOf(0f, 0.5f, 1f)) {
            at = p
            screen.waitForIdle()
            screen.onRoot().captureToImage()
        }
    }
}
