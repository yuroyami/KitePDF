package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.hyphenation.HyphenationSets

/**
 * Registers every set of `kitepdf-hyphenation` once, so an app on the `kitepdf` artifact
 * hyphenates every bundled language with no setup, as it did before the sets moved (#687).
 */
internal object BundledHyphenation {
    init {
        Hyphenator.register(HyphenationSets.all)
    }

    /** Touching the object runs its `init` once; this call has no other effect. */
    fun ensure() {}
}
