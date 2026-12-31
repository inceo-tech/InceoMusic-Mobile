package io.github.grapedjuice.ytmrs.player

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream

/** What a saved song says of itself in other apps. */
internal class SongTags(val title: String, val artist: String, val albumArtist: String?, val album: String?, val trackNr: Int?, /** A JPEG or PNG. */ val cover: ByteArray?)

/**
 * A song's file as other apps read it. YouTube's AAC comes as a fragmented MP4: the samples in
 * many `moof` + `mdat` pairs, with their sizes in each `moof` rather than in `moov`, which not
 * every player can read. Here it is a plain .m4a instead: [head], with the tags and a table of
 * every sample, then the audio as it was, [audio] naming its places in the file it came as. The
 * desktop app does the same (its `m4a.rs`).
 */
internal class M4aFile private constructor(val head: ByteArray, val audio: List<Piece>) {
    class Piece(val at: Long, val length: Long)

    /** Bytes in all. */
    val size: Long = head.size + audio.sumOf { it.length }

    /** Samples that sit together: one chunk of the plain file, starting at [at] in the fragmented one. */
    private class Chunk(val at: Long, val sizes: IntArray) {
        val length = sizes.sumOf { it.toLong() }
    }

    /** The boxes between [from] and [to] of [data]. */
    private class Box(val kind: String, val data: ByteArray, val from: Int, val to: Int) {
        fun int(at: Int): Int {
            if (at < 0 || from + at + 4 > to) throw NotPlain()
            return data.int(from + at)
        }

        fun long(at: Int): Long = (int(at).toLong() shl 32) or (int(at + 4).toLong() and 0xffff_ffffL)

        val boxes: List<Box> by lazy {
            buildList {
                var at = from
                while (at < to) {
                    if (at + 8 > to) throw NotPlain()
                    val size = data.int(at)
                    if (size < 8 || size > to - at) throw NotPlain()
                    add(Box(data.kind(at + 4), data, at + 8, at + size))
                    at += size
                }
            }
        }

        fun child(kind: String): Box? = boxes.firstOrNull { it.kind == kind }

        fun at(vararg path: String): Box = path.fold(this) { b, kind -> b.child(kind) ?: throw NotPlain() }

        fun body(): ByteArray = data.copyOfRange(from, to)
    }

    /** Not a file laid out the way YouTube's are. */
    private class NotPlain : Exception()

    /** How many bytes of audio a file says it has, and whether they are all there. */
    class Audio(val length: Long, val whole: Boolean)

    companion object {
        /** The most samples a chunk has: 32 of 1024 is under a second. Players that read a chunk at a time stutter at the edges of long ones. */
        private const val MAX_CHUNK = 32

        /** More than the `moov` and every `moof` of a song take, all together: what says it has more is not one to make room for. */
        private const val MAX_TABLES = 16L shl 20

        /**
         * The plain file for the fragmented one that is [size] bytes and read by [read] (from where,
         * how many), with [tags] in it. Null when it isn't fragmented, or not one audio track with all of
         * it there: that is saved as it is.
         */
        fun of(size: Long, tags: SongTags, read: (Long, Int) -> ByteArray): M4aFile? = try {
            make(size, tags, read)
        } catch (_: NotPlain) {
            null
        }

        /** The audio of the .m4a [from], null when it can't be told. */
        fun audioIn(from: InputStream): Audio? {
            val data = DataInputStream(from)
            val head = ByteArray(8)
            var first = true
            while (true) {
                try {
                    data.readFully(head)
                } catch (_: EOFException) {
                    return null
                }
                val length = (head.int(0).toLong() and 0xffff_ffffL) - 8
                if (length < 0 || first && head.kind(4) != "ftyp") return null
                val whole = data.pass(length)
                if (head.kind(4) == "mdat") return Audio(length, whole)
                if (!whole) return null
                first = false
            }
        }

        /** Goes past the next [n] bytes; false when there are fewer. A file can be skipped past its end, so the last one is read. */
        private fun InputStream.pass(n: Long): Boolean {
            var left = n
            while (left > 0) {
                val skipped = if (left > 1) skip(left - 1) else 0
                if (skipped > 0) left -= skipped else if (read() < 0) return false else left--
            }
            return true
        }

        private fun make(size: Long, tags: SongTags, read: (Long, Int) -> ByteArray): M4aFile {
            var moov: Box? = null
            val moofs = ArrayList<Pair<Long, Box>>()
            val mdats = ArrayList<LongRange>()
            var at = 0L
            var tables = 0L
            while (at < size) {
                if (at + 8 > size) throw NotPlain()
                val h = read(at, 8)
                val kind = h.kind(4)
                val length = h.int(0).toLong() and 0xffff_ffffL
                // Runs past the end, or has a 64-bit size, which YouTube's never do.
                if (length < 8 || length > size - at) throw NotPlain()
                if (at == 0L && kind != "ftyp") throw NotPlain()
                when (kind) {
                    "moov", "moof" -> {
                        tables += length
                        if (tables > MAX_TABLES) throw NotPlain()
                        val box = read(at + 8, (length - 8).toInt()).let { Box(kind, it, 0, it.size) }
                        if (kind == "moov") moov = box else moofs += at to box
                    }
                    "mdat" -> mdats += at + 8 until at + length
                }
                at += length
            }
            if (moov == null || moofs.isEmpty()) throw NotPlain()
            val trak = moov.boxes.filter { it.kind == "trak" }.singleOrNull() ?: throw NotPlain()
            // Samples in `moov` as well as in the fragments: not one of YouTube's.
            if (trak.at("mdia", "minf", "stbl", "stsz").int(8) != 0) throw NotPlain()
            val runs = ArrayList<Chunk>()
            val durations = Runs()
            for ((where, moof) in moofs) fragment(where, moof, moov.at("mvex", "trex"), runs, durations)
            // Each run's samples in one `mdat`: an offset into anything else isn't audio.
            var next = 0
            for (r in runs) {
                while (next < mdats.size && mdats[next].last < r.at) next++
                val m = mdats.getOrNull(next) ?: throw NotPlain()
                if (r.at < m.first || r.at + r.length - 1 > m.last) throw NotPlain()
            }
            if (runs.isEmpty()) throw NotPlain()
            val chunks = runs.flatMap(::cut)
            val length = chunks.sumOf { it.length }
            val top = box("ftyp") { write("M4A \u0000\u0000\u0000\u0000M4A mp42isom".latin()) }
            // Where a chunk starts counts from the file's start, after `moov`, whose size does not hang on it.
            val base = top.size + plainMoov(moov, chunks, durations, tags, 0).size + 8L
            if (base + length > Int.MAX_VALUE) throw NotPlain()
            val head = top + plainMoov(moov, chunks, durations, tags, base) + bytes {
                writeInt((length + 8).toInt())
                write("mdat".latin())
            }
            return M4aFile(head, runs.map { Piece(it.at, it.length) })
        }

        /** [c] in chunks of [MAX_CHUNK] samples; the bytes stay where they are, one after another. */
        private fun cut(c: Chunk): List<Chunk> {
            var at = c.at
            return (0 until c.sizes.size step MAX_CHUNK).map { i ->
                Chunk(at, c.sizes.copyOfRange(i, minOf(i + MAX_CHUNK, c.sizes.size))).also { at += it.length }
            }
        }

        /** Reads the samples of the fragment [moof], which starts at [where] in the file. */
        private fun fragment(where: Long, moof: Box, trex: Box, runs: MutableList<Chunk>, durations: Runs) {
            // One sample description, the one the table names.
            if (trex.int(8) != 1) throw NotPlain()
            val traf = moof.boxes.filter { it.kind == "traf" }.singleOrNull() ?: throw NotPlain()
            // It starts where the ones before it end: no gap the table can't keep.
            traf.child("tfdt")?.let {
                val start = if (it.int(0) ushr 24 == 1) it.long(4) else it.int(4).toLong() and 0xffff_ffffL
                if (start != durations.sum) throw NotPlain()
            }
            val tfhd = traf.at("tfhd")
            val flags = tfhd.int(0)
            if (tfhd.int(4) != trex.int(4)) throw NotPlain()
            var o = 8
            // Without an offset of its own, what follows counts from the `moof`, as YouTube's say.
            val base = if (flags and 0x1 != 0) tfhd.long(o).also { o += 8 } else where
            if (flags and 0x2 != 0) {
                if (tfhd.int(o) != 1) throw NotPlain()
                o += 4
            }
            val usual = if (flags and 0x8 != 0) tfhd.int(o) else trex.int(12)
            var next = base
            for (trun in traf.boxes) if (trun.kind == "trun") {
                val has = trun.int(0)
                // Composition offsets are video's. The size of each sample is given in YouTube's.
                if (has and 0x800 != 0 || has and 0x200 == 0) throw NotPlain()
                val count = trun.int(4)
                var p = 8
                if (has and 0x1 != 0) {
                    next = base + trun.int(p)
                    p += 4
                }
                if (has and 0x4 != 0) p += 4
                val each = 4 * Integer.bitCount(has and 0x700)
                if (count < 0 || p + count.toLong() * each > trun.to - trun.from) throw NotPlain()
                if (count == 0) continue
                val sizes = IntArray(count)
                for (i in 0 until count) {
                    durations.add(if (has and 0x100 != 0) trun.int(p).also { p += 4 } else usual)
                    sizes[i] = trun.int(p)
                    if (sizes[i] < 0) throw NotPlain()
                    p += 4
                    if (has and 0x400 != 0) p += 4
                }
                runs += Chunk(next, sizes).also { next += it.length }
            }
        }

        /** [moov] without its fragments' defaults, its track's table listing every sample, the chunks starting [base] bytes into the file. */
        private fun plainMoov(moov: Box, chunks: List<Chunk>, durations: Runs, tags: SongTags, base: Long): ByteArray {
            val stbl = { b: Box ->
                box("stbl") {
                    write(b.at("stsd").whole())
                    table("stts", durations.runs.size) { for ((n, d) in durations.runs) { writeInt(n); writeInt(d) } }
                    var first = 1
                    val per = Runs().apply { chunks.forEach { add(it.sizes.size) } }.runs
                    table("stsc", per.size) { for ((n, samples) in per) { writeInt(first); writeInt(samples); writeInt(1); first += n } }
                    box("stsz") {
                        writeInt(0)
                        writeInt(0)
                        writeInt(chunks.sumOf { it.sizes.size })
                        for (c in chunks) for (s in c.sizes) writeInt(s)
                    }.let(::write)
                    var at = base
                    table("stco", chunks.size) { for (c in chunks) { writeInt(at.toInt()); at += c.length } }
                }
            }
            val mdia = { m: Box ->
                m.with { b ->
                    when (b.kind) {
                        "mdhd" -> box("mdhd") { write(lasting(b, durations.sum)) }
                        "minf" -> b.with { if (it.kind == "stbl") stbl(it) else it.whole() }
                        else -> b.whole()
                    }
                }
            }
            return box("moov") {
                for (b in moov.boxes) when (b.kind) {
                    // The tags are written anew.
                    "mvex", "udta" -> Unit
                    // Its media last: the table in it is long, and players look for the rest near the start.
                    "trak" -> write(box("trak") { for (t in b.boxes.sortedBy { it.kind == "mdia" }) write(if (t.kind == "mdia") mdia(t) else t.whole()) })
                    else -> write(b.whole())
                }
                write(udta(tags))
            }
        }

        /** The `mdhd` [b] saying the track lasts [duration], in its own timescale. */
        private fun lasting(b: Box, duration: Long): ByteArray {
            val long = b.int(0) ushr 24 == 1
            b.int(if (long) 28 else 16)
            if (!long && duration >= 0xffff_ffffL) throw NotPlain()
            return b.body().also {
                if (long) it.put(24, (duration ushr 32).toInt())
                it.put(if (long) 28 else 16, duration.toInt())
            }
        }

        /** [t] as other apps look for it: the atoms iTunes made up. */
        private fun udta(t: SongTags): ByteArray {
            fun DataOutputStream.item(kind: String, type: Int, value: ByteArray) = write(
                box(kind) {
                    write(box("data") {
                        writeInt(type)
                        writeInt(0)
                        write(value)
                    })
                },
            )
            fun DataOutputStream.text(kind: String, value: String?) {
                if (!value.isNullOrBlank()) item(kind, 1, value.toByteArray())
            }
            return box("udta") {
                write(box("meta") {
                    writeInt(0)
                    write(box("hdlr") {
                        writeLong(0)
                        write("mdirappl".latin())
                        write(ByteArray(9))
                    })
                    write(box("ilst") {
                        text("©nam", t.title)
                        text("©ART", t.artist)
                        text("aART", t.albumArtist)
                        text("©alb", t.album)
                        if (t.trackNr != null && t.trackNr in 1..0xffff) item("trkn", 0, bytes { writeInt(t.trackNr); writeInt(0) })
                        if (t.cover != null) item("covr", if (t.cover[0] == 0x89.toByte()) 14 else 13, t.cover)
                    })
                })
            }
        }

        private fun Box.whole(): ByteArray = box(kind) { write(data, from, to - from) }

        private fun Box.with(each: (Box) -> ByteArray): ByteArray = box(kind) { for (b in boxes) write(each(b)) }

        private fun DataOutputStream.table(kind: String, entries: Int, fill: DataOutputStream.() -> Unit) = write(
            box(kind) {
                writeInt(0)
                writeInt(entries)
                fill()
            },
        )

        private fun box(kind: String, body: DataOutputStream.() -> Unit): ByteArray = bytes {
            writeInt(0)
            write(kind.latin())
            body()
        }.also { it.put(0, it.size) }

        private fun bytes(body: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also { DataOutputStream(it).body() }.toByteArray()

        private fun String.latin() = toByteArray(Charsets.ISO_8859_1)

        private fun ByteArray.kind(at: Int) = String(this, at, 4, Charsets.ISO_8859_1)

        private fun ByteArray.int(at: Int): Int =
            (this[at].toInt() and 0xff shl 24) or (this[at + 1].toInt() and 0xff shl 16) or (this[at + 2].toInt() and 0xff shl 8) or (this[at + 3].toInt() and 0xff)

        private fun ByteArray.put(at: Int, v: Int) {
            for (i in 0..3) this[at + i] = (v ushr (24 - 8 * i)).toByte()
        }
    }

    /** Values as runs of the same: how many in a row, and which. */
    private class Runs {
        val runs = ArrayList<Pair<Int, Int>>()
        var sum = 0L
            private set

        fun add(v: Int) {
            sum += v.toLong() and 0xffff_ffffL
            val last = runs.lastOrNull()
            if (last != null && last.second == v) runs[runs.size - 1] = last.first + 1 to v else runs += 1 to v
        }
    }
}
