package io.github.yuroyami.kitepdf.epub

/**
 * What a viewer needs from a book's scripts (#41). It is [io.github.yuroyami.kitepdf.core.KiteScriptHandler]
 * of `kitepdf-core`, so the viewer takes one without a dependency on this module (#693).
 */
public typealias EpubScriptHandler = io.github.yuroyami.kitepdf.core.KiteScriptHandler
