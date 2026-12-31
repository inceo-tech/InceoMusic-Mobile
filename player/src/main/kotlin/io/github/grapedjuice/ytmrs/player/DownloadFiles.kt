package io.github.grapedjuice.ytmrs.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import io.github.grapedjuice.ytmrs.innertube.Track
import io.github.grapedjuice.ytmrs.innertube.coverUrls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap

/** Saving downloads as files, as Settings shows it. */
data class SavedFiles(
    val on: Boolean = false,
    /** The folder's name; null when none is picked. */
    val folder: String? = null,
    /** The latest song could not be saved there. */
    val failed: Boolean = false,
)

/**
 * A copy of each song the listener downloads, as a file of its own in a folder they picked, for
 * other apps to play: the download itself is in a cache only this app reads. Off until a folder is
 * picked. The files are the listener's: nothing here ever deletes a whole one.
 *
 * A folder may be slow, or never answer (in the cloud, on a bad card). So songs wait their turn in a list
 * of their own, off the download threads, one at a time for each folder. The list is kept: what the
 * app was closed on is saved when it starts again.
 */
class DownloadFiles internal constructor(context: Context, private val services: YtmServices) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The switch's changes, in their order. */
    private val switching = Dispatchers.IO.limitedParallelism(1)
    private val prefs by lazy { prefsOf(app) }

    /** Held for the settings and the list, never while a folder is asked for something. */
    private val lock = Any()
    private val turns = ConcurrentHashMap<String, Mutex>()
    private val _state = MutableStateFlow(SavedFiles())
    val state: StateFlow<SavedFiles> = _state.asStateFlow()

    init {
        scope.launch {
            show()
            services.offline.index.loaded()
            waiting().forEach(::start)
        }
    }

    /** Turns it on, into the folder [tree] picked in Android's picker. Songs still waiting go there too: the one before may never have answered. */
    fun saveTo(tree: Uri) {
        scope.launch {
            val name = BackupFolder(app, tree).shownName()
            synchronized(lock) {
                val old = folder(app)
                try {
                    app.contentResolver.takePersistableUriPermission(tree, FOLDER_ACCESS)
                    prefs.edit { putBoolean(ON, true).putString(FOLDER, tree.toString()).putString(FOLDER_NAME, name).remove(FAILED) }
                    if (old != tree.toString()) waiting().forEach(::start)
                    // A song on its way there still needs it, to take back what it wrote: see [save].
                    if (old != null && turns[old]?.isLocked != true) letGoOfFolder(app, old)
                } catch (_: SecurityException) {
                    prefs.edit { putBoolean(FAILED, true) }
                }
                show()
            }
        }
    }

    /** Off, the songs still waiting are not saved any more. */
    fun setOn(on: Boolean) {
        scope.launch(switching) {
            synchronized(lock) {
                prefs.edit {
                    putBoolean(ON, on)
                    if (!on) remove(WAITING)
                }
                show()
            }
        }
    }

    /**
     * Has the finished download [id] saved as a file, and returns at once. What goes wrong is said in Settings:
     * the song is downloaded either way. What Smart downloads fetched is left out, as it comes and goes
     * by itself and the files would pile up; it is saved once the listener downloads it too ([Offline.own]).
     */
    internal fun add(id: String) {
        if (ready(id) == null) return
        synchronized(lock) {
            if (folder(app) == null || !prefs.getBoolean(ON, false)) return
            keep(waiting() + id)
            start(id)
        }
    }

    /** The song [id], when all of it is here and it is the listener's own. */
    private fun ready(id: String): Downloaded? = services.offline.index[id]?.takeIf { it.size > 0 && !it.auto }

    /** Saves the song [id] in the folder picked now, when it is its turn there. */
    private fun start(id: String) {
        val tree = folder(app) ?: return
        scope.launch { turns.getOrPut(tree) { Mutex() }.withLock { save(id, tree) } }
    }

    /** Whether the song [id] is still to go in [tree]: not once this was turned off, or another folder picked. */
    private fun wanted(id: String, tree: String) = synchronized(lock) { folder(app) == tree && id in waiting() }

    private fun save(id: String, tree: String) {
        // Null when there is nothing to say: the song was removed meanwhile, or is not to go here any more.
        val saved = ready(id)?.takeIf { wanted(id, tree) }?.let {
            try {
                write(it, BackupFolder(app, Uri.parse(tree))) { wanted(id, tree) }
                true
            } catch (e: Throwable) {
                Log.w(TAG, "a download could not be saved as a file: ${(e.cause ?: e).javaClass.simpleName}")
                if (ready(id) == null) null else false
            }
        }
        synchronized(lock) {
            if (wanted(id, tree)) {
                keep(waiting() - id)
                if (saved != null) prefs.edit { putBoolean(FAILED, !saved) }
                show()
            }
            if (folder(app) != tree) letGoOfFolder(app, tree)
        }
    }

    /** The songs still to be saved, the first to go first. */
    internal fun waiting(): List<String> = synchronized(lock) { prefs.getString(WAITING, null).orEmpty().lines().filter { it.isNotEmpty() } }

    private fun keep(ids: List<String>) = prefs.edit(commit = true) { putString(WAITING, ids.joinToString("\n")) }

    /** Stops, and leaves nothing behind, once the song is not [wanted] there any more. */
    private fun write(d: Downloaded, folder: BackupFolder, wanted: () -> Boolean) {
        // What is heard: a music video kept as its song is that song.
        val track = d.song ?: d.track
        val plain = M4aFile.of(d.size, tagsOf(track, cover(track))) { at, n -> read(d.id, at, n) }
        val name = DownloadNames.of(track, DownloadNames.ending(read(d.id, 0, minOf(d.size, 64).toInt())))
        folder.save(name, plain?.size ?: d.size, plain?.let { p -> p.audio.sumOf { it.length } }) { out ->
            fun copy(at: Long, n: Long) = pieces(d.id, at, n) { b, count ->
                if (!wanted()) throw InterruptedIOException()
                out.write(b, 0, count)
            }
            if (plain == null) {
                copy(0, d.size)
            } else {
                out.write(plain.head)
                for (p in plain.audio) copy(p.at, p.length)
            }
        }
    }

    private fun tagsOf(t: Track, cover: ByteArray?) = SongTags(t.title, t.artistLine, t.artists.firstOrNull()?.name, t.album?.name, t.trackNr, cover)

    /** The song's cover, or null when it can't be had: the file is saved without. */
    private fun cover(track: Track): ByteArray? = coverUrls(track.thumbs, COVER_PX).firstNotNullOfOrNull { url ->
        try {
            services.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val body = r.body
                if (!r.isSuccessful || body.contentLength() > MAX_COVER) null else body.source().apply { request(MAX_COVER + 1) }.buffer.takeIf { it.size <= MAX_COVER }?.readByteArray()?.takeIf(::isPicture)
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** JPEG or PNG, what a .m4a can have. */
    private fun isPicture(b: ByteArray) = b.size > 4 && (b[0] == 0xff.toByte() && b[1] == 0xd8.toByte() || b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte())

    private fun read(id: String, at: Long, n: Int): ByteArray {
        val into = ByteArray(n)
        var filled = 0
        pieces(id, at, n.toLong()) { b, count ->
            b.copyInto(into, filled, 0, count)
            filled += count
        }
        return into
    }

    /** Hands [to] the [n] bytes from [at] of [id]'s download, in pieces. */
    @OptIn(UnstableApi::class)
    private fun pieces(id: String, at: Long, n: Long, to: (ByteArray, Int) -> Unit) {
        if (n == 0L) return
        val source = CacheDataSource(services.offline.cache, PlaceholderDataSource.INSTANCE)
        try {
            source.open(DataSpec.Builder().setUri(ChunkedDataSource.uriFor(id)).setKey(id).setPosition(at).setLength(n).build())
            val buffer = ByteArray(minOf(n, 64L * 1024).toInt())
            var left = n
            while (left > 0) {
                val count = source.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) throw EOFException()
                to(buffer, count)
                left -= count
            }
        } finally {
            source.close()
        }
    }

    private fun show() = synchronized(lock) {
        val folder = folder(app)?.let { prefs.getString(FOLDER_NAME, null).orEmpty() }
        _state.value = SavedFiles(prefs.getBoolean(ON, false) && folder != null, folder, prefs.getBoolean(FAILED, false))
    }

    internal companion object {
        private const val TAG = "aeri"
        private const val ON = "on"
        private const val FOLDER = "folder"
        private const val FOLDER_NAME = "folderName"
        private const val FAILED = "failed"
        private const val WAITING = "waiting"
        private const val COVER_PX = 544
        private const val MAX_COVER = 5L shl 20

        private fun prefsOf(app: Context) = app.getSharedPreferences("download_files", Context.MODE_PRIVATE)

        /** The folder picked, on or not. */
        fun folder(app: Context): String? = prefsOf(app).getString(FOLDER, null)
    }
}

/** What saved songs are called. */
internal object DownloadNames {
    /** "Artist - Title.m4a", with nothing in it Windows, a memory card or Android refuses. */
    fun of(track: Track, ending: String): String {
        val whole = listOf(track.artistLine, track.title).filter { it.isNotBlank() }.joinToString(" - ")
        val clean = whole.map { if (it.isISOControl() || it in "<>:\"/\\|?*") '_' else it }.joinToString("")
        // Names go up to 255 bytes: room is left for the ending and " (2)". Never half of a character.
        val short = StringBuilder()
        var bytes = 0
        for (c in clean.trim().codePoints()) {
            val s = String(Character.toChars(c))
            bytes += s.toByteArray().size
            if (bytes > MAX_BYTES) break
            short.append(s)
        }
        // One that starts with a dot is hidden.
        return short.trim { it == '.' || it == ' ' }.ifEmpty { track.id }.toString() + ".$ending"
    }

    /** The ending of a file that starts with [start], by what it is: an audio source can say anything. */
    fun ending(start: ByteArray): String {
        val text = String(start, Charsets.ISO_8859_1)
        val first = start.getOrElse(0) { 0 }.toInt() and 0xff
        val second = start.getOrElse(1) { 0 }.toInt() and 0xff
        return when {
            text.startsWith("ftyp", 4) -> "m4a"
            text.startsWith("\u001aE\u00df\u00a3") -> "webm"
            text.startsWith("fLaC") -> "flac"
            text.startsWith("OggS") -> if ("OpusHead" in text) "opus" else "ogg"
            text.startsWith("RIFF") -> "wav"
            first == 0xff && second and 0xf6 == 0xf0 -> "aac"
            else -> "mp3"
        }
    }

    private const val MAX_BYTES = 200
}
