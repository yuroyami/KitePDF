package io.github.yuroyami.kitepdf.epub

/** Chapters that nest one kind of box past the depth limit of [HtmlParser], by a name for each. */
internal val nestedLayouts: Map<String, String> = listOf(
    "blocks" to ("<div>" to "</div>"),
    "flex and grid" to ("<div style='display:flex'><div style='display:grid'>" to "</div></div>"),
    "floated blocks" to ("<div style='float:left'>t " to "</div>"),
    "floated spans" to ("text <span style='float:left'>" to "</span>"),
    "floated spans that do not wrap" to ("text <span style='float:left;white-space:nowrap;width:90%'>" to "</span>"),
    "floated tables" to ("text <table style='float:left'><tr><td>" to "</td></tr></table>"),
    "floated grids" to ("t <span style='display:grid;float:left'>t " to "</span>"),
    "floats with columns" to ("t <div style='column-count:2;float:left'>w " to "</div>"),
    "boxes beside floats" to ("<div style='float:left;width:3pt;height:9pt'></div><div style='overflow:hidden'>w " to "</div>"),
    "absolute spans" to ("w <span style='position:absolute;right:1pt'>w " to "</span>"),
    "inline-blocks" to ("w <div style='display:inline-block'>w <p>w</p>" to "</div>"),
).associate { (name, tags) -> name to tags.first.repeat(100) + "deep words" + tags.second.repeat(100) }

/** FB2 books that nest one element 100,000 times around their last words, by its name (#1417). */
internal fun nestedFb2(): Map<String, ByteArray> = listOf("section", "emphasis").associateWith { tag ->
    val deep = "<$tag>".repeat(100_000) + (if (tag == "section") "<p>deep words</p>" else "deep words") + "</$tag>".repeat(100_000)
    val body = if (tag == "section") deep else "<section><p>$deep</p></section>"
    "<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\"><body>$body</body></FictionBook>".encodeToByteArray()
}
