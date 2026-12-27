package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.TrueTypeSubsetter as Engine

/**
 * Produces a subset TrueType font containing only the glyphs a document uses
 * (plus their composite-glyph dependencies and `.notdef`).
 *
 * Glyphs are renumbered to a dense 0..N-1 range, so the caller must map the
 * original glyph ids to the new ones. [Subset.oldToNew] exposes that map, and the
 * embedder turns it into a PDF `/CIDToGIDMap` stream (the content stream keeps the
 * *original* glyph ids as codes, and the map redirects them to the subset).
 */
public object TrueTypeSubsetter {

    public class Subset(public val fontBytes: ByteArray, public val oldToNew: Map<Int, Int>)

    public fun subset(font: TrueTypeFont, usedGids: Set<Int>): Subset =
        readingFont { Engine.subset(font.engine, usedGids).let { Subset(it.fontBytes, it.oldToNew) } }
}
