package io.github.yuroyami.kitepdf

import io.github.yuroyami.archivekodec.security.PortableNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [PdfAttachment.portableFilename]: a name that Windows, macOS and Linux all accept (#1450). */
class PortableFileNameTest {

    private fun portable(name: String, mimeType: String? = null): String {
        val attachment = PdfAttachment("key", name, null, mimeType, null) { ByteArray(0) }
        assertEquals(name, attachment.filename)
        val result = attachment.portableFilename
        assertNull(PortableNames.problem(result), result)
        assertTrue('/' !in result && result.none { it.isISOControl() }, result)
        return result
    }

    @Test
    fun a_good_name_stays() {
        for (name in listOf("invoice.txt", "Bericht 2026 (final).pdf", "\u5831\u544A\u66F8.pdf", ".profile", "archive.tar.gz", "README")) assertEquals(name, portable(name))
    }

    @Test
    fun characters_that_windows_refuses_become_underscores() {
        assertEquals("report_ final_.txt", portable("report: final?.txt"))
        assertEquals("a_b_c_d_e_f.txt", portable("a<b>c\"d|e*f.txt"))
    }

    @Test
    fun reserved_names_get_an_underscore() {
        assertEquals("_CON.txt", portable("CON.txt"))
        assertEquals("_nul", portable("nul"))
        assertEquals("_LPT1.tar.gz", portable("LPT1.tar.gz"))
        assertEquals("_COM\u00B9.txt", portable("COM\u00B9.txt"))
        assertEquals("CONSOLE.txt", portable("CONSOLE.txt"))
        assertEquals("_CON", portable("C:\\CON."))
    }

    @Test
    fun a_dot_or_a_space_at_the_end_goes() {
        assertEquals("report.pdf", portable("report.pdf."))
        assertEquals("report.pdf", portable("report.pdf. . "))
        assertEquals("report", portable("  report..."))
    }

    @Test
    fun folders_go_in_both_directions() {
        assertEquals("passwd", portable("../../etc/passwd"))
        assertEquals("plan.dwg", portable("C:\\Users\\me\\plan.dwg"))
        assertEquals("c.txt", portable("a/b\\c.txt"))
        assertEquals("c.txt", portable("a\\b/c.txt"))
    }

    @Test
    fun control_characters_go() {
        assertEquals("a_b_c_d_.txt", portable("a\nb\u0000c\u007Fd\u0085.txt"))
        // Half a surrogate pair has no UTF-8 form.
        assertEquals("a_b.txt", portable("a" + charArrayOf(0xD83D.toChar()).concatToString() + "b.txt"))
        assertEquals("a_.txt", portable("a" + charArrayOf(0xDE00.toChar()).concatToString() + ".txt"))
    }

    @Test
    fun a_long_name_keeps_its_extension() {
        assertEquals("a".repeat(251) + ".pdf", portable("a".repeat(300) + ".pdf"))
        assertEquals("a".repeat(255), portable("a".repeat(300)))
        assertEquals("a".repeat(251) + ".pdf", portable("a".repeat(251) + ".pdf"))
        // Three bytes each: 83 of them and the extension have 253 bytes.
        assertEquals("\u5831".repeat(83) + ".pdf", portable("\u5831".repeat(300) + ".pdf"))
        // Four bytes each, and never half of one.
        val emoji = charArrayOf(0xD83D.toChar(), 0xDE00.toChar()).concatToString()
        assertEquals(emoji.repeat(62) + ".pdf", portable(emoji.repeat(100) + ".pdf"))
        // What follows a dot is not an extension when it is a sentence.
        assertEquals("a." + "b".repeat(253), portable("a." + "b".repeat(300)))
        // The cut can end after a dot.
        assertEquals("a".repeat(254), portable("a".repeat(254) + "." + "b".repeat(300)))
        // The underscore of a reserved name counts too.
        assertEquals("_CON." + "b".repeat(246) + ".txt", portable("CON." + "b".repeat(247) + ".txt"))
    }

    @Test
    fun an_empty_name_gets_the_extension_of_its_type() {
        assertEquals("attachment.bin", portable(""))
        assertEquals("attachment.bin", portable("  ", "application/x-unheard-of"))
        assertEquals("attachment.pdf", portable("", "application/pdf"))
        assertEquals("attachment.xml", portable("..", "text/xml"))
        assertEquals("attachment.txt", portable("folder/", "text/plain; charset=utf-8"))
        assertEquals("attachment.xml", portable(".", "application/atom+xml"))
    }
}
