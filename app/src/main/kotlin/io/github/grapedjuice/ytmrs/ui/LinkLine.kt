package io.github.grapedjuice.ytmrs.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow

/**
 * The one line under a row's title, whose links ([linkedText]) open with a tap on their own
 * words. A finger anywhere else on it is the row's, and so is one that stays for a long press:
 * a row that can't tell by itself, once a link has the finger, gives [onHold].
 *
 * A text the framework finds links in is laid out twice, and has a box, a clickable and a
 * coroutine for every link: too much for each row that scrolls into view. This one draws plain
 * text and looks where the finger is. A screen reader is told of the links as before.
 */
@Composable
internal fun LinkLine(
    line: AnnotatedString,
    color: Color,
    style: TextStyle,
    tallTarget: Boolean = false,
    onHold: (() -> Unit)? = null,
) {
    val links = remember(line) { line.getLinkAnnotations(0, line.length) }
    // The link under the finger, or -1.
    var held by remember(line) { mutableIntStateOf(-1) }
    val laid = remember { arrayOfNulls<TextLayoutResult>(1) }
    val hold by rememberUpdatedState(onHold)
    val haptics = LocalHapticFeedback.current
    val words = remember(line, held) {
        buildAnnotatedString {
            append(line.text)
            val link = links.getOrNull(held)
            val pressed = link?.item?.styles?.pressedStyle
            if (link != null && pressed != null) addStyle(pressed, link.start, link.end)
        }
    }
    val touch = if (links.isEmpty()) Modifier else Modifier.clearAndSetSemantics { text = line }.pointerInput(line, tallTarget) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val layout = laid[0] ?: return@awaitEachGesture
            val height = if (tallTarget) size.height else layout.size.height
            val hit = layout.linkAt(down.position, links, height) ?: return@awaitEachGesture
            val at = hit.index
            down.consume()
            try {
                var over = false
                var up = withTimeoutOrNull(PRESS_SHOWS_MS) {
                    waitForLinkUpOrCancellation(down, hit, tallTarget).also { over = true }
                }
                if (!over) {
                    held = at
                    if (hold != null) {
                        up = withTimeoutOrNull(
                            minOf(LONG_PRESS_MS, viewConfiguration.longPressTimeoutMillis) - PRESS_SHOWS_MS
                        ) {
                            waitForLinkUpOrCancellation(down, hit, tallTarget).also { over = true }
                        }
                    } else {
                        up = waitForLinkUpOrCancellation(down, hit, tallTarget).also { over = true }
                    }
                }
                if (up != null) {
                    up.consume()
                    val link = links[at].item
                    link.linkInteractionListener?.onClick(link)
                } else if (!over) {
                    held = -1
                    val menu = hold ?: return@awaitEachGesture
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    menu()
                    // The rest of this touch belongs to the long press.
                    do {
                        val e = awaitPointerEvent()
                        e.changes.forEach { it.consume() }
                    } while (e.changes.any { it.pressed })
                }
            } finally {
                held = -1
            }
        }
    }
    // Only the player gets the taller target. The text keeps its original baseline
    // and horizontal positions. A tap between names still hits no link.
    val input = if (tallTarget && links.isNotEmpty()) {
        Modifier.fillMaxWidth().minTouchTarget().then(touch).wrapContentHeight()
    } else touch
    Text(words, modifier = input, color = color, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { laid[0] = it })
}

/** A finger has to stay this long for its link to light up: one that lands to scroll the list is gone by then. */
private const val PRESS_SHOWS_MS = 100L

private data class LinkHit(
    val index: Int,
    val left: Float,
    val right: Float,
)

/** The link under the finger and its horizontal bounds, or null. What the line cut off at its end isn't there. */
private fun TextLayoutResult.linkAt(
    at: Offset,
    links: List<AnnotatedString.Range<LinkAnnotation>>,
    touchHeight: Int,
): LinkHit? {
    if (at.y < 0f || at.y > touchHeight) return null

    val end = getLineEnd(0, visibleEnd = true)

    for (index in links.indices) {
        val link = links[index]
        val stop = minOf(link.end, end)

        if (link.start >= stop) continue

        var left = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY

        for (i in link.start until stop) {
            val box = getBoundingBox(i)
            left = minOf(left, box.left)
            right = maxOf(right, box.right)
        }

        if (at.x in left..right) {
            return LinkHit(index, left, right)
        }
    }

    return null
}

/** Cancel a player link press when the finger leaves the name, allowing a small horizontal movement beyond its bounds. */
private suspend fun AwaitPointerEventScope.waitForLinkUpOrCancellation(
    down: PointerInputChange,
    hit: LinkHit,
    cancelOnDrag: Boolean,
): PointerInputChange? {
    if (!cancelOnDrag) return waitForUpOrCancellation()

    val tolerance = viewConfiguration.touchSlop / 2f
    val left = hit.left - tolerance
    val right = hit.right + tolerance

    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id }
            ?: return null

        if (event.changes.any { it.isConsumed }) return null

        if (change.position.x < left || change.position.x > right) {
            return null
        }

        if (change.isOutOfBounds(size, extendedTouchPadding)) {
            return null
        }

        if (change.changedToUp()) return change

        val finalEvent = awaitPointerEvent(PointerEventPass.Final)
        if (finalEvent.changes.any { it.isConsumed }) return null
    }
}