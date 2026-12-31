package io.github.grapedjuice.ytmrs.player

import io.github.grapedjuice.ytmrs.innertube.Track
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** The songs that join a playlist kept downloaded: a few just come, many ask first, and once only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class KeptJoinedTest {
    private lateinit var phone: LinkedPhone
    private val offline get() = phone.services.offline
    private val first = Track("first", "First")

    @Before
    fun start() {
        phone = LinkedPhone(RuntimeEnvironment.getApplication())
        offline.manager
        until("the downloads to be read") { offline.ready.value }
        offline.lists.put(list(listOf(first)).copy(keep = true))
        until("the list") { offline.lists.kept("PL1") != null }
    }

    @After
    fun stop() = phone.close()

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        do {
            phone.pass(50)
            Thread.sleep(5)
            if (done()) return
        } while (System.nanoTime() < end)
        fail("$what never came")
    }

    private fun list(tracks: List<Track>) = DownloadedList("PL1", SavedKind.Playlist, "Mine", tracks = tracks.map { it.id })

    /** The playlist is loaded with [n] songs added to its first. */
    private fun load(n: Int): List<Track> {
        val all = listOf(first) + List(n) { Track("new$it", "New $it") }
        offline.seenLists(listOf(list(all)), all)
        until("the record") { offline.lists.kept("PL1")!!.tracks.size == all.size }
        return all - first
    }

    @Test
    fun aFewAreDownloaded() {
        val new = load(Offline.ASK_JOINED - 1)
        until("the downloads") { offline.index.entries.value.size == new.size }
        assertTrue(offline.askJoined.value.isEmpty())
    }

    @Test
    fun manyAskAndOnlyOnce() {
        val new = load(Offline.ASK_JOINED)
        until("the question") { offline.askJoined.value.isNotEmpty() }
        val asked = offline.askJoined.value.single()
        assertEquals("PL1" to new, asked.listId to asked.tracks)
        assertTrue(offline.index.entries.value.isEmpty())

        // Answered with a no: the next load finds nothing new, but for a song that joins then.
        offline.asked(asked)
        load(Offline.ASK_JOINED + 1)
        until("the one song") { offline.index.entries.value.isNotEmpty() }
        assertEquals(listOf("new${Offline.ASK_JOINED}"), offline.index.entries.value.map { it.id })
        assertTrue(offline.askJoined.value.isEmpty())
    }

    @Test
    fun whatSmartDownloadsHasBecomesTheListenersOwn() {
        offline.download(listOf(Track("new0", "New 0")), auto = true)
        until("the download") { offline.index["new0"]?.auto == true }
        load(1)
        until("it to be theirs") { offline.index["new0"]?.auto == false }
    }
}
