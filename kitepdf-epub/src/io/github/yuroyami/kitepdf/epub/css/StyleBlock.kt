package io.github.yuroyami.kitepdf.epub.css

/**
 * The declarations of a `style` attribute as a script reads and sets them (CSSOM, 6.6 and 6.7; #1257):
 * a value that does not parse for its property changes nothing, a shorthand is its longhands, and it
 * reads back from them.
 */
internal class StyleBlock private constructor(val declarations: List<Declaration>) {

    /** The value of the property or shorthand [name] and whether it is important, or null when the block does not give it. */
    fun get(name: String): Pair<String, Boolean>? {
        declarations.firstOrNull { it.property == name }?.let { return it.value to it.important }
        val shorthand = CssShorthands.all[name] ?: return null
        val parts = shorthand.longhands.map { n -> declarations.firstOrNull { it.property == n } ?: return null }
        if (parts.any { it.important != parts[0].important }) return null
        return CssShorthands.join(shorthand, parts.map { it.value })?.let { it to parts[0].important }
    }

    /** This block with [name] set to [value], or null when CSS rejects the value, so nothing changes. */
    fun with(name: String, value: String, important: Boolean): StyleBlock? {
        val set = expand(name, value) ?: return null
        val out = ArrayList(declarations)
        // A shorthand kept as text, for a value of `var()`, gives way to what is set after it.
        val gone = covered(name) - set.map { it.first }.toSet()
        out.removeAll { it.property in gone }
        for ((n, v) in set) put(out, Declaration(n, v, important))
        return StyleBlock(out)
    }

    /** This block without [name], a shorthand with all its longhands. */
    fun without(name: String): StyleBlock = covered(name).let { gone -> StyleBlock(declarations.filter { it.property !in gone }) }

    /** The text of the block, with a shorthand in place of the longhands it can stand for (CSSOM, 6.6.4). */
    override fun toString(): String {
        val done = HashSet<String>()
        val out = StringBuilder()
        fun write(name: String, value: String, important: Boolean) {
            if (out.isNotEmpty()) out.append(' ')
            out.append(name).append(": ").append(value)
            if (important) out.append(" !important")
            out.append(';')
        }
        for (d in declarations) {
            if (d.property in done) continue
            val joined = CssShorthands.of(d.property).firstNotNullOfOrNull { s ->
                if (s.longhands.any { it in done }) null else get(s.name)?.let { s to it }
            }
            if (joined == null) {
                write(d.property, d.value, d.important)
                done += d.property
            } else {
                write(joined.first.name, joined.second.first, joined.second.second)
                done += joined.first.longhands
            }
        }
        return out.toString()
    }

    companion object {
        /** Reads the text of a `style` attribute. A declaration that CSS rejects is not in the block. */
        fun parse(text: String): StyleBlock {
            // By name, in the order of each name's last declaration.
            val out = LinkedHashMap<String, Declaration>()
            for (part in CssParser.splitTopLevel(CssParser.stripComments(text), ';')) {
                val colon = part.indexOf(':')
                if (colon < 0) continue
                val raw = part.substring(0, colon).trim()
                val name = if (raw.startsWith("--")) raw else raw.lowercase()
                if (name.isEmpty()) continue
                var value = part.substring(colon + 1).trim()
                val bang = value.lastIndexOf('!')
                val important = bang >= 0 && value.substring(bang + 1).trim().equals("important", ignoreCase = true)
                if (important) value = value.substring(0, bang).trim()
                for ((n, v) in expand(name, value) ?: continue) {
                    // An important declaration wins over a later one that is not.
                    if (!important && out[n]?.important == true) continue
                    out.remove(n)
                    out[n] = Declaration(n, v, important)
                }
            }
            return StyleBlock(out.values.toList())
        }

        private fun put(out: MutableList<Declaration>, d: Declaration) {
            val at = out.indexOfFirst { it.property == d.property }
            if (at >= 0) out[at] = d else out += d
        }

        private fun covered(name: String): Set<String> = CssShorthands.all[name]?.longhands.orEmpty().toSet() + name

        /** The declarations that [name] with [value] stands for, or null when CSS rejects the value. */
        private fun expand(name: String, value: String): List<Pair<String, String>>? {
            if (name.startsWith("--")) return listOf(name to value)
            val v = value.trim().replace(WHITE_SPACE, " ")
            if (v.isEmpty() || !CssGrammar.balanced(v)) return null
            val shorthand = CssShorthands.all[name]
            if (v.lowercase() in CssGrammar.WIDE) return (shorthand?.longhands ?: listOf(name)).map { it to v.lowercase() }
            // The value is not known until the variables are, so it stays as it is.
            if (CssGrammar.hasVariable(v)) return listOf(name to v)
            if (shorthand == null) return CssGrammar.value(name, v)?.let { listOf(name to it) }
            val values = CssShorthands.split(shorthand, v) ?: return null
            return shorthand.longhands.zip(values)
        }

        private val WHITE_SPACE = Regex("[ \t\n\r\u000C]+")
    }
}
