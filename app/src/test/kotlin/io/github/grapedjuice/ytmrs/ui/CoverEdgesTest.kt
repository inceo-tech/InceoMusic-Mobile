package io.github.grapedjuice.ytmrs.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.pow

private const val ART_END = 0.54f
private const val TITLE_TOP = 0.585f

private fun picture(w: Int, h: Int, at: (x: Int, y: Int) -> Int) = IntArray(w * h) { at(it % w, it / w) or (0xFF shl 24) }

private fun edgesOf(w: Int = 96, h: Int = 96, crop: Float = 1f, at: (x: Int, y: Int) -> Int) = coverEdges(picture(w, h, at), w, h, crop)

private fun flat(rgb: Int) = edgesOf { _, _ -> rgb }

private fun rgb(c: Color) = c.toArgb() and 0xFFFFFF

/** The full-screen cover's colors: what its edges give, and a background that text can always be read on. */
class CoverEdgesTest {
    private val stripes = intArrayOf(0xC02020, 0xC08020, 0x80C020, 0x20C080, 0x2080C0, 0x8020C0)

    private val covers = mapOf(
        "white" to flat(0xFFFFFF),
        "black" to flat(0x000000),
        "red" to flat(0xFF0000),
        "yellow" to flat(0xFFFF00),
        "sky blue" to flat(0x87CEEB),
        "gray" to flat(0x808080),
        "stripes" to edgesOf { x, _ -> stripes[x * 6 / 96] },
        "dark foot" to edgesOf { _, y -> if (y < 30) 0xE03020 else 0x0B0B0B },
    )

    private fun part(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

    private fun light(r: Float, g: Float, b: Float) = 0.2126 * part(r) + 0.7152 * part(g) + 0.0722 * part(b)

    private fun white(alpha: Float, r: Float, g: Float, b: Float): Double {
        fun over(v: Float) = alpha + v * (1f - alpha)
        return (light(over(r), over(g), over(b)) + 0.05) / (light(r, g, b) + 0.05)
    }

    private fun lightAt(px: FloatArray, x: Int, y: Int) = ((y * MELT_WIDTH + x) * 3).let { light(px[it], px[it + 1], px[it + 2]) }

    @Test
    fun theSixColorsAreTheFootsFromLeftToRight() {
        // A dark blue over them: a picture with next to no color in it is read as grays.
        val edges = edgesOf { x, y -> if (y < 80) 0x102040 else stripes[x * 6 / 96] }
        assertEquals(stripes.toList(), edges.columns.map { rgb(it) })
    }

    @Test
    fun aSquareInATallAreaLosesItsSides() {
        val edges = edgesOf(crop = 0.5f) { x, _ -> if (x < 24 || x >= 72) 0x00FF00 else 0x2040E0 }
        assertTrue(edges.columns.all { rgb(it) == 0x2040E0 })
    }

    @Test
    fun aWidePictureIsCutToItsMiddle() {
        // 16:9, shown as wide as it is tall: the middle 54 of 96 across.
        val edges = edgesOf(w = 96, h = 54, crop = 1f) { x, _ -> if (x < 21 || x >= 75) 0x00FF00 else stripes[(x - 21) / 9] }
        assertEquals(stripes.toList(), edges.columns.map { rgb(it) })
    }

    @Test
    fun theBackgroundNeverGetsLighterFurtherDown() {
        for ((name, edges) in covers) {
            val px = meltPixels(edges, ART_END, TITLE_TOP, 0f)
            for (x in 0 until MELT_WIDTH) {
                for (y in 1 until MELT_HEIGHT) {
                    assertTrue("$name at $x $y", lightAt(px, x, y) <= lightAt(px, x, y - 1) + 0.000001)
                }
            }
        }
    }

    @Test
    fun theTextReadsOnEveryCover() {
        for ((name, edges) in covers) {
            for ((artEnd, titleTop) in listOf(ART_END to TITLE_TOP, 0.4f to 0.45f, 0.7f to 0.74f)) {
                val px = meltPixels(edges, artEnd, titleTop, 0f)
                for (y in 0 until MELT_HEIGHT) {
                    val down = (y + 0.5f) / MELT_HEIGHT
                    if (down < titleTop) continue
                    for (x in 0 until MELT_WIDTH) {
                        val at = (y * MELT_WIDTH + x) * 3
                        val alpha = if (down >= titleTop + 0.13f) 0.62f else 0.78f
                        assertTrue("$name at $x $y", white(alpha, px[at], px[at + 1], px[at + 2]) >= 4.5)
                    }
                }
            }
        }
    }

    @Test
    fun aDarkFootTakesTheVividColor() {
        val edges = covers.getValue("dark foot")
        assertTrue(edges.darkFoot)
        assertEquals(0xE03020, rgb(edges.vivid))
        val px = meltPixels(edges, ART_END, TITLE_TOP, 0f)
        val at = (MELT_HEIGHT / 3 * MELT_WIDTH + MELT_WIDTH / 2) * 3
        assertTrue(px[at] > 0.2f && px[at] > px[at + 1] * 2 && px[at] > px[at + 2] * 2)
    }

    @Test
    fun aFewStrayPointsAreNoVividColor() {
        val edges = edgesOf { x, y -> if (x < 4 && y < 4) 0xFF0000 else 0x0B0B0B }
        assertTrue(!edges.darkFoot)
    }

    @Test
    fun aBlackAndWhiteCoverStaysGray() {
        // As a JPEG leaves it, a touch off gray.
        val edges = edgesOf { x, y -> ((x * 2 + y) % 256).let { (it shl 16) or (it shl 8) or minOf(it + 2, 255) } }
        assertTrue(!edges.darkFoot)
        for (c in edges.columns + edges.top + edges.vivid) assertTrue(c.red == c.green && c.green == c.blue)
        val px = meltPixels(edges, ART_END, TITLE_TOP, 0f)
        for (i in px.indices step 3) assertTrue(abs(px[i] - px[i + 1]) < 0.001f && abs(px[i] - px[i + 2]) < 0.001f)
    }

    @Test
    fun dimBrightCoversMakesItDarker() {
        val edges = covers.getValue("white")
        val plain = meltPixels(edges, ART_END, TITLE_TOP, 0f)
        val dimmed = meltPixels(edges, ART_END, TITLE_TOP, 0.6f)
        assertTrue(dimmed[0] < plain[0] - 0.3f)
        assertTrue(topShade(edges, 0.6f).alpha > topShade(edges, 0f).alpha)
    }

    @Test
    fun theTopShadeGrowsWithTheCoversLight() {
        val shades = listOf(0x202020, 0x999999, 0xFFFFFF).map { topShade(flat(it), 0f).alpha }
        assertEquals(0.30f, shades[0], 0.01f)
        assertEquals(0.45f, shades[1], 0.01f)
        assertEquals(0.56f, shades[2], 0.01f)
    }

    @Test
    fun theLastCoverIsReadAsItWasWritten() {
        for (edges in covers.values) {
            val kept = LastEdges("https://lh3.googleusercontent.com/a b=w1200", 166, edges)
            assertEquals(kept, LastEdges.decode(kept.encode()))
        }
    }

    @Test
    fun brokenTextGivesNothing() {
        val good = LastEdges("a", 166, covers.getValue("red")).encode()
        val broken = listOf(null, "", "a", good.dropLast(2), "2" + good.drop(1), good.replace("false", "no"), good.replace(" 166 ", " x "))
        for (line in broken) assertNull(line, LastEdges.decode(line))
    }
}

/** The background as a picture: the same colors as it was worked out in. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverEdgesPictureTest {
    @Test
    fun thePictureHasTheWorkedOutColors() {
        val edges = coverEdges(picture(96, 96) { _, _ -> 0x87CEEB }, 96, 96, 1f)
        val picture = meltPicture(edges, ART_END, TITLE_TOP, 0f)
        assertNotNull(picture)
        assertEquals(Bitmap.Config.RGBA_F16, picture.config)
        val px = meltPixels(edges, ART_END, TITLE_TOP, 0f)
        for (y in listOf(0, 80, MELT_HEIGHT - 1)) {
            val at = (y * MELT_WIDTH + 12) * 3
            val got = picture.getPixel(12, y)
            assertEquals(px[at] * 255f, (got shr 16 and 0xFF).toFloat(), 2f)
            assertEquals(px[at + 1] * 255f, (got shr 8 and 0xFF).toFloat(), 2f)
            assertEquals(px[at + 2] * 255f, (got and 0xFF).toFloat(), 2f)
        }
    }
}
