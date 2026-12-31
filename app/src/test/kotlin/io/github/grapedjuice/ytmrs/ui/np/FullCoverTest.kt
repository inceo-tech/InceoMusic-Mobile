package io.github.grapedjuice.ytmrs.ui.np

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the cover is full screen, how tall it is then, and where it is on its way between its places. */
class FullCoverTest {
    private val width = 1080f
    private val height = 2340f
    private val gap = 90f

    @Test
    fun itIsAFifthTallerThanTheScreenIsWideAtMost() {
        assertEquals(width * 1.2f, fullArtHeight(width, height, titleTop = 1600f, gap), 0.01f)
    }

    @Test
    fun itEndsOverTheTitle() {
        assertEquals(1200f - gap, fullArtHeight(width, height, titleTop = 1200f, gap), 0.01f)
    }

    @Test
    fun withTooLittleRoomOverTheTitleItStaysSquare() {
        assertEquals(918f, fullArtHeight(width, height, titleTop = 918f + gap, gap), 0.01f)
        assertEquals(0f, fullArtHeight(width, height, titleTop = 917f + gap, gap), 0f)
    }

    @Test
    fun aSquatOrUnmeasuredWindowHasTheSquareCover() {
        assertEquals(0f, fullArtHeight(width, width * 1.59f, titleTop = 1300f, gap), 0f)
        assertTrue(fullArtHeight(width, width * 1.6f, titleTop = 1300f, gap) > 0f)
        assertEquals(0f, fullArtHeight(height, width, titleTop = 700f, gap), 0f)
        assertEquals(0f, fullArtHeight(width, height, titleTop = 0f, gap), 0f)
        assertEquals(0f, fullArtHeight(0f, height, titleTop = 1300f, gap), 0f)
    }

    @Test
    fun smallPicturesStaySquare() {
        assertTrue(sharpEnough(544, 544))
        assertTrue(sharpEnough(480, 480))
        assertFalse(sharpEnough(479, 479))
        // A wide one is cut at its sides.
        assertTrue(sharpEnough(1280, 720))
        assertFalse(sharpEnough(960, 540))
        assertFalse(sharpEnough(480, 270))
    }

    private val art = Size(width, 1296f)
    private val slot = Rect(72f, 400f, 1008f, 1336f)
    private val bar = Rect(36f, 1950f, 1044f, 2130f)
    private val mini = Rect(24f, 24f, 156f, 156f)
    private val thumb = Rect(156f, 96f, 288f, 228f)

    private fun geo(open: Float, full: FullCover?) = PlayerGeometry({ open }, dropped = { 0f }, away = { 0f }).also {
        it.screen = IntSize(width.toInt(), height.toInt())
        it.bar = bar
        it.miniCover = mini
        it.bigCover = slot
        it.full = full
    }

    private fun full() = FullCover().also { it.art = art }

    @Test
    fun openItIsTheArtAreaAndClosedTheMiniPlayersCover() {
        val inBar = mini.translate(bar.left, bar.top)
        assertEquals(Rect(Offset.Zero, art), geo(1f, full()).cover(0f, thumb))
        assertEquals(inBar, geo(0f, full()).cover(0f, thumb))
        // Without it everything is as it was.
        assertEquals(slot, geo(1f, null).cover(0f, thumb))
        assertEquals(inBar, geo(0f, null).cover(0f, thumb))
    }

    @Test
    fun onTheLyricsScreenItIsTheThumbnail() {
        assertEquals(thumb, geo(1f, full()).cover(1f, thumb))
        assertEquals(mini.translate(bar.left, bar.top), geo(0f, full()).cover(1f, thumb))
    }

    @Test
    fun thePictureIsASquareThatCoversTheArtArea() {
        assertEquals(1296f, full().side, 0f)
        assertEquals(width, FullCover().also { it.art = Size(width, 960f) }.side, 0f)
    }

    @Test
    fun theTitlesTopIsKnownOnceBothPartsAre() {
        val geo = geo(1f, null)
        assertEquals(0f, geo.titleTop, 0f)
        geo.controlsTop = 200f
        assertEquals(0f, geo.titleTop, 0f)
        geo.titleDown = 1100f
        assertEquals(1300f, geo.titleTop, 0f)
    }
}
