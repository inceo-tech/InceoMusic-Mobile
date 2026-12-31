package io.github.grapedjuice.ytmrs.player

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Tells [PlayingNowStore] what plays, and the app that its widgets have something new to show. */
@OptIn(UnstableApi::class)
internal class PlayingNowPart(private val context: Context, private val services: YtmServices, private val main: Handler) : PlaybackPart, Player.Listener {
    private lateinit var player: SwapPlayer
    private val store = PlayingNowStore.get(context)
    private val publish = Runnable { publishNow() }
    private var detached = false

    override fun attach(player: SwapPlayer, scope: CoroutineScope) {
        this.player = player
        player.addListener(this)
        services.library?.let { library -> scope.launch { library.likeChanges.collect { soon() } } }
        // Only Discord hears of this: the widgets show the phone's own song either way.
        scope.launch(Dispatchers.Main) {
            services.link.now.map { it.picked != null }.distinctUntilChanged().collect { tellDiscord() }
        }
    }

    override fun detach() {
        detached = true
        main.removeCallbacks(publish)
        player.removeListener(this)
        now()?.let { store.publish(it.stopped()) }
        YtmServices.onPlayingNow?.invoke(context)
        YtmServices.onDiscordPlayback?.invoke(context, null)
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                Player.EVENT_PLAYER_ERROR, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
            )
        ) soon()
    }

    /** Several things change at once when a song starts: one look after them all. */
    private fun soon() {
        main.removeCallbacks(publish)
        main.postDelayed(publish, 60)
    }

    private fun publishNow() {
        // An empty player keeps the last song in PlayingNowStore: the saved queue is on its way back, or Play brings it.
        val now = now()
        if (now == null) {
            store.now.value?.stopped()?.let { stopped ->
                if (stopped != store.now.value) {
                    store.publish(stopped)
                    YtmServices.onPlayingNow?.invoke(context)
                }
            }
        } else if (now != store.now.value) {
            store.publish(now)
            YtmServices.onPlayingNow?.invoke(context)
        }
        tellDiscord(now)
    }

    /** The one way Discord hears what the phone plays, so it is told the same from everywhere. */
    fun tellDiscord(song: PlayingNow? = now()) {
        // A look that was on its way as the service ended must not bring the card back.
        if (detached) return
        YtmServices.onDiscordPlayback?.invoke(context, discordSong(song, services.link.now.value.picked != null))
    }

    private fun now(): PlayingNow? {
        val track = player.currentMediaItem?.toTrack() ?: return null
        return PlayingNow(
            id = track.id,
            title = track.title,
            artist = track.artistLine,
            album = track.album?.name.orEmpty(),
            cover = player.currentMediaItem?.mediaMetadata?.artworkUri?.toString(),
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED,
            // The host's queue goes on for a guest, whatever this phone has of it.
            hasNext = player.hasNextMediaItem() || services.jam.guest,
            liked = services.library?.isLiked(track.id) == true,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it != C.TIME_UNSET } ?: ((track.duration ?: 0) * 1000L),
            moving = player.isPlaying,
            at = SystemClock.elapsedRealtime(),
            speed = player.playbackParameters.speed,
            uploaded = track.uploaded,
            artistId = track.artists.firstOrNull { it.id != null }?.id,
            albumId = track.album?.id,
            stopped = player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED,
            error = player.playerError != null,
            suppressed = player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
        )
    }
}
