package io.github.grapedjuice.ytmrs.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordCardTest {
    private val song = DiscordPlayback(
        title = "Song",
        artist = "Artist",
        album = "Album",
        artworkUrl = "https://example.com/a.jpg",
        mediaId = "dQw4w9WgXcQ",
        positionMs = 10_000L,
        durationMs = 180_000L,
        isPlaying = true,
        moving = true,
        speed = 1f,
        atElapsedMs = 5_000L,
        artistId = "UC123",
        albumId = "MPRE1",
    )
    private val paused = song.copy(isPlaying = false, moving = false)
    private val texts = DiscordCardTexts("Paused") { it.name }
    private val watch = "https://music.youtube.com/watch?v=dQw4w9WgXcQ"

    private fun card(
        playback: DiscordPlayback? = song,
        prefs: DiscordRpcState = DiscordRpcState(),
        jamLink: String? = null,
        artistPic: String? = null,
    ) = discordCard(playback, prefs, jamLink, artistPic, texts, nowMs = 1_000_000L, elapsedNow = 7_000L)

    @Test
    fun aPlayingSong() {
        val card = card(artistPic = "https://example.com/artist.jpg")!!
        assertEquals("Aeri", card.name)
        assertEquals("Song", card.line1)
        assertEquals("Artist", card.line2)
        assertNull(card.line3)
        assertEquals("https://example.com/a.jpg", card.largeImageUrl)
        assertEquals("https://example.com/artist.jpg", card.smallImageUrl)
        assertEquals("Artist", card.smallText)
        assertEquals(watch, card.line1Url)
        assertEquals(listOf(DiscordCardButton("SONG", watch)), card.buttons)
        // 2 s after the snapshot, 12 s in.
        assertEquals(988_000L, card.startMs)
        assertEquals(1_168_000L, card.endMs)
        assertEquals(2, card.statusDisplayType)
        assertEquals("Song", card.memberText)
        assertTrue(card.isPlaying)
    }

    @Test
    fun bufferingKeepsRealTimes() {
        val card = card(song.copy(moving = false))!!
        assertEquals(990_000L, card.startMs)
        assertEquals(1_170_000L, card.endMs)
    }

    @Test
    fun noCardWhenNothingIsToShow() {
        assertNull(card(null))
        assertNull(card(song.copy(title = " ")))
        assertNull(card(song.copy(stopped = true)))
        assertNull(card(song.copy(error = true)))
        assertNull(card(paused))
    }

    @Test
    fun pausedFollowsStatusTextAndShowsThePauseIcon() {
        val on = DiscordRpcState(showWhenPaused = true)
        val card = card(paused, on)!!
        assertEquals(PAUSED_ICON_URL, card.smallImageUrl)
        assertEquals("Paused", card.smallText)
        assertEquals(4_102_444_800_000L, card.startMs)
        assertEquals(4_102_444_980_000L, card.endMs)
        assertEquals(2, card.statusDisplayType)
        assertEquals(0, card(paused, on.copy(statusText = DiscordStatusText.APP_NAME))!!.statusDisplayType)
        assertEquals(1, card(paused, on.copy(statusText = DiscordStatusText.LINE_2))!!.statusDisplayType)
        assertEquals(PAUSED_ICON_URL, card(paused, on.copy(badge = DiscordBadge.NONE))!!.smallImageUrl)
    }

    @Test
    fun bothLinesAndTheirFallbacks() {
        val prefs = DiscordRpcState(statusText = DiscordStatusText.BOTH)
        val both = card(prefs = prefs)!!
        assertEquals("Song - Artist", both.line1)
        assertEquals("Artist", both.line2)
        assertEquals(2, both.statusDisplayType)

        val first = card(prefs = prefs.copy(line2 = DiscordLineField.NONE))!!
        assertEquals("Song", first.line1)
        assertEquals(2, first.statusDisplayType)

        val second = card(prefs = prefs.copy(line1 = DiscordLineField.NONE))!!
        assertNull(second.line1)
        assertEquals("Artist", second.line2)
        assertEquals(1, second.statusDisplayType)

        val none = card(prefs = prefs.copy(line1 = DiscordLineField.NONE, line2 = DiscordLineField.NONE))!!
        assertEquals(0, none.statusDisplayType)
        assertEquals("Aeri", none.memberText)
    }

    @Test
    fun anEmptyStatusLineFallsBackToTheAppName() {
        val noArtist = song.copy(artist = "")
        assertEquals(0, card(noArtist, DiscordRpcState(statusText = DiscordStatusText.LINE_2))!!.statusDisplayType)
        assertEquals(0, card(prefs = DiscordRpcState(line1 = DiscordLineField.NONE))!!.statusDisplayType)
    }

    @Test
    fun hiddenDetails() {
        val card = card(prefs = DiscordRpcState(hideDetails = true))!!
        assertNull(card.line1)
        assertNull(card.line2)
        assertNull(card.line3)
        assertNull(card.largeImageUrl)
        assertNull(card.smallImageUrl)
        assertNull(card.smallText)
        assertNull(card.line1Url)
        assertNull(card.startMs)
        assertNull(card.endMs)
        assertTrue(card.buttons.isEmpty())
        assertEquals(0, card.statusDisplayType)
    }

    @Test
    fun withoutAlbumArtThereIsNoCoverBadgeAndNoLine3() {
        val prefs = DiscordRpcState(showArtwork = false, line3 = DiscordLineField.ALBUM)
        val card = card(prefs = prefs)!!
        assertNull(card.largeImageUrl)
        assertNull(card.line3)
        assertNull(card.smallImageUrl)
        assertNull(card.smallText)
        assertEquals("Album", card(prefs = prefs.copy(showArtwork = true))!!.line3)
        assertEquals("https://example.com/a.jpg", card(prefs = prefs.copy(showArtwork = true))!!.smallImageUrl)
    }

    @Test
    fun anUploadedSongHasNoLinksOrButtons() {
        val prefs = DiscordRpcState(linkLine2 = true, linkArtwork = true, secondButton = DiscordButton.ARTIST)
        val card = card(song.copy(uploaded = true), prefs)!!
        assertNull(card.line1Url)
        assertNull(card.line2Url)
        assertNull(card.largeUrl)
        assertTrue(card.buttons.isEmpty())
    }

    @Test
    fun oneAddressGivesOneButton() {
        assertEquals(1, card(prefs = DiscordRpcState(secondButton = DiscordButton.SONG))!!.buttons.size)
    }

    @Test
    fun listenTogetherNeedsAJam() {
        val prefs = DiscordRpcState(firstButton = DiscordButton.LISTEN_TOGETHER)
        assertTrue(card(prefs = prefs)!!.buttons.isEmpty())
        assertEquals(
            listOf(DiscordCardButton("LISTEN_TOGETHER", "https://example.com/jam")),
            card(prefs = prefs, jamLink = "https://example.com/jam")!!.buttons,
        )
    }

    @Test
    fun oneCharacterIsPaddedAndALongTitleIsNotCutInsideAnEmoji() {
        assertEquals("a\u2800", card(song.copy(title = "a"))!!.line1)
        val long = "a".repeat(127) + "\uD83D\uDE00"
        assertEquals("a".repeat(127), card(song.copy(title = long))!!.line1)
    }

    @Test
    fun imageAddresses() {
        val card = card(song.copy(artworkUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"))!!
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", card.largeImageUrl)
        assertNull(card(song.copy(artworkUrl = "https://example.com/" + "a".repeat(260)))!!.largeImageUrl)
    }

    @Test
    fun sameAllowsASmallDriftInTheTimes() {
        val card = card()!!
        assertNotNull(card.startMs)
        assertTrue(card.same(card.copy(startMs = card.startMs!! + 1_999L)))
        assertFalse(card.same(card.copy(startMs = card.startMs + 2_000L)))
        assertFalse(card.same(card.copy(line1 = "Other")))
    }
}
