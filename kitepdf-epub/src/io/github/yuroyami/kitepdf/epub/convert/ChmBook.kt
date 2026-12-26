package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.epub.EpubFormatException
import io.github.yuroyami.kitepdf.epub.HtmlParser
import io.github.yuroyami.kitepdf.epub.script.WhatwgEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * A Windows help file as a book (#1448): its HTML pages in the order of the table of contents, then the pages
 * that the contents do not name, with their pictures and style sheets.
 */
internal object ChmBook {

    fun convert(bytes: ByteArray): ByteArray = Reader(ChmFile(bytes)).convert()

    private class Reader(private val file: ChmFile) {
        private val system = file.read("#SYSTEM") ?: ByteArray(0)

        /** The code page of the pages that do not name theirs, which is that of the language of the file. */
        private val language = (systemEntry(LANGUAGE)?.takeIf { it.size >= 4 }?.let { u16(it, 0) } ?: file.language) and 0xFFFF
        private val codePage = codePageOf(language)

        /** The name of the file itself without its extension, which its links to its own pages may give. */
        private val ownName = systemText(COMPILED)?.lowercase()

        init { file.rename { name -> codePage?.takeIf { it in EAST_ASIAN }?.let { WhatwgEncoding.decode(name, it) } ?: decode(name) } }

        fun convert(): ByteArray {
            val pages = file.names.filter(::isPage)
            if (pages.isEmpty()) throw EpubFormatException("the help file has no HTML pages", KiteFailureReason.Unsupported)
            val contents = contents()
            val order = LinkedHashSet<String>()
            // The page that the help window shows first, when the contents leave it out.
            val listed = LinkedHashSet<String>()
            fun list(nodes: List<Node>) { for (n in nodes) { n.href?.substringBefore('#')?.takeIf(::isPage)?.let(listed::add); list(n.children) } }
            list(contents)
            systemText(TOPIC)?.let { file.nameOf(clean(it)) }?.takeIf { isPage(it) && it !in listed }?.let(order::add)
            order += listed
            order += pages
            val title = systemText(TITLE) ?: "Untitled"
            val book = BookPackager(title, languageTag(language))
            val files = ArrayList<BookPackager.Later>()
            for (name in order) {
                files += BookPackager.Later(name, "text/html", isChapter = true) { file.read(name)?.let { BookPackager.marked(relink(decode(it), name)) } }
            }
            for (name in file.names) if (name !in order && !isInternal(name)) {
                val type = HtmlBook.mediaTypeOf(name)
                files += BookPackager.Later(name, type, isChapter = false) { file.read(name)?.let { if (type == "text/css") relinkCss(decode(it), name).encodeToByteArray() else it } }
            }
            contents.mapNotNull(::entryOf).forEach(book::nav)
            return book.buildLarge(files) ?: throw EpubFormatException("the help file is damaged: none of its pages can be read", KiteFailureReason.Damaged)
        }

        /** The text of [data]. The Chinese, Japanese and Korean code pages, which #532 brought for scripts, have more than one byte to a letter. */
        private fun decode(data: ByteArray): String {
            val named = TextEncoding.encodingOf(data)?.let(WhatwgEncoding::forLabel)
            val encoding = if (named != null) named.takeIf { it in EAST_ASIAN }
                else codePage?.takeIf { it in EAST_ASIAN && runCatching { data.decodeToString(throwOnInvalidSequence = true) }.isFailure }
            return if (encoding != null) WhatwgEncoding.decode(data, encoding) else TextEncoding.decode(data, codePage)
        }

        /* ── the table of contents ───────────────────────────────────── */

        private class Node(val label: String, val href: String?) { val children = ArrayList<Node>() }

        /** The entries of the `.hhc` file, which is HTML: a list for each level, and an `object` with the label and the page for each entry. */
        private fun contents(): List<Node> {
            val name = systemText(CONTENTS)?.let { file.nameOf(clean(it)) } ?: file.names.firstOrNull { it.endsWith(".hhc", ignoreCase = true) } ?: return emptyList()
            val data = file.read(name) ?: return emptyList()
            val roots = ArrayList<Node>()
            // The entries of each open level. The last entry of a level takes the list that follows it.
            val open = arrayListOf(roots)
            fun walk(el: KiteXmlNode.Element) {
                if (el.tag == "object" && el.attrs["type"].equals("text/sitemap", ignoreCase = true)) {
                    val params = HashMap<String, String>()
                    fun collect(e: KiteXmlNode.Element) {
                        for (c in e.children) if (c is KiteXmlNode.Element) {
                            if (c.tag == "param") params.getOrPut(c.attrs["name"].orEmpty().trim().lowercase()) { c.attrs["value"].orEmpty().trim() }
                            collect(c)
                        }
                    }
                    collect(el)
                    val label = params["name"].orEmpty()
                    val href = params["local"]?.let { address(it, name) ?: address(it, "") }
                    if (label.isNotEmpty() || href != null) open.last() += Node(label.ifEmpty { href!! }, href)
                    return
                }
                val isList = el.tag == "ul" && open.size < MAX_LEVELS
                if (isList) open += open.last().lastOrNull()?.children ?: open.last()
                for (c in el.children) if (c is KiteXmlNode.Element) walk(c)
                if (isList) open.removeAt(open.lastIndex)
            }
            walk(HtmlParser.parse(decode(data), html = true, maxDepth = 3 * MAX_LEVELS))
            return roots
        }

        /** An entry without a page, a chapter that only holds others, goes to the first page under it. */
        private fun entryOf(node: Node): BookPackager.NavEntry? {
            val children = node.children.mapNotNull(::entryOf)
            val href = node.href?.let(::url) ?: children.firstOrNull()?.href ?: return null
            return BookPackager.NavEntry(node.label, href, children)
        }

        /* ── addresses ───────────────────────────────────────────────── */

        /** Writes the addresses of [html], the page at [name], as the names of the files that they mean. */
        private fun relink(html: String, name: String): String = eachTag(html) { tag ->
            ADDRESS.replace(tag) { m ->
                val quoted = m.groupValues[2]
                val value = quoted.trim('"', '\'')
                val to = address(value.replace("&amp;", "&"), name) ?: return@replace m.value
                m.groupValues[1] + "\"" + BookPackager.attr(relative(to, name)) + "\""
            }
        }

        private fun relinkCss(css: String, name: String): String = CSS_URL.replace(css) { m ->
            val to = address((m.groupValues[1] + m.groupValues[2]).trim('"', '\''), name) ?: return@replace m.value
            "url(\"" + relative(to, name) + "\")"
        }

        /** The file and the fragment that [address] means on the page at [from], or null when it leads out of the file or nowhere. */
        private fun address(address: String, from: String): String? {
            // `ms-its:manual.chm::/page.htm` and `mk:@MSITStore:manual.chm::/page.htm` name a page of a help file.
            val inside = address.substringAfter("::", "")
            if (inside.isNotEmpty() && ownName != null && STORE.containsMatchIn(address)) {
                val other = address.substringBefore("::").substringAfterLast(':').substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
                if (other.isNotEmpty() && !other.equals(ownName, ignoreCase = true)) return null
            }
            val plain = (if (inside.isNotEmpty() && STORE.containsMatchIn(address)) "/" + inside.removePrefix("/") else address).trim().replace('\\', '/')
            if (plain.isEmpty() || plain.startsWith("#") || SCHEME.containsMatchIn(plain) || plain.startsWith("//")) return null
            val path = plain.substringBefore('#').substringBefore('?')
            val fragment = plain.substringAfter('#', "")
            val folder = if (path.startsWith("/")) "" else from.substringBeforeLast('/', "")
            val parts = ArrayList<String>()
            for (part in (if (folder.isEmpty()) path else "$folder/$path").split('/')) when (part) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts += part
            }
            val joined = parts.joinToString("/")
            val file = file.nameOf(joined) ?: file.nameOf(unescape(joined)) ?: return null
            return if (fragment.isEmpty()) file else "$file#$fragment"
        }

        private fun clean(path: String): String = path.replace('\\', '/').removePrefix("/")

        /** [to], a file with an optional fragment, as an address on the page at [from]. */
        private fun relative(to: String, from: String): String = "../".repeat(from.count { it == '/' }) + url(to)

        /* ── the #SYSTEM file ────────────────────────────────────────── */

        /** The entry [code] of `#SYSTEM`: after a version of 4 bytes, each has a code, a length and its data. */
        private fun systemEntry(code: Int): ByteArray? {
            var at = 4
            while (at + 4 <= system.size) {
                val length = u16(system, at + 2)
                if (at + 4 + length > system.size) return null
                if (u16(system, at) == code) return system.copyOfRange(at + 4, at + 4 + length)
                at += 4 + length
            }
            return null
        }

        private fun systemText(code: Int): String? {
            val data = systemEntry(code) ?: return null
            val end = data.indexOf(0).let { if (it < 0) data.size else it }
            return decode(data.copyOf(end)).trim().ifEmpty { null }
        }
    }

    private fun isPage(name: String): Boolean = !isInternal(name) && name.substringAfterLast('.', "").lowercase().let { it == "htm" || it == "html" || it == "xhtml" }

    /** The files of the help window itself: its tables, its contents and its index. */
    private fun isInternal(name: String): Boolean =
        name.isEmpty() || name[0] == '#' || name[0] == '$' || name.startsWith("::") || name.substringAfterLast('.', "").lowercase().let { it == "hhc" || it == "hhk" }

    /**
     * [html] with each start tag as [change] makes it. A `>` inside a quoted value does not end a tag. A text without the
     * end of a tag or of a quote is read once and no more, however often one starts.
     */
    private fun eachTag(html: String, change: (String) -> String): String {
        val out = StringBuilder(html.length + 64)
        var done = 0
        var at = html.indexOf('<')
        var noDouble = false
        var noSingle = false
        while (at >= 0) {
            val first = html.getOrElse(at + 1) { ' ' }
            if (first !in 'a'..'z' && first !in 'A'..'Z') { at = html.indexOf('<', at + 1); continue }
            var i = at + 2
            var last = ' '
            while (i < html.length && html[i] != '>') {
                val c = html[i]
                if (last == '=' && (c == '"' && !noDouble || c == '\'' && !noSingle)) {
                    val close = html.indexOf(c, i + 1)
                    if (close >= 0) i = close else if (c == '"') noDouble = true else noSingle = true
                }
                if (!c.isWhitespace()) last = c
                i++
            }
            if (i >= html.length) break
            out.append(html, done, at).append(change(html.substring(at, i + 1)))
            done = i + 1
            at = html.indexOf('<', done)
        }
        return if (done == 0) html else out.append(html, done, html.length).toString()
    }

    private fun url(name: String): String = buildString(name.length) {
        val fragment = name.indexOf('#').let { if (it < 0) name.length else it }
        for ((i, c) in name.withIndex()) when {
            c == ' ' -> append("%20")
            c == '%' && i < fragment -> append("%25")
            c == '"' -> append("%22")
            else -> append(c)
        }
    }

    /** [s] with each `%` and two hexadecimal digits as the byte that they mean, read as UTF-8. */
    private fun unescape(s: String): String {
        if ('%' !in s) return s
        val from = s.encodeToByteArray()
        val out = ByteArray(from.size)
        var n = 0
        var i = 0
        while (i < from.size) {
            val hex = if (from[i] == '%'.code.toByte() && i + 2 < from.size) from.decodeToString(i + 1, i + 3).toIntOrNull(16) else null
            out[n++] = if (hex != null) { i += 3; hex.toByte() } else from[i++]
        }
        return out.decodeToString(0, n)
    }

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    /** The encoding of a page that does not name its own, by the Windows code page of [lcid]. */
    private fun codePageOf(lcid: Int): String? = when (lcid) {
        // Taiwan, Hong Kong and Macao write traditional characters.
        0x0404, 0x0C04, 0x1404 -> "Big5"
        // Serbian, Azeri and Uzbek have a Cyrillic form beside the Latin one.
        0x0C1A, 0x1C1A, 0x201A, 0x281A, 0x301A, 0x082C, 0x0843 -> "windows-1251"
        else -> LANGUAGES[lcid and 0x3FF]?.second
    }

    private fun languageTag(lcid: Int): String? = when (lcid) {
        // Croatian, Serbian and Bosnian are one language to Windows.
        0x0C1A, 0x081A, 0x181A, 0x1C1A, 0x241A, 0x281A, 0x2C1A, 0x301A -> "sr"
        0x141A, 0x201A -> "bs"
        else -> LANGUAGES[lcid and 0x3FF]?.first
    }

    // The codes of the entries of #SYSTEM.
    private const val CONTENTS = 0
    private const val TOPIC = 2
    private const val TITLE = 3
    private const val LANGUAGE = 4
    private const val COMPILED = 6

    private const val MAX_LEVELS = 64

    private val EAST_ASIAN = setOf("GBK", "gb18030", "Big5", "Shift_JIS", "EUC-JP", "ISO-2022-JP", "EUC-KR")
    private val ADDRESS = Regex("""(\s(?:href|src|background|data|poster)\s*=\s*)("[^"]*"|'[^']*'|[^\s"'>]+)""", RegexOption.IGNORE_CASE)
    private val CSS_URL = Regex("""url\(\s*(?:("[^"\n]*"|'[^'\n]*')\s*|([^()"'\s][^()"']*))\)""", RegexOption.IGNORE_CASE)
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val STORE = Regex("^(ms-its|its|mk):", RegexOption.IGNORE_CASE)

    /** The language tag and the Windows code page of each primary language that a help file names. */
    private val LANGUAGES: Map<Int, Pair<String, String?>> = mapOf(
        0x01 to ("ar" to "windows-1256"), 0x02 to ("bg" to "windows-1251"), 0x03 to ("ca" to "windows-1252"), 0x04 to ("zh" to "GBK"),
        0x05 to ("cs" to "windows-1250"), 0x06 to ("da" to "windows-1252"), 0x07 to ("de" to "windows-1252"), 0x08 to ("el" to "windows-1253"),
        0x09 to ("en" to "windows-1252"), 0x0A to ("es" to "windows-1252"), 0x0B to ("fi" to "windows-1252"), 0x0C to ("fr" to "windows-1252"),
        0x0D to ("he" to "windows-1255"), 0x0E to ("hu" to "windows-1250"), 0x0F to ("is" to "windows-1252"), 0x10 to ("it" to "windows-1252"),
        0x11 to ("ja" to "Shift_JIS"), 0x12 to ("ko" to "EUC-KR"), 0x13 to ("nl" to "windows-1252"), 0x14 to ("no" to "windows-1252"),
        0x15 to ("pl" to "windows-1250"), 0x16 to ("pt" to "windows-1252"), 0x18 to ("ro" to "windows-1250"), 0x19 to ("ru" to "windows-1251"),
        0x1A to ("hr" to "windows-1250"), 0x1B to ("sk" to "windows-1250"), 0x1C to ("sq" to "windows-1250"), 0x1D to ("sv" to "windows-1252"),
        0x1E to ("th" to "windows-874"), 0x1F to ("tr" to "windows-1254"), 0x20 to ("ur" to "windows-1256"), 0x21 to ("id" to "windows-1252"),
        0x22 to ("uk" to "windows-1251"), 0x23 to ("be" to "windows-1251"), 0x24 to ("sl" to "windows-1250"), 0x25 to ("et" to "windows-1257"),
        0x26 to ("lv" to "windows-1257"), 0x27 to ("lt" to "windows-1257"), 0x28 to ("tg" to "windows-1251"), 0x29 to ("fa" to "windows-1256"), 0x2A to ("vi" to "windows-1258"),
        0x2C to ("az" to "windows-1254"), 0x2F to ("mk" to "windows-1251"), 0x36 to ("af" to "windows-1252"),
        0x3F to ("kk" to "windows-1251"), 0x40 to ("ky" to "windows-1251"), 0x44 to ("tt" to "windows-1251"), 0x50 to ("mn" to "windows-1251"),
    )
}
