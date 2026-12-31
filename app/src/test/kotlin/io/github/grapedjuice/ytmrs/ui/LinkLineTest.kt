package io.github.grapedjuice.ytmrs.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinkLineTest {

    @get:Rule
    val screen = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun artistLine() = buildAnnotatedString {
        withLink(LinkAnnotation.Clickable("Drake") {
            calls += "Drake"
        }) {
            append("Drake")
        }

        append(", ")

        withLink(LinkAnnotation.Clickable("Future") {
            calls += "Future"
        }) {
            append("Future")
        }
    }

    private fun tapSecondArtist(direction: LayoutDirection) {
        val line = artistLine()

        screen.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides direction
            ) {
                LinkLine(
                    line = line,
                    color = Color.Black,
                    style = TextStyle(
                        fontSize = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        textDirection = if (direction == LayoutDirection.Rtl)
                            TextDirection.Rtl else TextDirection.Ltr
                    )
                )
            }
        }

        // Tap the middle of "Future" in the monospaced text.
        screen.onNodeWithText("Drake, Future")
            .performTouchInput {
                click(Offset(width * 0.77f, centerY))
            }

        assertEquals(listOf("Future"), calls)
    }

    @Test
    fun secondArtistOpensInLtr() =
        tapSecondArtist(LayoutDirection.Ltr)

    @Test
    fun secondArtistOpensInRtl() =
        tapSecondArtist(LayoutDirection.Rtl)
}