package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.kitepdf.core.KiteByteSource
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The archive that the EPUB, CBZ and XPS writers build and change (#1373). */
class ZipPackageTest {

    private val hello = "hello zip".encodeToByteArray()
    private val long = ByteArray(4000) { (it % 251).toByte() }

    private fun ByteArray.holds(part: ByteArray): Boolean =
        (0..size - part.size).any { at -> part.indices.all { this[at + it] == part[it] } }

    private fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

    @Test
    fun new_parts_come_back_in_the_order_they_were_put() {
        val pkg = ZipPackage()
        pkg.put("b.txt", hello)
        pkg.put("a/long.bin", long)
        pkg.put("empty", ByteArray(0))
        pkg.put("first", hello, index = 0)
        val r = ZipReader(pkg.toByteArray(), strictCrc = true)
        assertEquals(listOf("first", "b.txt", "a/long.bin", "empty"), r.names.toList())
        assertContentEquals(hello, r.read("b.txt"))
        assertContentEquals(long, r.read("a/long.bin"))
        assertContentEquals(ByteArray(0), r.read("empty"))
        assertEquals(4, pkg.size)
    }

    @Test
    fun an_archive_without_parts_is_an_empty_archive() {
        assertEquals(emptySet(), ZipReader(ZipPackage().toByteArray()).names)
    }

    @Test
    fun a_stored_first_part_stands_where_ocf_asks_for_the_mimetype() {
        // OCF 3.3, 4.3: stored, no extra field, so that the type starts at byte 38 of the file.
        val pkg = ZipPackage()
        pkg.put("mimetype", "application/epub+zip".encodeToByteArray(), compress = false)
        pkg.put("x", long)
        val zip = pkg.toByteArray()
        assertEquals("mimetypeapplication/epub+zip", zip.copyOfRange(30, 58).decodeToString())
        assertEquals(0, zip.u16(6), "no flag, so no data descriptor")
        assertEquals(0, zip.u16(28), "no extra field")
    }

    @Test
    fun the_same_parts_give_the_same_bytes() {
        fun build() = ZipPackage().apply { put("a", long); put("b", hello) }.toByteArray()
        assertContentEquals(build(), build())
    }

    @Test
    fun a_part_that_deflating_does_not_shrink_is_stored() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()) + ByteArray(500)
        fun methodOf(bytes: ByteArray, compress: Boolean? = null) =
            ZipPackage().apply { put("a", bytes, compress) }.toByteArray().u16(8)
        assertEquals(8, methodOf(long))
        assertEquals(0, methodOf(hello), "nine bytes deflate to more")
        assertEquals(0, methodOf(png), "a PNG is compressed inside")
        assertEquals(8, methodOf(png, compress = true))
        assertEquals(0, methodOf(long, compress = false))
    }

    @Test
    fun an_untouched_entry_keeps_its_compressed_bytes() {
        // One stored block (RFC 1951, 3.2.4), which no encoder here writes for this text.
        val block = byteArrayOf(1, hello.size.toByte(), 0, hello.size.inv().toByte(), 0xFF.toByte()) + hello
        val base = ZipFixture.build(listOf(
            ZipFixture.Spec("keep", hello, deflate = true, payload = block),
            ZipFixture.Spec("change", long, deflate = true),
        ))
        val pkg = ZipPackage(ZipReader(base))
        pkg.put("change", hello)
        val saved = pkg.toByteArray()
        assertTrue(saved.holds(block))
        val r = ZipReader(saved, strictCrc = true)
        assertEquals(listOf("keep", "change"), r.names.toList())
        assertContentEquals(hello, r.read("keep"))
        assertContentEquals(hello, r.read("change"))
        assertTrue(pkg.isKept("keep"))
        assertFalse(pkg.isKept("change"))
    }

    @Test
    fun an_entry_that_does_not_decode_is_copied_as_it_is() {
        val base = ZipFixture.build(listOf(ZipFixture.Spec("bad", long, deflate = true, payload = byteArrayOf(-1, -1, -1, 7, 7)), ZipFixture.Spec("good", hello)))
        val reader = ZipReader(base)
        assertNull(reader.read("bad"))
        val pkg = ZipPackage(reader)
        pkg.remove("good")
        assertTrue(pkg.toByteArray().holds(byteArrayOf(-1, -1, -1, 7, 7)))
    }

    @Test
    fun an_entry_with_a_data_descriptor_gets_its_sizes_in_its_header() {
        val base = ZipFixture.build(listOf(ZipFixture.Spec("a", long, deflate = true, dataDescriptor = true)))
        val saved = ZipPackage(ZipReader(base)).toByteArray()
        assertEquals(0, saved.u16(6) and 0x08)
        assertEquals(long.size, saved.u16(22))
        assertContentEquals(long, ZipReader(saved, strictCrc = true).read("a"))
    }

    @Test
    fun an_entry_whose_sizes_stand_in_no_header_is_not_copied_as_an_empty_one() {
        val base = ZipFixture.build(listOf(ZipFixture.Spec("a", long, deflate = true, dataDescriptor = true, hideSizes = true)))
        assertContentEquals(long, ZipReader(base).read("a"))
        assertContentEquals(long, ZipReader(ZipPackage(ZipReader(base)).toByteArray(), strictCrc = true).read("a"))
    }

    @Test
    fun an_archive_with_zip64_records_can_be_changed() {
        val base = ZipFixture.build(listOf(ZipFixture.Spec("a", long, zip64Extra = true), ZipFixture.Spec("b", hello, zip64Extra = true)), zip64Eocd = true)
        val pkg = ZipPackage(ZipReader(base))
        pkg.put("c", hello)
        val r = ZipReader(pkg.toByteArray(), strictCrc = true)
        assertEquals(listOf("a", "b", "c"), r.names.toList())
        assertContentEquals(long, r.read("a"))
        assertContentEquals(hello, r.read("b"))
    }

    @Test
    fun an_archive_behind_other_bytes_can_be_changed() {
        val base = ByteArray(77) { 7 } + ZipFixture.build(listOf(ZipFixture.Spec("a", long, deflate = true), ZipFixture.Spec("b", hello)))
        val r = ZipReader(ZipPackage(ZipReader(base)).apply { remove("b") }.toByteArray(), strictCrc = true)
        assertEquals(setOf("a"), r.names)
        assertContentEquals(long, r.read("a"))
    }

    @Test
    fun parts_can_be_renamed_moved_and_taken_out() {
        val cp437 = byteArrayOf(0x82.toByte()) + ".png".encodeToByteArray()
        val base = ZipFixture.build(listOf(
            ZipFixture.Spec("e", hello, rawName = cp437), ZipFixture.Spec("a", long, deflate = true), ZipFixture.Spec("b", hello),
        ))
        val pkg = ZipPackage(ZipReader(base))
        assertEquals(listOf("\u00E9.png", "a", "b"), pkg.names)
        pkg.rename("\u00E9.png", "\u65E5.png")
        pkg.move("b", 0)
        assertTrue(pkg.remove("a"))
        assertFalse(pkg.remove("a"))
        assertNull(pkg.read("a"))
        assertContentEquals(hello, pkg.read("\u65E5.png"))
        val r = ZipReader(pkg.toByteArray(), strictCrc = true)
        assertEquals(listOf("b", "\u65E5.png"), r.names.toList())
        assertContentEquals(hello, r.read("\u65E5.png"))
        assertFailsWith<IllegalArgumentException> { pkg.rename("missing", "x") }
        assertFailsWith<IllegalArgumentException> { pkg.rename("b", "\u65E5.png") }
        assertFailsWith<IllegalArgumentException> { pkg.move("missing", 0) }
    }

    @Test
    fun a_name_that_is_not_a_plain_relative_path_is_refused() {
        val pkg = ZipPackage()
        for (name in listOf("", "/etc/passwd", "../up", "a/../../b", "a/./b", "a\\b", "c:/x", "a\u0000b", "a\nb", "x".repeat(65_536))) {
            assertFailsWith<IllegalArgumentException>(name.take(20)) { pkg.put(name, hello) }
        }
        pkg.put("a..b/c...", hello)
        pkg.put("a/12:30.txt", hello)
        assertEquals(2, pkg.size)
    }

    @Test
    fun bytes_can_come_from_a_function_or_a_source_when_they_are_needed() {
        var loads = 0
        val source = object : KiteByteSource {
            override val size: Long = long.size.toLong()
            // One short read after the other, as a socket gives them.
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                val n = minOf(length, 700, (size - position).toInt())
                long.copyInto(into, offset, position.toInt(), position.toInt() + n)
                return n
            }
        }
        val pkg = ZipPackage()
        pkg.put("loaded") { loads++; hello }
        pkg.put("streamed", source)
        assertEquals(0, loads)
        val r = ZipReader(pkg.toByteArray(), strictCrc = true)
        assertEquals(1, loads)
        assertContentEquals(hello, r.read("loaded"))
        assertContentEquals(long, r.read("streamed"))
        assertContentEquals(long, pkg.read("streamed"))
        assertContentEquals(long.copyOf(10), pkg.readPrefix("streamed", 10))
        assertContentEquals("hel".encodeToByteArray(), pkg.readPrefix("loaded", 3))
        assertNull(pkg.readPrefix("missing", 3))
    }

    @Test
    fun new_parts_carry_the_time_they_are_given_and_kept_ones_their_own() {
        val base = ZipPackage().apply { put("old", hello) }.toByteArray()
        assertEquals(0, base.u16(10))
        assertEquals((1 shl 5) or 1, base.u16(12), "1980-01-01")
        val pkg = ZipPackage(ZipReader(base))
        pkg.put("new", hello, index = 0)
        // 2026-12-24 09:30:42 UTC.
        val saved = pkg.toByteArray(modified = 1_798_104_642L)
        assertEquals((9 shl 11) or (30 shl 5) or 21, saved.u16(10))
        assertEquals((46 shl 9) or (12 shl 5) or 24, saved.u16(12))
        val second = 30 + 3 + hello.size
        assertEquals((1 shl 5) or 1, saved.u16(second + 12))
    }

    @Test
    fun the_package_can_be_written_twice() {
        val pkg = ZipPackage(ZipReader(ZipPackage().apply { put("a", long) }.toByteArray()))
        pkg.put("b", hello)
        assertContentEquals(pkg.toByteArray(), pkg.toByteArray())
        pkg.put("b", long)
        assertContentEquals(long, ZipReader(pkg.toByteArray()).read("b"))
    }

    private fun ByteArray.put32(at: Int, v: Long) { for (k in 0..3) this[at + k] = (v ushr (8 * k)).toByte() }

    /** Where the central directory record of each entry starts, in an archive without a comment. */
    private fun recordsOf(zip: ByteArray): List<Int> {
        val end = zip.size - 22
        var at = zip.u16(end + 16) or (zip.u16(end + 18) shl 16)
        return List(zip.u16(end + 10)) { at.also { at += 46 + zip.u16(at + 28) + zip.u16(at + 30) + zip.u16(at + 32) } }
    }

    /** An archive with [spec], whose name has four characters, and [others] more records that point at the same bytes. */
    private fun manyOnOne(spec: ZipFixture.Spec, others: Int): ByteArray {
        // The records of a real archive, with the entries behind them cut out.
        val zip = ZipFixture.build(listOf(spec) + List(others) { ZipFixture.Spec("p${it + 1}".padEnd(4, '_'), ByteArray(0)) })
        val records = recordsOf(zip)
        val directory = zip.copyOfRange(records[0], zip.size)
        val start = zip.u16(records[1] + 42) or (zip.u16(records[1] + 44) shl 16)
        for (r in records.drop(1)) zip.copyInto(directory, r - records[0] + 8, records[0] + 8, records[0] + 28)
        for (r in records) directory.put32(r - records[0] + 42, 0)
        directory.put32(directory.size - 6, start.toLong())
        return zip.copyOf(start) + directory
    }

    /** How many bytes a save of [zip] writes, and why it stopped, or null when it did not. */
    private fun written(zip: ByteArray): Pair<Long, String?> {
        var n = 0L
        val why = runCatching { ZipPackage(ZipReader(zip)).write({ _, _, length -> n += length }) }.exceptionOrNull()?.message
        return n to why
    }

    @Test
    fun many_records_on_one_entry_do_not_multiply_the_archive() {
        val zip = manyOnOne(ZipFixture.Spec("p0__", ByteArray(300_000) { (it * 31 + it / 251).toByte() }), 400)
        val reader = ZipReader(zip)
        assertEquals(401, reader.names.size)
        val (bytes, why) = written(zip)
        assertEquals(0, bytes, "a copy of each would take 120 MB, which the directory alone tells")
        assertTrue(why != null && "overlap" in why, "$why")
        // The parts that fit can still be saved.
        val pkg = ZipPackage(reader)
        for (name in pkg.names.drop(2)) pkg.remove(name)
        assertContentEquals(reader.read("p0__"), ZipReader(pkg.toByteArray(), strictCrc = true).read("p1__"))
    }

    @Test
    fun many_records_without_sizes_on_one_entry_do_not_multiply_the_archive() {
        // Only the decoder finds the end of such an entry, so it is written from its decoded bytes.
        val noise = Random(1).nextBytes(100_000)
        val zip = manyOnOne(ZipFixture.Spec("p0__", noise, deflate = true, dataDescriptor = true, hideSizes = true), 100)
        assertContentEquals(noise, ZipReader(zip).read("p7__"))
        val (bytes, why) = written(zip)
        assertTrue(bytes < 2 * zip.size + 1_300_000, "$bytes bytes out of ${zip.size}")
        assertTrue(why != null && "overlap" in why, "$why")
    }

    @Test
    fun a_shared_local_extra_field_does_not_multiply_the_archive() {
        // The record of the first entry gives it an extra field of 60,000 bytes, which the payload holds.
        val extra = 60_000
        val payload = ByteArray(4 + extra).apply { this[0] = 0x34; this[1] = 0x12; this[2] = (extra - 4).toByte(); this[3] = ((extra - 4) shr 8).toByte() }
        val zip = manyOnOne(ZipFixture.Spec("p0__", payload), 100)
        zip[28] = extra.toByte(); zip[29] = (extra shr 8).toByte()
        for (r in recordsOf(zip)) { zip.put32(r + 20, 4); zip.put32(r + 24, 4) }
        assertEquals(101, ZipReader(zip).names.size)
        val (bytes, why) = written(zip)
        assertTrue(bytes < 2 * zip.size + 1_300_000, "$bytes bytes out of ${zip.size}")
        assertTrue(why != null && "overlap" in why, "$bytes $why")
    }

    @Test
    fun a_few_names_for_one_entry_are_all_saved() {
        // As a tool that stores equal pages once writes them.
        val saved = ZipReader(ZipPackage(ZipReader(manyOnOne(ZipFixture.Spec("p0__", long), 9))).toByteArray(), strictCrc = true)
        assertEquals(10, saved.names.size)
        for (name in saved.names) assertContentEquals(long, saved.read(name), name)
    }
}
