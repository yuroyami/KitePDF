package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.document.KiteDocFormat
import io.github.yuroyami.kitepdf.epub.EpubDocument
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** `KiteDoc` sniffs and opens a Windows help file (#1448). */
class KiteDocChmTest {

    private val manual: ByteArray = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .map { File(it, "kitepdf-epub/testResources@jvm/chm/manual.chm") }.firstOrNull { it.exists() }.let { assertNotNull(it).readBytes() }

    @Test
    fun a_help_file_opens_by_its_first_bytes() {
        assertEquals(KiteDocFormat.Chm, KiteDoc.formatOf(manual))
        assertEquals("Справка", assertIs<EpubDocument>(KiteDoc.open(manual)).metadata.title)
        assertIs<EpubDocument>(KiteDoc.open(manual, KiteDocFormat.Chm))
    }

    @Test
    fun a_damaged_one_is_a_format_failure() {
        assertFailsWith<KiteFormatException> { KiteDoc.open(manual.copyOf(300)) }
    }
}
