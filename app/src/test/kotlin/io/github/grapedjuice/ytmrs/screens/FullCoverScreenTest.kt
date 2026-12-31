package io.github.grapedjuice.ytmrs.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.media3.common.MediaItem
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import android.os.Looper
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CompletableDeferred
import org.robolectric.Shadows.shadowOf
import java.io.IOException
import coil3.request.SuccessResult
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.player.Origin
import io.github.grapedjuice.ytmrs.player.PlayerState
import io.github.grapedjuice.ytmrs.player.QueueItem
import io.github.grapedjuice.ytmrs.player.QueueView
import io.github.grapedjuice.ytmrs.ui.LIQUID
import io.github.grapedjuice.ytmrs.ui.LocalUi
import io.github.grapedjuice.ytmrs.ui.LookPrefs
import io.github.grapedjuice.ytmrs.ui.LookStyle
import io.github.grapedjuice.ytmrs.ui.PlayerCover
import io.github.grapedjuice.ytmrs.ui.Ui
import io.github.grapedjuice.ytmrs.ui.np.PlayerGeometry
import io.github.grapedjuice.ytmrs.ui.np.PlayerSheet
import io.github.grapedjuice.ytmrs.ui.rememberUi
import io.github.grapedjuice.ytmrs.player.PlayerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

private const val BLUE = "https://covers.invalid/full-sky"
private const val RED = "https://covers.invalid/full-sunset"
private const val TINY = "https://covers.invalid/full-tiny"
private const val GREEN = "https://covers.invalid/full-meadow"
private const val BROKEN = "https://covers.invalid/full-broken"
private const val LATE = "https://covers.invalid/full-late"
/** A small picture whose size is slow to be known, though the picture itself is not. */
private const val SLOW_SMALL = "https://covers.invalid/full-slow-small"

/**
 * [PHONE] at a low density, for the tests with something in motion: every frame of it is drawn in software, and at the
 * phone's own density one takes seconds. Sizes in dp are the same. The lower one of the two is for those that keep no
 * picture of the screen.
 */
private const val MOVING = "w411dp-h891dp-ldpi"
private const val MOVING_PICTURED = "w411dp-h891dp-mdpi"

/** Made-up covers: a blue sky with a figure and a red mark, an evening with a sun, and a picture too small for the screen. */
private fun made(url: String): Bitmap {
    val small = url == TINY || url == SLOW_SMALL
    val w = if (small) 480 else 1200
    val h = if (small) 270 else 1200
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val (top, foot) = when (url) {
        RED -> 0xFFC2240C.toInt() to 0xFF5A0D02.toInt()
        GREEN, SLOW_SMALL -> 0xFF2F8F3A.toInt() to 0xFF0C3D14.toInt()
        else -> 0xFF5D87A1.toInt() to 0xFF9DBBC6.toInt()
    }
    paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, foot, Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
    paint.shader = null
    if (url == RED) {
        paint.color = 0xFFFFB25A.toInt()
        canvas.drawCircle(w * 0.55f, h * 0.36f, h * 0.27f, paint)
        paint.color = 0xFF1A0503.toInt()
        canvas.drawCircle(w * 0.45f, h * 0.42f, h * 0.13f, paint)
        canvas.drawOval(w * 0.22f, h * 0.52f, w * 0.74f, h * 1.3f, paint)
    } else {
        paint.color = 0xFF2B2F36.toInt()
        paint.strokeWidth = w * 0.012f
        canvas.drawLine(w * 0.12f, 0f, w * 0.52f, h * 0.6f, paint)
        canvas.drawLine(w * 0.28f, 0f, w * 0.6f, h * 0.55f, paint)
        paint.color = 0xFFE9837F.toInt()
        canvas.drawOval(w * 0.4f, h * 0.38f, w * 0.68f, h * 0.72f, paint)
        paint.color = 0xFF241815.toInt()
        canvas.drawCircle(w * 0.56f, h * 0.79f, h * 0.085f, paint)
        paint.color = 0xFFF2F2F2.toInt()
        canvas.drawRect(w * 0.82f, h * 0.05f, w * 0.96f, h * 0.15f, paint)
    }
    return bitmap
}

/** The whole player with a full-screen cover, open over made-up covers, beside the square one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class FullCoverScreenTest : OfflineScreens() {
    private var state by mutableStateOf(PlayerState(artworkUri = BLUE, mediaId = "one", title = "Paper Kite Parade", artist = "The Paper Kites Club", durationMs = 297_000))
    private var queue by mutableStateOf(QueueView())
    private lateinit var prefs: LookPrefs
    private lateinit var ui: Ui
    private lateinit var geo: PlayerGeometry

    /** Holds back the cover that comes late. */
    private val late = CompletableDeferred<Unit>()

    private fun item(id: String, url: String) = QueueItem(1, id, id, "Somebody", url, Origin.entries.first(), false, MediaItem.Builder().setMediaId(id).build())

    private fun open(cover: PlayerCover, style: LookStyle = LookStyle.Aeri, direction: LayoutDirection = LayoutDirection.Ltr) {
        app(signedIn = false, downloads = false)
        val pictures = Interceptor { chain ->
            val url = chain.request.data.toString()
            if (url == LATE) late.await()
            // Only the read for its colors keeps nothing in memory.
            if (url == SLOW_SMALL && chain.request.memoryCachePolicy == CachePolicy.DISABLED) late.await()
            if (url == BROKEN) {
                ErrorResult(null, chain.request, IOException("not to be had"))
            } else {
                SuccessResult(made(url).asImage(), chain.request, DataSource.MEMORY)
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        SingletonImageLoader.setUnsafe(ImageLoader.Builder(context).components { add(pictures) }.build())
        context.getSharedPreferences("look", Context.MODE_PRIVATE).edit().clear().putString("player_cover", cover.name).commit()
        prefs = savedLook(style)
        val player = PlayerController(context)
        screen.mainClock.autoAdvance = false
        screen.show(style, prefs) {
            CompositionLocalProvider(LocalUi provides rememberUi(model, player), LocalLayoutDirection provides direction) {
                ui = LocalUi.current
                geo = remember { PlayerGeometry({ ui.np.value }, dropped = { 0f }, away = { 0f }) }
                LaunchedEffect(ui) { ui.np.snapTo(1f) }
                Box(Modifier.fillMaxSize()) { PlayerSheet(ui, state, queue, geo, Modifier, idle = { false }) }
            }
        }
        settle()
        settle()
    }

    private fun change(what: () -> Unit) {
        screen.runOnUiThread {
            what()
            Snapshot.sendApplyNotifications()
        }
        settle()
    }

    private fun pixels() = screen.onRoot().captureToImage().toPixelMap()

    private fun near(a: Color, b: Color) = abs(a.red - b.red) < 0.06f && abs(a.green - b.green) < 0.06f && abs(a.blue - b.blue) < 0.06f

    /** Where Now Playing's own part is: the mini player's, faded out at the top, has the same words. */
    private fun lowest(nodes: SemanticsNodeInteractionCollection): Rect = nodes.fetchSemanticsNodes().maxBy { it.boundsInRoot.top }.boundsInRoot

    private fun title() = lowest(screen.onAllNodesWithText("Paper Kite Parade"))

    private fun places() = listOf(
        title(),
        lowest(screen.onAllNodesWithText("The Paper Kites Club")),
        lowest(screen.onAllNodesWithText("Lyrics")),
        lowest(screen.onAllNodesWithText("Up next")),
        lowest(screen.onAllNodesWithContentDescription(string(R.string.play))),
        lowest(screen.onAllNodesWithContentDescription(string(R.string.close_now_playing))),
    )

    /** Whether the cover's own sky is at the screen's left edge, a good way down. */
    private fun PixelMap.coverAtTheEdge(): Boolean {
        val c = this[2, (width * 0.45f).roundToInt()]
        return c.blue > 0.55f && c.blue > c.red + 0.12f
    }

    private fun untilFull() = until("The full cover did not come") {
        settle()
        pixels().coverAtTheEdge() && geo.full?.face?.melt != null
    }

    @Test
    fun theControlsStayWhereTheyAre() {
        open(PlayerCover.Square)
        val square = places()
        assertTrue("square already covers the edge", !pixels().coverAtTheEdge())
        picture("full-cover-square")
        change { prefs.setPlayerCover(PlayerCover.Full) }
        untilFull()
        assertEquals(square, places())
        picture("full-cover-phone")
        change { prefs.setPlayerCover(PlayerCover.Square) }
        until("The square did not come back") {
            settle()
            !pixels().coverAtTheEdge()
        }
        assertEquals(square, places())
    }

    @Test
    fun theCoverFillsTheTopAndDissolvesUnderTheTopBar() {
        open(PlayerCover.Full)
        untilFull()
        val map = pixels()
        val art = geo.full!!.art
        val face = geo.full!!.face!!
        assertEquals("over the whole width", map.width.toFloat(), art.width, 0.5f)
        assertTrue("over the title", art.height < title().top)
        // Where it ends there is only the background: the same on a column the cover has something on and on one it has not.
        val foot = art.height.toInt() - 2
        val melt = face.melt!!
        assertTrue("$melt", melt.height == 160)
        for (x in listOf(2, map.width / 2, map.width - 3)) {
            val around = map[x, foot]
            val under = map[x, foot + 6]
            assertTrue("a step at the cover's end, column $x: $around and $under", near(around, under))
        }
        // The top bar is over it.
        val label = screen.onNodeWithText(string(R.string.now_playing).uppercase()).fetchSemanticsNode().boundsInRoot
        val white = (label.left.toInt() until label.right.toInt()).any { x ->
            (label.top.toInt() until label.bottom.toInt()).any { y -> map[x, y].let { it.red > 0.9f && it.green > 0.9f && it.blue > 0.9f } }
        }
        assertTrue("the words are under the cover", white)
    }

    @Test
    fun rightToLeftItFillsTheSameRoom() {
        open(PlayerCover.Full, direction = LayoutDirection.Rtl)
        untilFull()
        val map = pixels()
        val y = (map.width * 0.45f).roundToInt()
        assertTrue("not up to the right edge", map[map.width - 3, y].let { it.blue > 0.55f && it.blue > it.red + 0.12f })
        picture("full-cover-right-to-left")
    }

    @Test
    fun aSmallPictureStaysSquare() {
        state = state.copy(artworkUri = TINY)
        open(PlayerCover.Full)
        until("Its colors did not come") {
            settle()
            geo.full?.face != null && geo.full?.on == false
        }
        settle()
        assertTrue(!pixels().coverAtTheEdge())
        picture("full-cover-small-picture")
    }

    @Test
    @Config(qualifiers = MOVING_PICTURED)
    fun aSwipePoursTheNextCoverInAndLands() {
        queue = QueueView(rest = listOf(item("two", RED)))
        open(PlayerCover.Full)
        untilFull()
        until("The next one was not ready") {
            settle()
            geo.full!!.canPour(BLUE, RED)
        }
        val places = places()
        val y = geo.full!!.art.height * 0.55f
        screen.onRoot().performTouchInput {
            down(Offset(width * 0.85f, y))
            repeat(10) { moveBy(Offset(-width * 0.05f, 0f)) }
        }
        settle()
        assertTrue("no picture of the swipe", geo.full!!.pouring)
        val half = pixels()
        val row = (geo.full!!.art.height * 0.2f).toInt()
        assertTrue("the old cover is gone already", half[2, row].let { it.blue > it.red })
        assertTrue("the new one is not in", half[half.width - 3, row].let { it.red > it.blue })
        picture("full-cover-swipe-half")
        assertEquals(places, places())
        screen.onRoot().performTouchInput { up() }
        until("It did not land") {
            settle()
            !geo.full!!.pouring && geo.full!!.face?.url == RED && pixels()[2, row].let { it.red > it.blue }
        }
        picture("full-cover-swipe-landed")
    }

    @Test
    @Config(qualifiers = MOVING)
    fun aShortSwipeSpringsBack() {
        queue = QueueView(rest = listOf(item("two", RED)))
        open(PlayerCover.Full)
        untilFull()
        until("The next one was not ready") {
            settle()
            geo.full!!.canPour(BLUE, RED)
        }
        val row = (geo.full!!.art.height * 0.2f).toInt()
        // Short of where it lands, and too slow to be a flick.
        screen.onRoot().performTouchInput {
            down(Offset(width * 0.8f, height * 0.3f))
            repeat(12) { moveBy(Offset(-width * 0.01f, 0f), delayMillis = 100) }
        }
        settle()
        assertTrue("no picture of the swipe", geo.full!!.pouring)
        screen.onRoot().performTouchInput { up() }
        until("It did not come back") {
            settle()
            !geo.full!!.pouring
        }
        assertEquals(BLUE, geo.full!!.face?.url)
        assertTrue(pixels()[pixels().width - 3, row].let { it.blue > it.red })
    }

    @Test
    fun atTheQueuesEndItGivesWayAndComesBack() {
        open(PlayerCover.Full)
        untilFull()
        val y = geo.full!!.art.height * 0.5f
        val row = (geo.full!!.art.height * 0.3f).toInt()
        fun line(map: PixelMap) = (0 until map.width).map { map[it, row] }
        val still = line(pixels())
        screen.onRoot().performTouchInput {
            down(Offset(width * 0.8f, y))
            repeat(8) { moveBy(Offset(-width * 0.05f, 0f)) }
        }
        settle()
        assertTrue(!geo.full!!.pouring)
        val given = line(pixels())
        assertTrue("it did not move", still != given)
        // Still to both edges.
        assertTrue(given.first().blue > given.first().red && given.last().blue > given.last().red)
        screen.onRoot().performTouchInput { up() }
        until("It did not come back") {
            settle()
            line(pixels()) == still
        }
    }

    /** The player open with the square cover: where its controls are. Then the full one, waited for. */
    private fun squareThenFull(style: LookStyle = LookStyle.Aeri): List<Rect> {
        open(PlayerCover.Square, style)
        val square = places()
        change { prefs.setPlayerCover(PlayerCover.Full) }
        untilFull()
        return square
    }

    /** How far apart the two are on the average in [area], 0 to 1. */
    private fun apart(a: PixelMap, b: PixelMap, area: Rect): Float {
        var sum = 0f
        var n = 0
        for (y in area.top.toInt() until area.bottom.toInt()) {
            for (x in area.left.toInt() until area.right.toInt()) {
                val p = a[x, y]
                val q = b[x, y]
                sum += (abs(p.red - q.red) + abs(p.green - q.green) + abs(p.blue - q.blue)) / 3f
                n++
            }
        }
        return sum / n
    }

    private fun at(open: Float) = change { ui.np.follow(open) }

    @Test
    fun closedItIsTheSquarePlayersAllTheWay() {
        open(PlayerCover.Square)
        at(0.002f)
        val bar = geo.bar
        val mini = geo.miniCover.translate(bar.topLeft)
        val small = pixels()
        at(0.5f)
        // Beside the shrinking cover, a little under the shape's top.
        val beside = Rect(Offset(pixels().width - 12f, geo.frame().top + 120f), Size(8f, 8f))
        val half = pixels()
        change { ui.np.snapTo(1f) }
        change { prefs.setPlayerCover(PlayerCover.Full) }
        untilFull()
        at(0.002f)
        val closed = pixels()
        assertTrue("the cover at the mini player", apart(small, closed, mini) < 0.02f)
        assertTrue("the mini player", apart(small, closed, bar) < 0.02f)
        at(0.5f)
        assertTrue("the cover's colors are still up half way", apart(half, pixels(), beside) < 0.02f)
        for (percent in listOf(95, 90, 75, 60, 40, 12, 0)) {
            at(percent / 100f)
            picture("full-cover-closing-$percent")
        }
    }

    @Test
    fun onTheLyricsScreenItIsTheSameThumbnail() {
        open(PlayerCover.Square)
        change { ui.openLyrics() }
        settle()
        val square = pixels()
        change { ui.closeLyrics() }
        settle()
        change { prefs.setPlayerCover(PlayerCover.Full) }
        untilFull()
        change { ui.openLyrics() }
        settle()
        val full = pixels()
        val header = Rect(0f, 0f, full.width.toFloat(), 90f * full.width / 411f)
        assertTrue("the header with its thumbnail", apart(square, full, header) < 0.01f)
        picture("full-cover-lyrics")
    }

    /** The controls where the square cover has them, and all but the top bar's under the full one. */
    private fun assertRoomForTheControls(square: List<Rect>) {
        val full = places()
        assertEquals(square, full)
        val end = geo.full!!.art.height
        for (place in full.dropLast(1)) assertTrue("$place is on the cover, which ends at $end", place.top >= end)
    }

    @Test
    @Config(qualifiers = SMALL)
    fun onASmallPhone() {
        assertRoomForTheControls(squareThenFull())
        picture("full-cover-small-phone")
    }

    @Test
    @Config(qualifiers = PHONE, fontScale = 1.3f)
    fun withLargeText() {
        assertRoomForTheControls(squareThenFull())
        picture("full-cover-large-text")
    }

    @Test
    fun inLiquidGlass() {
        assertRoomForTheControls(squareThenFull(LookStyle.Glass))
        picture("full-cover-glass")
    }

    @Test
    fun inMaterial() {
        assertRoomForTheControls(squareThenFull(LookStyle.Material))
        picture("full-cover-material")
    }

    private fun frames(ms: Long) {
        screen.mainClock.advanceTimeBy(ms)
        screen.waitForIdle()
    }

    private fun drag(share: Float) = screen.onRoot().performTouchInput {
        down(Offset(width * 0.85f, height * 0.3f))
        repeat(10) { moveBy(Offset(-width * share / 10f, 0f), delayMillis = 100) }
    }

    private fun letGo() = screen.onRoot().performTouchInput { up() }

    private fun faceOf(url: String) = geo.full!!.face?.url == url

    @Test
    @Config(qualifiers = MOVING_PICTURED)
    fun aCoverThatCannotBeHadDoesNotKeepTheOldOnesColors() {
        queue = QueueView(rest = listOf(item("two", RED)))
        open(PlayerCover.Full)
        untilFull()
        until("The next one was not ready") {
            settle()
            geo.full!!.canPour(BLUE, RED)
        }
        // A jump far down the queue, to a cover that does not load.
        change { state = state.copy(artworkUri = BROKEN, mediaId = "far") }
        assertTrue("the old picture would be poured from", !geo.full!!.canPour(BROKEN, RED))
        drag(0.4f)
        settle()
        assertTrue("it poured", !geo.full!!.pouring)
        screen.onRoot().performTouchInput { cancel() }
        until("The old colors stayed") {
            settle()
            geo.full!!.face == null
        }
        picture("full-cover-not-to-be-had")
    }

    @Test
    @Config(qualifiers = MOVING)
    fun aSmallPictureIsNotPouredIn() {
        queue = QueueView(rest = listOf(item("two", TINY)))
        open(PlayerCover.Full)
        untilFull()
        until("The next one was not ready") {
            settle()
            geo.full!!.ready[TINY]?.art != null
        }
        assertTrue(!geo.full!!.canPour(BLUE, TINY))
        drag(0.6f)
        settle()
        assertTrue("it poured", !geo.full!!.pouring)
        letGo()
        until("It did not land, square") {
            settle()
            faceOf(TINY) && !geo.full!!.on
        }
        assertTrue(!pixels().coverAtTheEdge())
    }

    @Test
    @Config(qualifiers = MOVING)
    fun aPictureThatArrivesWhileItLandsChangesNothingOfTheSwipe() {
        queue = QueueView(rest = listOf(item("two", LATE)))
        open(PlayerCover.Full)
        untilFull()
        drag(0.6f)
        letGo()
        frames(48)
        late.complete(Unit)
        repeat(60) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
            frames(16)
            assertTrue("the swipe's picture came up as it landed", !geo.full!!.pouring)
        }
        until("It did not land") {
            settle()
            faceOf(LATE)
        }
    }

    private fun press(description: Int) {
        val nodes = screen.onAllNodesWithContentDescription(string(description))
        val lowest = nodes.fetchSemanticsNodes().indices.maxBy { nodes[it].fetchSemanticsNode().boundsInRoot.top }
        nodes[lowest].performClick()
    }

    @Test
    @Config(qualifiers = MOVING_PICTURED)
    fun nextPoursFromTheRightAndPreviousFromTheLeft() {
        state = state.copy(hasNext = true)
        queue = QueueView(previous = item("zero", RED), rest = listOf(item("two", RED)))
        open(PlayerCover.Full)
        untilFull()
        until("The neighbors were not ready") {
            settle()
            geo.full!!.canPour(BLUE, RED)
        }
        val row = (geo.full!!.art.height * 0.2f).toInt()
        fun red(map: PixelMap, x: Int) = map[x, row].let { it.red > it.blue }
        for ((button, fromRight) in listOf(R.string.next to true, R.string.previous to false)) {
            press(button)
            frames(140 + 240)
            assertTrue("no picture of the swipe", geo.full!!.pouring)
            val half = pixels()
            assertEquals("the right side", fromRight, red(half, half.width - 3))
            assertEquals("the left side", !fromRight, red(half, 2))
            picture(if (fromRight) "full-cover-next-half" else "full-cover-previous-half")
            // The song has changed meanwhile, as the player would have it.
            change { state = state.copy(artworkUri = RED, mediaId = "two") }
            until("It did not land") {
                settle()
                !geo.full!!.pouring && faceOf(RED)
            }
            change { state = state.copy(artworkUri = BLUE, mediaId = "one") }
            until("The first song did not come back") {
                settle()
                faceOf(BLUE) && geo.full!!.canPour(BLUE, RED)
            }
        }
    }

    @Test
    @Config(qualifiers = MOVING)
    fun aPressDuringAChangeGoesOnFromWhereItWasGoing() {
        state = state.copy(hasNext = true)
        queue = QueueView(rest = listOf(item("two", RED), item("three", GREEN)))
        open(PlayerCover.Full)
        untilFull()
        until("The next one was not ready") {
            settle()
            geo.full!!.canPour(BLUE, RED)
        }
        press(R.string.next)
        frames(140 + 100)
        change { state = state.copy(artworkUri = RED, mediaId = "two") }
        queue = QueueView(previous = item("one", BLUE), rest = listOf(item("three", GREEN)))
        press(R.string.next)
        frames(140 + 32)
        change { state = state.copy(artworkUri = GREEN, mediaId = "three") }
        until("It did not end on the third song") {
            settle()
            !geo.full!!.pouring && faceOf(GREEN)
        }
    }

    @Test
    @Config(qualifiers = MOVING)
    fun aSongFromFurtherOffWaitsForItsSizeAndASmallOneIsNeverUpFullScreen() {
        open(PlayerCover.Full)
        untilFull()
        // Frame by frame from here: the stage waits less than a settling takes.
        screen.runOnUiThread {
            state = state.copy(artworkUri = SLOW_SMALL, mediaId = "far", title = "Meadow Song")
            Snapshot.sendApplyNotifications()
        }
        frames(32)
        // The words are the new song's at once; the cover is the last one's while the size is not known.
        assertTrue(screen.onAllNodesWithText("Meadow Song").fetchSemanticsNodes().isNotEmpty())
        repeat(15) {
            frames(16)
            assertTrue("the small one is up full screen", pixels().coverAtTheEdge())
            assertEquals(BLUE, geo.full!!.face?.url)
        }
        late.complete(Unit)
        until("It did not come, square") {
            settle()
            faceOf(SLOW_SMALL) && !geo.full!!.on
        }
    }

    @Test
    fun aPlayerBroughtBackOnASmallPictureStartsSquare() {
        state = state.copy(artworkUri = TINY)
        open(PlayerCover.Full)
        until("Its colors did not come") {
            settle()
            faceOf(TINY) && !geo.full!!.on
        }
        val song = state
        change { ui.np.snapTo(0f) }
        change { state = PlayerState() }
        until("It was not let go of") {
            settle()
            geo.full == null
        }
        screen.runOnUiThread {
            state = song
            ui.np.snapTo(1f)
            Snapshot.sendApplyNotifications()
        }
        until("It did not come back") {
            frames(16)
            geo.full != null
        }
        assertEquals("it started full and would shrink", 0f, geo.full!!.amount.value, 0f)
    }

    @Test
    @Config(qualifiers = MOVING_PICTURED)
    fun thePictureOfAPressGoesWhenThePlayerStartsToClose() {
        state = state.copy(hasNext = true)
        queue = QueueView(rest = listOf(item("two", RED)))
        open(PlayerCover.Full)
        untilFull()
        until("The next one was not ready") {
            settle()
            geo.full!!.canPour(BLUE, RED)
        }
        press(R.string.next)
        frames(140 + 120)
        assertTrue("no picture of the swipe", geo.full!!.pouring)
        screen.runOnUiThread {
            ui.np.follow(0.6f)
            Snapshot.sendApplyNotifications()
        }
        frames(32)
        assertTrue("it stayed up while the sheet moved", !geo.full!!.pouring)
        picture("full-cover-press-while-closing")
    }

    @Test
    fun aPlayerPutAwayKeepsNoneOfItsPictures() {
        open(PlayerCover.Full)
        untilFull()
        val first = geo.full
        val song = state
        change { ui.np.snapTo(0f) }
        change { state = PlayerState() }
        until("It was not let go of") {
            settle()
            geo.full == null
        }
        change { state = song }
        change { ui.np.snapTo(1f) }
        untilFull()
        assertTrue("the same one as before", geo.full !== first)
    }

    /**
     * A mistake in the swipe's shader would be a crash on the phone. Under 35: the runtime for the older ones does not
     * know the way a shader is read in any of the app's own.
     */
    @Test
    @Config(sdk = [35])
    fun theLiquidShaderCompiles() {
        assertThrows(IllegalArgumentException::class.java) { RuntimeShader("half4 main(float2 c) { return nothing; }") }
        RuntimeShader(LIQUID)
    }
}
