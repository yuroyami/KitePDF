package io.github.yuroyami.kitepdf.epub.write

/** How [EpubEditor.saveAsKindle] compresses the text of a book. */
public enum class KindleCompression {
    /** Fast to write and to read. */
    PALM_DOC,

    /** Makes a smaller file, with one dictionary of phrases for the whole book. It takes longer to write. */
    HUFF_CDIC,
}
