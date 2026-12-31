package io.github.grapedjuice.ytmrs.discord

import io.github.grapedjuice.ytmrs.innertube.coverFallbacks

/** What the player was doing at [atElapsedMs] (the phone's time since it started). */
data class DiscordPlayback(
    val title: String?,
    val artist: String?,
    val album: String?,
    val artworkUrl: String?,
    val mediaId: String?,
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val moving: Boolean,
    val speed: Float,
    val atElapsedMs: Long,
    val artistId: String? = null,
    val albumId: String? = null,
    val uploaded: Boolean = false,
    val stopped: Boolean = false,
    val error: Boolean = false,
)

data class DiscordCardButton(val label: String, val url: String)

/** The card exactly as it is sent to Discord. */
data class DiscordCard(
    val name: String,
    /** Discord's details line. */
    val line1: String?,
    /** Discord's state line. */
    val line2: String?,
    /** The large image's hover text. */
    val line3: String?,
    val largeImageUrl: String?,
    val smallImageUrl: String?,
    val smallText: String?,
    val line1Url: String?,
    val line2Url: String?,
    val largeUrl: String?,
    val buttons: List<DiscordCardButton>,
    val startMs: Long?,
    val endMs: Long?,
    /** 0: the app name, 1: the state line, 2: the details line. */
    val statusDisplayType: Int,
    val isPlaying: Boolean,
) {
    /** What the member list shows after "Listening to". */
    val memberText: String
        get() = when (statusDisplayType) {
            1 -> line2
            2 -> line1
            else -> null
        } ?: name

    /** Whether sending [other] would change nothing: times within 2 s count as equal. */
    fun same(other: DiscordCard): Boolean {
        fun near(a: Long?, b: Long?): Boolean = when {
            a == null && b == null -> true
            a != null && b != null -> kotlin.math.abs(a - b) < 2000L
            else -> false
        }
        return near(startMs, other.startMs) &&
            near(endMs, other.endMs) &&
            copy(startMs = null, endMs = null) == other.copy(startMs = null, endMs = null)
    }
}

/** The app's words that go on the card. */
class DiscordCardTexts(val paused: String, val button: (DiscordButton) -> String)

/** The card for [playback] under the settings in [prefs], or null when none is to be shown. */
fun discordCard(
    playback: DiscordPlayback?,
    prefs: DiscordRpcState,
    jamLink: String?,
    artistPicUrl: String?,
    texts: DiscordCardTexts,
    nowMs: Long,
    elapsedNow: Long,
): DiscordCard? {
    if (playback == null || playback.title.isNullOrBlank() || playback.stopped || playback.error) return null
    if (!playback.isPlaying && !prefs.showWhenPaused) return null
    val hidden = prefs.hideDetails

    fun fieldText(field: DiscordLineField): String? = when (field) {
        DiscordLineField.NONE -> null
        DiscordLineField.SONG_TITLE -> playback.title
        DiscordLineField.ARTIST -> playback.artist
        DiscordLineField.ALBUM -> playback.album
    }?.trim()?.takeIf { it.isNotEmpty() }

    val raw1 = if (hidden) null else fieldText(prefs.line1)
    val raw2 = if (hidden) null else fieldText(prefs.line2)
    val both = prefs.statusText == DiscordStatusText.BOTH
    val line1 = if (both && raw1 != null && raw2 != null) clamp("$raw1 - $raw2") else clamp(raw1)
    val line2 = clamp(raw2)
    val statusDisplayType = when (prefs.statusText) {
        DiscordStatusText.APP_NAME -> 0
        DiscordStatusText.LINE_1 -> if (line1 != null) 2 else 0
        DiscordStatusText.LINE_2 -> if (line2 != null) 1 else 0
        DiscordStatusText.BOTH -> when {
            line1 != null -> 2
            line2 != null -> 1
            else -> 0
        }
    }

    var startMs: Long? = null
    var endMs: Long? = null
    if (!hidden && prefs.showTimestamps) {
        if (!playback.isPlaying) {
            // Far-future start time holds the bar at 0:00 while paused.
            startMs = PAUSED_START_MS
            endMs = if (playback.durationMs > 0L) PAUSED_START_MS + playback.durationMs else null
        } else {
            // While it loads the song stands still, but the card still counts from where it is.
            val elapsed = if (playback.moving) {
                ((elapsedNow - playback.atElapsedMs).coerceAtLeast(0L) * playback.speed).toLong()
            } else {
                0L
            }
            val position = (playback.positionMs + elapsed)
                .let { if (playback.durationMs > 0L) it.coerceAtMost(playback.durationMs) else it }
                .coerceAtLeast(0L)
            val speed = playback.speed.coerceAtLeast(0.1f)
            startMs = nowMs - (position / speed).toLong()
            endMs = if (playback.durationMs > 0L) {
                nowMs + ((playback.durationMs - position).coerceAtLeast(0L) / speed).toLong()
            } else {
                null
            }
        }
    }

    val isPublicYouTube = !playback.uploaded && !playback.mediaId.isNullOrBlank()
    val songUrl = if (isPublicYouTube) "https://music.youtube.com/watch?v=${playback.mediaId}" else null

    fun button(button: DiscordButton): DiscordCardButton? {
        if (hidden || !prefs.showButtons) return null
        val url = when (button) {
            DiscordButton.NONE -> null
            DiscordButton.SONG -> songUrl
            DiscordButton.ARTIST -> playback.artistId?.takeIf { isPublicYouTube && it.isNotBlank() }
                ?.let { "https://music.youtube.com/channel/$it" }
            DiscordButton.ALBUM -> playback.albumId?.takeIf { isPublicYouTube && it.isNotBlank() }
                ?.let { "https://music.youtube.com/browse/$it" }
            DiscordButton.LISTEN_TOGETHER -> jamLink
        } ?: return null
        return DiscordCardButton(texts.button(button), url)
    }

    val cover = if (prefs.showArtwork) imageUrl(playback.artworkUrl) else null
    val largeImageUrl = if (hidden) null else cover
    val name = clamp(prefs.appName) ?: DEFAULT_APP_NAME
    var smallImageUrl: String? = null
    var smallText: String? = null
    when {
        hidden -> {}
        !playback.isPlaying -> {
            smallImageUrl = PAUSED_ICON_URL
            smallText = texts.paused
        }
        prefs.badge == DiscordBadge.ARTIST_PICTURE -> {
            smallImageUrl = imageUrl(artistPicUrl) ?: cover
            if (smallImageUrl != null) smallText = clamp(playback.artist)
        }
        prefs.badge == DiscordBadge.APP_ICON -> {
            smallImageUrl = APP_ICON_URL
            smallText = name
        }
    }

    return DiscordCard(
        name = name,
        line1 = line1,
        line2 = line2,
        line3 = if (largeImageUrl != null) clamp(fieldText(prefs.line3)) else null,
        largeImageUrl = largeImageUrl,
        smallImageUrl = smallImageUrl,
        smallText = smallText,
        line1Url = if (!hidden && prefs.linkLine1) songUrl else null,
        line2Url = if (!hidden && prefs.linkLine2) songUrl else null,
        largeUrl = if (!hidden && prefs.showArtwork && prefs.linkArtwork) songUrl else null,
        buttons = listOfNotNull(button(prefs.firstButton), button(prefs.secondButton)).distinctBy { it.url },
        startMs = startMs,
        endMs = endMs,
        statusDisplayType = statusDisplayType,
        isPlaying = playback.isPlaying,
    )
}

/** [text] as a Discord field takes it: null when empty, at least two and at most 128 characters. */
private fun clamp(text: String?): String? {
    val trimmed = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    // A braille blank: Discord can trim a normal space away.
    val padded = if (trimmed.length == 1) trimmed + "\u2800" else trimmed
    if (padded.length <= MAX_FIELD_LEN) return padded
    val end = if (Character.isHighSurrogate(padded[MAX_FIELD_LEN - 1])) MAX_FIELD_LEN - 1 else MAX_FIELD_LEN
    return padded.substring(0, end)
}

/** [url] as Discord can show it: a video cover in the size every video has, and nothing too long to send. */
private fun imageUrl(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return coverFallbacks(url).last().takeIf { it.length <= MAX_IMAGE_URL_LEN }
}

private const val PAUSED_START_MS = 4_102_444_800_000L
private const val MAX_FIELD_LEN = 128
private const val MAX_IMAGE_URL_LEN = 256
private const val DEFAULT_APP_NAME = "Aeri"
internal const val APP_ICON_URL = "https://raw.githubusercontent.com/grapedjuice/aeri-mobile/main/docs/readme/icon.png"
internal const val PAUSED_ICON_URL = "https://raw.githubusercontent.com/grapedjuice/aeri-mobile/main/docs/readme/pause.png"
