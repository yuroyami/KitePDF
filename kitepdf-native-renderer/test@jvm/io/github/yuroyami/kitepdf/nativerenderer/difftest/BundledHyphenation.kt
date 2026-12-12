package io.github.yuroyami.kitepdf.nativerenderer.difftest

import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.hyphenation.HyphenationSets

/**
 * Registers every bundled hyphenation set, as the `kitepdf` artifact does for an app (#687). The
 * EPUB tests call it in their `init`, so their page counts and pixels do not depend on test order.
 */
internal fun registerBundledHyphenation() {
    Hyphenator.register(HyphenationSets.all)
}
