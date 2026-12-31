package io.github.grapedjuice.ytmrs.ui.np

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.grapedjuice.ytmrs.player.QueueView
import io.github.grapedjuice.ytmrs.player.YtmServices
import io.github.grapedjuice.ytmrs.ui.ClipColors
import io.github.grapedjuice.ytmrs.ui.CoverEdgeCache
import io.github.grapedjuice.ytmrs.ui.CoverEdges
import io.github.grapedjuice.ytmrs.ui.CoverSwipe
import io.github.grapedjuice.ytmrs.ui.LiquidCover
import io.github.grapedjuice.ytmrs.ui.LocalHideCovers
import io.github.grapedjuice.ytmrs.ui.LocalLook
import io.github.grapedjuice.ytmrs.ui.LocalMotion
import io.github.grapedjuice.ytmrs.ui.LocalSpec
import io.github.grapedjuice.ytmrs.ui.LookBackground
import io.github.grapedjuice.ytmrs.ui.Motion
import io.github.grapedjuice.ytmrs.ui.Palette
import io.github.grapedjuice.ytmrs.ui.PlayerCover
import io.github.grapedjuice.ytmrs.ui.Ui
import io.github.grapedjuice.ytmrs.ui.Ytm
import io.github.grapedjuice.ytmrs.ui.coverBitmap
import io.github.grapedjuice.ytmrs.ui.coverEdges
import io.github.grapedjuice.ytmrs.ui.coverNow
import io.github.grapedjuice.ytmrs.ui.meltPicture
import io.github.grapedjuice.ytmrs.ui.prepareLiquid
import io.github.grapedjuice.ytmrs.ui.rememberCoverColors
import io.github.grapedjuice.ytmrs.ui.topShade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The full-screen cover on Now Playing: when it is used and how big it is, the colors and pictures
 * it needs for the song and its neighbors, the background under it and the swipe between two.
 */

/** The cover is at most this much taller than the screen is wide, and at least this much. */
private const val TALLEST = 1.2f
private const val SHORTEST = 0.85f

/** A window squatter than this has the square cover. */
private const val TALL_WINDOW = 1.6f

/** How far over the title the cover ends. */
internal val ART_ABOVE_TITLE = 30.dp

/** The fewest points down a picture for it to fill the screen; a wide one is cut at its sides and needs more. */
private const val SHARP = 480
private const val SHARP_WIDE = 600
private const val WIDE = 1.25f

/**
 * How tall the cover is, over the whole width of a screen [width] by [height] with the title at [titleTop] and [gap]
 * to be kept over that; 0 where it stays square.
 */
internal fun fullArtHeight(width: Float, height: Float, titleTop: Float, gap: Float): Float {
    if (width <= 0f || height < width * TALL_WINDOW || titleTop <= 0f) return 0f
    val tall = min(width * TALLEST, titleTop - gap)
    return if (tall >= width * SHORTEST) tall else 0f
}

/** Whether a picture [width] by [height] points is sharp enough to fill the screen. */
internal fun sharpEnough(width: Int, height: Int): Boolean = height >= if (width > height * WIDE) SHARP_WIDE else SHARP

/** How long the last cover's colors stay while the shown one's can't be had, ms. */
private const val WAIT_FOR_FACE = 700L

/** The background is the cover's colors from here to open, and Now Playing's own below it. */
private const val MELT_FROM = 0.6f

/** What one cover is shown with: its edge colors, the background made of them and its picture, cut square. */
internal data class CoverFace(val url: String, val edges: CoverEdges, val melt: Bitmap?, val shade: Color, val art: Bitmap?) {
    val sharp: Boolean get() = sharpEnough(edges.sourceWidth, edges.sourceHeight)
}

/**
 * The full-screen cover while it is in use. [amount] is 1 with it and 0 where the song's picture is too small and
 * the square one stands in; between the two it grows or shrinks.
 */
@Stable
internal class FullCover {
    /** The art area, from the screen's top left corner. */
    var art by mutableStateOf(Size.Zero)

    /** The side of the square the picture is laid out in: it covers the art area, cut off at two sides. */
    val side: Float get() = max(art.width, art.height)

    var amount by mutableStateOf(Animatable(1f))
        private set
    private var begun = false
    val on: Boolean by derivedStateOf { amount.value > 0.5f }

    /** The song's cover and, while the background goes over from it, the one before. */
    var face by mutableStateOf<CoverFace?>(null)
        private set
    var was by mutableStateOf<CoverFace?>(null)
        private set
    val mix = Animatable(1f)

    /** 1 with the cover's colors there; it eases to 0 where the shown cover's can't be had, not to keep another's. */
    val held = Animatable(1f)

    private val fading = Mutex()

    /** The faces that are ready: the song's and its neighbors'. */
    val ready = mutableStateMapOf<String, CoverFace>()

    /** The background is the cover's colors, not the one picked for the look. */
    var melts by mutableStateOf(true)

    /** The swipe's picture is up and stands in for the covers. */
    var pouring by mutableStateOf(false)

    /** The height of the finger on the screen as the front has it, px. */
    var finger by mutableStateOf(0f)

    /** The shade under the top bar as it is now. */
    val shade: Color
        get() {
            val now = face?.shade ?: Color.Transparent
            val both = was?.let { lerp(it.shade, now, mix.value) } ?: now
            return both.copy(alpha = both.alpha * held.value)
        }

    /**
     * Whether the swipe's picture can go from [shown], what the stage has up, to [to]: both pictures are there, and
     * the new one is sharp enough to fill the screen.
     */
    fun canPour(shown: String?, to: String?): Boolean {
        if (face?.takeIf { it.url == shown }?.art == null) return false
        val next = to?.let(ready::get) ?: return false
        return next.art != null && next.sharp
    }

    /** Its first cover is [url]: where that is known to be too small, it starts square instead of shrinking to it. */
    fun begin(url: String?) {
        if (begun) return
        begun = true
        val known = url?.let { CoverEdgeCache.peek(it, art.width / art.height) } ?: return
        if (!sharpEnough(known.sourceWidth, known.sourceHeight)) amount = Animatable(0f)
    }

    /** A swipe has landed on [url]: its colors are there at once. */
    fun land(url: String?) {
        val next = ready[url ?: return] ?: return
        face = next
        was = null
    }

    /**
     * The stage shows [url] now. Its colors come, over 450 ms as the cover melts with [animate]; until they are
     * known the last ones stay. [open] is whether any of this is seen.
     */
    suspend fun turn(url: String?, animate: Boolean, open: Boolean, motion: Motion) = coroutineScope {
        if (url == null) {
            face = null
            was = null
            amount.snapTo(0f)
            return@coroutineScope
        }
        val next = ready[url] ?: return@coroutineScope
        val before = face
        val eased = open && !motion.still
        val to = if (next.sharp) 1f else 0f
        if (amount.targetValue != to) {
            launch { if (eased) amount.animateTo(to, motion.moveTween(300)) else amount.snapTo(to) }
        }
        if (held.value < 1f || held.targetValue < 1f) {
            launch { if (open) held.animateTo(1f, motion.fadeTween(450)) else held.snapTo(1f) }
        }
        if (before?.url == url) {
            // More of the same cover came in. Where its colors are others now, a moving cover's say, they ease over too.
            if (!open || before.melt === next.melt && before.shade == next.shade) {
                face = next
                return@coroutineScope
            }
            fading.withLock {
                snapshotFlow { mix.isRunning }.first { !it }
                val from = face
                val now = ready[url]
                if (from?.url != url || now == null) return@withLock
                mix.snapTo(0f)
                was = from
                face = now
                mix.animateTo(1f, motion.fadeTween(450))
                was = null
            }
            return@coroutineScope
        }
        face = next
        if (animate && open && before != null) {
            was = before
            mix.snapTo(0f)
            mix.animateTo(1f, motion.fadeTween(450))
        }
        was = null
    }

    /** The shown cover's colors are not to be had for now: the last ones give way to Now Playing's own background. */
    suspend fun letGo(motion: Motion) {
        held.animateTo(0f, motion.fadeTween(450))
        face = null
        was = null
    }
}

/**
 * The full-screen cover where it is in use: picked in Settings, covers shown, a dark look, and a screen with room for
 * it over the title. Null otherwise, and everything is as with the square cover.
 */
@Composable
internal fun rememberFullCover(geo: PlayerGeometry, playing: String?): FullCover? {
    val look = LocalLook.current
    val wanted = look.playerCover == PlayerCover.Full && !LocalHideCovers.current && !Ytm.light
    if (!wanted) {
        SideEffect { geo.full = null }
        return null
    }
    val gap = with(LocalDensity.current) { ART_ABOVE_TITLE.toPx() }
    val height by remember(geo, gap) {
        derivedStateOf { fullArtHeight(geo.screen.width.toFloat(), geo.screen.height.toFloat(), geo.titleTop, gap) }
    }
    val full = remember(geo) { FullCover() }
    val there = height > 0f
    if (there) {
        full.art = Size(geo.screen.width.toFloat(), height)
        full.begin(playing)
    }
    full.melts = look.background == LookBackground.Theme || look.background == LookBackground.Fade
    SideEffect { geo.full = if (there) full else null }
    return full.takeIf { there }
}

/** Keeps [full] in step with the stage: the song's face, and with Now Playing up ([awake]) its neighbors'. */
@Composable
internal fun FullCoverFaces(full: FullCover, swipe: CoverSwipe, queue: QueueView, geo: PlayerGeometry, playing: String?, open: () -> Boolean, awake: Boolean) {
    val shown = swipe.displayUrl
    // The playing song's too, ahead of the stage, which waits for it.
    val around = if (awake) listOfNotNull(shown, playing, queue.previous?.artwork, queue.next?.artwork) else listOfNotNull(shown, playing)
    // The one a swipe is bringing in stays, also when the queue has moved on to it.
    val urls = (around + listOfNotNull(swipe.peek?.artwork)).distinct()
    for (url in urls) key(url) { Face(full, url, geo) }
    SideEffect { full.ready.keys.retainAll { it in urls || it == full.face?.url } }

    val motion by rememberUpdatedState(LocalMotion.current)
    val seen by rememberUpdatedState(open)
    // One at a time each, and none cut short by the next: a fade goes on while its own cover's picture arrives.
    LaunchedEffect(full, swipe) {
        snapshotFlow { swipe.displayUrl.let { it to it?.let(full.ready::get) } }.collect { (url, _) ->
            launch { full.turn(url, swipe.animateChange, seen(), motion) }
        }
    }
    val face = shown?.let { full.ready[it] }

    val missing = shown != null && face == null && full.face.let { it != null && it.url != shown }
    LaunchedEffect(full, shown, missing) {
        if (!missing) return@LaunchedEffect
        delay(WAIT_FOR_FACE)
        full.letGo(motion)
    }

    // The playing cover's colors are kept, so that the next start has them in its first frame.
    val context = LocalContext.current
    val crop = full.art.width / full.art.height
    LaunchedEffect(face, playing, crop) {
        if (face != null && face.url == playing && ClipColors.frame?.clip?.artwork != playing) {
            CoverEdgeCache.keep(context, face.url, crop, face.edges)
        }
    }
}

/** Works out what [url] is shown with, ahead of its being shown, and puts it among [full]'s ready faces. */
@Composable
private fun Face(full: FullCover, url: String, geo: PlayerGeometry) {
    val context = LocalContext.current
    val art = full.art
    val crop = art.width / art.height
    val side = full.side.roundToInt()

    var still by remember(url, crop) { mutableStateOf(CoverEdgeCache.peek(url, crop)) }
    LaunchedEffect(url, crop) {
        if (still != null) return@LaunchedEffect
        val returns = YtmServices.get(context).networkReturns
        while (still == null) {
            val at = returns.value
            still = CoverEdgeCache.load(context, url, crop)
            // Offline: they come once the network is back.
            if (still == null) returns.first { it > at }
        }
    }
    // A moving cover's first frame has the say, where it gives the app its colors.
    val frame = ClipColors.frame?.takeIf { it.clip.artwork == url }?.picture
    var moving by remember(url, crop) { mutableStateOf<CoverEdges?>(null) }
    LaunchedEffect(frame, still, crop) {
        val from = still
        moving = if (frame == null || from == null) null else withContext(Dispatchers.Default) {
            val pixels = IntArray(frame.width * frame.height)
            frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
            coverEdges(pixels, frame.width, frame.height, crop, from.sourceWidth, from.sourceHeight)
        }
    }
    val edges = moving ?: still ?: return

    val brightness = rememberCoverColors(url).first?.brightness
    val dim = if (LocalSpec.current.dimBright && brightness != null) Palette.dimFor(brightness) else 0f
    val height = geo.screen.height.toFloat().coerceAtLeast(1f)
    val artEnd = art.height / height
    val titleTop = geo.titleTop / height
    // The background with the colors it was made of, so that the two change in one go.
    var made by remember(url) { mutableStateOf<Pair<CoverEdges, Bitmap?>?>(null) }
    LaunchedEffect(edges, artEnd, titleTop, dim, full.melts) {
        made = edges to if (full.melts) withContext(Dispatchers.Default) { meltPicture(edges, artEnd, titleTop, dim) } else null
    }

    var picture by remember(url, side) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url, side) {
        suspend fun take(loaded: Bitmap) {
            val square = withContext(Dispatchers.Default) { squared(loaded) }
            prepareLiquid(square)
            picture = square
        }
        val returns = YtmServices.get(context).networkReturns
        var stoodIn = false
        while (true) {
            val at = returns.value
            val large = coverBitmap(context, url, side, fill = true)
            if (large != null) return@LaunchedEffect take(large)
            // The small copy stands in until the network is back.
            if (!stoodIn) coverNow(context, url)?.let { take(it) }
            stoodIn = true
            returns.first { it > at }
        }
    }

    val (shown, background) = made ?: return
    if (full.melts && background == null) return
    val face = CoverFace(url, shown, background.takeIf { full.melts }, topShade(shown, dim), picture)
    SideEffect { if (full.ready[url] != face) full.ready[url] = face }
}

/** The middle square of [picture], as the resting cover cuts it. */
private fun squared(picture: Bitmap): Bitmap {
    val side = min(picture.width, picture.height)
    if (picture.width == picture.height) return picture
    return Bitmap.createBitmap(picture, (picture.width - side) / 2, (picture.height - side) / 2, side, side)
}

/**
 * The cover's colors behind Now Playing, over its own background; they go as the Lyrics screen comes ([lyrics]), and
 * early as the player closes ([open], 1 to 0), so that the shrinking cover has the calm background around it.
 */
internal fun Modifier.fullMelt(full: FullCover, open: () -> Float, lyrics: () -> Float): Modifier = drawWithContent {
    drawContent()
    drawMelt(full, full.amount.value * full.held.value * meltAt(open()) * (1f - lyrics()).coerceIn(0f, 1f))
}

/** How much of the cover's colors the background has with the player [open] so far: all of it open, none from [MELT_FROM] down. */
internal fun meltAt(open: Float): Float {
    val t = ((open - MELT_FROM) / (1f - MELT_FROM)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun ContentDrawScope.drawMelt(full: FullCover, alpha: Float) {
    if (alpha <= 0f || !full.melts) return
    val now = full.face?.melt ?: return
    val before = full.was?.melt
    val whole = IntSize(size.width.roundToInt(), size.height.roundToInt())
    if (before != null) drawImage(before.asImageBitmap(), dstSize = whole, alpha = alpha)
    drawImage(now.asImageBitmap(), dstSize = whole, alpha = if (before == null) alpha else alpha * full.mix.value)
}

/** The swipe from the song's cover to the neighbor's, over everything behind Now Playing's parts. */
@Composable
internal fun FullCoverLiquid(full: FullCover, swipe: CoverSwipe, geo: PlayerGeometry, ui: Ui) {
    // Only on the open player: it does not move with a player that is closing or with the Lyrics screen.
    val open by remember(ui) { derivedStateOf { ui.np.value > 0.97f && ui.lyr.value < 0.05f } }
    if (!open) return
    // What was settled as the finger let go holds until it has landed.
    if (swipe.bare || !full.on || !full.canPour(swipe.displayUrl, swipe.peek?.artwork)) return
    val from = full.face ?: return
    val to = swipe.peek?.artwork?.let { full.ready[it] } ?: return
    val a = from.art ?: return
    val b = to.art ?: return
    SideEffect { full.pouring = true }
    DisposableEffect(full) { onDispose { full.pouring = false } }

    // The front follows the finger's height a little behind it.
    LaunchedEffect(full, swipe) {
        val rest = geo.screen.width * 250f / 390f
        full.finger = swipe.finger.takeUnless { it.isNaN() } ?: rest
        snapshotFlow { swipe.finger.takeUnless { it.isNaN() } ?: rest }.collectLatest { target ->
            var last = withFrameNanos { it }
            while (abs(target - full.finger) > 0.5f) {
                val now = withFrameNanos { it }
                full.finger += (target - full.finger) * min(1f, (now - last) / 1e9f * 18f)
                last = now
            }
        }
    }
    LiquidCover(
        from = a, to = b, fromMelt = from.melt, toMelt = to.melt, fromShade = from.shade, toShade = to.shade, art = full.art,
        progress = { (swipe.x.value * swipe.side / geo.screen.width.coerceAtLeast(1)).coerceIn(0f, 1f) },
        direction = { if (swipe.side > 0) 1 else -1 },
        fingerY = { full.finger },
    )
}
