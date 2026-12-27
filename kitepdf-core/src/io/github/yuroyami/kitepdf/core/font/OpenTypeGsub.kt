package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.Gdef
import io.github.yuroyami.kitefont.GsubGlyph as EngineGlyph
import io.github.yuroyami.kitefont.OpenTypeGsub as Engine

/**
 * The substitution half of OpenType shaping: the `GSUB` table (OpenType 1.9, "GSUB: Glyph
 * Substitution Table"), which KiteFont reads and applies as HarfBuzz does (#211).
 *
 * [single] and [ligatures] read one feature on its own, for a caller that wants one glyph.
 */
public class OpenTypeGsub private constructor(private val engine: Engine?) {
    /** A ligature rule: [rest] are the 2nd..nth component glyph ids, [lig] the result. */
    public class LigRule(public val rest: IntArray, public val lig: Int)

    /** The single-substitution glyph for [gid] under [feature], or null. */
    public fun single(feature: String, gid: Int): Int? = engine?.single(feature, gid)

    /** Ligature rules whose first component is [firstGid] under [feature], longest first. */
    public fun ligatures(feature: String, firstGid: Int): List<LigRule>? =
        engine?.ligatures(feature, firstGid)?.map { LigRule(it.rest, it.lig) }

    public val hasArabicJoining: Boolean get() = engine?.hasArabicJoining == true

    /** True when the table has a script record tagged [tag], such as `arab` or `dev2`. */
    public fun hasScript(tag: String): Boolean = engine?.hasScript(tag) == true

    /**
     * Substitutes [glyphs] in place. [script] and [language] are OpenType tags, such as
     * `arab` and `URD `; a script the font lacks falls back to `DFLT`, `dflt` and `latn`, and
     * a language it lacks falls back to the default language system. Each list of [stages]
     * applies before the next, its lookups in LookupList order.
     *
     * A feature in [positional] applies only to the glyphs whose [GsubGlyph.features] name
     * it, as the joining forms of Arabic do. Every other feature applies to every glyph. A
     * lookup whose features are all in [perSyllable] matches only inside the
     * [GsubGlyph.syllable] of the glyph it starts at, as HarfBuzz constrains the features of an
     * Indic syllable.
     *
     * Matching passes over a [GsubGlyph.ignorable] glyph that does not match, as HarfBuzz
     * does, with two exceptions for the joiners. Inside the input, a ZWNJ never passes, and a
     * ZWJ does not pass for a lookup that a feature in [manualZwj] references. Before or after
     * the input, a ZWJ always passes, and a ZWNJ passes unless a feature in [manualZwnj]
     * references the lookup.
     */
    public fun substitute(
        glyphs: MutableList<GsubGlyph>,
        script: String,
        language: String?,
        stages: List<List<String>>,
        positional: Set<String> = emptySet(),
        perSyllable: Set<String> = emptySet(),
        manualZwj: Set<String> = emptySet(),
        manualZwnj: Set<String> = emptySet(),
    ) {
        val engine = engine ?: return
        // A glyph that stays keeps its object, which a shaper may hold.
        val known = glyphs.associateBy { it.engine }
        val run = glyphs.mapTo(ArrayList(glyphs.size)) { it.engine }
        engine.substitute(run, script, language, stages, positional, perSyllable, manualZwj, manualZwnj)
        glyphs.clear()
        run.mapTo(glyphs) { known[it] ?: GsubGlyph(it) }
    }

    /**
     * True when a lookup of [feature] for [script] would substitute exactly [gids], as
     * HarfBuzz's Indic shaper asks the font whether a consonant takes a below-base form. With
     * [zeroContext], a chained rule counts only when it needs no glyphs before or after its
     * input; without it, the rule counts whatever glyphs it needs around the input.
     */
    public fun wouldSubstitute(feature: String, script: String, gids: IntArray, zeroContext: Boolean = true): Boolean =
        engine?.wouldSubstitute(feature, script, null, gids, zeroContext) == true

    /**
     * The form of [gid] that the feature `locl` gives a text of [script] and [language], both
     * OpenType tags, or null when the font has none for that language. It is for a glyph that is
     * shaped on its own, such as an ideograph (#1127).
     */
    public fun localForm(gid: Int, script: String, language: String): Int? = engine?.localForm(gid, script, language)

    public companion object {
        /**
         * A table with no scripts, features or lookups, for a font without GSUB. A shaper still
         * reorders and normalizes its text, as HarfBuzz does for such a font.
         */
        public val EMPTY: OpenTypeGsub = OpenTypeGsub(null)

        public fun from(gsub: ByteArray?): OpenTypeGsub? = from(gsub, null)

        /** The GSUB table [gsub] with the glyph classes of the GDEF table [gdef], or null when [gsub] cannot be read. */
        public fun from(gsub: ByteArray?, gdef: ByteArray?): OpenTypeGsub? = Engine.from(gsub, Gdef.from(gdef))?.let(::OpenTypeGsub)
    }
}

/**
 * One glyph of a run that [OpenTypeGsub.substitute] reshapes.
 *
 * @property gid The glyph id.
 * @property cluster The index of the first character this glyph stands for. A ligature takes
 *   the cluster of its first component, and so do the marks between its components; the
 *   glyphs of a multiple substitution keep the cluster of the glyph they replace.
 * @property features The features that reach this glyph besides the global ones, such as the
 *   joining form of an Arabic letter.
 * @property isMark True for a combining mark. A lookup flag reads it when the font has no
 *   GDEF glyph classes of its own.
 * @property ignorable The kind of default ignorable character this glyph stands for, which a
 *   lookup may pass over, or null for any other glyph. CGJ, the Mongolian free variation
 *   selectors and the tag characters stay null, because HarfBuzz does not pass over them in GSUB.
 */
public class GsubGlyph internal constructor(internal val engine: EngineGlyph) {
    public constructor(
        gid: Int,
        cluster: Int,
        features: Set<String> = emptySet(),
        isMark: Boolean = false,
        ignorable: Ignorable? = null,
    ) : this(EngineGlyph(gid, cluster, features, isMark, ignorable?.let { EngineGlyph.Ignorable.valueOf(it.name) }))

    /** The default ignorable characters a lookup may pass over, as HarfBuzz tells them apart. */
    public enum class Ignorable { ZWJ, ZWNJ, OTHER }

    public var gid: Int by engine::gid
    public var cluster: Int by engine::cluster
    public var features: Set<String> by engine::features
    public val isMark: Boolean get() = engine.isMark
    public val ignorable: Ignorable? get() = engine.ignorable?.let { Ignorable.valueOf(it.name) }

    /** The syllable of the glyph, which a per-syllable lookup does not match across. */
    public var syllable: Int by engine::syllable

    /** Free for the shaper: the category and position an Indic shaper keeps with each glyph. */
    public var shaperData: Int by engine::shaperData

    /** How many glyphs a ligature joined into this one, 1 for any other glyph. */
    public var components: Int
        get() = engine.components
        internal set(value) { engine.setLigature(1, value) }

    /**
     * True once any substitution replaced this glyph. A lookup no longer passes over it. A
     * shaper may clear it, as HarfBuzz clears it between the stages of its Universal Shaping
     * Engine to see what the next stage substitutes.
     */
    public var substituted: Boolean by engine::substituted

    /**
     * The ligature component this glyph belongs to, as HarfBuzz's lig_comp counts it: for a mark
     * a ligature passed over, the component of the ligature it attaches to; for a part of a
     * multiple substitution, its index among the parts; 0 for a ligature and any other glyph.
     */
    public val component: Int get() = engine.component

    /** True once a ligature substitution produced this glyph. A shaper may clear it. */
    public var ligated: Boolean by engine::ligated

    /** True when a multiple substitution produced this glyph and no ligature has joined it since. A shaper may clear it. */
    public var multiplied: Boolean by engine::multiplied

    /**
     * True for a glyph a shaper inserted, such as a dotted circle. Until a substitution replaces
     * it, it has no glyph class, so no lookup flag passes over it, as in HarfBuzz.
     */
    public var inserted: Boolean by engine::inserted
}
