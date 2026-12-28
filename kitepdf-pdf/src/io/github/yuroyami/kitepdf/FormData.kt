package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.ByteReader
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.Lexer
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.parser.Parser
import io.github.yuroyami.kitepdf.parser.PdfRepair
import io.github.yuroyami.kitepdf.writer.PdfObjectWriter
import io.github.yuroyami.kitepdf.writer.PdfText

/**
 * Form data exchange (#950): the values of a form as XFDF (ISO 19444-1) or FDF (ISO 32000-1,
 * 12.7.7), and the values such a file carries, by fully qualified field name.
 */
internal object FormData {

    /** One field's value: its fully qualified name, its kind, and its values, several for a list box. */
    class Value(val name: String, val button: Boolean, val values: List<String>)

    /** The values of [doc]'s fields that hold one: text, check box and radio button states, choices. */
    fun valuesOf(doc: PdfDocument): List<Value> = doc.formFields.mapNotNull { field ->
        when (field.type) {
            PdfFormField.FieldType.Text -> field.value?.let { Value(field.fullyQualifiedName, false, listOf(it)) }
            // A push button holds no value (Table 226, bit 17).
            PdfFormField.FieldType.Button -> if (field.flags and (1 shl 16) != 0) null else field.value?.let { Value(field.fullyQualifiedName, true, listOf(it)) }
            PdfFormField.FieldType.Choice -> {
                val s = field.choiceSelection
                val picked = s.indices.mapNotNull { i -> field.choiceOptions.firstOrNull { it.index == i }?.exportValue } + s.unresolvedValues + listOfNotNull(s.freeText)
                picked.takeIf { it.isNotEmpty() }?.let { Value(field.fullyQualifiedName, false, it) }
            }
            else -> null
        }
    }

    /** A tree of partial names, for the nesting both formats write. */
    private class Node(val name: String) {
        val kids = LinkedHashMap<String, Node>()
        var value: Value? = null
    }

    private fun tree(values: List<Value>): Node {
        val root = Node("")
        for (v in values) {
            var at = root
            for (part in v.name.split('.')) at = at.kids.getOrPut(part) { Node(part) }
            at.value = v
        }
        return root
    }

    fun xfdf(doc: PdfDocument, source: String?): String {
        val sb = StringBuilder("""<?xml version="1.0" encoding="UTF-8"?>""" + "\n")
        sb.append("""<xfdf xmlns="http://ns.adobe.com/xfdf/" xml:space="preserve">""").append('\n')
        if (source != null) sb.append("""<f href="${escape(source)}"/>""").append('\n')
        sb.append("<fields>\n")
        fun write(node: Node) {
            sb.append("""<field name="${escape(node.name)}">""")
            node.value?.values?.forEach { sb.append("<value>").append(escape(it)).append("</value>") }
            for (kid in node.kids.values) write(kid)
            sb.append("</field>\n")
        }
        for (kid in tree(valuesOf(doc)).kids.values) write(kid)
        sb.append("</fields>\n</xfdf>\n")
        return sb.toString()
    }

    fun fdf(doc: PdfDocument, source: String?): ByteArray {
        fun text(s: String) = PdfString(PdfText.encodeTextString(s))
        fun fieldOf(node: Node): PdfDictionary {
            val d = LinkedHashMap<String, PdfObject>()
            d["T"] = text(node.name)
            node.value?.let { v ->
                d["V"] = when {
                    v.button -> PdfName(v.values.first())
                    v.values.size == 1 -> text(v.values.first())
                    else -> PdfArray(v.values.map(::text))
                }
            }
            if (node.kids.isNotEmpty()) d["Kids"] = PdfArray(node.kids.values.map(::fieldOf))
            return PdfDictionary(d)
        }
        val fdf = LinkedHashMap<String, PdfObject>()
        fdf["Fields"] = PdfArray(tree(valuesOf(doc)).kids.values.map(::fieldOf))
        if (source != null) fdf["F"] = text(source)
        val out = ByteArrayBuilder()
        out.append("%FDF-1.2\n%âãÏÓ\n1 0 obj\n".encodeToByteArray())
        PdfObjectWriter.writeObject(PdfDictionary(linkedMapOf("FDF" to PdfDictionary(fdf))), out)
        out.append("\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n".encodeToByteArray())
        return out.toByteArray()
    }

    /** The values that [data], an XFDF or an FDF file, carries, by fully qualified name. */
    fun parse(data: ByteArray): List<Pair<String, List<String>>> {
        val start = data.indexOfFirst { it.toInt().toChar() !in " \t\r\n﻿" && it != 0xEF.toByte() && it != 0xBB.toByte() && it != 0xBF.toByte() }
        return if (start >= 0 && data[start] == '<'.code.toByte()) parseXfdf(data.decodeToString()) else parseFdf(data)
    }

    private fun parseXfdf(xml: String): List<Pair<String, List<String>>> {
        val out = ArrayList<Pair<String, List<String>>>()
        val names = NameBudget(xml.length)
        // A stack of its own, since a file can nest its fields as deep as it likes.
        val open = ArrayList<Pair<Iterator<KiteXmlNode>, String?>>().apply { add(KiteXml.parse(xml).children.iterator() to null) }
        while (open.isNotEmpty()) {
            val (children, prefix) = open.last()
            if (!children.hasNext()) { open.removeAt(open.lastIndex); continue }
            val child = children.next() as? KiteXmlNode.Element ?: continue
            when (child.tag) {
                // The annotations of an XFDF are not form values.
                "annots", "value", "value-richtext" -> {}
                "field" -> {
                    val full = nested(prefix, child.attrs["name"] ?: continue, open.size) ?: continue
                    val values = child.children.filterIsInstance<KiteXmlNode.Element>().filter { it.tag == "value" }.map(::textOf)
                    if (values.isNotEmpty() && names.takes(full)) out += full to values
                    open.add(child.children.iterator() to full)
                }
                // `xfdf` and `fields` hold the fields.
                else -> open.add(child.children.iterator() to prefix)
            }
        }
        return out
    }

    /** The full name of the field [name] in the field [prefix], or null when it nests deeper or is longer than a form's names are. */
    private fun nested(prefix: String?, name: String, depth: Int): String? = when {
        depth > MAX_FIELD_DEPTH || (prefix?.length ?: 0) + name.length > MAX_NAME_LENGTH -> null
        prefix == null -> name
        else -> "$prefix.$name"
    }

    /**
     * What the full names of one file may take together. Every field repeats the names above it, so a long
     * name over many fields makes a list of any size from a small file. Names of 200 characters fit for every field that [size] bytes can hold.
     */
    private class NameBudget(size: Int) {
        private var left = (1L shl 24) + 16L * size
        private var told = false
        fun takes(name: String): Boolean {
            if (name.length <= left) { left -= name.length; return true }
            if (!told) kiteWarn { "form data: the names of the fields are too long together, the rest is left out" }
            told = true
            return false
        }
    }

    private fun parseFdf(data: ByteArray): List<Pair<String, List<String>>> {
        // An FDF file has the syntax of PDF without its cross-reference table, so each "n g obj" is read where it stands.
        val objects = HashMap<Long, PdfObject>()
        val text = buildString(data.size) { for (b in data) append((b.toInt() and 0xFF).toChar()) }
        val starts = OBJ.findAll(text).map { it.range.first.toLong() }.toList()
        val budget = PdfRepair.ReadBudget(data.size.toLong())
        val reader = ByteReader(data)
        val endstreamAfter = PdfRepair.endstreamFinder(reader)
        for ((i, start) in starts.withIndex()) {
            var number = 0L
            PdfRepair.readWithin(budget, reader, start, { starts.getOrElse(i + 1) { -1L } }) { from, end ->
                Parser(Lexer(from), endstreamAfter = end ?: endstreamAfter).readIndirectObject().also { number = it.number }.value
            }?.let { objects[number] = it }
        }
        val refs = IndirectResolver { objects[it.objectNumber] }
        val fdf = objects.values.firstNotNullOfOrNull { (it as? PdfDictionary)?.getDict("FDF", refs) } ?: return emptyList()
        val out = ArrayList<Pair<String, List<String>>>()
        // Each field has one path to it (ISO 32000-1, 12.7.3.1), so one seen again is damage and is passed over.
        val seen = HashSet<Long>()
        val names = NameBudget(data.size)
        // Fields can share one value, which is read once.
        val texts = HashMap<Long, String?>()
        val lists = HashMap<Long, List<String>>()
        fun textOf(entry: PdfObject): String? {
            fun read() = when (val v = entry.resolve(refs)) {
                is PdfString, is PdfStream -> fieldTextOf(v)
                is PdfName -> v.value
                else -> null
            }
            return if (entry is PdfReference) texts.getOrPut(entry.objectNumber, ::read) else read()
        }
        val open = ArrayList<Pair<Iterator<PdfObject>, String?>>().apply { add(fdf.getArray("Fields", refs).orEmpty().iterator() to null) }
        while (open.isNotEmpty()) {
            val (fields, prefix) = open.last()
            if (!fields.hasNext()) { open.removeAt(open.lastIndex); continue }
            val item = fields.next()
            if (item is PdfReference && !seen.add(item.objectNumber)) continue
            val field = item.resolve(refs) as? PdfDictionary ?: continue
            val partial = (field["T"]?.resolve(refs) as? PdfString)?.asText()
            val full = (if (partial == null) prefix else nested(prefix, partial, open.size)) ?: continue
            val entry = field["V"]
            fun read(): List<String> = when (val v = entry?.resolve(refs)) {
                is PdfArray -> v.mapNotNull { item -> if (item.resolve(refs) is PdfString) textOf(item) else null }
                null -> emptyList()
                else -> listOfNotNull(textOf(entry))
            }
            val values = if (entry is PdfReference) lists.getOrPut(entry.objectNumber, ::read) else read()
            if (values.isNotEmpty() && names.takes(full)) out += full to values
            field.getArray("Kids", refs)?.let { open.add(it.iterator() to full) }
        }
        return out
    }

    private const val MAX_FIELD_DEPTH = 1_000
    private const val MAX_NAME_LENGTH = 1 shl 16

    private fun textOf(el: KiteXmlNode.Element): String = buildString {
        val open = ArrayList<Iterator<KiteXmlNode>>().apply { add(el.children.iterator()) }
        while (open.isNotEmpty()) {
            val children = open.last()
            if (!children.hasNext()) { open.removeAt(open.lastIndex); continue }
            when (val c = children.next()) {
                is KiteXmlNode.Text -> append(c.text)
                is KiteXmlNode.Element -> open.add(c.children.iterator())
                else -> {}
            }
        }
    }

    private fun escape(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            else -> append(c)
        }
    }

    private val OBJ = Regex("""(?<![0-9])\d+\s+\d+\s+obj\b""")
}
