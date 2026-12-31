package io.github.grapedjuice.ytmrs.ui

import androidx.compose.runtime.snapshotFlow
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.innertube.Card
import io.github.grapedjuice.ytmrs.innertube.Podcasts
import io.github.grapedjuice.ytmrs.innertube.Thumb
import io.github.grapedjuice.ytmrs.innertube.Track
import io.github.grapedjuice.ytmrs.innertube.coverUrl
import io.github.grapedjuice.ytmrs.player.DownloadStatus
import io.github.grapedjuice.ytmrs.player.DownloadedList
import io.github.grapedjuice.ytmrs.player.DownloadedListsJson
import io.github.grapedjuice.ytmrs.player.Offline
import io.github.grapedjuice.ytmrs.player.PlaybackPrefs
import io.github.grapedjuice.ytmrs.player.SavedKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Downloads of more songs than this ask first. */
const val BIG_DOWNLOAD = 100

/** How long the screen is free of sheets before [askJoined] asks: the one before has slid away by then. */
private const val SHEET_GONE_MS = 350L

/**
 * Downloads [tracks], as part of the album or playlist [listId] when given; [about] is that
 * list's card, and [tracks] then all of it, for its record. More than
 * [BIG_DOWNLOAD] songs ask first. With [keep], the songs that join the list later are downloaded
 * too ([DownloadedList.keep]). Uploads download only signed in (only the account plays
 * them): signed out they are left out, and a toast says why.
 */
fun Ui.download(tracks: List<Track>, listId: String? = null, name: String? = null, about: Card? = null, keep: Boolean = false) {
    val states = offline.states.value
    val signedIn = library.signedIn
    val wanted = tracks.filter { states[it.id]?.status != DownloadStatus.Done }.distinctBy { it.id }
    val todo = wanted.filter { signedIn || !it.uploaded }
    if (todo.size < wanted.size) toast(string(R.string.upload_download_needs_sign_in))
    // A list with no songs has nothing to show later.
    val record = about?.takeIf { tracks.isNotEmpty() }?.asDownloadedList(tracks)?.copy(keep = keep)
    // With every song on the phone already, the list itself is still noted.
    if (wanted.isEmpty()) {
        offline.own(tracks)
        record?.let(offline.lists::put)
        if (keep) toast(string(R.string.toast_playlist_kept))
    }
    if (todo.isEmpty()) return
    val go = {
        offline.own(tracks)
        offline.download(todo, listId)
        record?.let(offline.lists::put)
        // Off Wi-Fi with Wi-Fi only on (or on a network without internet) they wait: say so.
        val waiting = when (Offline.waitingText(offline.notMet.value)) {
            null -> null
            io.github.grapedjuice.ytmrs.player.R.string.download_waiting_wifi -> R.plurals.toast_download_waiting_wifi
            else -> R.plurals.toast_download_waiting_network
        }
        toast(if (keep && waiting == null) string(R.string.toast_playlist_kept) else plural(waiting ?: R.plurals.toast_downloading, todo.size, todo.size))
    }
    if (todo.size <= BIG_DOWNLOAD) {
        go()
        return
    }
    ask(ConfirmAsk(plural(R.plurals.download_n_songs_title, todo.size, todo.size), string(R.string.download_large_body, sizeOf(todo.size)), string(R.string.download)) { go() })
}

/** What [songs] songs take, in words: about 3.5 MB each (four minutes of 128 kbps AAC). */
private fun Ui.sizeOf(songs: Int): String = android.text.format.Formatter.formatShortFileSize(context, songs * 3_500_000L)

/**
 * Puts the covers of [tracks] in the image cache, so a downloaded song shows its cover
 * offline: the one the player shows, a tile's and the one a song row shows.
 */
internal fun Ui.keepCovers(tracks: List<Track>) {
    keepImages(tracks.flatMap { listOfNotNull(coverUrl(it.thumbs, 1200), coverUrl(it.thumbs, 544), coverUrl(it.thumbs, 256)) }.distinct())
}

/** The same for a downloaded list's cover, at the sizes its card and its page use. */
internal fun Ui.keepListCover(thumbs: List<Thumb>) =
    keepImages(listOfNotNull(coverUrl(thumbs, 1200), coverUrl(thumbs, 544), coverUrl(thumbs, 256)).distinct())

private fun Ui.keepImages(urls: List<String>) {
    if (urls.isEmpty()) return
    val loader = coil3.SingletonImageLoader.get(context)
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
        for (url in urls) {
            val request = coil3.request.ImageRequest.Builder(context).data(url)
                .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build()
            loader.execute(request)
        }
    }
}

/** Downloads every song of a list, fetched first by [all] (a playlist's beyond what is loaded). */
fun Ui.downloadAll(listId: String?, about: Card? = null, keep: Boolean = false, all: suspend () -> List<Track>?) {
    scope.launch {
        val tracks = all()
        if (tracks == null) toast(string(R.string.error_generic)) else download(tracks, listId, about = about, keep = keep)
    }
}

/**
 * Keep downloaded, for the menu of the playlist [id]: on, all of it ([d]) is downloaded, and later
 * the songs that join it. While it is on, the way to turn it off, which needs nothing of the list
 * loaded. Null for any other list, and for lists of episodes.
 */
internal fun Ui.keepAction(id: String?, d: Downloadable?, enabled: Boolean): Action? {
    if (id == null) return null
    if (offline.lists.kept(id) != null) {
        return Action(Icons.Refresh, string(R.string.stop_keeping_downloaded)) {
            offline.lists.stopKeeping(id)
            toast(string(R.string.toast_playlist_not_kept))
        }
    }
    if (d?.card?.asDownloadedList()?.kind != SavedKind.Playlist || Podcasts.listsEpisodes(id)) return null
    return Action(Icons.Refresh, string(R.string.keep_downloaded), enabled) { downloadAll(d.listId, d.card, keep = true, all = d.all) }
}

/** Loads [list], kept downloaded, for the songs that joined it, and downloads those; whether there are any. */
internal suspend fun Offline.follow(list: DownloadedList, load: suspend (String) -> List<Track>?): Boolean {
    val tracks = load(list.id) ?: return false
    // Its name and cover may have changed meanwhile: the record keeps the ones it has.
    val seen = list.copy(title = "", subtitle = "", thumbs = emptyList(), tracks = tracks.map { it.id })
    val new = DownloadedListsJson.joined(lists.entries.value, seen).isNotEmpty()
    seenLists(listOf(seen), tracks)
    return new
}

/** [tracks] were added to the playlist [id] here: kept downloaded, it gets them now, not once YouTube Music lists them. */
internal fun Ui.keepAdded(id: String, tracks: List<Track>) {
    val list = offline.lists.kept(id) ?: return
    val new = DownloadedListsJson.joined(listOf(list), list.copy(tracks = tracks.map { it.id }))
    offline.lists.added(id, new.toList())
    offline.joined(id, tracks.filter { it.id in new })
}

/**
 * Asks about each of [Offline.askJoined] in turn, once no other sheet has been up for
 * [SHEET_GONE_MS], the question before included; closing the question is a no. Runs until cancelled.
 */
internal suspend fun Ui.askJoined() {
    val free = snapshotFlow { sheet == Sheet.None && over == Sheet.None }
    while (true) {
        val songs = offline.askJoined.first { it.isNotEmpty() }.first()
        // A sheet that opens in the meantime starts the wait over.
        do free.first { it } while (withTimeoutOrNull(SHEET_GONE_MS) { free.first { !it } } != null)
        offline.asked(songs)
        val name = offline.lists.kept(songs.listId)?.title ?: continue
        val n = songs.tracks.size
        val question = ConfirmAsk(plural(R.plurals.download_n_songs_title, n, n), string(R.string.kept_many_joined_body, name, sizeOf(n)), string(R.string.download)) {
            offline.download(songs.tracks, songs.listId)
        }
        ask(question)
    }
}

/** Turns Smart downloads off; with songs it downloaded here, asks first whether they go or stay. */
internal fun Ui.stopSmartDownloads(prefs: PlaybackPrefs) {
    fun stop(keep: Boolean) {
        prefs.setSmartDownloads(false)
        offline.endSmart(keep)
    }
    val n = offline.index.entries.value.count { it.auto && it.size > 0 }
    if (n == 0) return stop(keep = true)
    ask(
        ConfirmAsk(
            string(R.string.smart_downloads_off_title), plural(R.plurals.smart_downloads_off_body, n, n), string(R.string.smart_downloads_delete),
            other = string(R.string.smart_downloads_keep) to { stop(keep = true) },
        ) {
            stop(keep = false)
            toast(string(R.string.toast_downloads_removed))
        },
    )
}

/** Takes [track] off the phone (or stops its download). */
fun Ui.removeDownload(track: Track) {
    val done = offline.states.value[track.id]?.status == DownloadStatus.Done
    offline.remove(listOf(track.id))
    toast(string(if (done) R.string.toast_download_removed else R.string.toast_download_canceled))
}

/** Asks, then takes [ids] off the phone; [body] says which songs they are. */
fun Ui.removeDownloads(ids: kotlin.collections.Collection<String>, body: String) {
    if (ids.isEmpty()) return
    ask(ConfirmAsk(string(R.string.remove_downloads_title), body, string(R.string.remove_downloads)) {
        offline.remove(ids)
        toast(string(R.string.toast_download_removed))
    })
}

/** Stops the downloads of [ids] not finished yet; finished ones stay. */
fun Ui.cancelDownloads(ids: kotlin.collections.Collection<String>) {
    offline.cancel(ids)
    toast(string(R.string.toast_download_canceled))
}
