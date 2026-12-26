package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.kitepdf.core.KiteByteTarget
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A ZIP that is changed in place (#1441). */
class ZipInPlaceTest {

    /** A file in memory. With [room] it takes that many more bytes and then fails, as a full disk does. */
    private class Target(var bytes: ByteArray, var room: Int = Int.MAX_VALUE) : KiteByteTarget {
        override val size: Long get() = bytes.size.toLong()

        override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) {
            val n = minOf(length, room)
            val end = position.toInt() + n
            if (end > this.bytes.size) this.bytes = this.bytes.copyOf(end)
            bytes.copyInto(this.bytes, position.toInt(), offset, offset + n)
            room -= n
            if (n < length) throw IllegalStateException("the disk is full")
        }

        override fun truncate(size: Long) { bytes = bytes.copyOf(size.toInt()) }
    }

    private val big = Random(1).nextBytes(50_000)
    private val old = ZipPackage().apply {
        put("mimetype", "application/epub+zip".encodeToByteArray(), compress = false)
        put("a.bin", big)
        put("b.txt", "old text".encodeToByteArray())
        put("c.txt", "gone soon".encodeToByteArray())
    }.toByteArray()

    private fun change(from: ByteArray = old) = ZipPackage(ZipReader(from)).apply {
        put("mimetype", "application/epub+zip".encodeToByteArray(), compress = false, index = 0)
        put("b.txt", "new text".encodeToByteArray())
        put("d.txt", "added".encodeToByteArray())
        remove("c.txt")
    }

    @Test
    fun the_old_bytes_stay_and_only_the_changes_are_written() {
        val target = Target(old)
        change().writeInPlace(target)
        assertContentEquals(old, target.bytes.copyOf(old.size), "every byte that was there")
        assertTrue(target.bytes.size - old.size < 600, "${target.bytes.size - old.size} bytes written")
        val zip = ZipReader(target.bytes, strictCrc = true)
        assertEquals(listOf("mimetype", "a.bin", "b.txt", "d.txt"), zip.names.toList())
        assertContentEquals(big, zip.read("a.bin"))
        assertEquals("new text", zip.readText("b.txt"))
        assertEquals("added", zip.readText("d.txt"))
        assertNull(zip.read("c.txt"))
        // The same content as a whole save, which drops what is not listed.
        val whole = ZipReader(change().toByteArray())
        for (name in whole.names) assertContentEquals(whole.read(name), zip.read(name), name)
        assertContentEquals(whole.names.toList(), zip.names.toList())
    }

    @Test
    fun it_can_be_changed_again_and_again() {
        var bytes = old
        for (i in 0 until 5) {
            val target = Target(bytes)
            ZipPackage(ZipReader(bytes)).apply { put("b.txt", "text $i".encodeToByteArray()) }.writeInPlace(target)
            bytes = target.bytes
            assertEquals("text $i", ZipReader(bytes).readText("b.txt"))
        }
        assertEquals(4, ZipReader(bytes).names.size)
        assertTrue(ZipPackage(ZipReader(bytes)).toByteArray().size <= old.size, "a whole save drops the old texts")
    }

    @Test
    fun a_renamed_part_is_copied_under_its_new_name() {
        val target = Target(old)
        ZipPackage(ZipReader(old)).apply { rename("a.bin", "z.bin") }.writeInPlace(target)
        val zip = ZipReader(target.bytes, strictCrc = true)
        assertContentEquals(big, zip.read("z.bin"))
        assertNull(zip.entry("a.bin"))
    }

    @Test
    fun a_write_that_fails_at_any_step_leaves_the_old_file() {
        val needs = Target(old).also { change().writeInPlace(it) }.bytes.size - old.size
        for (room in 0 until needs) {
            val target = Target(old, room)
            assertFailsWith<IllegalStateException> { change().writeInPlace(target) }
            assertContentEquals(old, target.bytes, "after $room bytes")
        }
    }

    @Test
    fun a_file_that_a_crash_left_half_written_still_reads() {
        // Nothing took the write back. The old list is no longer at the end, and the files are found without it.
        val whole = Target(old).also { change().writeInPlace(it) }.bytes
        for (length in old.size + 1 until whole.size) {
            val zip = ZipReader(whole.copyOf(length))
            assertContentEquals(big, zip.read("a.bin"), "at $length")
            assertEquals(listOf("old text", "gone soon"), listOf(zip.readText("b.txt"), zip.readText("c.txt")), "as before the change, at $length")
        }
        // A change with more bytes than the search for the end record covers.
        val more = Target(old).also { ZipPackage(ZipReader(old)).apply { put("b.txt", Random(2).nextBytes(200_000)) }.writeInPlace(it) }.bytes
        for (length in listOf(old.size + 100_000, old.size + 199_000, more.size - 1)) {
            val zip = ZipReader(more.copyOf(length))
            assertTrue(zip.isCutOff, "at $length")
            assertEquals("old text", zip.readText("b.txt"), "at $length")
        }
    }

    @Test
    fun what_cannot_change_in_place_is_refused_before_a_byte_is_written() {
        val other = Target(old + 0)
        assertFailsWith<IllegalStateException> { change().writeInPlace(other) }
        assertEquals(old.size + 1, other.bytes.size)
        val cut = old.copyOf(old.size - 30)
        assertTrue(ZipReader(cut).isCutOff)
        assertFailsWith<IllegalStateException> { change(cut).writeInPlace(Target(cut)) }
        assertFailsWith<IllegalStateException> { ZipPackage().writeInPlace(Target(old)) }
        // The number of the disk that the end record is on: a split archive.
        val split = old.copyOf().also { it[old.size - 22 + 4] = 1 }
        assertNull(readZipDirectory(split.size.toLong()) { at, length -> split.copyOfRange(at.toInt(), at.toInt() + length) })
    }
}
