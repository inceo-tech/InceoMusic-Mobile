package io.github.grapedjuice.ytmrs.discord

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.edit
import io.github.grapedjuice.ytmrs.BuildConfig
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.innertube.scrobble.Credentials
import io.github.grapedjuice.ytmrs.innertube.scrobble.Stored
import io.github.grapedjuice.ytmrs.jam.JamCodes
import io.github.grapedjuice.ytmrs.player.PlayingNow
import io.github.grapedjuice.ytmrs.player.SecretVault
import io.github.grapedjuice.ytmrs.player.YtmServices
import io.github.grapedjuice.ytmrs.ui.openInBrowser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class DiscordStatusText(@StringRes val labelRes: Int) {
    APP_NAME(R.string.discord_status_app_name),
    LINE_1(R.string.discord_status_line_1),
    LINE_2(R.string.discord_status_line_2),
    BOTH(R.string.discord_status_both),
}

enum class DiscordLineField(@StringRes val labelRes: Int) {
    NONE(R.string.discord_field_none),
    SONG_TITLE(R.string.discord_field_song_title),
    ARTIST(R.string.discord_field_artist),
    ALBUM(R.string.discord_field_album),
}

enum class DiscordBadge(@StringRes val labelRes: Int) {
    NONE(R.string.discord_badge_none),
    ARTIST_PICTURE(R.string.discord_badge_artist),
    APP_ICON(R.string.discord_badge_app),
}

enum class DiscordButton(@StringRes val labelRes: Int, @StringRes val previewLabelRes: Int) {
    NONE(R.string.discord_button_none, 0),
    SONG(R.string.discord_button_song, R.string.discord_button_song_label),
    ARTIST(R.string.discord_button_artist, R.string.discord_button_artist_label),
    ALBUM(R.string.discord_button_album, R.string.discord_button_album_label),
    LISTEN_TOGETHER(R.string.discord_button_listen_together, R.string.discord_button_listen_together),
}

data class DiscordRpcState(
    val configured: Boolean = false,
    val authenticated: Boolean = false,
    val accountName: String? = null,
    val accountAvatar: String? = null,
    val enabled: Boolean = false,
    val runtimeInstalled: Boolean = false,
    val showWhenPaused: Boolean = false,
    val hideDetails: Boolean = false,
    val statusText: DiscordStatusText = DiscordStatusText.LINE_1,
    val appName: String = "",
    val line1: DiscordLineField = DiscordLineField.SONG_TITLE,
    val line2: DiscordLineField = DiscordLineField.ARTIST,
    val line3: DiscordLineField = DiscordLineField.NONE,
    val badge: DiscordBadge = DiscordBadge.ARTIST_PICTURE,
    val showTimestamps: Boolean = true,
    val showArtwork: Boolean = true,
    val linkLine1: Boolean = true,
    val linkLine2: Boolean = false,
    val linkArtwork: Boolean = false,
    val showButtons: Boolean = true,
    val firstButton: DiscordButton = DiscordButton.SONG,
    val secondButton: DiscordButton = DiscordButton.NONE,
    /** The component is downloading. */
    val busy: Boolean = false,
    val downloadProgress: Float? = null,
    val signingIn: Boolean = false,
    val error: String? = null,
    /** The latest from the player, also while Discord is off; null when nothing plays. */
    val playback: DiscordPlayback? = null,
    /** The link to the jam this phone is in, as of [playback]. */
    val jamLink: String? = null,
    val artistPicUrl: String? = null,
)

/** Discord's answer to a token request. */
data class TokenResponse(val code: Int, val body: String)

/**
 * Coordinates the on-demand Discord Social SDK component and Rich Presence updates.
 * Does not load any Discord code unless [DiscordRpcState.enabled] is turned on.
 */
class DiscordRpcService(
    context: Context,
    private val applicationId: Long = BuildConfig.DISCORD_APP_ID,
    private val runtimeManager: DiscordRuntimeManager = DiscordRuntimeManager(context.applicationContext),
    private val sdk: DiscordSocialSdk = DiscordSocialSdk(),
    private val tokenStore: Credentials = SecretVault(context.applicationContext),
    private val tokenRequest: (String) -> TokenResponse = ::postTokenRequest,
    private val userRequest: (String) -> String? = ::getUser,
    private val revokeRequest: (String) -> Unit = ::postRevokeRequest,
    private val installer: suspend ((Float?) -> Unit) -> Boolean = { progress ->
        runtimeManager.downloadAndInstall(onProgress = progress)
    },
    private val artistPicture: suspend (String) -> String? = { id -> YtmServices.get(context).api.artist(id).bannerUrl },
    private val currentJamLink: () -> String? = { jamLinkOf(context) },
    private val isOnline: () -> Boolean = { hasValidatedNetwork(context) },
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    /** By artist ID; empty for an artist page that has no picture. */
    private val artistPics = ConcurrentHashMap<String, String>()
    private val artistPicFailures = ConcurrentHashMap<String, Long>()
    private val pendingArtistPics = ConcurrentHashMap.newKeySet<String>()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val sdkDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + sdkDispatcher)

    private enum class StartResult {
        STARTED,
        LOAD_FAILED,
        /** The login has expired and can't be renewed for now: the callback loop keeps trying. */
        NOT_YET,
        STOPPED,
    }

    private enum class InstallResult { OK, RETRY, FAILED }

    @Volatile
    private var callbackJob: Job? = null
    private var downloadJob: Job? = null
    private var downloadRetryJob: Job? = null
    private var refreshJob: Job? = null
    private var retryJob: Job? = null
    /** The callback loop's renewal, apart from it so the callbacks go on. */
    private var renewalJob: Job? = null
    /** One renewal at a time: a refresh token works once. A disconnect never waits for it. */
    private val renewalMutex = Mutex()
    internal val isRenewing: Boolean get() = renewalMutex.isLocked
    /** Done once what was queued on the lane before it has run. */
    internal fun laneMarker(): Job = scope.launch {}
    /** Tokens the vault would not take: used for as long as the app runs. */
    private val unsavedTokens = ConcurrentHashMap<String, String>()
    private var retryDelayMs = INITIAL_RETRY_DELAY_MS
    private var downloadRetryDelayMs = INITIAL_DOWNLOAD_RETRY_MS
    private var reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
    private var nextReconnectAtMs = 0L
    private var failedReconnects = 0
    private var nextForcedRenewalAtMs = 0L
    private var tokenRetryDelayMs = INITIAL_TOKEN_RETRY_MS
    private var nextTokenCheckAtMs = 0L
    private var nextTokenRenewalAttemptAtMs = 0L
    /** Bumped when Discord is turned on or off: work started before that is not to go on. */
    private val sessionGeneration = AtomicLong()
    /**
     * Bumped when the account changes. Turning Discord off leaves it, as Discord replaces the
     * refresh token on each renewal: one in progress has to be saved.
     */
    private val authGeneration = AtomicLong()
    private var lastSentActivity: DiscordCard? = null

    val isConfigured: Boolean get() = applicationId != 0L

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<DiscordRpcState> = _state.asStateFlow()

    init {
        if (isConfigured) {
            scope.launch {
                val auth = authGeneration.get()
                val installed = runtimeManager.isInstalled()
                _state.update { it.copy(runtimeInstalled = installed) }
                // A vault that can't be read now (the Keystore, after a restart) says nothing about being signed in.
                var wait = INITIAL_VAULT_RETRY_MS
                var saved = tokenStore.get(VAULT_ACCESS_TOKEN)
                while (saved == Stored.Unreadable) {
                    delay(wait)
                    wait = (wait * 2L).coerceAtMost(MAX_RETRY_DELAY_MS)
                    // Signed in or out while waiting: that stands.
                    if (authGeneration.get() != auth) return@launch
                    saved = tokenStore.get(VAULT_ACCESS_TOKEN)
                }
                val authenticated = saved is Stored.Found
                val enabled = authenticated && prefs.getBoolean(KEY_ENABLED, false)
                _state.update {
                    if (authGeneration.get() != auth) it else it.copy(authenticated = authenticated, enabled = enabled)
                }
                if (enabled && authGeneration.get() == auth) {
                    ensureComponentAndStart()
                }
            }
        }
    }

    private fun loadState(): DiscordRpcState {
        return DiscordRpcState(
            configured = isConfigured,
            authenticated = false,
            accountName = prefs.getString(KEY_USER_NAME, null)?.takeIf { it.isNotBlank() && it != "null" },
            accountAvatar = prefs.getString(KEY_USER_AVATAR, null)?.takeIf { it.isNotBlank() && it != "null" },
            enabled = false,
            runtimeInstalled = false,
            showWhenPaused = prefs.getBoolean(KEY_SHOW_WHEN_PAUSED, false),
            hideDetails = prefs.getBoolean(KEY_HIDE_DETAILS, false),
            statusText = readEnum(KEY_STATUS_TEXT, DiscordStatusText.LINE_1),
            appName = prefs.getString(KEY_APP_NAME, "") ?: "",
            line1 = readEnum(KEY_LINE_1, DiscordLineField.SONG_TITLE),
            line2 = readEnum(KEY_LINE_2, DiscordLineField.ARTIST),
            line3 = readEnum(KEY_LINE_3, DiscordLineField.NONE),
            badge = readEnum(KEY_BADGE, DiscordBadge.ARTIST_PICTURE),
            showTimestamps = prefs.getBoolean(KEY_SHOW_TIMESTAMPS, true),
            showArtwork = prefs.getBoolean(KEY_SHOW_ARTWORK, true),
            linkLine1 = prefs.getBoolean(KEY_LINK_LINE_1, true),
            linkLine2 = prefs.getBoolean(KEY_LINK_LINE_2, false),
            linkArtwork = prefs.getBoolean(KEY_LINK_ARTWORK, false),
            showButtons = prefs.getBoolean(KEY_SHOW_BUTTONS, true),
            firstButton = readEnum(KEY_FIRST_BUTTON, DiscordButton.SONG),
            secondButton = readEnum(KEY_SECOND_BUTTON, DiscordButton.NONE),
        )
    }

    private inline fun <reified T : Enum<T>> readEnum(key: String, default: T): T {
        val name = prefs.getString(key, null) ?: return default
        return runCatching { enumValueOf<T>(name) }.getOrDefault(default)
    }

    fun setEnabled(enabled: Boolean) {
        if (!isConfigured) return
        if (!enabled) {
            downloadJob?.cancel()
            downloadJob = null
            downloadRetryJob?.cancel()
            downloadRetryJob = null
            prefs.edit().putBoolean(KEY_ENABLED, false).apply()
            _state.update { it.copy(enabled = false, busy = false, downloadProgress = null, error = null) }
            stop()
            return
        }
        if (!_state.value.authenticated) return
        if (downloadJob?.isActive == true) return
        sessionGeneration.incrementAndGet()
        downloadRetryJob?.cancel()
        downloadRetryJob = null
        downloadRetryDelayMs = INITIAL_DOWNLOAD_RETRY_MS
        prefs.edit().putBoolean(KEY_ENABLED, true).apply()
        _state.update { it.copy(enabled = true, error = null) }
        ensureComponentAndStart()
    }

    fun downloadComponent(onInstalled: () -> Unit = {}) {
        if (!isConfigured || downloadJob?.isActive == true) return
        val gen = sessionGeneration.get()
        _state.update { it.copy(busy = true, downloadProgress = null, error = null) }
        downloadJob = scope.launch {
            val ok = if (runtimeManager.isInstalled()) {
                _state.update { it.copy(busy = false, runtimeInstalled = true) }
                true
            } else {
                installComponent() == InstallResult.OK
            }
            if (ok && sessionGeneration.get() == gen) {
                onInstalled()
            }
        }
    }

    private suspend fun CoroutineScope.installComponent(): InstallResult {
        _state.update { it.copy(busy = true, downloadProgress = null, error = null) }
        val result = try {
            val installed = installer { p -> _state.update { it.copy(downloadProgress = p) } }
            if (installed) InstallResult.OK else InstallResult.FAILED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The Discord component could not be installed", e)
            if (e is DiscordDownloadException && e.retry) InstallResult.RETRY else InstallResult.FAILED
        }
        // Turned off meanwhile: that has reset the state already.
        ensureActive()
        _state.update {
            it.copy(
                busy = false,
                downloadProgress = null,
                runtimeInstalled = runtimeManager.isInstalled(),
                error = if (result == InstallResult.OK) null else app.getString(R.string.discord_error_download_failed),
            )
        }
        return result
    }

    private fun ensureComponentAndStart() {
        if (downloadJob?.isActive == true) return
        val gen = sessionGeneration.get()
        downloadJob = scope.launch {
            if (!runtimeManager.isInstalled()) {
                val result = installComponent()
                if (sessionGeneration.get() != gen) return@launch
                when (result) {
                    InstallResult.OK -> downloadRetryDelayMs = INITIAL_DOWNLOAD_RETRY_MS
                    InstallResult.RETRY -> {
                        if (_state.value.enabled) scheduleComponentRetry(gen)
                        return@launch
                    }
                    InstallResult.FAILED -> {
                        prefs.edit { putBoolean(KEY_ENABLED, false) }
                        _state.update { it.copy(enabled = false) }
                        return@launch
                    }
                }
            }
            when (startIfReady()) {
                StartResult.STARTED -> {
                    refreshPresenceInternal()
                    delay(1500L)
                    refreshPresenceInternal()
                }
                StartResult.LOAD_FAILED -> if (sessionGeneration.get() == gen) {
                    prefs.edit { putBoolean(KEY_ENABLED, false) }
                    _state.update {
                        it.copy(
                            enabled = false,
                            runtimeInstalled = runtimeManager.isInstalled(),
                            error = app.getString(R.string.discord_error_load_failed),
                        )
                    }
                    stop()
                }
                StartResult.NOT_YET, StartResult.STOPPED -> {}
            }
        }
    }

    private fun scheduleComponentRetry(gen: Long) {
        if (downloadRetryJob?.isActive == true) return
        val delayMs = downloadRetryDelayMs
        downloadRetryDelayMs = (downloadRetryDelayMs * 2L).coerceAtMost(MAX_RETRY_DELAY_MS)
        downloadRetryJob = scope.launch {
            delay(delayMs)
            downloadRetryJob = null
            if (sessionGeneration.get() == gen && _state.value.enabled) {
                ensureComponentAndStart()
            }
        }
    }

    fun setShowWhenPaused(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_WHEN_PAUSED, show).apply()
        _state.update { it.copy(showWhenPaused = show) }
        refreshPresence()
    }

    fun setHideDetails(hide: Boolean) {
        prefs.edit().putBoolean(KEY_HIDE_DETAILS, hide).apply()
        _state.update { it.copy(hideDetails = hide) }
        refreshPresence()
    }

    fun setAppName(name: String) {
        prefs.edit().putString(KEY_APP_NAME, name).apply()
        _state.update { it.copy(appName = name) }
        refreshPresence()
    }

    fun setStatusText(value: DiscordStatusText) {
        prefs.edit().putString(KEY_STATUS_TEXT, value.name).apply()
        _state.update { it.copy(statusText = value) }
        refreshPresence()
    }

    fun setLine1(value: DiscordLineField) {
        prefs.edit().putString(KEY_LINE_1, value.name).apply()
        _state.update { it.copy(line1 = value) }
        refreshPresence()
    }

    fun setLine2(value: DiscordLineField) {
        prefs.edit().putString(KEY_LINE_2, value.name).apply()
        _state.update { it.copy(line2 = value) }
        refreshPresence()
    }

    fun setLine3(value: DiscordLineField) {
        prefs.edit().putString(KEY_LINE_3, value.name).apply()
        _state.update { it.copy(line3 = value) }
        refreshPresence()
    }

    fun setBadge(value: DiscordBadge) {
        prefs.edit().putString(KEY_BADGE, value.name).apply()
        _state.update { it.copy(badge = value) }
        refreshPresence()
    }

    fun setFirstButton(value: DiscordButton) {
        prefs.edit().putString(KEY_FIRST_BUTTON, value.name).apply()
        _state.update { it.copy(firstButton = value) }
        refreshPresence()
    }

    fun setSecondButton(value: DiscordButton) {
        prefs.edit().putString(KEY_SECOND_BUTTON, value.name).apply()
        _state.update { it.copy(secondButton = value) }
        refreshPresence()
    }

    fun setShowTimestamps(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_TIMESTAMPS, show).apply()
        _state.update { it.copy(showTimestamps = show) }
        refreshPresence()
    }

    fun setShowArtwork(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_ARTWORK, show).apply()
        _state.update { it.copy(showArtwork = show) }
        refreshPresence()
    }

    fun setLinkLine1(link: Boolean) {
        prefs.edit().putBoolean(KEY_LINK_LINE_1, link).apply()
        _state.update { it.copy(linkLine1 = link) }
        refreshPresence()
    }

    fun setLinkLine2(link: Boolean) {
        prefs.edit().putBoolean(KEY_LINK_LINE_2, link).apply()
        _state.update { it.copy(linkLine2 = link) }
        refreshPresence()
    }

    fun setLinkArtwork(link: Boolean) {
        prefs.edit().putBoolean(KEY_LINK_ARTWORK, link).apply()
        _state.update { it.copy(linkArtwork = link) }
        refreshPresence()
    }

    fun setShowButtons(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_BUTTONS, show).apply()
        _state.update { it.copy(showButtons = show) }
        refreshPresence()
    }

    fun resetPreferences() {
        val prev = _state.value
        val savedName = prefs.getString(KEY_USER_NAME, null)
        val savedAvatar = prefs.getString(KEY_USER_AVATAR, null)
        prefs.edit().clear().apply {
            putBoolean(KEY_ENABLED, prev.enabled)
            if (savedName != null) putString(KEY_USER_NAME, savedName)
            if (savedAvatar != null) putString(KEY_USER_AVATAR, savedAvatar)
        }.apply()
        _state.update { cur ->
            loadState().copy(
                authenticated = cur.authenticated,
                enabled = cur.enabled,
                runtimeInstalled = cur.runtimeInstalled,
                busy = cur.busy,
                downloadProgress = cur.downloadProgress,
                signingIn = cur.signingIn,
                error = cur.error,
                playback = cur.playback,
                jamLink = cur.jamLink,
                artistPicUrl = cur.artistPicUrl,
            )
        }
        refreshPresence()
    }

    fun clearPresence() {
        _state.update { it.copy(playback = null, jamLink = null, artistPicUrl = null) }
        scope.launch { clearAndStopCallbacks() }
    }

    fun updateFromPlayingNow(now: PlayingNow?) {
        if (now == null || now.stopped || now.error) {
            clearPresence()
            return
        }
        updatePresence(
            title = now.title,
            artist = now.artist,
            album = now.album.ifBlank { null },
            artworkUrl = now.cover,
            mediaId = now.id,
            positionMs = now.positionMs,
            durationMs = now.durationMs,
            // A call or another app holding the sound: set to play, but silent.
            isPlaying = now.playing && !now.suppressed,
            moving = now.moving,
            speed = now.speed,
            atElapsedMs = now.at,
            artistId = now.artistId,
            albumId = now.albumId,
            uploaded = now.uploaded,
            stopped = now.stopped,
            error = now.error,
        )
    }

    fun updatePresence(
        title: String?,
        artist: String?,
        album: String?,
        artworkUrl: String?,
        mediaId: String?,
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        moving: Boolean = isPlaying,
        speed: Float = 1f,
        atElapsedMs: Long = SystemClock.elapsedRealtime(),
        artistId: String? = null,
        albumId: String? = null,
        uploaded: Boolean = false,
        stopped: Boolean = false,
        error: Boolean = false,
    ) {
        if (stopped || error) {
            clearPresence()
            return
        }
        val playback = DiscordPlayback(
            title = title,
            artist = artist,
            album = album,
            artworkUrl = artworkUrl,
            mediaId = mediaId,
            positionMs = positionMs,
            durationMs = durationMs,
            isPlaying = isPlaying,
            moving = moving,
            speed = speed,
            atElapsedMs = atElapsedMs,
            artistId = artistId,
            albumId = albumId,
            uploaded = uploaded,
            stopped = stopped,
            error = error,
        )
        val jamLink = currentJamLink()
        _state.update { it.copy(playback = playback, jamLink = jamLink, artistPicUrl = knownArtistPic(playback)) }
        refreshPresence()
    }

    private fun refreshPresence() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(300L)
            refreshPresenceInternal()
        }
    }

    private fun saveSecret(key: String, value: String): Boolean =
        tokenStore.set(key, value.toByteArray(Charsets.UTF_8))

    private fun readSecret(key: String): String? =
        unsavedTokens[key] ?: when (val s = tokenStore.get(key)) {
            is Stored.Found -> s.value.toString(Charsets.UTF_8)
            else -> null
        }

    /**
     * Saves what Discord sent. It has used up the old refresh token, so the new one goes first;
     * tokens the vault won't take, twice over, are kept in memory and saved with the next renewal.
     */
    private fun saveTokens(access: String, refresh: String?, expiresAtMs: Long) {
        val tokens = LinkedHashMap<String, String>()
        (refresh ?: unsavedTokens[VAULT_REFRESH_TOKEN])?.let { tokens[VAULT_REFRESH_TOKEN] = it }
        tokens[VAULT_ACCESS_TOKEN] = access
        tokens[VAULT_EXPIRES_AT] = expiresAtMs.toString()
        fun write() = tokens.all { (key, value) -> saveSecret(key, value) }
        if (write() || write()) {
            unsavedTokens.clear()
        } else {
            Log.w(TAG, "The tokens could not be saved")
            unsavedTokens.putAll(tokens)
        }
    }

    /** Like every write of the tokens, on [scope] only: a late one can't then undo a newer sign-in. */
    private fun clearTokens() {
        unsavedTokens.clear()
        tokenStore.delete(VAULT_ACCESS_TOKEN)
        tokenStore.delete(VAULT_REFRESH_TOKEN)
        tokenStore.delete(VAULT_EXPIRES_AT)
        tokenStore.delete(VAULT_PKCE_VERIFIER)
        tokenStore.delete(VAULT_PKCE_STATE)
        prefs.edit()
            .remove(KEY_USER_NAME)
            .remove(KEY_USER_AVATAR)
            .apply()
    }

    fun startOAuth() {
        if (!isConfigured) return
        _state.update { it.copy(error = null) }
        scope.launch {
            val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            val verifier = android.util.Base64.encodeToString(
                bytes,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
            )
            val stateBytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            val oauthState = android.util.Base64.encodeToString(
                stateBytes,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
            )
            saveSecret(VAULT_PKCE_VERIFIER, verifier)
            saveSecret(VAULT_PKCE_STATE, oauthState)
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(verifier.toByteArray(Charsets.US_ASCII))
            val challenge = android.util.Base64.encodeToString(
                digest,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
            )
            val redirect = android.net.Uri.encode("discord-$applicationId://authorize/callback")
            val url = "https://discord.com/oauth2/authorize" +
                "?client_id=$applicationId" +
                "&response_type=code" +
                "&redirect_uri=$redirect" +
                "&scope=sdk.social_layer_presence" +
                "&code_challenge=$challenge" +
                "&code_challenge_method=S256" +
                "&state=$oauthState"
            val opened = withContext(Dispatchers.Main) { openInBrowser(app, url) }
            if (!opened) {
                _state.update { it.copy(error = app.getString(R.string.discord_error_no_browser)) }
            }
        }
    }

    private enum class TokenExchangeResult {
        OK,
        UNAUTHORIZED,
        /** Discord answered, but not with a token: a server error or too many requests. */
        NETWORK_ERROR,
        /** No answer at all. */
        OFFLINE,
    }

    fun handleOAuthCallback(uri: android.net.Uri) {
        val code = uri.getQueryParameter("code")
        val oauthError = uri.getQueryParameter("error")
        if (code == null && oauthError == null) return
        val returnedState = uri.getQueryParameter("state") ?: return
        scope.launch {
            // Nothing from here to the exchange suspends: what is read here can't change in between.
            val expectedState = readSecret(VAULT_PKCE_STATE)
            val verifier = readSecret(VAULT_PKCE_VERIFIER)
            if (code == null) {
                if (returnedState != expectedState) return@launch
                tokenStore.delete(VAULT_PKCE_VERIFIER)
                tokenStore.delete(VAULT_PKCE_STATE)
                val message = if (oauthError == "access_denied") {
                    R.string.discord_error_cancelled
                } else {
                    R.string.discord_error_sign_in_failed
                }
                _state.update { it.copy(error = app.getString(message)) }
                return@launch
            }
            // The same callback delivered again.
            if (expectedState == null && (_state.value.authenticated || _state.value.signingIn)) return@launch
            if (expectedState == null || verifier == null || returnedState != expectedState) {
                _state.update { it.copy(error = app.getString(R.string.discord_error_state_mismatch)) }
                return@launch
            }
            // The code works once: taken before the exchange, so a second delivery can't start another.
            tokenStore.delete(VAULT_PKCE_VERIFIER)
            tokenStore.delete(VAULT_PKCE_STATE)
            val auth = authGeneration.get()
            _state.update { it.copy(signingIn = true, error = null) }
            val result = exchangeToken(
                "client_id=$applicationId" +
                    "&grant_type=authorization_code" +
                    "&code=${java.net.URLEncoder.encode(code, "UTF-8")}" +
                    "&redirect_uri=${java.net.URLEncoder.encode("discord-$applicationId://authorize/callback", "UTF-8")}" +
                    "&code_verifier=${java.net.URLEncoder.encode(verifier, "UTF-8")}",
                auth,
            )
            if (authGeneration.get() != auth) return@launch
            if (result != TokenExchangeResult.OK) {
                _state.update { it.copy(signingIn = false, error = app.getString(R.string.discord_error_sign_in_failed)) }
                return@launch
            }
            // Fails when a disconnect has come in since the check above.
            val signedIn = auth + 1
            if (!authGeneration.compareAndSet(auth, signedIn)) return@launch
            sessionGeneration.incrementAndGet()
            failedReconnects = 0
            nextForcedRenewalAtMs = 0L
            tokenRetryDelayMs = INITIAL_TOKEN_RETRY_MS
            nextTokenRenewalAttemptAtMs = 0L
            prefs.edit().putBoolean(KEY_ENABLED, true).apply()
            _state.update {
                // Disconnect may have come in between.
                if (authGeneration.get() != signedIn) {
                    it
                } else {
                    it.copy(
                        authenticated = true,
                        accountName = savedUserName(),
                        accountAvatar = savedUserAvatar(),
                        enabled = true,
                        signingIn = false,
                        error = null,
                    )
                }
            }
            ensureComponentAndStart()
        }
    }

    private fun savedUserName(): String? =
        prefs.getString(KEY_USER_NAME, null)?.takeIf { it.isNotBlank() && it != "null" }

    private fun savedUserAvatar(): String? =
        prefs.getString(KEY_USER_AVATAR, null)?.takeIf { it.isNotBlank() && it != "null" }

    /** Saves nothing when the account has changed by the time Discord answers. */
    private suspend fun exchangeToken(formBody: String, auth: Long): TokenExchangeResult {
        val response = try {
            withContext(Dispatchers.IO) { tokenRequest(formBody) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Token exchange failed: ${e.javaClass.simpleName}")
            return TokenExchangeResult.OFFLINE
        }
        // Checked and saved with nothing suspending in between, so a late answer undoes no disconnect.
        if (authGeneration.get() != auth) return TokenExchangeResult.NETWORK_ERROR
        if (response.code == 400 || response.code == 401) {
            Log.w(TAG, "Token exchange refused HTTP ${response.code}")
            return TokenExchangeResult.UNAUTHORIZED
        }
        if (response.code !in 200..299) {
            Log.w(TAG, "Token exchange HTTP ${response.code}")
            return TokenExchangeResult.NETWORK_ERROR
        }
        return try {
            val json = org.json.JSONObject(response.body)
            val accessToken = json.optString("access_token").takeIf { it.isNotBlank() && it != "null" }
                ?: return TokenExchangeResult.UNAUTHORIZED
            val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() && it != "null" }
            val expiresInSec = json.optLong("expires_in", 7L * 24L * 3600L)
            saveTokens(accessToken, refreshToken, System.currentTimeMillis() + expiresInSec * 1000L)
            fetchDiscordUser(accessToken, auth)
            TokenExchangeResult.OK
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // The class alone: a parse error's message quotes the answer, tokens and all.
            Log.w(TAG, "Token answer could not be read: ${e.javaClass.simpleName}")
            TokenExchangeResult.NETWORK_ERROR
        }
    }

    private suspend fun fetchDiscordUser(accessToken: String, auth: Long) {
        try {
            val body = withContext(Dispatchers.IO) { userRequest(accessToken) } ?: return
            if (authGeneration.get() != auth) return
            val json = org.json.JSONObject(body)
            fun optText(key: String): String? =
                if (json.isNull(key)) null else json.optString(key).takeIf { it.isNotBlank() && it != "null" }
            val id = optText("id")
            val avatarHash = optText("avatar")
            val avatarUrl = if (id != null && avatarHash != null) {
                "https://cdn.discordapp.com/avatars/$id/$avatarHash.png"
            } else {
                null
            }
            val name = optText("global_name") ?: optText("username")
            prefs.edit {
                if (name != null) putString(KEY_USER_NAME, name) else remove(KEY_USER_NAME)
                if (avatarUrl != null) putString(KEY_USER_AVATAR, avatarUrl) else remove(KEY_USER_AVATAR)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
    }

    /**
     * Renews the token when it is close to its end, or with [force] regardless. Says whether there
     * is a token to use. A refusal ends the session.
     */
    private suspend fun renewTokenIfNeeded(force: Boolean = false): Boolean {
        val auth = authGeneration.get()
        val asked = readSecret(VAULT_ACCESS_TOKEN) ?: return false
        val nowElapsed = SystemClock.elapsedRealtime()
        // Without the lock: a fresh token waits for no one.
        if (!force && tokenExpiresAt() - System.currentTimeMillis() > TOKEN_RENEW_WINDOW_MS) {
            tokenRetryDelayMs = INITIAL_TOKEN_RETRY_MS
            nextTokenRenewalAttemptAtMs = 0L
            nextTokenCheckAtMs = nowElapsed + TOKEN_CHECK_INTERVAL_MS
            return true
        }
        // Not the caller's child: cancelling that must not lose the refresh token Discord sends back.
        return scope.async {
            renewalMutex.withLock { renewLocked(auth, asked, force) }
        }.await()
    }

    private fun tokenExpiresAt(): Long = readSecret(VAULT_EXPIRES_AT)?.toLongOrNull() ?: 0L

    private suspend fun renewLocked(auth: Long, asked: String, force: Boolean): Boolean {
        if (authGeneration.get() != auth) return false
        val access = readSecret(VAULT_ACCESS_TOKEN) ?: return false
        val expiresAt = tokenExpiresAt()
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        // Renewed by whoever had the lock before.
        if (access != asked) return expiresAt > nowMs
        val refresh = readSecret(VAULT_REFRESH_TOKEN) ?: return expiresAt > nowMs
        if (!force && nowElapsed < nextTokenRenewalAttemptAtMs) {
            return expiresAt > nowMs
        }
        val result = exchangeToken(
            "client_id=$applicationId" +
                "&grant_type=refresh_token" +
                "&refresh_token=${java.net.URLEncoder.encode(refresh, "UTF-8")}",
            auth,
        )
        if (authGeneration.get() != auth) return false
        // Without a connection nothing was tried, so that does not count.
        if (force && result != TokenExchangeResult.OFFLINE) {
            nextForcedRenewalAtMs = nowElapsed + FORCED_RENEWAL_INTERVAL_MS
        }
        return when (result) {
            TokenExchangeResult.OK -> {
                tokenRetryDelayMs = INITIAL_TOKEN_RETRY_MS
                nextTokenRenewalAttemptAtMs = 0L
                nextTokenCheckAtMs = SystemClock.elapsedRealtime() + TOKEN_CHECK_INTERVAL_MS
                true
            }
            TokenExchangeResult.UNAUTHORIZED -> {
                endSession(auth)
                false
            }
            TokenExchangeResult.NETWORK_ERROR, TokenExchangeResult.OFFLINE -> {
                // Offline or transient error: keep tokens and retry with backoff.
                val usable = expiresAt > nowMs
                if (usable) {
                    val backoff = tokenRetryDelayMs
                    tokenRetryDelayMs = (tokenRetryDelayMs * 2L).coerceAtMost(TOKEN_CHECK_INTERVAL_MS)
                    val retryAt = SystemClock.elapsedRealtime() + backoff
                    nextTokenRenewalAttemptAtMs = retryAt
                    nextTokenCheckAtMs = retryAt
                } else {
                    // Expired: the client can't connect, and the reconnect delay paces the tries.
                    nextTokenRenewalAttemptAtMs = 0L
                    nextTokenCheckAtMs = SystemClock.elapsedRealtime() + TOKEN_CHECK_INTERVAL_MS
                }
                usable
            }
        }
    }

    /** Discord no longer takes the login: forgets it and stops. */
    private fun endSession(auth: Long) {
        if (authGeneration.get() != auth) return
        clearTokens()
        prefs.edit { putBoolean(KEY_ENABLED, false) }
        _state.update {
            if (authGeneration.get() != auth) {
                it
            } else {
                it.copy(
                    authenticated = false,
                    accountName = null,
                    accountAvatar = null,
                    enabled = false,
                    error = app.getString(R.string.discord_error_session_expired),
                )
            }
        }
        // May cancel the coroutine this runs in: the clearing is launched apart from it.
        stop()
    }

    fun disconnect() {
        authGeneration.incrementAndGet()
        val gen = sessionGeneration.incrementAndGet()
        downloadJob?.cancel()
        downloadJob = null
        downloadRetryJob?.cancel()
        downloadRetryJob = null
        refreshJob?.cancel()
        refreshJob = null
        retryJob?.cancel()
        retryJob = null
        callbackJob?.cancel()
        callbackJob = null
        lastSentActivity = null
        prefs.edit()
            .putBoolean(KEY_ENABLED, false)
            .remove(KEY_USER_NAME)
            .remove(KEY_USER_AVATAR)
            .apply()
        _state.update {
            it.copy(
                authenticated = false,
                accountName = null,
                accountAvatar = null,
                enabled = false,
                busy = false,
                downloadProgress = null,
                signingIn = false,
                error = null,
            )
        }
        scope.launch {
            val access = readSecret(VAULT_ACCESS_TOKEN)
            clearTokens()
            if (sessionGeneration.get() == gen) {
                callbackJob?.cancel()
                callbackJob = null
                sdk.clearActivity()
                repeat(3) {
                    if (sessionGeneration.get() != gen) return@repeat
                    sdk.runCallbacks()
                    delay(100L)
                }
                if (sessionGeneration.get() == gen) {
                    sdk.dispose()
                }
            }
            if (access != null) {
                // Off this dispatcher, so a slow network holds up no callbacks.
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        revokeRequest("client_id=$applicationId&token=${java.net.URLEncoder.encode(access, "UTF-8")}")
                    } catch (e: Throwable) {
                        Log.w(TAG, "The token could not be revoked: ${e.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    private suspend fun clearAndStopCallbacks() {
        lastSentActivity = null
        sdk.clearActivity()
        repeat(3) {
            sdk.runCallbacks()
            delay(100L)
        }
        if (readSecret(VAULT_ACCESS_TOKEN) == null) {
            callbackJob?.cancel()
            callbackJob = null
        }
    }

    private suspend fun refreshPresenceInternal() {
        val playback = _state.value.playback ?: run {
            clearAndStopCallbacks()
            return
        }
        val jamLink = currentJamLink()
        _state.update { it.copy(jamLink = jamLink) }
        val current = _state.value
        if (!isConfigured || !current.enabled || !current.runtimeInstalled) return
        val wantsPicture = current.badge == DiscordBadge.ARTIST_PICTURE && !current.hideDetails && playback.isPlaying
        val card = discordCard(
            playback = playback,
            prefs = current,
            jamLink = jamLink,
            artistPicUrl = if (wantsPicture) resolveArtistPic(playback) else null,
            texts = DiscordCardTexts(app.getString(R.string.discord_paused)) { app.getString(it.previewLabelRes) },
            nowMs = System.currentTimeMillis(),
            elapsedNow = SystemClock.elapsedRealtime(),
        )
        if (card == null) {
            clearAndStopCallbacks()
            return
        }
        if (callbackJob?.isActive != true) {
            startCallbackLoop()
        }
        if (!sdk.isReady()) {
            lastSentActivity = null
            scheduleRetry()
            return
        }
        retryJob?.cancel()
        retryJob = null
        if (lastSentActivity?.same(card) == true) return
        lastSentActivity = card
        val first = card.buttons.getOrNull(0)
        val second = card.buttons.getOrNull(1)
        sdk.setActivity(
            title = card.line1.orEmpty(),
            artist = card.line2,
            album = card.line3,
            appName = card.name,
            largeImageUrl = card.largeImageUrl,
            smallImageUrl = card.smallImageUrl,
            smallText = card.smallText,
            detailsUrl = card.line1Url,
            stateUrl = card.line2Url,
            largeUrl = card.largeUrl,
            buttonLabel = first?.label,
            buttonUrl = first?.url,
            button2Label = second?.label,
            button2Url = second?.url,
            startTimestampMs = card.startMs,
            endTimestampMs = card.endMs,
            statusDisplayType = card.statusDisplayType,
            isPlaying = card.isPlaying,
        )
        sdk.runCallbacks()
    }

    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        val delayMs = retryDelayMs
        retryDelayMs = (retryDelayMs * 2L).coerceAtMost(MAX_RETRY_DELAY_MS)
        retryJob = scope.launch {
            delay(delayMs)
            retryJob = null
            if (_state.value.enabled && _state.value.playback != null) {
                refreshPresenceInternal()
            }
        }
    }

    private fun startCallbackLoop() {
        if (callbackJob?.isActive == true) return
        callbackJob = scope.launch {
            var wasReady = false
            nextTokenCheckAtMs = SystemClock.elapsedRealtime() + TOKEN_CHECK_INTERVAL_MS
            nextReconnectAtMs = SystemClock.elapsedRealtime() + INITIAL_RECONNECT_DELAY_MS
            reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
            while (isActive) {
                sdk.runCallbacks()
                when (sdk.consumePresenceResult()) {
                    1 -> {
                        retryDelayMs = INITIAL_RETRY_DELAY_MS
                        retryJob?.cancel()
                        retryJob = null
                    }
                    -1 -> {
                        lastSentActivity = null
                        scheduleRetry()
                    }
                }
                val nowElapsed = SystemClock.elapsedRealtime()
                if (nowElapsed >= nextTokenCheckAtMs) {
                    nextTokenCheckAtMs = nowElapsed + TOKEN_CHECK_INTERVAL_MS
                    if (_state.value.authenticated) renewForClient(force = false, reconnect = false)
                }
                val ready = sdk.isReady()
                if (ready) {
                    failedReconnects = 0
                    reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
                    nextReconnectAtMs = nowElapsed + INITIAL_RECONNECT_DELAY_MS
                    if (!wasReady && _state.value.playback != null) {
                        lastSentActivity = null
                        retryDelayMs = INITIAL_RETRY_DELAY_MS
                        refreshPresenceInternal()
                    }
                } else if (_state.value.authenticated && nowElapsed >= nextReconnectAtMs && renewalJob?.isActive != true) {
                    val delayMs = reconnectDelayMs
                    reconnectDelayMs = (reconnectDelayMs * 2L).coerceAtMost(MAX_RETRY_DELAY_MS)
                    nextReconnectAtMs = nowElapsed + delayMs
                    // Access removed on Discord's side leaves a token that looks good for days.
                    // Without a working network a failed reconnect says nothing about the login.
                    val force = failedReconnects >= FAILED_RECONNECTS_BEFORE_RENEWAL && nowElapsed >= nextForcedRenewalAtMs && isOnline()
                    if (force) failedReconnects = 0
                    renewForClient(force, reconnect = true)
                }
                wasReady = ready
                delay(CALLBACK_INTERVAL_MS)
            }
        }
    }

    /**
     * Renews when due and hands the token to the client: always to [reconnect], else only a new one.
     */
    private fun renewForClient(force: Boolean, reconnect: Boolean) {
        if (renewalJob?.isActive == true) return
        val gen = sessionGeneration.get()
        val auth = authGeneration.get()
        renewalJob = scope.launch {
            val before = readSecret(VAULT_ACCESS_TOKEN)
            if (!renewTokenIfNeeded(force)) return@launch
            if (sessionGeneration.get() != gen || authGeneration.get() != auth || !_state.value.enabled) return@launch
            val token = readSecret(VAULT_ACCESS_TOKEN) ?: return@launch
            if (reconnect || token != before) {
                sdk.updateToken(token)
                if (reconnect && isOnline()) failedReconnects++
            }
        }
    }

    private suspend fun startIfReady(): StartResult {
        val gen = sessionGeneration.get()
        val auth = authGeneration.get()
        val current = _state.value
        if (!isConfigured || !current.enabled || !current.authenticated) return StartResult.STOPPED
        if (!sdk.load(app) || !sdk.initialize(applicationId)) return StartResult.LOAD_FAILED
        _state.update { it.copy(runtimeInstalled = true) }
        val usable = renewTokenIfNeeded()
        // Turned off or signed out while loading or renewing.
        if (sessionGeneration.get() != gen || authGeneration.get() != auth || !_state.value.enabled) return StartResult.STOPPED
        if (usable) {
            readSecret(VAULT_ACCESS_TOKEN)?.let { token ->
                sdk.updateToken(token)
                if (savedUserAvatar() == null) {
                    scope.launch {
                        fetchDiscordUser(token, auth)
                        if (authGeneration.get() == auth) {
                            _state.update { it.copy(accountName = savedUserName(), accountAvatar = savedUserAvatar()) }
                        }
                    }
                }
            }
        }
        startCallbackLoop()
        return if (usable) StartResult.STARTED else StartResult.NOT_YET
    }

    private fun stop() {
        val gen = sessionGeneration.incrementAndGet()
        lastSentActivity = null
        refreshJob?.cancel()
        refreshJob = null
        retryJob?.cancel()
        retryJob = null
        callbackJob?.cancel()
        callbackJob = null
        scope.launch {
            if (sessionGeneration.get() != gen) return@launch
            // Again from here: a start that was under way may have begun one since.
            callbackJob?.cancel()
            callbackJob = null
            sdk.clearActivity()
            repeat(4) {
                if (sessionGeneration.get() != gen) return@launch
                sdk.runCallbacks()
                delay(100L)
            }
            if (sessionGeneration.get() != gen) return@launch
            sdk.dispose()
        }
    }

    private fun knownArtistPic(playback: DiscordPlayback): String? =
        playback.artistId?.let { artistPics[it] }?.ifEmpty { null }

    /** The artist's picture when it is known; looks it up otherwise and refreshes once it is there. */
    private fun resolveArtistPic(playback: DiscordPlayback): String? {
        val id = playback.artistId?.takeIf { it.isNotBlank() } ?: return null
        if (artistPics.containsKey(id)) return knownArtistPic(playback)
        val failedAt = artistPicFailures[id]
        if (failedAt != null && SystemClock.elapsedRealtime() - failedAt < ARTIST_PIC_RETRY_MS) return null
        if (pendingArtistPics.add(id)) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val url = artistPicture(id).orEmpty()
                    artistPics[id] = url
                    artistPicFailures.remove(id)
                    if (url.isNotEmpty()) {
                        // The song may have changed: the state only ever holds its own artist's.
                        _state.update { if (it.playback?.artistId == id) it.copy(artistPicUrl = url) else it }
                        scope.launch {
                            if (_state.value.playback?.artistId == id) refreshPresenceInternal()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "The artist's picture could not be looked up", e)
                    artistPicFailures[id] = SystemClock.elapsedRealtime()
                } finally {
                    pendingArtistPics.remove(id)
                }
            }
        }
        return null
    }

    companion object {
        @Volatile
        private var instance: DiscordRpcService? = null

        fun get(context: Context): DiscordRpcService =
            instance ?: synchronized(this) {
                instance ?: DiscordRpcService(context).also { instance = it }
            }

        private const val TAG = "DiscordRpcService"
        private const val PREFS_NAME = "discord_rpc"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_SHOW_WHEN_PAUSED = "show_when_paused"
        private const val KEY_HIDE_DETAILS = "hide_details"
        private const val KEY_STATUS_TEXT = "status_text"
        private const val KEY_APP_NAME = "app_name"
        private const val KEY_LINE_1 = "line_1"
        private const val KEY_LINE_2 = "line_2"
        private const val KEY_LINE_3 = "line_3"
        private const val KEY_BADGE = "badge"
        private const val KEY_SHOW_TIMESTAMPS = "show_timestamps"
        private const val KEY_SHOW_ARTWORK = "show_artwork"
        private const val KEY_LINK_LINE_1 = "link_line_1"
        private const val KEY_LINK_LINE_2 = "link_line_2"
        private const val KEY_LINK_ARTWORK = "link_artwork"
        private const val KEY_SHOW_BUTTONS = "show_buttons"
        private const val KEY_FIRST_BUTTON = "first_button"
        private const val KEY_SECOND_BUTTON = "second_button"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_USER_AVATAR = "user_avatar"
        private const val VAULT_ACCESS_TOKEN = "discord_access_token"
        private const val VAULT_REFRESH_TOKEN = "discord_refresh_token"
        private const val VAULT_EXPIRES_AT = "discord_token_expires_at"
        private const val VAULT_PKCE_VERIFIER = "discord_pkce_verifier"
        private const val VAULT_PKCE_STATE = "discord_pkce_state"
        private const val TOKEN_RENEW_WINDOW_MS = 24L * 60L * 60L * 1000L
        private const val INITIAL_TOKEN_RETRY_MS = 30_000L
        private const val TOKEN_CHECK_INTERVAL_MS = 15L * 60L * 1000L
        private const val CALLBACK_INTERVAL_MS = 250L
        private const val INITIAL_RETRY_DELAY_MS = 1_000L
        private const val INITIAL_DOWNLOAD_RETRY_MS = 5_000L
        private const val INITIAL_RECONNECT_DELAY_MS = 5_000L
        private const val INITIAL_VAULT_RETRY_MS = 250L
        private const val MAX_RETRY_DELAY_MS = 60_000L
        private const val FAILED_RECONNECTS_BEFORE_RENEWAL = 3
        private const val FORCED_RENEWAL_INTERVAL_MS = 60L * 60L * 1000L
        private const val ARTIST_PIC_RETRY_MS = 60_000L
    }
}

/** Whether the network in use has been seen to reach the internet. An answer that can't be had counts as yes. */
private fun hasValidatedNetwork(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
    return try {
        val network = cm.activeNetwork ?: return false
        cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ?: true
    } catch (_: RuntimeException) {
        true
    }
}

private fun jamLinkOf(context: Context): String? {
    val jam = YtmServices.get(context).jam.state.value
    val code = jam.code
    return if (jam.active && !code.isNullOrBlank()) JamCodes.shareLink(code) else null
}

private fun discordConnection(url: String, timeoutMs: Int): HttpURLConnection =
    (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
    }

private fun HttpURLConnection.postForm(body: String) {
    requestMethod = "POST"
    doOutput = true
    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
}

private fun postTokenRequest(formBody: String): TokenResponse {
    val conn = discordConnection("https://discord.com/api/oauth2/token", 15_000)
    return try {
        conn.postForm(formBody)
        val code = conn.responseCode
        TokenResponse(code, if (code in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else "")
    } finally {
        conn.disconnect()
    }
}

private fun getUser(accessToken: String): String? {
    val conn = discordConnection("https://discord.com/api/users/@me", 15_000)
    return try {
        conn.setRequestProperty("Authorization", "Bearer $accessToken")
        if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
    } finally {
        conn.disconnect()
    }
}

private fun postRevokeRequest(formBody: String) {
    val conn = discordConnection("https://discord.com/api/oauth2/token/revoke", 10_000)
    try {
        conn.postForm(formBody)
        conn.responseCode
    } finally {
        conn.disconnect()
    }
}
