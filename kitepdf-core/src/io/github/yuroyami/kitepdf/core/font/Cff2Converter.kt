package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.Cff2Converter as Engine

/** Writes the default instance of a CFF2 program as a CFF program, which a PDF can embed (#199). */
public object Cff2Converter {
    /** The glyphs of [cff2] as a CID-keyed CFF program with the same glyph ids. */
    public fun toCff(cff2: CffFont): ByteArray = readingCff { Engine.toCff(cff2.engine) }
}
