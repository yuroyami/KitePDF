package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitefont.SfntWriter
import io.github.yuroyami.kitefont.TrueTypeFont as EngineFont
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
        readingFont { Engine.subset(withGlyphs(font), usedGids).let { Subset(it.fontBytes, it.oldToNew) } }

    /** The program of [font], with empty glyphs for one that has none, such as a font of colour bitmaps. KiteFont cuts outlines only. */
    private fun withGlyphs(font: TrueTypeFont): EngineFont {
        if (font.engine.hasTable("glyf") && font.engine.hasTable("loca")) return font.engine
        val tables = LinkedHashMap<String, ByteArray>()
        for (tag in KEPT) font.rawTable(tag)?.let { tables[tag] = it }
        tables["loca"] = ByteArray((font.numGlyphs + 1) * 4)
        tables["glyf"] = ByteArray(0)
        return EngineFont.parse(SfntWriter.assemble(tables), 0, allowCutGlyphs = true)
    }

    private val KEPT = listOf("head", "hhea", "maxp", "hmtx", "cmap", "name", "OS/2", "cvt ", "fpgm", "prep")
}
