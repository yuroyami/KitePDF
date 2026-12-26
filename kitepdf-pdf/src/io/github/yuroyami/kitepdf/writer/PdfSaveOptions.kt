package io.github.yuroyami.kitepdf.writer

/** How [PdfEditor.saveRewritten] compresses the streams of a file: its page content, fonts, samples of images and the rest. */
public enum class PdfCompression {
    /** Each stream that did not change keeps its bytes. The fastest save. */
    Keep,

    /**
     * The smallest Flate data that KitePDF can make (ISO 32000-1, 7.4.4). Every stream is compressed again, the ones
     * with no filter, LZW, run lengths and ASCII filters too. Every reader opens the file. It takes some seconds for a
     * large one.
     */
    Flate,

    /**
     * Brotli data. Four files of the test corpus got 5 to 39 percent smaller than with [Flate]. This is an extension of PDF 2.0 by the PDF Association
     * (EXTN-BROTLI-1), and most readers of today do not have it: they show empty pages or refuse the file. Use it only
     * where you choose the reader, for example an app that shows its own files with KitePDF.
     */
    Brotli,
}

/** How [PdfEditor.saveRewritten] stores the JPEG images of a file. No choice here changes a pixel. */
public enum class PdfJpegPacking {
    /** Each image keeps its bytes. */
    Keep,

    /** The same coefficients with Huffman tables made for the image, as `jpegtran -optimize` writes them. */
    Baseline,

    /** As [Baseline], or as a progressive JPEG where that is smaller, which it usually is. A PDF can hold one since version 1.3 (ISO 32000-1, 7.4.8). */
    Progressive,
}

/**
 * How [PdfEditor.saveRewritten] writes a file. The defaults are the ones of a plain `saveRewritten()`.
 *
 * For the smallest file that every reader opens:
 *
 * ```kotlin
 * editor.saveRewritten(PdfSaveOptions(PdfCompression.Flate, PdfJpegPacking.Progressive))
 * ```
 *
 * A stream or an image that would not get smaller keeps its bytes, and so does one that is damaged or has more than
 * 64 MiB, because packing holds a stream whole. A metadata stream with no filter stays in clear, because programs
 * that do not read PDF look for it in the file (14.3.2).
 */
public class PdfSaveOptions(
    public val compression: PdfCompression = PdfCompression.Keep,
    public val jpegs: PdfJpegPacking = PdfJpegPacking.Keep,
    /**
     * True to pack the objects that are not streams into an object stream (7.5.7), which needs a reader of PDF 1.5.
     * On when [compression] makes the file smaller.
     */
    public val useObjectStreams: Boolean = compression != PdfCompression.Keep,
    /** False to write an encrypted document in clear, with no password and no permissions. */
    public val keepEncryption: Boolean = true,
)
