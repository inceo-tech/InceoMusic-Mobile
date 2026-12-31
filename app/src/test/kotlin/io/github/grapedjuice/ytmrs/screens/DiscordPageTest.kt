package io.github.grapedjuice.ytmrs.screens

import android.content.Context
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import io.github.grapedjuice.ytmrs.discord.DiscordPlayback
import io.github.grapedjuice.ytmrs.discord.DiscordRpcState
import io.github.grapedjuice.ytmrs.discord.DiscordStatusText
import io.github.grapedjuice.ytmrs.player.PlayerController
import io.github.grapedjuice.ytmrs.player.YtmServices
import io.github.grapedjuice.ytmrs.ui.AppModel
import io.github.grapedjuice.ytmrs.ui.ConfirmSheet
import io.github.grapedjuice.ytmrs.ui.Likes
import io.github.grapedjuice.ytmrs.ui.LocalUi
import io.github.grapedjuice.ytmrs.ui.rememberUi
import io.github.grapedjuice.ytmrs.ui.settings.DiscordPage
import io.github.grapedjuice.ytmrs.ui.settings.DiscordPreview
import io.github.grapedjuice.ytmrs.ui.uiFont
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = PHONE)
class DiscordPageTest {
    @get:Rule
    val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun plainPictures() {
        // Every picture is one plain color: nothing is fetched.
        val plain = Interceptor { chain -> SuccessResult(ColorImage(Color.GRAY, 200, 200), chain.request, DataSource.MEMORY) }
        SingletonImageLoader.setUnsafe(ImageLoader.Builder(context).components { add(plain) }.build())
    }

    @After
    fun tidy() {
        uiFont = null
        SingletonImageLoader.reset()
        for (c in listOf(AppModel::class.java, Likes::class.java, YtmServices::class.java)) forget(c)
    }

    /** The one instance of a class goes, so that the next test starts the app anew. */
    private fun forget(c: Class<*>) = c.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)

    private fun song(playing: Boolean = true) = DiscordPlayback(
        title = "Paper Kite Parade",
        artist = "The Paper Kites Club",
        album = "Glass Harvest",
        artworkUrl = null,
        mediaId = "made-up",
        positionMs = 5_000L,
        durationMs = 200_000L,
        isPlaying = playing,
        moving = playing,
        speed = 1f,
        atElapsedMs = 0L,
    )

    private fun preview(state: DiscordRpcState) = rule.show { DiscordPreview(state, youtubeName = null, youtubePhoto = null) }

    private fun shown(text: String) = rule.onNodeWithText(text).assertIsDisplayed()

    private fun absent(text: String) = rule.onNodeWithText(text).assertDoesNotExist()

    @Test
    fun rendersTogglesAndAsksBeforeTheDownload() {
        val model = AppModel.get(context)
        val player = PlayerController(context)
        rule.show {
            val ui = rememberUi(model, player)
            CompositionLocalProvider(LocalUi provides ui) {
                Box {
                    DiscordPage(model = model)
                    // The app draws the question in its own sheet, over the page.
                    ui.confirm?.let { ConfirmSheet(ui, it) }
                }
            }
        }

        shown("Rich Presence")
        shown("Show when paused")
        shown("Hide details")

        // Tapping Rich Presence when the component is not installed asks before downloading it.
        rule.onNodeWithText("Rich Presence").performClick()
        shown("Download Discord component?")
        shown("Cancel")
        shown("Download")
    }

    @Test
    fun beforeAnythingPlaysASampleSongIsShown() {
        preview(DiscordRpcState())

        shown("Listening to Aeri")
        shown("Song title")
        shown("Artist")
        shown("♫ 1:19")
        shown("Listen on YouTube Music")
        shown("♫ Song title")
    }

    @Test
    fun theSongThatPlaysIsShownWithoutSampleText() {
        preview(DiscordRpcState(playback = song()))

        shown("Paper Kite Parade")
        shown("The Paper Kites Club")
        absent("Song title")
        absent("Artist")
    }

    @Test
    fun aPausedSongSaysThatItIsNotShown() {
        preview(DiscordRpcState(playback = song(playing = false)))

        shown("Paused songs aren't shown.")
        absent("Paper Kite Parade")
        absent("Listening to Aeri")
    }

    @Test
    fun bothLinesAreJoinedOnTheFirst() {
        preview(DiscordRpcState(statusText = DiscordStatusText.BOTH, playback = song()))

        shown("Paper Kite Parade - The Paper Kites Club")
        shown("♫ Paper Kite Parade - The Paper Kites Club")
    }
}
