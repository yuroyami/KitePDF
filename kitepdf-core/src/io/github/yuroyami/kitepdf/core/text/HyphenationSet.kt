package io.github.yuroyami.kitepdf.core.text

/**
 * One language's Knuth-Liang hyphenation patterns (the TeX algorithm), in the plain text form of
 * the hyph-utf8 project. `Hyphenator.register` in `kitepdf-epub` makes a set available to EPUB
 * layout and to the PDF text writer.
 *
 * The 71 sets that KitePDF bundles are in the `kitepdf-hyphenation` artifact, as
 * `HyphenationSets.EnUs`, `HyphenationSets.De1996` and so on. An app can also implement this
 * interface for a set that KitePDF does not bundle, for example one under a licence that an
 * Apache-2.0 library cannot carry.
 */
public interface HyphenationSet {
    /**
     * The name of the set, as hyph-utf8 names its files (`hyph-<id>.pat.txt`): `"en-us"`,
     * `"de-1996"`, `"sh-latn"`. `Hyphenator.forLanguage` maps a language tag to these names, and
     * for a language with one set the name is the language subtag, such as `"cs"`.
     */
    public val id: String

    /** TeX's `lefthyphenmin`: the fewest characters a break leaves before it. */
    public val minPrefix: Int

    /** TeX's `righthyphenmin`: the fewest characters a break leaves after it. */
    public val minSuffix: Int

    /** The patterns, one to a line, such as `.ach4` or `4b1b`. */
    public val patterns: String

    /** The exception words, one to a line with a hyphen at each break; empty when the set has none. */
    public val exceptions: String
}
