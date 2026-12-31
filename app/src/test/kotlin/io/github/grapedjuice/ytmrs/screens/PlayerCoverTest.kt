package io.github.grapedjuice.ytmrs.screens

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.grapedjuice.ytmrs.ui.LookStyle
import io.github.grapedjuice.ytmrs.ui.PlayerCover
import io.github.grapedjuice.ytmrs.ui.settings.CoversGroup
import io.github.grapedjuice.ytmrs.ui.settings.PlayerCoverRow
import io.github.grapedjuice.ytmrs.ui.uiFont
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The row for the cover on Now Playing, in Settings › Theme, and what is saved of it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class PlayerCoverTest {
    @get:Rule
    val screen = createComposeRule()

    private val saved get() = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("look", Context.MODE_PRIVATE)

    @Before
    fun nothingPicked() {
        saved.edit().clear().commit()
    }

    @After
    fun reset() {
        saved.edit().clear().commit()
        uiFont = null
    }

    private fun covers() {
        val prefs = savedLook()
        screen.show(LookStyle.Aeri, prefs) {
            Page {
                item { Spacer(Modifier.height(24.dp)) }
                item { CoversGroup(prefs) }
            }
        }
    }

    private fun row(title: String) = screen.onNodeWithText(title)

    @Test
    fun squareUntilPickedAndThePickIsSaved() {
        assertEquals(PlayerCover.Square, savedLook().look.value!!.playerCover)
        covers()
        row("Square").assertIsSelected()
        row("Full screen").performClick().assertIsSelected()
        // What is picked is written off the main thread.
        screen.waitUntil(5_000) { saved.getString("player_cover", null) == "Full" }
        assertEquals(PlayerCover.Full, savedLook().look.value!!.playerCover)
    }

    @Test
    fun aNameThatIsNotKnownIsSquare() {
        saved.edit().putString("player_cover", "Round").commit()
        assertEquals(PlayerCover.Square, savedLook().look.value!!.playerCover)
    }

    @Test
    fun choosingFullScreenCallsBack() {
        var picked: PlayerCover? = null
        screen.show(LookStyle.Aeri, savedLook()) { PlayerCoverRow(PlayerCover.Square, hidden = false, light = false) { picked = it } }
        row("How the cover looks on Now Playing.").assertIsDisplayed()
        row("Full screen").assertIsEnabled().performClick()
        assertEquals(PlayerCover.Full, picked)
    }

    @Test
    fun withCoversHiddenItCanNotBePickedAndSaysWhy() {
        var picked: PlayerCover? = null
        screen.show(LookStyle.Aeri, savedLook()) { PlayerCoverRow(PlayerCover.Full, hidden = true, light = false) { picked = it } }
        row("Covers are hidden.").assertIsDisplayed()
        row("Square").assertIsNotEnabled().assertIsSelected()
        row("Full screen").assertIsNotEnabled().assertIsNotSelected().performClick()
        assertEquals(null, picked)
    }

    @Test
    fun inALightLookItIsStillPickedAndSaysWhatItNeeds() {
        var picked: PlayerCover? = null
        screen.show(LookStyle.Aeri, savedLook()) { PlayerCoverRow(PlayerCover.Square, hidden = false, light = true) { picked = it } }
        row("How the cover looks on Now Playing. Full screen needs a dark look.").assertIsDisplayed()
        row("Full screen").assertIsEnabled().performClick()
        assertEquals(PlayerCover.Full, picked)
    }
}
