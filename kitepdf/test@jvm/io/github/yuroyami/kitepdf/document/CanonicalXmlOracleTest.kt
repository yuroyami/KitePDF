package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalForm
import io.github.yuroyami.kitepdf.core.xml.XmlCanonicalizer
import io.github.yuroyami.kitepdf.core.xml.XmlInfoset
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.difftest.CorpusSelection
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
import io.github.yuroyami.kitepdf.difftest.orSkip
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The canonical form of the XML parts of the corpora equals that of libxml2, byte for byte (#1391, #1429). lxml runs
 * it for all of them in one process.
 */
class CanonicalXmlOracleTest {

    private class Part(val name: String, val bytes: ByteArray)

    /** lxml knows no Canonical XML 1.1, which gives the same as 1.0 for a whole document. */
    private val forms = mapOf(
        XmlCanonicalForm.Xml10 to "10", XmlCanonicalForm.Xml10WithComments to "10c", XmlCanonicalForm.Xml11 to "10", XmlCanonicalForm.Xml11WithComments to "10c",
        XmlCanonicalForm.Exclusive to "ex", XmlCanonicalForm.ExclusiveWithComments to "exc",
    )

    private fun books(): List<Part> {
        val books = CorpusSelection.repoCorpus("epub")?.listFiles()?.filter { it.extension == "epub" }?.sortedBy { it.name }.orSkip("the corpus")
        return books.flatMap { parts(it.name, it.readBytes()) }
    }

    private fun parts(archive: String, bytes: ByteArray): List<Part> {
        val zip = ZipReader(bytes)
        return zip.names.filter { it.substringAfterLast('.').lowercase() in EXTENSIONS }.mapNotNull { name -> zip.read(name)?.let { Part("$archive!$name", it) } }
    }

    /** The packages of XPS have parts in many namespaces, with prefixes that are used and that are not. */
    private fun packages(): List<Part> = listOf("public-joss-10604", "public-verapdf-ua1-form", "public-wikimedia-editing-arabic-wikipedia").flatMap { name ->
        val pdf = CorpusSelection.repoCorpus("pdf")?.let { File(it, "$name.pdf") }?.takeIf { it.isFile }.orSkip("$name.pdf of the corpus")
        parts("$name.xps", KiteDoc.open(pdf.readBytes()).convertTo(KiteDocFormat.Xps) { pages = listOf(0) })
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The SHA-256 of each canonical form that libxml2 gives for each of [parts], by the names of [forms], or why it refuses the part. */
    private fun libxml2(parts: List<Part>): List<Map<String, String>> {
        val python = Oracles.python("lxml.etree").orOracle("Python with lxml")
        val folder = File("build/canonical-xml").apply { mkdirs() }
        parts.forEachIndexed { i, part -> File(folder, "$i.xml").writeBytes(part.bytes) }
        val script = """
            |import hashlib, os, sys
            |from lxml import etree
            |forms = {"10": (False, False), "10c": (False, True), "ex": (True, False), "exc": (True, True)}
            |for i in range(int(sys.argv[2])):
            |    try:
            |        parser = etree.XMLParser(no_network=True, load_dtd=False, attribute_defaults=False, resolve_entities="internal", huge_tree=True)
            |        tree = etree.parse(os.path.join(sys.argv[1], str(i) + ".xml"), parser)
            |        print(*(k + "=" + hashlib.sha256(etree.tostring(tree, method="c14n", exclusive=e, with_comments=c)).hexdigest() for k, (e, c) in forms.items()))
            |    except Exception as failure:
            |        print("refused=" + "_".join(str(failure).split()))
        """.trimMargin()
        val run = Oracles.run(python.path, "-I", "-c", script, folder.path, "${parts.size}", timeoutSeconds = 180)
        assertEquals(0, run.exitCode, run.errors)
        return run.text.trim().lines().map { line -> line.split(' ').associate { it.substringBefore('=') to it.substringAfter('=') } }.also { assertEquals(parts.size, it.size) }
    }

    /** What is not the same in [parts] and in [theirs]. */
    private fun differences(parts: List<Part>, theirs: List<Map<String, String>>): List<String> = parts.zip(theirs).flatMap { (part, expected) ->
        val document = runCatching { XmlInfoset.parse(part.bytes) }
        val refused = expected["refused"]
        if (refused != null || document.isFailure) {
            return@flatMap if (refused != null && document.isFailure) emptyList() else listOf("${part.name}: libxml2 says ${refused ?: "nothing"}, KitePDF ${document.exceptionOrNull() ?: "nothing"}")
        }
        forms.filter { (form, name) -> sha256(XmlCanonicalizer.canonicalize(document.getOrThrow(), form)) != expected[name] }.map { "${part.name}: ${it.key}" }
    }

    @Test
    fun the_xml_of_the_corpora_has_the_canonical_form_of_libxml2() {
        val parts = books() + packages()
        assertTrue(parts.size > 1_000, "only ${parts.size} parts")
        val theirs = libxml2(parts)
        assertEquals(emptyList(), theirs.mapIndexedNotNull { i, found -> found["refused"]?.let { "${parts[i].name}: $it" } }, "libxml2 refuses a part, so it is not compared")
        assertEquals(emptyList(), differences(parts, theirs))
    }

    /** Parts whose text is not what the other side read: one letter, one more space in a text, one comment. And one that is no XML. */
    @Test
    fun a_part_that_differs_is_found() {
        val good = Part("good", "<?xml version='1.0'?><a b='1' xmlns:n='urn:u'><!--c--><n:d>text</n:d>&#13;</a>".encodeToByteArray())
        fun with(from: String, to: String) = Part(to, good.bytes.decodeToString().replace(from, to).encodeToByteArray())
        val changed = listOf(with("text", "tExt"), with("text", " text"), with("<!--c-->", "<!--x-->"), with("</a>", "</b>"))
        val theirs = libxml2(List(changed.size) { good })
        assertEquals(emptyList(), differences(listOf(good), theirs.take(1)))
        val found = differences(changed, theirs)
        for (part in changed) assertTrue(found.any { it.startsWith(part.name + ": ") }, "${part.name} is not in $found")
        // Order of attributes and the way of the quotes are no difference.
        assertEquals(emptyList(), differences(listOf(with("<a b='1' xmlns:n='urn:u'>", "<a xmlns:n=\"urn:u\"   b=\"1\">")), theirs.take(1)))
    }

    private companion object {
        val EXTENSIONS = setOf("xhtml", "html", "htm", "xml", "opf", "ncx", "svg", "smil", "pls", "rels", "fdseq", "fdoc", "fpage", "struct", "frag")
    }
}
