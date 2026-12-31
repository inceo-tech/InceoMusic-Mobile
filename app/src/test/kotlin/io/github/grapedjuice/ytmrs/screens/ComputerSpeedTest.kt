package io.github.grapedjuice.ytmrs.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.grapedjuice.ytmrs.link.LinkCmd
import io.github.grapedjuice.ytmrs.link.LinkEffects
import io.github.grapedjuice.ytmrs.ui.ComputerSpeed
import io.github.grapedjuice.ytmrs.ui.LookStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The picked computer's speed and effects, on the phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class ComputerSpeedTest {
    @get:Rule
    val screen = createComposeRule()

    private var effects by mutableStateOf(LinkEffects())
    private var on by mutableStateOf(true)
    private var jam by mutableStateOf(false)
    private val asked = mutableListOf<LinkCmd.Effects>()

    private fun sheet(style: LookStyle = LookStyle.Aeri) = screen.show(style) {
        // The computer does as it is told.
        ComputerSpeed("Desk", effects, on, jam) {
            asked += it
            effects = it.on(effects)
        }
    }

    private fun tap(label: String) = screen.onNodeWithContentDescription(label).performScrollTo().performClick()

    @Test
    fun eachControlAsksForItsOwn() {
        sheet()
        tap("Faster")
        tap("Lower")
        tap("More bass")
        tap("More reverb")
        // The rooms are there once there is any reverb.
        screen.onNodeWithText("Big hall").performScrollTo().performClick()
        assertEquals(
            listOf(LinkCmd.Effects(speed = 1.05f), LinkCmd.Effects(transpose = -1), LinkCmd.Effects(bass = 5), LinkCmd.Effects(reverb = 5), LinkCmd.Effects(room = "big_hall")),
            asked,
        )
        screen.onNodeWithText("Back to normal").performScrollTo().performClick()
        assertEquals(LinkEffects(room = "big_hall"), effects)
        screen.onNodeWithText("Back to normal").assertIsNotEnabled()
    }

    @Test
    fun nothingIsSetInAJamOrWhileTheComputerIsAway() {
        effects = LinkEffects(speed = 1.25f, bass = 30)
        sheet()
        val normal = screen.onNodeWithText("Back to normal")
        normal.assertIsEnabled()
        jam = true
        normal.assertIsNotEnabled()
        jam = false
        on = false
        normal.assertIsNotEnabled()
        tap("Faster")
        assertEquals(emptyList<LinkCmd.Effects>(), asked)
    }

    @Test
    fun picture() {
        effects = LinkEffects(speed = 0.85f, keepPitch = false, bass = 30, reverb = 55, room = "hall")
        sheet()
        screen.onRoot().captureRoboImage("build/outputs/roborazzi/computer-speed.png")
    }
}
