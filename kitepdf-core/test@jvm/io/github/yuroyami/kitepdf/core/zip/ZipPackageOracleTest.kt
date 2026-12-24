package io.github.yuroyami.kitepdf.core.zip

import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** What [ZipPackage] writes, read by the JDK: once from the central directory, and once as a stream of local headers. */
class ZipPackageOracleTest {

    private fun checkWithJdk(zip: ByteArray, expected: Map<String, ByteArray>) {
        val file = File.createTempFile("kite", ".zip").apply { deleteOnExit(); writeBytes(zip) }
        ZipFile(file).use { z ->
            assertEquals(expected.keys.toList(), z.entries().asSequence().map { it.name }.toList())
            for ((name, bytes) in expected) assertContentEquals(bytes, z.getInputStream(z.getEntry(name)).readBytes(), name)
        }
        val streamed = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                streamed[e.name] = z.readBytes()
            }
        }
        assertEquals(expected.keys.toList(), streamed.keys.toList())
        for ((name, bytes) in expected) assertContentEquals(bytes, streamed[name], name)
        file.delete()
    }

    @Test
    fun the_jdk_reads_new_and_copied_parts() {
        val text = "The quick brown fox. ".repeat(500).encodeToByteArray()
        val noise = ByteArray(10_000).also { java.util.Random(1).nextBytes(it) }
        val first = ZipPackage().apply { put("mimetype", "x/y".encodeToByteArray(), compress = false); put("t\u00EAte/\u65E5.txt", text); put("noise", noise) }.toByteArray()
        checkWithJdk(first, linkedMapOf("mimetype" to "x/y".encodeToByteArray(), "t\u00EAte/\u65E5.txt" to text, "noise" to noise))
        val pkg = ZipPackage(ZipReader(first)).apply { put("noise", text); put("more", noise); rename("t\u00EAte/\u65E5.txt", "plain.txt") }
        checkWithJdk(pkg.toByteArray(), linkedMapOf("mimetype" to "x/y".encodeToByteArray(), "plain.txt" to text, "noise" to text, "more" to noise))
    }

    @Test
    fun an_archive_that_the_jdk_streamed_can_be_changed() {
        // ZipOutputStream leaves the sizes to data descriptors.
        val out = java.io.ByteArrayOutputStream()
        val text = "Down the rabbit hole. ".repeat(200).encodeToByteArray()
        java.util.zip.ZipOutputStream(out).use { z ->
            z.setComment("a comment")
            z.putNextEntry(java.util.zip.ZipEntry("a").apply { comment = "of an entry" }); z.write(text); z.closeEntry()
            z.putNextEntry(java.util.zip.ZipEntry("b")); z.write(text); z.closeEntry()
        }
        val saved = ZipPackage(ZipReader(out.toByteArray())).apply { remove("b"); put("c", text) }.toByteArray()
        checkWithJdk(saved, linkedMapOf("a" to text, "c" to text))
        val file = File.createTempFile("kite", ".zip").apply { deleteOnExit(); writeBytes(saved) }
        ZipFile(file).use { z ->
            assertEquals("a comment", z.comment)
            assertEquals("of an entry", z.getEntry("a").comment)
        }
        file.delete()
    }

    @Test
    fun more_parts_than_the_first_zip_could_count_go_into_zip64_records() {
        val pkg = ZipPackage()
        for (i in 0 until 65_600) pkg.put("p/$i", byteArrayOf(i.toByte()))
        val zip = pkg.toByteArray()
        val file = File.createTempFile("kite", ".zip").apply { deleteOnExit(); writeBytes(zip) }
        ZipFile(file).use { z ->
            assertEquals(65_600, z.size())
            assertContentEquals(byteArrayOf(65_599.toByte()), z.getInputStream(z.getEntry("p/65599")).readBytes())
        }
        file.delete()
        val again = ZipPackage(ZipReader(zip, maxEntries = 70_000)).apply { remove("p/7") }
        assertEquals(65_599, ZipReader(again.toByteArray(), maxEntries = 70_000).names.size)
    }
}
