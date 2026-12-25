package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.encodePng
import io.github.yuroyami.kitepdf.epub.EpubFixtures

/** Files for the tests that write books. */
internal object WriteFixtures {

    fun png(width: Int = 4, height: Int = 6, color: Int = 0xFF3366CC.toInt()): ByteArray =
        KiteRaster(width, height, IntArray(width * height) { color }).encodePng()

    /** A file that starts as a TrueType font does. */
    val font: ByteArray = byteArrayOf(0, 1, 0, 0) + ByteArray(2000) { (it * 7).toByte() }

    /** A file that starts as an MP3 does. */
    val mp3: ByteArray = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0) + ByteArray(800)

    const val SVG = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 50"><title>Map</title><rect width="100" height="50" fill="green"/><text x="5" y="20">Harbour</text></svg>"""

    fun builder(title: String = "The Kite"): EpubBuilder = EpubBuilder().metadata { this.title = title; language = "en"; modified = 1_700_000_000 }

    /** A small EPUB 2 book of three chapters, with an NCX, a guide and an obfuscated font. */
    fun epub2(): ByteArray {
        fun page(title: String, body: String) = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en"><head><title>$title</title><link rel="stylesheet" type="text/css" href="../css/main.css"/></head><body>
$body
</body></html>"""
        val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
    <dc:title>Old Book</dc:title>
    <dc:creator opf:role="aut" opf:file-as="Writer, Ada">Ada Writer</dc:creator>
    <dc:language>en</dc:language>
    <dc:identifier id="uid" opf:scheme="UUID">urn:uuid:00112233-4455-6677-8899-aabbccddeeff</dc:identifier>
    <meta name="calibre:series" content="Winds"/>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="css" href="css/main.css" media-type="text/css"/>
    <item id="font" href="fonts/a.ttf" media-type="application/x-font-ttf"/>
    <item id="pic" href="images/pic%C3%A9.png" media-type="image/png"/>
    <item id="c1" href="text/one.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="text/two.xhtml" media-type="application/xhtml+xml"/>
    <item id="c3" href="text/three.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine toc="ncx">
    <itemref idref="c1"/>
    <itemref idref="c2"/>
    <itemref idref="c3"/>
  </spine>
  <guide>
    <reference type="text" title="Start" href="text/two.xhtml"/>
  </guide>
</package>
"""
        val ncx = """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head>
    <meta name="dtb:uid" content="urn:uuid:00112233-4455-6677-8899-aabbccddeeff"/>
    <meta name="dtb:depth" content="2"/>
  </head>
  <docTitle><text>Old Book</text></docTitle>
  <navMap>
    <navPoint id="n1" playOrder="1"><navLabel><text>One</text></navLabel><content src="text/one.xhtml"/></navPoint>
    <navPoint id="n2" playOrder="2"><navLabel><text>Two</text></navLabel><content src="text/two.xhtml"/>
      <navPoint id="n3" playOrder="3"><navLabel><text>Part</text></navLabel><content src="text/two.xhtml#part"/></navPoint>
    </navPoint>
    <navPoint id="n4" playOrder="4"><navLabel><text>Three</text></navLabel><content src="text/three.xhtml"/></navPoint>
  </navMap>
</ncx>
"""
        val encryption = """<?xml version="1.0" encoding="UTF-8"?>
<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
  <enc:EncryptedData><enc:EncryptionMethod Algorithm="http://ns.adobe.com/pdf/enc#RC"/><enc:CipherData><enc:CipherReference URI="OPS/fonts/a.ttf"/></enc:CipherData></enc:EncryptedData>
</encryption>
"""
        return EpubFixtures.storedZip(
            listOf(
                "mimetype" to "application/epub+zip".encodeToByteArray(),
                "META-INF/container.xml" to PackageSkeleton.container("OPS/content.opf").encodeToByteArray(),
                "META-INF/encryption.xml" to encryption.encodeToByteArray(),
                "OPS/content.opf" to opf.encodeToByteArray(),
                "OPS/toc.ncx" to ncx.encodeToByteArray(),
                "OPS/css/main.css" to "@font-face { font-family: A; src: url(../fonts/a.ttf) }\np { font-family: A }\n".encodeToByteArray(),
                "OPS/fonts/a.ttf" to io.github.yuroyami.kitepdf.epub.Deobfuscate.adobe(font, "urn:uuid:00112233-4455-6677-8899-aabbccddeeff"),
                "OPS/images/pic\u00E9.png" to png(),
                "OPS/text/one.xhtml" to page("One", "<h1>One</h1><p>First. <a href=\"two.xhtml#part\">To part</a> and <a href=\"three.xhtml\">three</a>.</p><p><img src=\"../images/pic%C3%A9.png\" alt=\"A pic\"/></p>").encodeToByteArray(),
                "OPS/text/two.xhtml" to page("Two", "<h1>Two</h1><p>Second.</p><h2 id=\"part\">Part</h2><p>More.</p>").encodeToByteArray(),
                "OPS/text/three.xhtml" to page("Three", "<h1>Three</h1><p>Third.</p>").encodeToByteArray(),
            ),
        )
    }
}
