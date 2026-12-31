package io.github.grapedjuice.ytmrs.ui.np

import androidx.compose.foundation.layout.Box
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import io.github.grapedjuice.ytmrs.player.PlayerState
import io.github.grapedjuice.ytmrs.player.QueueView
import io.github.grapedjuice.ytmrs.ui.CoverSwipe
import io.github.grapedjuice.ytmrs.ui.LyricsFade
import io.github.grapedjuice.ytmrs.ui.LyricsScreen
import io.github.grapedjuice.ytmrs.ui.PreviewShown
import io.github.grapedjuice.ytmrs.ui.PreviewWhole
import io.github.grapedjuice.ytmrs.ui.UNSEEN
import io.github.grapedjuice.ytmrs.ui.Ui
import io.github.grapedjuice.ytmrs.ui.Ytm
import io.github.grapedjuice.ytmrs.ui.blockPointers
import io.github.grapedjuice.ytmrs.ui.coverSwipe
import io.github.grapedjuice.ytmrs.ui.glass.GlassOver
import io.github.grapedjuice.ytmrs.ui.glass.glassSource
import io.github.grapedjuice.ytmrs.ui.glass.rememberGlassLayer
import io.github.grapedjuice.ytmrs.ui.lyrics.LyricsAhead
import io.github.grapedjuice.ytmrs.ui.rememberSongLyrics
import io.github.grapedjuice.ytmrs.ui.LocalMotion
import io.github.grapedjuice.ytmrs.ui.windowWidth
import kotlin.math.roundToInt

/** This far into a song, Previous starts it again, ms. */
private const val PREVIOUS_RESTARTS = 3_000L

/**
 * Now Playing: the backdrop tinted from the cover, the top bar, a slot for the cover (the
 * cover itself is drawn by [CoverStage], so it can fly in from the mini player), the title,
 * the seek bar, the transport and the row of Lyrics, Up next and Play on.
 *
 * It is laid out once, as big as the screen, and is a part of the [PlayerSheet], which cuts it to its
 * shape: on the way it only goes down with that shape's top edge and fades. While it is closed
 * ([awake] false) it may be kept ready, and then nothing in it goes on. [swipe] is the cover's.
 *
 * With a full-screen cover ([full]) the stage is given as [cover] and lies over the backdrop, under the parts.
 */
@Composable
internal fun NowPlayingLayer(
    ui: Ui, state: PlayerState, queue: QueueView, geo: PlayerGeometry, swipe: CoverSwipe, awake: Boolean,
    full: FullCover? = null, cover: (@Composable () -> Unit)? = null,
) {
    val p = ui.np
    val motion = LocalMotion.current
    val theme = Ytm.theme
    var root by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val player = ui.player
    val empty = state.mediaId == null

    Box(
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = ui.npFade.value }
            .then(if (awake) Modifier else Modifier.clearAndSetSemantics {}),
    ) {
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        val shown by lifecycle.currentStateAsState()
        // What the glass over the player shows, in the look that has any: the background alone, and only while this is up.
        val under = if (awake) rememberGlassLayer() else null
        // And the cover, for the top bar's glass over a full-screen one.
        val coverUnder = if (awake && full != null) rememberGlassLayer() else null
        // What moves in it does only while a song plays: paused, nothing redraws.
        NowPlayingBackdrop(
            theme, moving = awake && state.isPlaying && shown.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED),
            modifier = Modifier.graphicsLayer {
                translationY = geo.top
                alpha = backdropAlpha(p.value)
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }.glassSource(under).then(if (full != null) Modifier.fullMelt(full, open = { ui.np.value }, lyrics = { ui.lyr.value }) else Modifier),
        )
        val song = rememberSongLyrics(ui, queue, up = awake)
        if (awake) LyricsAhead(song, windowWidth())
        val lyr = ui.lyr
        // Only at rest: kept while it flies, the cover would be recorded again in every frame.
        val resting by remember(ui) { derivedStateOf { ui.np.value >= 1f && ui.lyr.value == 0f } }
        if (cover != null) {
            Box(Modifier.fillMaxSize().glassSource(coverUnder.takeIf { resting })) {
                cover()
                if (full != null) FullCoverLiquid(full, swipe, geo, ui)
            }
        }
        val overCover = if (full?.on == true && resting && under != null && coverUnder != null) rememberCombinedBackdrop(under, coverUnder) else under
        GlassOver(under) { Column(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    translationY = geo.top
                    alpha = partsAlpha(p.value) * (1f - lyr.value).coerceIn(0f, 1f)
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                // Inside what moves, so the cover's slot is measured where it is when open.
                .onPlaced { root = it },
        ) {
            val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().coerceAtLeast(16.dp)
            GlassOver(overCover) { TopBar(state, ui, queue, overCover = full?.on == true) }
            // The cover's place, centered in the room above the controls and never cut off, and the controls. The
            // title and the seek bar are lifted by a part of the room the cover leaves, the row of buttons stays
            // at the bottom, and the transport is in the middle between the times and that row.
            Layout(
                modifier = Modifier.weight(1f).fillMaxWidth().onPlaced { geo.controlsTop = it.positionInParent().y },
                content = {
                    // A computer that is gone for the moment: its player goes gray until it is back.
                    val dim = Modifier.graphicsLayer { alpha = if (state.computer?.connected == false) 0.45f else 1f }
                    val jump = rememberSongJump(player, state)
                    Box(
                        Modifier
                            .onGloballyPositioned { slot -> root?.let { r -> if (r.isAttached) geo.bigCover = r.localBoundingBoxOf(slot, clipBounds = false) } }
                            .coverSwipe(ui, queue, geo, swipe),
                    )
                    Column(Modifier.padding(horizontal = 24.dp).fillMaxWidth().then(dim)) {
                        Meta(state, queue, ui, empty, song)
                        Spacer(
                            Modifier.height(16.dp).onGloballyPositioned { gap ->
                                root?.let { r -> if (r.isAttached) ui.npToastRoom = r.size.height - r.localPositionOf(gap, Offset.Zero).y }
                            },
                        )
                        SeekBar(state, ui, visible = awake, jump = jump)
                    }
                    Column(Modifier.padding(horizontal = 24.dp).fillMaxWidth().then(dim)) {
                        Spacer(Modifier.height(TRANSPORT_GAP))
                        // With a full-screen cover, Next and Previous bring the cover in as a swipe would.
                        Transport(state, ui, empty, jump) { step ->
                            val target = if (step > 0) queue.next else queue.previous
                            // Previous a few seconds in goes back to the start of this song, and a jam's guest only asks.
                            val restarts = step < 0 && ui.player.positionMs() > PREVIOUS_RESTARTS
                            val asks = ui.player.jam.state.value.guest
                            val onShow = ui.np.value > 0.97f && !motion.still
                            if (full?.on == true && onShow && target != null && !restarts && !asks) {
                                swipe.press(target, -step, geo.screen.width.toFloat(), motion)
                            }
                        }
                    }
                    Column(Modifier.padding(horizontal = 24.dp)) {
                        Spacer(Modifier.height(ROW_GAP))
                        Actions(ui, queue, empty, away = state.computer != null)
                        Spacer(Modifier.height(navInset + 14.dp))
                    }
                    // A full-screen cover is swiped anywhere on it.
                    if (full?.on == true) Box(Modifier.coverSwipe(ui, queue, geo, swipe))
                },
            ) { measurables, constraints ->
                val (slot, title, transport, actions) = measurables
                val width = constraints.maxWidth
                val height = constraints.maxHeight
                // One under the other, each with what those before it have left, as a column gives it out.
                var left = height
                val (top, mid, bottom) = listOf(title, transport, actions).map { part ->
                    part.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = left)).also { left -= it.height }
                }
                val room = left
                fun coverSide(room: Int) = minOf(width - 48.dp.roundToPx(), room - COVER_AIR.roundToPx()).coerceAtLeast(0)
                // The lift goes by the room with the lyrics line there, so that nothing moves more for a song without one.
                val whole = top[PreviewWhole]
                val steady = if (whole == AlignmentLine.Unspecified) room else room - (whole - top[PreviewShown])
                val up = controlsLift((steady - coverSide(steady)).toDp()).roundToPx()
                val side = coverSide(room)
                val cover = slot.measure(Constraints.fixed(side, side))
                geo.titleDown = (steady - up).toFloat()
                val art = measurables.getOrNull(4)?.measure(Constraints.fixed(width, (room - up).coerceAtLeast(0)))
                layout(width, height) {
                    art?.place(0, 0)
                    cover.place((width - side) / 2, ((room - up - side) / 2f).roundToInt() + 4.dp.roundToPx())
                    top.place(0, room - up)
                    val rowAt = room + top.height + mid.height
                    // Between what is seen over and under it: the times' digits, and the row's boxes or bare icons.
                    val times = top[TimesBaseline].takeIf { it != AlignmentLine.Unspecified } ?: top.height
                    val row = bottom[ActionsInk].takeIf { it != AlignmentLine.Unspecified } ?: ROW_GAP.roundToPx()
                    val gap = TRANSPORT_GAP.roundToPx()
                    val play = transportTop(room - up + times, rowAt + row, mid.height - gap, least = room - up + top.height + gap)
                    mid.place(0, play - gap)
                    bottom.place(0, rowAt)
                }
            }
        } }
        // The Lyrics screen crossfades over the player; the cover flies to its corner (CoverStage).
        LyricsOver(
            ui.lyricsFade,
            layer = {
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        translationY = geo.top
                        alpha = partsAlpha(p.value) * lyr.value.coerceIn(0f, 1f)
                    }
                    .then(if (ui.lyricsOpen) Modifier.blockPointers() else Modifier)
            },
        ) {
            val up by remember { derivedStateOf { p.value > 0.97f } }
            GlassOver(under) { LyricsScreen(ui, state, queue, song, shown = ui.lyricsOpen && up) }
        }
    }
}

/**
 * Where the Lyrics screen is: there from the moment it is asked for, so that all its lines are composed and laid out
 * while it can't be seen yet and none of that holds up the fade, and until it has faded out. [layer] is asked only
 * while it is there.
 */
@Composable
internal fun LyricsOver(fade: LyricsFade, layer: @Composable () -> Modifier, content: @Composable () -> Unit) {
    val there by remember(fade) { derivedStateOf { fade.isOpen || fade.amount.value > UNSEEN } }
    if (there) Box(layer()) { content() }
}

/** The room the cover always has around it, over and under together. */
private val COVER_AIR = 40.dp

/** The least between the seek bar and the transport, and the room kept over the row of buttons. */
private val TRANSPORT_GAP = 10.dp
private val ROW_GAP = 16.dp

/**
 * How far the title and the seek bar are lifted off their place over the bottom row, for the [spare] room between
 * the top bar and the controls that the cover's side doesn't take: three quarters of what is more than
 * [COVER_AIR], 96 at most. The row of Lyrics, Up next and Play on is not lifted.
 */
internal fun controlsLift(spare: Dp): Dp = ((spare - COVER_AIR) * 0.75f).coerceIn(0.dp, 96.dp)

/**
 * Where the transport's top goes, in px: its [height] in the middle of what is seen [above] and [below] it,
 * but never higher than [least].
 */
internal fun transportTop(above: Int, below: Int, height: Int, least: Int): Int = maxOf(least, (above + below - height) / 2)
