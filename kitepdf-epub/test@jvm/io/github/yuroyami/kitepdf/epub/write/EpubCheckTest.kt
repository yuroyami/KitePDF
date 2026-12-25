package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.difftest.EpubCheck
import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubIdentifier
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.EpubPageSpread
import io.github.yuroyami.kitepdf.epub.EpubSeries
import io.github.yuroyami.kitepdf.epub.orSkip
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** EPUBCheck finds nothing in a book of each kind that the builder makes, in an edited one, and in a converted one (#1375). */
class EpubCheckTest {

    private fun accept(what: String, book: ByteArray) {
        // For a look at the files with other tools.
        System.getenv("KITEPDF_KEEP_BOOKS")?.let { File(it).mkdirs(); File(it, "$what.epub").writeBytes(book) }
        assertEquals(emptyList(), EpubCheck.findings(book), what)
    }

    private val png get() = WriteFixtures.png()

    @Test
    fun a_reflowable_book_with_all_metadata_passes() {
        val book = WriteFixtures.builder().metadata {
            subtitle = "A Story"; titleSortName = "Kite, The"; alternateTitles = mapOf("ja" to "\u51E7")
            creators += EpubContributor("Ada Writer", role = "aut", sortName = "Writer, Ada", alternateNames = mapOf("ja" to "\u30A8\u30A4\u30C0"))
            creators += EpubContributor("\u05D0\u05D1\u05D2", role = "aut", language = "he", rightToLeft = true)
            contributors += EpubContributor("Tom Translator", role = "trl")
            identifiers += EpubIdentifier("9780000000002", "ISBN")
            series = EpubSeries("Winds", position = 2.0); description = "Wind & weather."; publisher = "House"; published = "2026-12"
            subjects += listOf("Fiction", "Wind"); rights = "Public domain"; source = "urn:isbn:9780000000003"
            accessibility {
                accessModes += "textual"; sufficientAccessModes += "textual"; features += "tableOfContents"; hazards += "none"
                summary = "Good."; conformsTo += "EPUB Accessibility 1.1 - WCAG 2.2 Level AA"; certifiedBy = "A Checker"
            }
            prefix("my", "https://example.com/vocab#"); meta("my:mood", "calm"); meta("schema:genre", "novel")
        }
            .stylesheet("css/book.css", "@font-face { font-family: Kite; src: url(../Kite.ttf) }\np { text-indent: 1em; background: url('../images/map%C3%A9.png') }")
            .font("Kite.ttf", WriteFixtures.font, obfuscate = true)
            .cover(png)
            .contentsPage()
            .chapter("One", "<h1 id=\"h\">One</h1><p>It was windy.&nbsp;<img src=\"images/map%C3%A9.png\" alt=\"map\"/> <a href=\"two.xhtml#t\">on</a> <a href=\"notes.xhtml\">note</a></p>") { type = "chapter" }
            .chapter("Two", "<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Two</title></head><body><p id=\"t\">Two</p><math xmlns=\"http://www.w3.org/1998/Math/MathML\"><mi>x</mi></math></body></html>") { name = "two.xhtml"; id = "two" }
            .chapter("Map", WriteFixtures.SVG)
            .textChapter("Plain", "One line\nand <another>.\n\n\nA paragraph & more.")
            .chapter("Notes", "<aside epub:type=\"footnote\"><p>Note.</p></aside><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\"/>") { name = "notes.xhtml"; linear = false; inContents = false }
            .resource("images/map\u00E9.png", png)
            .pageList(listOf(EpubNavEntry("i", "chapter-2.xhtml#h"), EpubNavEntry("1", "two.xhtml#t")))
            .landmark("endnotes", "Notes", "notes.xhtml")
            .build()
        accept("reflowable", book)
    }

    @Test
    fun a_fixed_layout_book_passes() {
        val b = WriteFixtures.builder().rendition(EpubLayout.PRE_PAGINATED).cover(png)
        for (i in 1..4) b.chapter("Page $i", "<p style=\"position: absolute; top: 10px\">$i</p>") { viewport(600, 800); pageSpread = if (i % 2 == 0) EpubPageSpread.LEFT else EpubPageSpread.RIGHT }
        accept("fixed", b.chapter("Map", WriteFixtures.SVG).chapter("After", "<p>Flows</p>") { layout = EpubLayout.REFLOWABLE }.build())
        accept("roll", WriteFixtures.builder().rendition(EpubLayout.ROLL).chapter("Strip", "<p>x</p>") { viewport(600, 800) }.build())
    }

    @Test
    fun a_right_to_left_and_a_vertical_book_pass() {
        accept("rtl", WriteFixtures.builder("\u05E2\u05E4\u05D9\u05E4\u05D5\u05DF").metadata { language = "he" }.rightToLeft().chapter("\u05D0", "<p dir=\"rtl\">\u05E8\u05D5\u05D7</p>").build())
        accept("vertical", WriteFixtures.builder("\u51E7").metadata { language = "ja" }.vertical().chapter("\u4E00", "<p>\u98A8</p>").build())
    }

    @Test
    fun a_book_with_a_narration_passes() {
        val book = WriteFixtures.builder().narration(narrator = "Vera Voice", activeClass = "lit", playbackActiveClass = "on")
            .chapter("One", "<p id=\"a\">A.</p><p id=\"b\">B.</p>") { narration = listOf(EpubNarrationClip("a", "sound/one.mp3", 0.0, 1.5), EpubNarrationClip("b", "sound/one.mp3", 1.5, 3.25)) }
            .chapter("Two", "<p id=\"a\">A.</p>") { narration = listOf(EpubNarrationClip("a", "sound/one.mp3", 3.25, 4.0)) }
            .resource("sound/one.mp3", WriteFixtures.mp3).build()
        accept("overlay", book)
        val editor = EpubDocument.open(book).edit()
        editor.removeChapter(1)
        editor.replaceChapter(0, "<p id=\"b\">B only.</p>")
        accept("overlay-edited", editor.save())
    }

    @Test
    fun a_book_with_scripts_and_a_remote_sound_passes() {
        accept(
            "scripts",
            WriteFixtures.builder().resource("run.js", "document.title = 'x'".encodeToByteArray())
                .chapter("One", "<p onclick=\"go()\">Click</p><form><input type=\"text\"/></form>") { scripts = listOf("run.js") }
                .chapter("Two", "<audio controls=\"controls\" src=\"https://example.com/a.mp3\">no sound</audio>").build(),
        )
    }

    @Test
    fun ugly_markup_from_an_author_passes() {
        accept("ugly", WriteFixtures.builder().chapter("One", FROM_AUTHOR).build())
    }

    @Test
    fun an_epub_2_book_passes_before_and_after_every_edit() {
        accept("v2", WriteFixtures.epub2())
        fun edit(what: String, change: EpubEditor.() -> Unit) = accept("v2-$what", EpubDocument.open(WriteFixtures.epub2()).edit().apply(change).save())
        edit("metadata") {
            metadata {
                title = "New"; subtitle = "Sub"; creators += EpubContributor("B", role = "ill", sortName = "BB"); identifier = "urn:uuid:11112222-3333-4444-5555-666677778888"
                publisher = "P"; published = "2026"; description = "D"; subjects += "S"; series = EpubSeries("X", 3.5); identifiers += EpubIdentifier("9780000000002", "ISBN")
            }
        }
        edit("plain-id") { metadata { identifier = "book-7" } }
        edit("cover") { setCover(png) }
        edit("remove") { removeChapter(1) }
        edit("move") { moveChapter(2, 0) }
        edit("rename") { renameResource("OPS/images/pic\u00E9.png", "OPS/art/p&q.png"); renameResource("OPS/text/two.xhtml", "OPS/deux.xhtml"); renameResource("OPS/fonts/a.ttf", "OPS/f/b.ttf") }
        edit("keep") { keepChapters(listOf(2)) }
        edit("add") {
            addChapter("Four", "<section><p>Four <mark>marked</mark></p></section><figure><img src=\"../images/pic%C3%A9.png\"/><figcaption>c</figcaption></figure>loose text")
            addChapter("Five", FROM_AUTHOR); addStylesheet("OPS/css/more.css", "p { color: red }")
        }
        edit("replace") { replaceChapter(1, "<p>No part any more</p>") }
        edit("pages") { pageList = listOf(EpubNavEntry("iv", "OPS/text/one.xhtml"), EpubNavEntry("5", "OPS/text/two.xhtml#part")); setLandmark("cover", "C", "OPS/text/one.xhtml") }
        edit("append-3") { appendChapters(EpubDocument.open(kinds())) }
    }

    /** A book of EPUB 3 with something of most kinds. */
    private fun kinds(): ByteArray = WriteFixtures.builder("Three").stylesheet("s.css", "p { color: green }").font("f.ttf", WriteFixtures.font, obfuscate = true)
        .chapter("One", "<section><p id=\"a:1\">Text <a href=\"#a:1\">self</a> <a href=\"two.xhtml\">two</a></p></section>") { narration = listOf(EpubNarrationClip("a:1", "m.mp3", 0.0, 1.0)) }
        .chapter("Two", "<p>Two</p>") { name = "two.xhtml" }.resource("m.mp3", WriteFixtures.mp3).cover(png).build()

    @Test
    fun an_epub_3_book_with_others_after_it_passes() {
        val editor = EpubDocument.open(kinds()).edit()
        editor.appendChapters(EpubDocument.open(WriteFixtures.epub2()))
        editor.appendChapters(EpubDocument.open(kinds()), title = "Again")
        editor.appendChapters(EpubDocument.open(WriteFixtures.builder("Fixed").rendition(EpubLayout.PRE_PAGINATED).chapter("P", "<p>x</p>") { viewport(10, 10) }.build()), listOf(0))
        accept("append", editor.save())
    }

    @Test
    fun converted_books_pass() {
        accept("text", EpubDocument.openText("Hello & <there>.\n\nNext\u0001 one.".encodeToByteArray(), title = "T").edit().save())
        accept("html", EpubDocument.openHtml(("<title>Ugly</title><body bgcolor=red text='#112233'>$UGLY").encodeToByteArray()) { if (it.endsWith("png")) png else if (it.endsWith("css")) CSS.encodeToByteArray() else null }.edit().save())
        accept("fb2", EpubDocument.openFb2(FB2.encodeToByteArray()).edit().save())
    }

    @Test
    fun converted_kindle_books_pass() {
        for (name in listOf("gutenberg-11-alice.mobi", "gutenberg-11-alice.azw3")) {
            val saved = EpubDocument.openMobi(corpus("mobi/$name")).edit().save()
            accept(name, saved)
        }
    }

    internal companion object {
        fun corpus(name: String): ByteArray {
            var d: File? = File(System.getProperty("user.dir")).absoluteFile
            while (d != null && !File(d, "corpus/$name").exists()) d = d.parentFile
            return d?.let { File(it, "corpus/$name") }.orSkip("corpus/$name").readBytes()
        }

        const val CSS = "<!-- p { color: red; ; bad } .1x { color: blue } @font-face { font-family: Q } td { width: } h1 { direction: rtl; margin: 0 } @media print { p { color: black } } -->"

        /** What real pages of the nineties do, and worse. */
        val UGLY = """
<link rel=stylesheet href=s.css><style>p { color: red; } .x { background: url(none.png) }</style>
<CENTER><FONT color=#ff0000 size=+2 face="Arial, Times New Roman">Big <b>bold <i>both</b> wrong</i></FONT></CENTER>
<p align=center>One<p>Two <div>block in p</div> after <ul><li>in p</ul> tail
<span>inline <h2 id=a>heading in span</h2> more <table><tr><td>t</table></span>
<li>loose item<li>another <dt>loose term<dd>loose def
<table border=2 cellpadding=5 cellspacing=0 width="80%" align=center bgcolor="ffeedd">text in table<caption align=bottom>cap<caption>cap2
<tr valign=top><td width=50% nowrap colspan=0 rowspan=x>a<td align=right height=20px bgcolor=yellow>b<th>h
<tfoot><tr><td>foot</tfoot><thead><tr><th>head</thead><tr><p>stray</p></table>
<ol type=A start=3><li value=5>x<ol><li>y</ol><p>para in li</ol><ul type=square>text<div>d</div></ul><ol></ol>
<dl><dd>no term<dt>t<p>x</p></dl><dl>only text</dl><dl><dt>a</dl>
<a name="b c">anchor</a><a name=a>dup</a><a href="#b c">to</a><a href="nowhere.html">gone</a><a href="#zz">none</a><a href="javascript:alert(1)">js</a><a href="http://x y/z|q">odd</a><a href=http://example.com/a?b=c&d=e>amp</a>
<a href="#a">outer <a href="#a">inner</a></a> <a href="#a"><div>block link</div></a>
<img src=pic.png><img src="pic.png" align=left hspace=4 border=0 width=50% height=10 alt='q"q'><img><img src=none.png alt=missing><img src="http://example.com/r.gif">
<hr size=3 width=50% noshade color=red><br clear=all><nobr>no</nobr><wbr><tt>tt</tt><big>b</big><strike>s</strike><acronym title=x>a</acronym><u>u</u>
<blink>x</blink><marquee>m</marquee><dir><li>d</dir><xmp>x&lt;y</xmp><o:p>word</o:p><foo-bar>c</foo-bar><unknown x=1>u<p>v</p></unknown>
<h1><p>p in h1</p></h1><b><p>p in b</p><h3>h in b</h3></b><p id="a b">id</p><p id=a>dup</p><p id="">empty</p><pre>pre <div>div</div></pre>
<form action=x><input type=text name=q><select><option>o</select><textarea>ta</textarea><button>go <div>d</div></button><label>l <label>k</label></label></form>
<figure><figcaption>one</figcaption><p>x</p><figcaption>two</figcaption></figure><details>no summary</details><details><p>x</p><summary>late</summary></details>
<ruby>x<rt>y</ruby><rt>loose</rt><address><h2>h</h2><p>p</p></address><header><footer>f</footer></header>
<svg viewbox="0 0 1 1" onload="x()"><LINEARGRADIENT id=g></LINEARGRADIENT><rect width=1 height=1 fill="url(#g)"/><foreignobject><p>x</p></foreignobject></svg>
<p lang="not a tag" style="color:red;;:x;direction:rtl" onclick="x" foo=bar hidden=no dir=up>attrs &nbsp;&eacute;&bogus;&#1; &#xFFFE; &lt;</p>
<script>alert("</p>")</script><noscript><p>ns</p></noscript><iframe src=x></iframe><object data=x.swf><param name=a><p>fallback</p></object><embed src=y>
<main>m</main><main>n</main><q cite=x>q</q><bdo>b</bdo><area shape=rect><map name=m><area shape=rect coords=0,0,1,1 href="#a"></map><video></video><audio src=z.mp3></audio>
<caption>c</caption><tr><td>loose cell<legend>l</legend><fieldset>f<legend>g</legend></fieldset><title>late title</title><meta name=x><base href=/>
"""

        /** [UGLY] without what leads nowhere, which the builder refuses and a conversion takes out. */
        val FROM_AUTHOR = UGLY.replace(Regex("url\\(none.png\\)"), "none").replace(Regex("\\b(src|href|data|cite|action)=\"?(?!\"?#[ab])(?!http://(x|example.com/a))[^ >\"]*\"?"), "")

        val FB2 = """<?xml version="1.0" encoding="UTF-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink"><description><title-info><genre>sf</genre>
<author><first-name>Ada</first-name><last-name>Writer</last-name></author><book-title>FB <![CDATA[&]]> Two</book-title><annotation><p>About <strong>it</strong>.</p></annotation><date>spring 1999</date><coverpage><image l:href="#c.png"/></coverpage><lang>e_n</lang>
<translator><first-name>Tom</first-name></translator><sequence name="Winds" number="2"/></title-info><publish-info><publisher>House</publisher><year>2001</year><isbn>9780000000002</isbn></publish-info></description>
<body><title><p>Main</p></title><epigraph><p>E</p><text-author>A</text-author></epigraph><section id="s 1"><title><p>First</p><p>line two</p></title><p>Text <a l:href="#n1" type="note">1</a> <a l:href="#gone">x</a> <emphasis>em</emphasis></p><empty-line/><poem><stanza><v>v1</v><v>v2</v></stanza></poem>
<table><tr><th>h</th><td colspan="2">c</td></tr></table><image l:href="#c.png"/><section><title><p>Inner</p></title><p>i</p></section></section><section><p>Untitled</p><cite><p>c</p></cite></section></body>
<body name="notes"><section id="n1"><title><p>1</p></title><p>Note</p></section></body><binary id="c.png" content-type="image/png">${java.util.Base64.getEncoder().encodeToString(WriteFixtures.png())}</binary></FictionBook>"""
    }
}
