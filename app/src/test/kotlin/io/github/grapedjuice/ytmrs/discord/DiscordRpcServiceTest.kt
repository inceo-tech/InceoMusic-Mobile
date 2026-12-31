package io.github.grapedjuice.ytmrs.discord

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.innertube.scrobble.Credentials
import io.github.grapedjuice.ytmrs.innertube.scrobble.Stored
import io.github.grapedjuice.ytmrs.player.PlayingNow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class DiscordRpcServiceTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private data class RecordedActivity(
        val title: String,
        val artist: String?,
        val album: String?,
        val appName: String?,
        val largeImageUrl: String?,
        val smallImageUrl: String?,
        val smallText: String?,
        val detailsUrl: String?,
        val stateUrl: String?,
        val largeUrl: String?,
        val buttonLabel: String?,
        val buttonUrl: String?,
        val button2Label: String?,
        val button2Url: String?,
        val startTimestampMs: Long?,
        val endTimestampMs: Long?,
        val statusDisplayType: Int,
        val isPlaying: Boolean,
    )

    private class FakeDiscordSdk : DiscordSocialSdk() {
        val activities = CopyOnWriteArrayList<RecordedActivity>()
        val clearCalls = AtomicInteger(0)
        val disposeCalls = AtomicInteger(0)
        val tokens = CopyOnWriteArrayList<String>()
        @Volatile var ready = true
        @Volatile var loads = true
        @Volatile var connects = true
        val loadCalls = AtomicInteger(0)

        override fun load(context: Context): Boolean {
            loadCalls.incrementAndGet()
            return loads
        }
        override fun initialize(applicationId: Long): Boolean = true
        override fun isReady(): Boolean = ready
        override fun updateToken(token: String) {
            tokens += token
            if (connects) ready = true
        }
        override fun runCallbacks() {}
        override fun consumePresenceResult(): Int = 1
        override fun dispose() {
            disposeCalls.incrementAndGet()
        }

        override fun clearActivity() {
            clearCalls.incrementAndGet()
        }

        override fun setActivity(
            title: String,
            artist: String?,
            album: String?,
            appName: String?,
            largeImageUrl: String?,
            smallImageUrl: String?,
            smallText: String?,
            detailsUrl: String?,
            stateUrl: String?,
            largeUrl: String?,
            buttonLabel: String?,
            buttonUrl: String?,
            button2Label: String?,
            button2Url: String?,
            startTimestampMs: Long?,
            endTimestampMs: Long?,
            statusDisplayType: Int,
            isPlaying: Boolean,
        ) {
            activities += RecordedActivity(
                title = title,
                artist = artist,
                album = album,
                appName = appName,
                largeImageUrl = largeImageUrl,
                smallImageUrl = smallImageUrl,
                smallText = smallText,
                detailsUrl = detailsUrl,
                stateUrl = stateUrl,
                largeUrl = largeUrl,
                buttonLabel = buttonLabel,
                buttonUrl = buttonUrl,
                button2Label = button2Label,
                button2Url = button2Url,
                startTimestampMs = startTimestampMs,
                endTimestampMs = endTimestampMs,
                statusDisplayType = statusDisplayType,
                isPlaying = isPlaying,
            )
        }
    }

    private class FakeStore : Credentials {
        private val values = ConcurrentHashMap<String, ByteArray>()
        /** Writes of the tokens fail while set. */
        @Volatile var failTokenWrites = false
        /** How many reads are still to come back as unreadable. */
        val unreadableReads = AtomicInteger(0)

        override fun get(name: String): Stored<ByteArray> = when {
            unreadableReads.getAndUpdate { maxOf(it - 1, 0) } > 0 -> Stored.Unreadable
            else -> values[name]?.let { Stored.Found(it) } ?: Stored.None
        }

        override fun set(name: String, secret: ByteArray): Boolean {
            if (failTokenWrites && "token" in name) return false
            values[name] = secret
            return true
        }

        override fun delete(name: String) {
            values.remove(name)
        }

        fun put(name: String, value: String) {
            set(name, value.toByteArray(Charsets.UTF_8))
        }

        fun text(name: String): String? = values[name]?.toString(Charsets.UTF_8)
    }

    private fun signedInStore(expiresInMs: Long = 7L * DAY_MS) = FakeStore().apply {
        put("discord_access_token", "test-token")
        put("discord_refresh_token", "test-refresh")
        put("discord_token_expires_at", (System.currentTimeMillis() + expiresInMs).toString())
    }

    private fun tokenAnswer() = TokenResponse(200, """{"access_token":"new-token","refresh_token":"new-refresh","expires_in":604800}""")

    private val prefs
        get() = context.getSharedPreferences("discord_rpc", Context.MODE_PRIVATE)

    private fun newEnabledService(
        fakeSdk: FakeDiscordSdk,
        store: FakeStore = signedInStore(),
        installed: () -> Boolean = { true },
        installer: suspend ((Float?) -> Unit) -> Boolean = { true },
        tokenRequest: (String) -> TokenResponse = { throw IOException("offline") },
        revoked: MutableList<String> = CopyOnWriteArrayList(),
        artistPicture: suspend (String) -> String? = { null },
        isOnline: () -> Boolean = { true },
    ): DiscordRpcService {
        prefs.edit().clear()
            .putBoolean("enabled", true)
            .putString("user_name", "TestUser")
            .putString("user_avatar", "https://example.com/avatar.png")
            .commit()
        val fakeRuntime = object : DiscordRuntimeManager(context) {
            override fun isInstalled(): Boolean = installed()
        }
        return DiscordRpcService(
            context,
            applicationId = 12345L,
            runtimeManager = fakeRuntime,
            sdk = fakeSdk,
            tokenStore = store,
            tokenRequest = tokenRequest,
            userRequest = { null },
            revokeRequest = { revoked += it },
            installer = installer,
            artistPicture = artistPicture,
            currentJamLink = { null },
            isOnline = isOnline,
        )
    }

    /** A token request that does not answer until [answer] is opened. */
    private inner class HangingRequest : (String) -> TokenResponse {
        val calls = AtomicInteger(0)
        val answer = CountDownLatch(1)

        override fun invoke(body: String): TokenResponse {
            calls.incrementAndGet()
            if (!answer.await(30L, TimeUnit.SECONDS)) throw IOException("never answered")
            return tokenAnswer()
        }
    }

    private fun text(id: Int): String = context.getString(id)

    private fun DiscordRpcService.playSong() = updatePresence(
        title = "Song A",
        artist = "Artist A",
        album = "Album A",
        artworkUrl = "https://example.com/a.jpg",
        mediaId = "dQw4w9WgXcQ",
        positionMs = 10_000L,
        durationMs = 180_000L,
        isPlaying = true,
    )

    private fun waitUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    /** As [waitUntil], with the phone's clock going on by [step] each time: the service's timers follow it. */
    private fun waitAdvancing(step: Duration, predicate: () -> Boolean) = waitUntil {
        ShadowSystemClock.advanceBy(step)
        predicate()
    }

    @Test
    fun componentUrlHasAFixedVersion() {
        assertEquals(
            "https://files.aerimusic.app/discord/1/discord-rpc-arm64-v8a.zip",
            DiscordRuntimeManager.componentUrl("arm64-v8a"),
        )
        assertEquals(4, DiscordRuntimeManager.COMPONENT_HASHES.size)
        val sha256Regex = Regex("^[0-9a-f]{64}$")
        DiscordRuntimeManager.COMPONENT_HASHES.forEach { (abi, hash) ->
            assertTrue("Invalid SHA-256 for $abi: $hash", sha256Regex.matches(hash))
        }
    }


    @Test
    fun settingsPersistAcrossServiceInstances() {
        val prefs = context.getSharedPreferences("discord_rpc", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val first = DiscordRpcService(context, applicationId = 12345L)
        assertFalse(first.state.value.showWhenPaused)
        assertFalse(first.state.value.hideDetails)

        first.setHideDetails(true)
        first.setShowWhenPaused(true)
        first.setAppName("MyPlayer")
        first.setStatusText(DiscordStatusText.BOTH)
        first.setLine1(DiscordLineField.ARTIST)
        first.setBadge(DiscordBadge.APP_ICON)
        first.setSecondButton(DiscordButton.ARTIST)

        val second = DiscordRpcService(context, applicationId = 12345L)
        assertTrue(second.state.value.hideDetails)
        assertTrue(second.state.value.showWhenPaused)
        assertEquals("MyPlayer", second.state.value.appName)
        assertEquals(DiscordStatusText.BOTH, second.state.value.statusText)
        assertEquals(DiscordLineField.ARTIST, second.state.value.line1)
        assertEquals(DiscordBadge.APP_ICON, second.state.value.badge)
        assertEquals(DiscordButton.ARTIST, second.state.value.secondButton)

        second.resetPreferences()
        assertFalse(second.state.value.hideDetails)
        assertFalse(second.state.value.showWhenPaused)
        assertEquals("", second.state.value.appName)
    }

    @Test
    fun updatePresenceHandlesPlayingPausedStoppedErrorUploadedAndHideDetails() {
        val fakeSdk = FakeDiscordSdk()
        val service = newEnabledService(fakeSdk)
        service.setBadge(DiscordBadge.APP_ICON)
        service.setLinkLine2(true)
        service.setLinkArtwork(true)
        service.setSecondButton(DiscordButton.ARTIST)

        // 1. Playing
        service.updatePresence(
            title = "Song A",
            artist = "Artist A",
            album = "Album A",
            artworkUrl = "https://example.com/a.jpg",
            mediaId = "dQw4w9WgXcQ",
            positionMs = 10_000L,
            durationMs = 180_000L,
            isPlaying = true,
            moving = true,
            speed = 2f,
            artistId = "UC123",
        )
        waitUntil { fakeSdk.activities.isNotEmpty() }
        val playing = fakeSdk.activities.last()
        assertEquals("Song A", playing.title)
        assertEquals("Artist A", playing.artist)
        assertEquals("Aeri", playing.appName)
        assertEquals("https://example.com/a.jpg", playing.largeImageUrl)
        assertNotNull(playing.smallImageUrl)
        assertEquals("Aeri", playing.smallText)
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", playing.detailsUrl)
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", playing.stateUrl)
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", playing.largeUrl)
        assertEquals("Listen on YouTube Music", playing.buttonLabel)
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", playing.buttonUrl)
        assertEquals("View Artist", playing.button2Label)
        assertEquals("https://music.youtube.com/channel/UC123", playing.button2Url)
        assertNotNull(playing.startTimestampMs)
        assertNotNull(playing.endTimestampMs)
        assertEquals(90_000L, (playing.endTimestampMs!! - playing.startTimestampMs!!))
        assertEquals(2, playing.statusDisplayType)
        assertTrue(playing.isPlaying)

        // 2. Paused with showWhenPaused = false -> clears card
        val clearsBeforePause = fakeSdk.clearCalls.get()
        service.updatePresence(
            title = "Song A",
            artist = "Artist A",
            album = "Album A",
            artworkUrl = "https://example.com/a.jpg",
            mediaId = "dQw4w9WgXcQ",
            positionMs = 10_000L,
            durationMs = 180_000L,
            isPlaying = false,
            moving = false,
        )
        waitUntil { fakeSdk.clearCalls.get() > clearsBeforePause }

        // 3. Paused with showWhenPaused = true -> far-future timer + paused badge
        service.setShowWhenPaused(true)
        val countBeforePausedShow = fakeSdk.activities.size
        waitUntil { fakeSdk.activities.size > countBeforePausedShow }
        val paused = fakeSdk.activities.last()
        assertFalse(paused.isPlaying)
        assertEquals(4_102_444_800_000L, paused.startTimestampMs)
        assertEquals(4_102_444_800_000L + 180_000L, paused.endTimestampMs)
        assertEquals(PAUSED_ICON_URL, paused.smallImageUrl)
        assertEquals("Paused", paused.smallText)

        // 4. Uploaded song -> no YouTube links or buttons
        val countBeforeUploaded = fakeSdk.activities.size
        service.updatePresence(
            title = "Uploaded Track",
            artist = "Me",
            album = null,
            artworkUrl = null,
            mediaId = "dQw4w9WgXcQ",
            positionMs = 0L,
            durationMs = 60_000L,
            isPlaying = true,
            moving = true,
            uploaded = true,
        )
        waitUntil { fakeSdk.activities.size > countBeforeUploaded }
        val uploaded = fakeSdk.activities.last()
        assertEquals("Uploaded Track", uploaded.title)
        assertNull(uploaded.detailsUrl)
        assertNull(uploaded.stateUrl)
        assertNull(uploaded.largeUrl)
        assertNull(uploaded.buttonLabel)
        assertNull(uploaded.buttonUrl)
        assertNull(uploaded.button2Label)
        assertNull(uploaded.button2Url)

        // 5. Hidden details -> publish a populated normal track first, then verify hideDetails clears all fields
        val countBeforePopulated = fakeSdk.activities.size
        service.updatePresence(
            title = "Song B",
            artist = "Artist B",
            album = "Album B",
            artworkUrl = "https://example.com/b.jpg",
            mediaId = "dQw4w9WgXcQ",
            positionMs = 5_000L,
            durationMs = 120_000L,
            isPlaying = true,
            moving = true,
            artistId = "UC123",
        )
        waitUntil { fakeSdk.activities.size > countBeforePopulated }
        val populated = fakeSdk.activities.last()
        assertEquals("https://example.com/b.jpg", populated.largeImageUrl)
        assertNotNull(populated.detailsUrl)
        assertNotNull(populated.buttonLabel)
        assertNotNull(populated.button2Label)

        val countBeforeBoth = fakeSdk.activities.size
        service.setStatusText(DiscordStatusText.BOTH)
        waitUntil { fakeSdk.activities.size > countBeforeBoth }
        assertEquals("Song B - Artist B", fakeSdk.activities.last().title)
        service.setStatusText(DiscordStatusText.LINE_1)

        val countBeforeHide = fakeSdk.activities.size
        service.setHideDetails(true)
        waitUntil { fakeSdk.activities.size > countBeforeHide }
        val hidden = fakeSdk.activities.last()
        assertEquals("", hidden.title)
        assertNull(hidden.artist)
        assertNull(hidden.album)
        assertNull(hidden.largeImageUrl)
        assertNull(hidden.smallImageUrl)
        assertNull(hidden.detailsUrl)
        assertNull(hidden.stateUrl)
        assertNull(hidden.largeUrl)
        assertNull(hidden.buttonLabel)
        assertNull(hidden.buttonUrl)
        assertNull(hidden.button2Label)
        assertNull(hidden.button2Url)
        assertNull(hidden.startTimestampMs)
        assertNull(hidden.endTimestampMs)
        assertEquals(0, hidden.statusDisplayType)

        // 6. Stopped & Error -> clear card even with showWhenPaused = true
        val clearsBeforeStop = fakeSdk.clearCalls.get()
        service.updatePresence(
            title = "Song A",
            artist = "Artist A",
            album = null,
            artworkUrl = null,
            mediaId = "dQw4w9WgXcQ",
            positionMs = 0L,
            durationMs = 0L,
            isPlaying = false,
            stopped = true,
        )
        waitUntil { fakeSdk.clearCalls.get() > clearsBeforeStop }

        val clearsBeforeError = fakeSdk.clearCalls.get()
        service.updatePresence(
            title = "Song A",
            artist = "Artist A",
            album = null,
            artworkUrl = null,
            mediaId = "dQw4w9WgXcQ",
            positionMs = 0L,
            durationMs = 0L,
            isPlaying = false,
            error = true,
        )
        waitUntil { fakeSdk.clearCalls.get() > clearsBeforeError }
    }

    @Test
    fun aCallShowsAsPaused() {
        val fakeSdk = FakeDiscordSdk()
        val service = newEnabledService(fakeSdk)
        service.setShowWhenPaused(true)
        service.updateFromPlayingNow(
            PlayingNow(id = "dQw4w9WgXcQ", title = "Song A", artist = "Artist A", playing = true, suppressed = true),
        )
        waitUntil { fakeSdk.activities.isNotEmpty() }
        assertFalse(fakeSdk.activities.last().isPlaying)
        assertEquals(PAUSED_ICON_URL, fakeSdk.activities.last().smallImageUrl)
    }

    @Test
    fun aRefusedRenewalWhileRunningEndsTheSession() {
        val fakeSdk = FakeDiscordSdk()
        val store = signedInStore()
        val service = newEnabledService(fakeSdk, store, tokenRequest = { TokenResponse(400, "") })
        service.playSong()
        waitUntil { fakeSdk.activities.isNotEmpty() }
        val clears = fakeSdk.clearCalls.get()
        store.put("discord_token_expires_at", (System.currentTimeMillis() + 60_000L).toString())
        waitAdvancing(Duration.ofMinutes(16)) { fakeSdk.disposeCalls.get() > 0 }
        assertTrue(fakeSdk.clearCalls.get() > clears)
        assertEquals(text(R.string.discord_error_session_expired), service.state.value.error)
        assertFalse(service.state.value.enabled)
        assertFalse(service.state.value.authenticated)
        assertNull(store.text("discord_access_token"))
        assertFalse(prefs.getBoolean("enabled", true))
    }

    @Test
    fun anExpiredLoginWhileOfflineStaysOnAndRecovers() {
        val fakeSdk = FakeDiscordSdk().apply { ready = false }
        val requests = AtomicInteger(0)
        val online = AtomicBoolean(false)
        val service = newEnabledService(
            fakeSdk,
            signedInStore(expiresInMs = -DAY_MS),
            tokenRequest = {
                requests.incrementAndGet()
                if (!online.get()) throw IOException("offline")
                tokenAnswer()
            },
        )
        service.playSong()
        waitUntil { requests.get() > 0 }
        assertTrue(service.state.value.enabled)
        assertTrue(service.state.value.authenticated)
        assertNull(service.state.value.error)
        assertTrue(fakeSdk.tokens.isEmpty())

        online.set(true)
        waitAdvancing(Duration.ofSeconds(6)) { fakeSdk.activities.isNotEmpty() }
        assertEquals("new-token", fakeSdk.tokens.first())
        assertEquals("Song A", fakeSdk.activities.last().title)
        assertNull(service.state.value.error)
    }

    @Test
    fun aComponentThatDoesNotLoadSwitchesDiscordOff() {
        val fakeSdk = FakeDiscordSdk().apply { loads = false }
        val service = newEnabledService(fakeSdk)
        waitUntil { service.state.value.error != null }
        assertEquals(text(R.string.discord_error_load_failed), service.state.value.error)
        assertFalse(service.state.value.enabled)
        assertTrue(service.state.value.authenticated)
        assertFalse(prefs.getBoolean("enabled", true))
    }

    @Test
    fun aBrokenDownloadIsNotTriedAgain() {
        val attempts = AtomicInteger(0)
        val service = newEnabledService(
            FakeDiscordSdk(),
            installed = { false },
            installer = {
                attempts.incrementAndGet()
                throw DiscordDownloadException("checksum", retry = false)
            },
        )
        waitUntil { service.state.value.error != null && !service.state.value.enabled }
        assertEquals(text(R.string.discord_error_download_failed), service.state.value.error)
        assertFalse(prefs.getBoolean("enabled", true))
        assertEquals(1, attempts.get())
    }

    @Test
    fun aNetworkFailureIsTriedAgainAndStaysOn() {
        val attempts = AtomicInteger(0)
        val installed = AtomicBoolean(false)
        val fakeSdk = FakeDiscordSdk()
        val service = newEnabledService(
            fakeSdk,
            installed = { installed.get() },
            installer = {
                if (attempts.incrementAndGet() == 1) throw DiscordDownloadException("offline", retry = true)
                installed.set(true)
                true
            },
        )
        service.playSong()
        waitUntil { service.state.value.error != null }
        assertEquals(text(R.string.discord_error_download_failed), service.state.value.error)
        assertTrue(service.state.value.enabled)
        assertTrue(prefs.getBoolean("enabled", false))
        // The first retry comes by itself after 5 s.
        waitUntil { fakeSdk.activities.isNotEmpty() }
        assertEquals(2, attempts.get())
        assertNull(service.state.value.error)
    }

    @Test
    fun theSongShowsAgainAfterSigningOutAndIn() {
        val fakeSdk = FakeDiscordSdk()
        val store = signedInStore()
        val revoked = CopyOnWriteArrayList<String>()
        val service = newEnabledService(fakeSdk, store, tokenRequest = { tokenAnswer() }, revoked = revoked)
        service.playSong()
        waitUntil { fakeSdk.activities.isNotEmpty() }

        service.disconnect()
        waitUntil { revoked.isNotEmpty() }
        assertTrue(revoked.single().endsWith("&token=test-token"))
        assertTrue(fakeSdk.disposeCalls.get() > 0)
        assertNull(store.text("discord_access_token"))
        assertNotNull(service.state.value.playback)

        val shown = fakeSdk.activities.size
        store.put("discord_pkce_state", "expected")
        store.put("discord_pkce_verifier", "verifier")
        service.handleOAuthCallback(Uri.parse("discord-12345://authorize/callback?code=abc&state=expected"))
        waitUntil { fakeSdk.activities.size > shown }
        assertEquals("Song A", fakeSdk.activities.last().title)
        assertEquals("new-token", store.text("discord_access_token"))
        assertFalse(service.state.value.signingIn)
    }

    @Test
    fun aCancelledSignInSaysSoOnlyWithTheRightState() {
        val store = FakeStore()
        val service = newEnabledService(FakeDiscordSdk(), store)
        store.put("discord_pkce_state", "expected")
        service.handleOAuthCallback(Uri.parse("discord-12345://authorize/callback?error=server_error&state=other"))
        service.handleOAuthCallback(Uri.parse("discord-12345://authorize/callback?error=access_denied&state=expected"))
        // Both run in order: the first, ignored, would have left its own message.
        waitUntil { service.state.value.error != null }
        assertEquals(text(R.string.discord_error_cancelled), service.state.value.error)
    }

    @Test
    fun disconnectDoesNotWaitForATokenRequestAndItsAnswerIsDropped() {
        val fakeSdk = FakeDiscordSdk()
        val store = signedInStore(expiresInMs = 3_600_000L)
        val request = HangingRequest()
        val service = newEnabledService(fakeSdk, store, tokenRequest = request)
        service.playSong()
        waitUntil { request.calls.get() == 1 && fakeSdk.activities.isNotEmpty() }
        val clears = fakeSdk.clearCalls.get()

        service.disconnect()
        waitUntil { fakeSdk.disposeCalls.get() > 0 }
        assertTrue(fakeSdk.clearCalls.get() > clears)
        assertNull(store.text("discord_access_token"))

        request.answer.countDown()
        waitUntil { !service.isRenewing }
        assertNull(store.text("discord_access_token"))
        assertNull(store.text("discord_refresh_token"))
        assertFalse(service.state.value.authenticated)
    }

    @Test
    fun switchingOffDuringARenewalStillSavesTheNewTokens() {
        val store = signedInStore(expiresInMs = 3_600_000L)
        val request = HangingRequest()
        val service = newEnabledService(FakeDiscordSdk(), store, tokenRequest = request)
        waitUntil { request.calls.get() == 1 }

        service.setEnabled(false)
        request.answer.countDown()
        waitUntil { store.text("discord_refresh_token") == "new-refresh" && !service.isRenewing }
        assertEquals("new-token", store.text("discord_access_token"))
        assertFalse(service.state.value.enabled)
        assertTrue(service.state.value.authenticated)
    }

    @Test
    fun overlappingRenewalsMakeOneRequest() {
        val fakeSdk = FakeDiscordSdk()
        val request = HangingRequest()
        val service = newEnabledService(fakeSdk, signedInStore(expiresInMs = 3_600_000L), tokenRequest = request)
        waitUntil { request.calls.get() == 1 }

        // The new start asks too while the first one's request is out.
        service.setEnabled(false)
        service.setEnabled(true)
        waitUntil { fakeSdk.loadCalls.get() == 2 }
        request.answer.countDown()
        waitUntil { "new-token" in fakeSdk.tokens && !service.isRenewing }
        assertEquals(1, request.calls.get())
    }

    @Test
    fun theSameCallbackTwiceExchangesOnce() {
        val store = FakeStore()
        val request = HangingRequest()
        val service = newEnabledService(FakeDiscordSdk(), store, tokenRequest = request)
        store.put("discord_pkce_state", "expected")
        store.put("discord_pkce_verifier", "verifier")
        val callback = Uri.parse("discord-12345://authorize/callback?code=abc&state=expected")
        service.handleOAuthCallback(callback)
        service.handleOAuthCallback(callback)
        val handled = service.laneMarker()
        waitUntil { handled.isCompleted && request.calls.get() == 1 }
        assertNull(service.state.value.error)
        assertTrue(service.state.value.signingIn)
        request.answer.countDown()
        waitUntil { service.state.value.authenticated }

        service.handleOAuthCallback(callback)
        val replayed = service.laneMarker()
        waitUntil { replayed.isCompleted }
        assertTrue(service.state.value.authenticated)
        assertNull(service.state.value.error)
        assertEquals(1, request.calls.get())
    }

    @Test
    fun threeFailedReconnectsForceARenewal() {
        val fakeSdk = FakeDiscordSdk().apply {
            ready = false
            connects = false
        }
        val requests = AtomicInteger(0)
        val service = newEnabledService(
            fakeSdk,
            tokenRequest = {
                requests.incrementAndGet()
                tokenAnswer()
            },
        )
        service.playSong()
        waitAdvancing(Duration.ofSeconds(10)) { "new-token" in fakeSdk.tokens }
        // The start's own, then the three reconnects that led nowhere.
        assertEquals(4, fakeSdk.tokens.indexOf("new-token"))
        assertEquals(1, requests.get())
    }

    @Test
    fun offlineReconnectsForceNoRenewal() {
        val fakeSdk = FakeDiscordSdk().apply {
            ready = false
            connects = false
        }
        val requests = AtomicInteger(0)
        val service = newEnabledService(
            fakeSdk,
            tokenRequest = {
                requests.incrementAndGet()
                tokenAnswer()
            },
            isOnline = { false },
        )
        service.playSong()
        waitAdvancing(Duration.ofSeconds(10)) { fakeSdk.tokens.size >= 8 }
        assertEquals(0, requests.get())
    }

    @Test
    fun aRenewalIsForcedAtMostOnceAnHour() {
        val fakeSdk = FakeDiscordSdk().apply {
            ready = false
            connects = false
        }
        val askedAt = CopyOnWriteArrayList<Long>()
        val service = newEnabledService(
            fakeSdk,
            tokenRequest = {
                askedAt += SystemClock.elapsedRealtime()
                tokenAnswer()
            },
        )
        service.playSong()
        waitAdvancing(Duration.ofSeconds(30)) { askedAt.size >= 2 }
        // The clock runs on while a request is out, so a little under the hour is allowed for.
        assertTrue("Forced again after ${askedAt[1] - askedAt[0]} ms", askedAt[1] - askedAt[0] >= 50L * 60L * 1000L)
    }

    @Test
    fun tokensTheVaultWontTakeAreUsedAllTheSame() {
        val fakeSdk = FakeDiscordSdk()
        val store = signedInStore(expiresInMs = 3_600_000L).apply { failTokenWrites = true }
        val revoked = CopyOnWriteArrayList<String>()
        val service = newEnabledService(fakeSdk, store, tokenRequest = { tokenAnswer() }, revoked = revoked)
        waitUntil { "new-token" in fakeSdk.tokens }
        assertTrue(service.state.value.enabled)
        assertTrue(service.state.value.authenticated)
        assertNull(service.state.value.error)
        assertEquals("test-token", store.text("discord_access_token"))

        // Disconnect has the newest one revoked, and keeps none.
        service.disconnect()
        waitUntil { revoked.isNotEmpty() }
        assertTrue(revoked.single().endsWith("&token=new-token"))
        assertNull(store.text("discord_access_token"))
    }

    @Test
    fun aFirstSignInTheVaultWontTakeStillSignsIn() {
        val fakeSdk = FakeDiscordSdk()
        val store = FakeStore().apply { failTokenWrites = true }
        val service = newEnabledService(fakeSdk, store, tokenRequest = { tokenAnswer() })
        store.put("discord_pkce_state", "expected")
        store.put("discord_pkce_verifier", "verifier")
        service.handleOAuthCallback(Uri.parse("discord-12345://authorize/callback?code=abc&state=expected"))
        waitUntil { "new-token" in fakeSdk.tokens }
        assertTrue(service.state.value.enabled)
        assertTrue(service.state.value.authenticated)
        assertNull(service.state.value.error)
    }

    @Test
    fun aVaultThatCantBeReadAtFirstIsNotSignedOut() {
        val fakeSdk = FakeDiscordSdk()
        val store = signedInStore().apply { unreadableReads.set(2) }
        val service = newEnabledService(fakeSdk, store)
        service.playSong()
        waitUntil { fakeSdk.activities.isNotEmpty() }
        assertTrue(service.state.value.authenticated)
        assertTrue(service.state.value.enabled)
    }

    @Test
    fun aFailedPictureLookupIsTriedAgainAndAFoundOneIsKept() {
        val fakeSdk = FakeDiscordSdk()
        val lookups = AtomicInteger(0)
        val service = newEnabledService(
            fakeSdk,
            artistPicture = {
                if (lookups.incrementAndGet() == 1) throw IOException("offline")
                "https://example.com/artist.jpg"
            },
        )

        fun play(title: String) = service.updatePresence(
            title = title,
            artist = "Artist A",
            album = null,
            artworkUrl = "https://example.com/a.jpg",
            mediaId = "dQw4w9WgXcQ",
            positionMs = 0L,
            durationMs = 180_000L,
            isPlaying = true,
            artistId = "UC123",
        )

        fun shows(title: String) = fakeSdk.activities.lastOrNull()?.title == title

        play("One")
        waitUntil { lookups.get() == 1 && shows("One") }
        play("Two")
        waitUntil { shows("Two") }
        assertEquals(1, lookups.get())

        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        play("Three")
        waitUntil { fakeSdk.activities.lastOrNull()?.smallImageUrl == "https://example.com/artist.jpg" }
        play("Four")
        waitUntil { shows("Four") }
        assertEquals("https://example.com/artist.jpg", fakeSdk.activities.last().smallImageUrl)
        assertEquals(2, lookups.get())
    }

    private companion object {
        const val DAY_MS = 24L * 3600L * 1000L
    }
}
