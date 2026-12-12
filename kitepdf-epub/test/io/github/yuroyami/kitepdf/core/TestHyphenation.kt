package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.hyphenation.HyphenationSets

/**
 * Registers every bundled set, as the `kitepdf` artifact does for an app (#687). A test class that
 * hyphenates calls it in its `init`, so it does not depend on another class having run first.
 */
internal fun registerBundledHyphenation() {
    Hyphenator.register(HyphenationSets.all)
}
