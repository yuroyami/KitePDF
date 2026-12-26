package io.github.yuroyami.kitepdf.core

/**
 * A document whose pages can share compressed data, as a solid 7z or RAR comic does, where reading
 * one page decodes the pages before it. A viewer that needs something of every page, such as its size or its
 * thumbnail, gets it here in one run over the data (#1433).
 *
 * The runs block, so call them away from the UI thread. A page can draw in another thread meanwhile.
 */
@KiteRawApi
public interface KiteSolidPages {
    /** Whether pages of this document share data. When it is false, each page reads by itself and the rest of this interface has no use. */
    public val hasSharedPages: Boolean

    /** Whether page [index] shares data. One that does not reads by itself, and no run here reads it. */
    public fun isShared(index: Int): Boolean

    /** Reads the size of every shared page that is not known. Each of them has [KitePage.isSizeKnown] true as soon as its size is found. */
    public fun readSizes()

    /** Whether page [index] draws at [height] pixels without decoding the pages before it. */
    public fun hasThumbnail(index: Int, height: Int): Boolean

    /**
     * Makes the thumbnail of every page for which [hasThumbnail] is false, in the order of the file. The
     * document keeps them, each of [height] pixels or a little more, or less in a document of very many pages.
     * It stops after the page it is at once [cancellation] reads true.
     */
    public fun readThumbnails(height: Int, cancellation: KiteCancellation)
}
