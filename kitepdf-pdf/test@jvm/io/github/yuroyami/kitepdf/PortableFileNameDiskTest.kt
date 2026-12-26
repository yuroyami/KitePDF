package io.github.yuroyami.kitepdf

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** The file system of the machine that runs the test accepts each [PdfAttachment.portableFilename] (#1450). */
class PortableFileNameDiskTest {

    @Test
    fun each_name_makes_a_file() {
        // ASCII only, because a JVM without a UTF-8 locale refuses every other path. PortableFileNameTest has the rest.
        val names = listOf(
            "report: final?.txt", "CON.txt", "nul", "report.pdf.", "../../etc/passwd", "a\\b/c.txt", "a\nb\u0000c.txt",
            "a".repeat(300) + ".pdf", "", "..", "a<b>c\"d|e*f.txt",
        )
        val folder = Files.createTempDirectory("kitepdf-names")
        try {
            for (name in names) {
                val saveAs = PdfAttachment("key", name, null, "text/plain", null) { ByteArray(0) }.portableFilename
                val file = Files.write(folder.resolve(saveAs), byteArrayOf(1))
                try {
                    assertEquals(folder, file.parent, saveAs)
                    // Windows drops a dot at the end and opens a device for a reserved name, so ask for the name back.
                    assertEquals(listOf(saveAs), folder.toFile().list()!!.toList())
                } finally {
                    Files.delete(file)
                }
            }
        } finally {
            Files.delete(folder)
        }
    }
}
