package io.github.grapedjuice.ytmrs.screens

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import io.github.grapedjuice.ytmrs.link.LinkEffects
import io.github.grapedjuice.ytmrs.link.LinkState
import io.github.grapedjuice.ytmrs.link.LinkView
import io.github.grapedjuice.ytmrs.player.link.Computer
import io.github.grapedjuice.ytmrs.player.link.ComputerState
import io.github.grapedjuice.ytmrs.player.link.LinkNow
import io.github.grapedjuice.ytmrs.player.link.RemoteView
import io.github.grapedjuice.ytmrs.ui.ComputerSpeedMenuItem
import io.github.grapedjuice.ytmrs.ui.LocalUi
import io.github.grapedjuice.ytmrs.ui.np.NpButton
import io.github.grapedjuice.ytmrs.ui.np.NpScene
import io.github.grapedjuice.ytmrs.ui.np.soundAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The picked computer's speed in Now Playing's menu and on its Sound button. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = PHONE)
class ComputerSpeedShownTest : OfflineScreens() {
    /** The Sound button with the computer's player shown, and with the phone's own. */
    private var there: NpButton? = null
    private var here: NpButton? = null

    private fun computer(jam: Boolean) {
        val state = LinkState(jam = jam, effects = LinkEffects(speed = 1.25f))
        val desk = ComputerState(Computer("desk", "Desk", emptyList()), on = true, remote = RemoteView(LinkView(state, at = 0)))
        flow<LinkNow>(services.link, "_now").value = LinkNow(ready = true, computers = listOf(desk), picked = "desk")
        settle()
    }

    private fun shown() {
        app(downloads = false)
        show {
            val ui = LocalUi.current
            val queue by ui.player.queue.collectAsState()
            there = soundAction.button(NpScene(ui, queue, empty = false, away = true))
            here = soundAction.button(NpScene(ui, queue, empty = false, away = false))
            ComputerSpeedMenuItem(ui)
        }
    }

    @Test
    fun inAJamItIsTheSpeedItPlaysAt() {
        shown()
        computer(jam = false)
        screen.onNodeWithText("1.25×").assertIsDisplayed()
        assertEquals("1.25×", there?.words)
        computer(jam = true)
        screen.onNodeWithText("1×").assertIsDisplayed()
        assertNotNull(there)
        assertNull(there?.words)
    }

    @Test
    fun theButtonIsTheComputersOnlyWhileItsPlayerIsShown() {
        shown()
        computer(jam = false)
        assertNotNull(there)
        // The phone's own speed and effects are off.
        assertNull(here)
    }
}
