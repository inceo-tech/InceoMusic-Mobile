package io.github.grapedjuice.ytmrs.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

/** A list loaded two at a time, loaded again while it is on screen. */
class PagedSourceTest {
    @Volatile private var songs = ('a'..'f').toList()
    @Volatile private var broken = false
    @Volatile private var gate = CompletableDeferred(Unit)
    private val asked = CompletableDeferred<Unit>()

    private fun page(from: Int) = songs.drop(from).take(2) to (from + 2).takeIf { it < songs.size }?.toString()

    private val list = PagedSource(
        CoroutineScope(Dispatchers.Default.limitedParallelism(1)),
        first = { page(0).let { (items, token) -> Paged(Unit, items, token) } },
        next = { token -> asked.complete(Unit); gate.await(); if (broken) throw IOException("made up"); page(token.toInt()) },
    )

    private suspend fun shows(want: String): Paged<Unit, Char> = withTimeout(10_000) {
        (list.state.first { s -> (s as? Load.Ready)?.value?.let { !it.busy && it.items.joinToString("") == want } == true } as Load.Ready).value
    }

    @Test
    fun itIsLoadedAsFarAsItWas() = runBlocking {
        shows("ab")
        list.more()
        shows("abcd")
        songs = listOf('x') + songs
        list.reload { it }
        assertEquals("4", shows("xabc").token)
        list.more()
        shows("xabcde")
        // Part of it comes: the rest is asked for at the end of the list.
        broken = true
        list.reload { it }
        assertEquals(true, shows("xa").failed)
    }

    @Test
    fun aPageAskedForBeforeIsNoPartOfIt() = runBlocking {
        shows("ab")
        gate = CompletableDeferred()
        list.more()
        asked.await()
        songs = songs.reversed()
        val again = launch { list.reload { it } }
        gate.complete(Unit)
        again.join()
        shows("fedc")
        list.more()
        shows("fedcba")
        Unit
    }
}
