package io.github.yuroyami.kitepdf.svg

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A property that the renderer reads and `SvgStyles.PROPERTIES` misses stops working in every file with a style sheet (#1357). */
class SvgPropertyListTest {
    private val repo = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .first { File(it, "kitepdf-svg/src/io/github/yuroyami/kitepdf/svg").isDirectory }

    @Test
    fun the_cascade_knows_every_property_the_renderer_reads() {
        val sources = File(repo, "kitepdf-svg/src/io/github/yuroyami/kitepdf/svg")
        val read = Regex("""(?:styleOrAttr\([^()",]+,|declaration\((?:stop,)?|styles\.value\([^()",]+,|markerFor\(el,)\s*"([a-zA-Z-]+)"""")
        val names = sources.listFiles()!!.filter { it.extension == "kt" }
            .flatMap { f -> read.findAll(f.readText()).map { it.groupValues[1] } }.toSet()
        assertTrue(names.size > 30 && "marker-end" in names && "stop-color" in names, "the scan finds the reads: $names")
        assertEquals(emptySet(), names - SvgStyles.PROPERTIES)
    }

    /** The EPUB cascade hands an inline SVG the properties of its own copy of the list. */
    @Test
    fun the_epub_cascade_passes_on_the_same_properties() {
        val source = File(repo, "kitepdf-epub/src/io/github/yuroyami/kitepdf/epub/css/StyleResolver.kt").readText()
        val list = source.substringAfter("val SVG_PROPERTIES = setOf(").substringBefore(")")
        assertEquals(SvgStyles.PROPERTIES, Regex("\"([a-z-]+)\"").findAll(list).map { it.groupValues[1] }.toSet())
    }
}
