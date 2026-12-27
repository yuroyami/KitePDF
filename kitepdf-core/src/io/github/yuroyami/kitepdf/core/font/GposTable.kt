package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.Gdef
import io.github.yuroyami.kitefont.GsubGlyph
import io.github.yuroyami.kitefont.OpenTypeGpos
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder

/**
 * A GPOS table that also places text whose script is not known, by the lookups of every script. KiteFont asks for a
 * script, so [everyScript] is a copy of the table whose only script has them all.
 */
internal class GposTable private constructor(val engine: OpenTypeGpos, private val bytes: ByteArray, private val scripts: Set<String>, private val gdef: Gdef) {

    private val everyScript: OpenTypeGpos by lazy { runCatching { OpenTypeGpos.from(withOneScript(bytes), gdef) }.getOrNull() ?: engine }

    /** Whether a lookup of the table places marks: of type 4, 5 or 6, or an extension (9) of one. */
    val placesMarks: Boolean by lazy {
        runCatching {
            val list = u16(bytes, 8)
            (0 until u16(bytes, list)).any { i ->
                val lookup = list + u16(bytes, list + 2 + 2 * i)
                val type = u16(bytes, lookup)
                (if (type == 9) u16(bytes, lookup + u16(bytes, lookup + 6) + 2) else type) in 4..6
            }
        }.getOrDefault(false)
    }

    /** What a text of one script and language takes from the table. */
    class Plan(private val engine: OpenTypeGpos, private val script: String, private val language: String?) {
        fun has(feature: String): Boolean = engine.hasFeature(feature, script, language)

        fun position(glyphs: List<GsubGlyph>, at: OpenTypePositioning.Placement, rightToLeft: Boolean, vertical: Boolean, beforeFinish: () -> Unit) =
            engine.position(glyphs, OpenTypeGpos.Placement(at.xOffset, at.yOffset, at.xAdvance), script, language, rightToLeft, vertical, beforeFinish)
    }

    /** The plan for [script] and [language], an OpenType or a BCP 47 tag. A script that the font has nothing for takes every lookup. */
    fun plan(script: String?, language: String?): Plan {
        val tag = language?.let { if (it.length == 4 && it.any { c -> c.isUpperCase() }) it else OpenTypeLanguage.tagOf(it) }
        if (script != null) {
            val own = Plan(engine, script, tag)
            if (script in scripts || FALLBACKS.any { it in scripts } || FEATURES.any(own::has)) return own
        }
        return Plan(everyScript, "DFLT", null)
    }

    companion object {
        /** The features that apply without being asked for. */
        val FEATURES = setOf("curs", "kern", "dist", "abvm", "blwm", "mark", "mkmk")

        /** Those of [FEATURES] that place marks. */
        val MARK_FEATURES = setOf("abvm", "blwm", "mark", "mkmk")

        /** The scripts that stand for one the font lacks. */
        private val FALLBACKS = listOf("DFLT", "dflt", "latn")

        fun from(table: ByteArray?, gdef: Gdef): GposTable? {
            val engine = OpenTypeGpos.from(table, gdef) ?: return null
            val scripts = runCatching { tags(table!!, u16(table, 4)) }.getOrDefault(emptyList())
            return GposTable(engine, table!!, scripts.toSet(), gdef)
        }

        private fun u16(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

        /** The tags of a ScriptList or a FeatureList at [list]. */
        private fun tags(b: ByteArray, list: Int): List<String> = List(u16(b, list)) { i -> b.decodeToString(list + 2 + 6 * i, list + 6 + 6 * i) }

        /** The table [b] with one script, `DFLT`, which has each of [FEATURES] once with the lookups that any script gives it. */
        private fun withOneScript(b: ByteArray): ByteArray? {
            val list = u16(b, 6)
            val lookups = LinkedHashMap<String, MutableSet<Int>>()
            for ((i, tag) in tags(b, list).withIndex()) {
                if (tag !in FEATURES) continue
                val feature = list + u16(b, list + 6 + 6 * i)
                val into = lookups.getOrPut(tag) { LinkedHashSet() }
                repeat(u16(b, feature + 2)) { into += u16(b, feature + 4 + 2 * it) }
            }
            val lookupList = u16(b, 8)
            val features = lookups.entries.sortedBy { it.key }
            val featureList = 10 + 8 + 4 + 6 + 2 * features.size
            val firstFeature = 2 + 6 * features.size
            val end = featureList + firstFeature + features.sumOf { 4 + 2 * it.value.size }
            // The offset of the lookups has 16 bits. They follow each other from the start of their list, so they move as one.
            if (end > 0xFFFF) return null
            return ByteArrayBuilder(end + b.size - lookupList).apply {
                appendU16BE(1); appendU16BE(0); appendU16BE(10); appendU16BE(featureList); appendU16BE(end)
                appendU16BE(1); append("DFLT".encodeToByteArray()); appendU16BE(8) // ScriptList
                appendU16BE(4); appendU16BE(0) // Script: its default language system, and no other
                appendU16BE(0); appendU16BE(0xFFFF); appendU16BE(features.size)
                for (i in features.indices) appendU16BE(i)
                appendU16BE(features.size)
                var at = firstFeature
                for ((tag, of) in features) { append(tag.encodeToByteArray()); appendU16BE(at); at += 4 + 2 * of.size }
                for ((_, of) in features) { appendU16BE(0); appendU16BE(of.size); for (l in of) appendU16BE(l) }
                append(b.copyOfRange(lookupList, b.size))
            }.toByteArray()
        }
    }
}
