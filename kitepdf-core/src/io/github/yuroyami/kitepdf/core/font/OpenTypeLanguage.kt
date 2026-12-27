package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.OpenTypeLanguage as Engine

/** The OpenType language system tags of BCP 47 language tags. */
public object OpenTypeLanguage {
    /** The OpenType tag of [bcp47], such as `URD ` for `ur`, or null for a language that has none. */
    public fun tagOf(bcp47: String): String? = Engine.tagOf(bcp47)
}
