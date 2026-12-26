package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteResourceSource
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A reader on a [KiteByteSource] reads what a reader on the whole array reads, and fetches
 * only the central directory and the entries asked for.
 */
class ZipByteSourceTest {

    private val hello = "hello zip".encodeToByteArray()
    private val long = ByteArray(40_000) { (it % 251).toByte() }

    /** Counts what the reader fetches, and fails reads that touch [failing], as a damaged disk would. */
    private class CountingSource(private val bytes: ByteArray, private val failing: LongRange? = null) :
        KiteByteSource {
        var fetched = 0L
        override val size: Long get() = bytes.size.toLong()

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            if (failing != null && failing.first <= position + n - 1 && position <= failing.last) throw IllegalStateException("disk gone at $position")
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            fetched += n
            return n
        }
    }

    @Test
    fun every_shape_reads_as_it_does_from_the_array() {
        val zip = ZipFixture.build(
            listOf(
                ZipFixture.Spec("s.bin", long),
                ZipFixture.Spec("d.bin", long, deflate = true),
                ZipFixture.Spec("sd.bin", long, dataDescriptor = true, hideSizes = true),
                ZipFixture.Spec("dd.bin", long, deflate = true, dataDescriptor = true, hideSizes = true),
                ZipFixture.Spec("z.bin", hello, zip64Extra = true),
                ZipFixture.Spec("bad.bin", hello, corruptData = true),
            ),
            zip64Eocd = true,
        )
        val fromArray = ZipReader(zip)
        val fromSource = ZipReader(CountingSource(zip))
        assertEquals(fromArray.names, fromSource.names)
        for (name in fromArray.names) {
            assertContentEquals(fromArray.read(name), fromSource.read(name), name)
            assertContentEquals(fromArray.readPrefix(name, 100), fromSource.readPrefix(name, 100), name)
            assertEquals(fromArray.verify(name), fromSource.verify(name), name)
        }
    }

    /** The case the source exists for: a large entry beside the one being read is never fetched. */
    @Test
    fun reading_one_entry_does_not_fetch_another() {
        val big = ByteArray(8 * 1024 * 1024) { (it * 31).toByte() }
        val zip = ZipFixture.build(listOf(ZipFixture.Spec("big.bin", big), ZipFixture.Spec("a.txt", hello)))
        val source = CountingSource(zip)
        val reader = ZipReader(source)
        assertContentEquals(hello, reader.read("a.txt"))
        assertContentEquals(big.copyOf(64), reader.readPrefix("big.bin", 64))
        assertTrue(source.fetched < 128 * 1024, "fetched ${source.fetched} bytes of ${zip.size}")
    }

    /** An entry sized only by its data descriptor ends at the next header, so the entry after it is not fetched. */
    @Test
    fun a_descriptor_entry_does_not_fetch_the_entries_after_it() {
        val big = ByteArray(8 * 1024 * 1024) { (it * 31).toByte() }
        val zip = ZipFixture.build(
            listOf(
                ZipFixture.Spec("d.bin", long, deflate = true, dataDescriptor = true, hideSizes = true),
                ZipFixture.Spec("s.bin", long, dataDescriptor = true, hideSizes = true),
                ZipFixture.Spec("big.bin", big),
            ),
        )
        val source = CountingSource(zip)
        val reader = ZipReader(source)
        assertContentEquals(long, reader.read("d.bin"))
        assertContentEquals(long, reader.read("s.bin"))
        assertContentEquals(long.copyOf(100), reader.readPrefix("d.bin", 100))
        assertTrue(source.fetched < 512 * 1024, "fetched ${source.fetched} bytes of ${zip.size}")
    }

    /**
     * Two directory records that name one local header must not end the entry where it starts.
     * A bare binary search can land on either record and bound the entry to zero bytes. The
     * records agree on the method, the flags and the sizes, because ArchiveKodec refuses an
     * archive whose records for one header disagree.
     */
    @Test
    fun two_records_that_share_a_local_header_still_read() {
        val zip = ZipFixture.build(
            listOf(
                ZipFixture.Spec("a.bin", long, deflate = true, dataDescriptor = true, hideSizes = true),
                ZipFixture.Spec("b.bin", hello, deflate = true),
            ),
        )
        // Make the second central record a copy of the first under its own name: the flags,
        // method, time, CRC-32, sizes (bytes 8 to 27) and the local header offset (42 to 45).
        val eocd = zip.size - 22
        val cdStart = u32(zip, eocd + 16)
        val second = cdStart + 46 + "a.bin".length
        for (i in 8 until 28) zip[second + i] = zip[cdStart + i]
        for (i in 42 until 46) zip[second + i] = zip[cdStart + i]
        for (reader in listOf(ZipReader(zip), ZipReader(CountingSource(zip)))) {
            assertEquals(setOf("a.bin", "b.bin"), reader.names)
            assertContentEquals(long, reader.read("a.bin"))
            assertContentEquals(long, reader.read("b.bin"))
            assertContentEquals(long.copyOf(100), reader.readPrefix("a.bin", 100))
        }
    }

    private fun u32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    @Test
    fun a_source_that_fails_makes_an_entry_unreadable_and_never_throws() {
        val zip = ZipFixture.build(listOf(ZipFixture.Spec("a.txt", hello), ZipFixture.Spec("b.bin", long)))
        // Part of the second entry's payload is unreadable; the first entry and the directory are not.
        val damaged = ZipReader(CountingSource(zip, failing = 30_000L..30_010L))
        assertEquals(setOf("a.txt", "b.bin"), damaged.names)
        assertContentEquals(hello, damaged.read("a.txt"))
        assertNull(damaged.read("b.bin"))
        assertNull(damaged.verify("b.bin"))

        // A source that fails everywhere opens as an empty archive.
        assertEquals(emptySet(), ZipReader(CountingSource(zip, failing = 0L..Long.MAX_VALUE)).names)
    }

    /** Reads all of [source] from start to end in pieces of [piece] bytes. */
    private fun whole(source: KiteResourceSource, piece: Int = 1000): ByteArray {
        val out = ByteArray(source.size.toInt())
        var at = 0
        while (at < out.size) {
            val n = source.read(at.toLong(), out, at, minOf(piece, out.size - at))
            assertTrue(n > 0, "read gave $n at $at")
            at += n
        }
        assertEquals(-1, source.read(source.size, ByteArray(1), 0, 1))
        return out
    }

    @Test
    fun an_opened_entry_reads_the_same_bytes_at_any_place() {
        val zip = ZipFixture.build(
            listOf(
                ZipFixture.Spec("s.bin", long),
                ZipFixture.Spec("d.bin", long, deflate = true),
                ZipFixture.Spec("sd.bin", long, dataDescriptor = true, hideSizes = true),
                ZipFixture.Spec("dd.bin", long, deflate = true, dataDescriptor = true, hideSizes = true),
                ZipFixture.Spec("z.bin", long, zip64Extra = true),
                ZipFixture.Spec("empty.bin", ByteArray(0)),
            ),
            zip64Eocd = true,
        )
        for (reader in listOf(ZipReader(zip), ZipReader(CountingSource(zip)))) {
            for (name in reader.names - "empty.bin") {
                val entry = checkNotNull(reader.open(name), { name })
                assertEquals(long.size.toLong(), entry.size, name)
                assertContentEquals(long, whole(entry), name)
                val buffer = ByteArray(8)
                for (place in listOf(39_990, 5, 20_000, 19_999, 0, 39_992)) {
                    var done = 0
                    while (done < 8) done += entry.read(place + done.toLong(), buffer, done, 8 - done)
                    assertContentEquals(long.copyOfRange(place, place + 8), buffer, "$name at $place")
                }
                entry.close()
                assertFailsWith<IllegalStateException> { entry.read(0, buffer, 0, 1) }
            }
            assertEquals(-1, checkNotNull(reader.open("empty.bin")).read(0, ByteArray(1), 0, 1))
            assertNull(reader.open("gone.bin"))
        }
    }

    /** `maxEntryBytes` bounds what a read holds in memory, and an opened entry holds a piece. */
    @Test
    fun an_opened_entry_can_be_larger_than_the_limit_of_a_read() {
        val zip = ZipFixture.build(listOf(ZipFixture.Spec("s.bin", long), ZipFixture.Spec("d.bin", long, deflate = true)))
        val reader = ZipReader(zip, maxEntryBytes = 1000)
        for (name in reader.names) {
            assertNull(reader.read(name), name)
            assertContentEquals(long, whole(checkNotNull(reader.open(name))), name)
        }
    }

    @Test
    fun a_read_of_a_stored_entry_fetches_only_what_it_gives() {
        val big = ByteArray(8 * 1024 * 1024) { (it * 31).toByte() }
        val source = CountingSource(ZipFixture.build(listOf(ZipFixture.Spec("big.bin", big))))
        val entry = checkNotNull(ZipReader(source).open("big.bin"))
        val buffer = ByteArray(10_000)
        for (place in listOf(8_000_000, 100, 4_000_000)) {
            assertEquals(buffer.size, entry.read(place.toLong(), buffer, 0, buffer.size))
            assertContentEquals(big.copyOfRange(place, place + buffer.size), buffer)
        }
        assertTrue(source.fetched < 256 * 1024, "fetched ${source.fetched} bytes")
    }

    @Test
    fun an_entry_that_does_not_decode_does_not_open() {
        val zip = ZipFixture.build(listOf(ZipFixture.Spec("bad.bin", long, deflate = true, payload = ByteArray(50) { -1 })))
        assertNull(ZipReader(zip).open("bad.bin"))
    }
}
