package io.github.grapedjuice.ytmrs.player

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import io.github.grapedjuice.ytmrs.innertube.Track
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** Start radio in the app, with the real [PlaybackService] and no network behind it ([LinkedPhone]). */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class StartRadioTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var phone: LinkedPhone
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var media: MediaController
    private lateinit var player: PlayerController

    private val songs = listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc").map { Track(it, "Song $it") }
    private val own get() = (LinkedPhone.field(service.get(), "session").get(service.get()) as MediaSession).player
    private val queue get() = List(own.mediaItemCount) { own.getMediaItemAt(it).mediaId }

    @Before
    fun start() {
        phone = LinkedPhone(context)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val session = LinkedPhone.field(service.get(), "session").get(service.get()) as MediaSession
        val connecting = MediaController.Builder(context, session.token).buildAsync()
        until("the controller") { connecting.isDone }
        media = connecting.get()
        player = PlayerController(context)
        LinkedPhone.field(player, "controller").set(player, media)
        // The second of three songs, 30 seconds in.
        own.setMediaItems(songs.map { it.toMediaItem() }, 1, AT)
        until("the queue") { media.mediaItemCount == 3 && media.currentMediaItemIndex == 1 }
    }

    @After
    fun stop() {
        media.release()
        service.destroy()
        phone.idle()
        phone.close()
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        do {
            phone.pass(50)
            if (done()) return
            Thread.sleep(5)
        } while (System.nanoTime() < end)
        fail("$what never came")
    }

    @Test
    fun theSongPlayingGoesOnWhereItIs() {
        // Kept as it happens: with no network the song soon fails to load, and the player stops again.
        var played = false
        own.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) played = true
            }
        })
        player.startRadio(songs[1])
        // The radio and the play after it are two commands: the queue is there before the song plays.
        until("the radio") { queue == listOf(songs[1].id) && played }
        assertTrue(own.currentPosition >= AT, "at ${own.currentPosition}")
        assertEquals(SourceKind.Radio, phone.services.queueSettings.source.value?.kind)
    }

    @Test
    fun anotherSongStartsAtItsBeginning() {
        assertFalse(player.radioInPlace(songs[2]))
        player.startRadio(songs[2])
        until("the song") { queue == listOf(songs[2].id) }
        assertTrue(own.currentPosition < AT, "at ${own.currentPosition}")
    }

    @Test
    fun aTapOnTheSongPlayingStillStartsItOver() {
        player.play(songs[1])
        until("the song") { queue == listOf(songs[1].id) }
        assertTrue(own.currentPosition < AT, "at ${own.currentPosition}")
    }

    @Test
    fun offlineTheQueueStays() {
        @Suppress("UNCHECKED_CAST")
        (LinkedPhone.field(phone.services, "_online").get(phone.services) as MutableStateFlow<Boolean>).value = false
        assertTrue(player.goesOnWithRadio(songs[1]))
        assertFalse(player.radioInPlace(songs[1]))
        phone.pass(500)
        assertEquals(songs.map { it.id }, queue)
    }

    private companion object {
        const val AT = 30_000L
    }
}
