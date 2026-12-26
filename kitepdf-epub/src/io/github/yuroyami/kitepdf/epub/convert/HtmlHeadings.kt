package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.epub.HtmlParser
import io.github.yuroyami.kitepdf.epub.TocParser

/**
 * What an HTML page says about itself for the metadata of a book made from it (#1229): the headings
 * `h1` to `h6`, and the language of its `html` element.
 */
internal class HtmlHeadings private constructor(
    /** The page as it was, but for an `id` on each heading that had none, so a contents entry can go to it. */
    val markup: String,
    /** The `lang` or `xml:lang` of the `html` element, or null. */
    val language: String?,
    private val headings: List<Heading>,
) {
    /** A heading of level 1 to 6 with its plain text. */
    private class Heading(val level: Int, val id: String, val label: String)

    /** The headings as a table of contents of the page in [file]: each lies under the nearest one before it with a higher rank. */
    fun contents(file: String): List<BookPackager.NavEntry> {
        val roots = ArrayList<BookPackager.NavEntry>()
        // The open entry of each level on the way down to the last heading, with the list that takes its children.
        val open = ArrayList<Pair<Int, ArrayList<BookPackager.NavEntry>>>()
        for (heading in headings) {
            while (open.isNotEmpty() && open.last().first >= heading.level) open.removeAt(open.lastIndex)
            val children = ArrayList<BookPackager.NavEntry>()
            (open.lastOrNull()?.second ?: roots) += BookPackager.NavEntry(heading.label, "$file#${heading.id}", children)
            open += heading.level to children
        }
        return roots
    }

    companion object {
        /** Reads the page [text], XHTML when [xhtml] says so. One pass over the text, whatever its markup is. */
        fun read(text: String, xhtml: Boolean): HtmlHeadings {
            var made = highestMadeId(text)
            val out = StringBuilder(text.length)
            var copied = 0
            var language: String? = null
            val headings = ArrayList<Heading>()
            var level = 0
            var id = ""
            var from = 0
            fun close(at: Int) {
                if (level == 0) return
                val label = TocParser.navLabel(HtmlParser.parse(text.substring(from, at), html = !xhtml))
                if (label.isNotEmpty()) headings += Heading(level, id, label)
                level = 0
            }
            var at = text.indexOf('<')
            while (at >= 0) {
                if (text.startsWith("<!--", at)) {
                    at = text.indexOf("-->", at + 4)
                    if (at < 0) break
                    at = text.indexOf('<', at)
                    continue
                }
                if (xhtml && text.startsWith("<![CDATA[", at)) {
                    at = text.indexOf("]]>", at)
                    if (at < 0) break
                    at = text.indexOf('<', at)
                    continue
                }
                val closing = text.startsWith("</", at)
                val nameAt = at + if (closing) 2 else 1
                var end = nameAt
                while (end < text.length && (text[end].isLetterOrDigit() || text[end] == ':' || text[end] == '-')) end++
                val name = text.substring(nameAt, minOf(end, nameAt + LONGEST_NAME)).lowercase()
                if (name.isEmpty()) {
                    at = text.indexOf('<', at + 1)
                    continue
                }
                val rank = if (name.length == 2 && name[0] == 'h' && name[1] in '1'..'6') name[1] - '0' else 0
                if (rank > 0) close(at)
                val tag = attributesOf(text, end)
                if (!closing && rank > 0 && !(xhtml && tag.empty)) {
                    level = rank
                    from = tag.end
                    val own = tag.values["id"]?.takeIf { it.isNotEmpty() && '#' !in it }
                    id = own ?: "$MADE_ID${++made}"
                    if (own == null) {
                        out.append(text, copied, end).append(" id=\"").append(id).append('"')
                        copied = end
                    }
                }
                if (!closing && name == "html" && language == null) language = (tag.values["lang"] ?: tag.values["xml:lang"])?.trim()?.ifEmpty { null }
                at = tag.end
                // What is in these is text, also where it looks like a tag.
                if (!closing && name in RAW_TEXT && !(xhtml && tag.empty)) {
                    at = text.indexOf("</$name", at, ignoreCase = true)
                    if (at < 0) break
                }
                at = text.indexOf('<', at)
            }
            close(text.length)
            out.append(text, copied, text.length)
            return HtmlHeadings(out.toString(), language, headings)
        }

        /** The highest number after [MADE_ID] anywhere in [text], or 0, so that a made id above it is new to the page. */
        private fun highestMadeId(text: String): Int {
            var highest = 0
            var at = text.indexOf(MADE_ID)
            while (at >= 0) {
                val from = at + MADE_ID.length
                var end = from
                while (end < text.length && text[end] in '0'..'9') end++
                // A longer number is none that this reader makes.
                if (end - from in 1..9) highest = maxOf(highest, text.substring(from, end).toInt())
                at = text.indexOf(MADE_ID, end)
            }
            return highest
        }

        private const val MADE_ID = "kite-heading-"

        /** The attributes of a start tag, the offset after its `>`, and whether it ends with `/>`. */
        private class Tag(val values: Map<String, String>, val end: Int, val empty: Boolean)

        /** Reads the attributes that follow a tag name at [start]. A tag that never ends takes the rest of [text]. */
        private fun attributesOf(text: String, start: Int): Tag {
            val values = HashMap<String, String>()
            var at = start
            while (at < text.length) {
                val c = text[at]
                if (c == '>') return Tag(values, at + 1, empty = text[at - 1] == '/')
                if (c.isWhitespace() || c == '/') { at++; continue }
                val nameAt = at
                // An `=` in the first place is part of the name, as in the HTML tokenizer.
                at++
                while (at < text.length && !text[at].isWhitespace() && text[at] != '=' && text[at] != '>' && text[at] != '/') at++
                val name = text.substring(nameAt, at).lowercase()
                while (at < text.length && text[at].isWhitespace()) at++
                if (at >= text.length || text[at] != '=') { values.getOrPut(name) { "" }; continue }
                at++
                while (at < text.length && text[at].isWhitespace()) at++
                if (at >= text.length) break
                val quote = text[at]
                val from: Int
                if (quote == '"' || quote == '\'') {
                    from = at + 1
                    at = text.indexOf(quote, from).let { if (it < 0) text.length else it }
                } else {
                    from = at
                    while (at < text.length && !text[at].isWhitespace() && text[at] != '>') at++
                }
                values.getOrPut(name) { text.substring(from, at) }
                if (at < text.length && (quote == '"' || quote == '\'')) at++
            }
            return Tag(values, text.length, empty = false)
        }

        /** The longest name that means something here; a longer one is cut, so a run of letters is not copied. */
        private const val LONGEST_NAME = 16

        private val RAW_TEXT = setOf("script", "style", "textarea", "title", "xmp", "iframe", "noembed", "noframes")
    }
}
