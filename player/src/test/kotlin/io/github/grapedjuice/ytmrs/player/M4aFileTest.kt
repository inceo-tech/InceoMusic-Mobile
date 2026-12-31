package io.github.grapedjuice.ytmrs.player

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class M4aFileTest {
    private val tags = SongTags("Título", "One, Two", "One", "Album", 7, byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1, 2, 3))

    private fun make(data: ByteArray): ByteArray? = M4aFile.of(data.size.toLong(), tags) { at, n -> data.copyOfRange(at.toInt(), at.toInt() + n) }?.let { f ->
        val out = f.audio.fold(f.head) { all, p -> all + data.copyOfRange(p.at.toInt(), (p.at + p.length).toInt()) }
        assertEquals(f.size, out.size.toLong())
        out
    }

    @Test
    fun everySampleIsWhereTheTableSays() {
        val parts = listOf(samples(431, 4), samples(430, 5), samples(100, 6))
        val plain = assertNotNull(make(Fragmented.of(parts)))
        val got = readBack(plain)
        assertEquals(961, got.size)
        parts.flatten().zip(got).forEach { (a, b) -> assertContentEquals(a, b) }
    }

    @Test
    fun chunksAreShortAndTheTrackLastsAsLongAsItsSamples() {
        val plain = assertNotNull(make(Fragmented.of(listOf(samples(431, 4), samples(100, 6)))))
        val stbl = find(plain, "moov", "trak", "mdia", "minf", "stbl")
        assertEquals(14 + 4, find(stbl, "stco").int(4))
        val stts = find(stbl, "stts")
        assertEquals(listOf(1, 531, 1024), listOf(stts.int(4), stts.int(8), stts.int(12)))
        assertEquals(531 * 1024, find(plain, "moov", "trak", "mdia", "mdhd").int(16))
        assertNull(boxes(find(plain, "moov")).firstOrNull { it.first == "mvex" })
    }

    @Test
    fun theTagsAreInIt() {
        val plain = assertNotNull(make(Fragmented.of(listOf(samples(3, 1)))))
        val meta = find(plain, "moov", "udta", "meta")
        val ilst = find(meta.copyOfRange(4, meta.size), "ilst")
        val values = boxes(ilst).associate { (k, v) -> k to find(v, "data").let { it.int(0) to it.copyOfRange(8, it.size) } }
        assertEquals("Título", String(values.getValue("©nam").second))
        assertEquals("One, Two", String(values.getValue("©ART").second))
        assertEquals("One", String(values.getValue("aART").second))
        assertEquals("Album", String(values.getValue("©alb").second))
        assertEquals(7, values.getValue("trkn").second.int(0))
        assertEquals(13, values.getValue("covr").first)
        assertContentEquals(tags.cover, values.getValue("covr").second)
    }

    @Test
    fun whatIsNotLaidOutThatWayIsLeftAlone() {
        val whole = Fragmented.of(listOf(samples(40, 1), samples(40, 2)))
        assertNull(make(ByteArray(0)))
        assertNull(make(ByteArray(500)))
        assertNull(make("OggS and then some".toByteArray()))
        // A plain file already, and one with a piece missing at any place.
        assertNull(make(assertNotNull(make(whole))))
        for (n in 1 until whole.size step 7) make(whole.copyOf(n))?.let { cut -> assertTrue(readBack(cut).size == 40, "cut at $n") }
        // Nor does any broken byte end in anything but a file or none.
        for (i in 0 until 1200) make(whole.copyOf().also { it[i] = (it[i] + 0x55).toByte() })
    }

    @Test
    fun tablesThatWouldFillTheMemoryAreNotRead() {
        // Says it is 1 GB of `moof`, 8 MB each.
        val each = 8 shl 20
        var read = 0L
        val file = M4aFile.of(1L shl 30, tags) { at, n ->
            read += n
            val kind = if (at == 0L) "ftyp" else "moof"
            if (n == 8) java.nio.ByteBuffer.allocate(8).putInt(each).put(kind.toByteArray()).array() else ByteArray(n)
        }
        assertNull(file)
        assertTrue(read < 17L shl 20, "$read")
    }

    @Test
    fun namesAreSafeForAnyFolder() {
        fun name(title: String, artist: String = "A") = DownloadNames.of(io.github.grapedjuice.ytmrs.innertube.Track("id", title, listOf(io.github.grapedjuice.ytmrs.innertube.Link(artist, null))), "m4a")
        assertEquals("A - B_C_ D.m4a", name("B/C? D"))
        assertEquals("AC_DC - T.N.T.m4a", name("T.N.T.", "AC/DC"))
        assertEquals("id.m4a", name("...", ""))
        val long = name("😀".repeat(200))
        assertTrue(long.toByteArray().size <= 204 && '\uFFFD' !in String(long.toByteArray()), long)
    }

    @Test
    fun theEndingIsWhatTheFileIs() {
        fun ending(vararg b: Int) = DownloadNames.ending(ByteArray(b.size) { b[it].toByte() })
        assertEquals("m4a", DownloadNames.ending(Fragmented.of(listOf(samples(1, 1)))))
        assertEquals("webm", ending(0x1a, 0x45, 0xdf, 0xa3, 0))
        assertEquals("flac", DownloadNames.ending("fLaC".toByteArray()))
        assertEquals("opus", DownloadNames.ending("OggS....................OpusHead".toByteArray()))
        assertEquals("aac", ending(0xff, 0xf1, 0x50))
        assertEquals("mp3", ending(0xff, 0xfb, 0x90))
        assertEquals("mp3", DownloadNames.ending("ID3".toByteArray()))
    }

    private fun samples(n: Int, seed: Int) = Fragmented.samples(n, seed)

    private fun ByteArray.int(at: Int) = java.nio.ByteBuffer.wrap(this).getInt(at)

    private fun boxes(b: ByteArray): List<Pair<String, ByteArray>> = buildList {
        var at = 0
        while (at < b.size) {
            val n = b.int(at)
            add(String(b, at + 4, 4, Charsets.ISO_8859_1) to b.copyOfRange(at + 8, at + n))
            at += n
        }
    }

    private fun find(b: ByteArray, vararg path: String) = path.fold(b) { d, k -> boxes(d).first { it.first == k }.second }

    /** Each sample's bytes as the file's table places them. */
    private fun readBack(plain: ByteArray): List<ByteArray> {
        val stbl = find(plain, "moov", "trak", "mdia", "minf", "stbl")
        val (stsc, stsz, stco) = listOf("stsc", "stsz", "stco").map { find(stbl, it) }
        var sample = 0
        return buildList {
            for (c in 0 until stco.int(4)) {
                val run = (0 until stsc.int(4)).last { stsc.int(8 + 12 * it) <= c + 1 }
                var at = stco.int(8 + 4 * c)
                repeat(stsc.int(12 + 12 * run)) {
                    val n = stsz.int(12 + 4 * sample++)
                    add(plain.copyOfRange(at, at + n))
                    at += n
                }
            }
            assertEquals(stsz.int(8), sample)
        }
    }
}

/** Files laid out as YouTube's AAC is: `moov` with the defaults in `mvex`, `sidx`, then a `moof` + `mdat` for each part. */
internal object Fragmented {
    private const val STSD =
        "0000000000000001000000596d703461000000000000000100000000000000000002001000000000ac4400000000003565736473000000000327000100041f40150000000000000000000000051012100000000000000000000000000000060102"

    fun samples(n: Int, seed: Int): List<ByteArray> = List(n) { i -> ByteArray(20 + i * 7 % 50) { (seed + i * 31 + it).toByte() } }

    private fun box(kind: String, body: ByteArray) = ByteArrayOutputStream().also {
        DataOutputStream(it).apply {
            writeInt(body.size + 8)
            write(kind.toByteArray(Charsets.ISO_8859_1))
            write(body)
        }
    }.toByteArray()

    private fun ints(vararg v: Int) = ByteArrayOutputStream().also { o -> DataOutputStream(o).apply { v.forEach(::writeInt) } }.toByteArray()

    private fun full(kind: String, vararg v: Int) = box(kind, ints(*v))

    fun of(parts: List<List<ByteArray>>): ByteArray {
        val one = 0x10000
        val mvhd = full("mvhd", 0, 0, 0, 44_100, 1_000, one, 0x0100_0000, 0, 0, one, 0, 0, 0, one, 0, 0, 0, 0x4000_0000, 0, 0, 0, 0, 0, 0, 2)
        val tkhd = full("tkhd", 3, 0, 0, 1, 0, 1_000, 0, 0, 0, 0x0100_0000, one, 0, 0, 0, one, 0, 0, 0, 0x4000_0000, 0, 0)
        val stsd = ByteArray(STSD.length / 2) { STSD.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        val stbl = box("stbl", box("stsd", stsd) + full("stts", 0, 0) + full("stsc", 0, 0) + full("stsz", 0, 0, 0) + full("stco", 0, 0))
        val hdlr = box("hdlr", ByteArray(8) + "soun".toByteArray() + ByteArray(13))
        val mdia = box("mdia", full("mdhd", 0, 0, 0, 44_100, 1_000, 0x55c4_0000) + hdlr + box("minf", full("smhd", 0, 0) + stbl))
        val moov = box("moov", mvhd + box("mvex", full("trex", 0, 1, 1, 0, 0, 0)) + box("trak", tkhd + mdia))
        var file = box("ftyp", "dash\u0000\u0000\u0000\u0000iso6mp41".toByteArray()) + moov + box("sidx", ByteArray(24))
        var decoded = 0
        for (samples in parts) {
            val sizes = samples.map { it.size }.toIntArray()
            // Offsets from the `moof`, one sample description, a default duration of 1024 and default flags.
            val tfhd = full("tfhd", 0x0002_002a, 1, 1, 1024, 0)
            val moof = 8 + 16 + 8 + tfhd.size + 16 + 20 + 4 * sizes.size
            val traf = box("traf", tfhd + full("tfdt", 0, decoded) + full("trun", 0x201, sizes.size, moof + 8, *sizes))
            decoded += 1024 * sizes.size
            file += box("moof", full("mfhd", 0, 1) + traf) + box("mdat", samples.fold(ByteArray(0)) { a, b -> a + b })
        }
        return file
    }
}
