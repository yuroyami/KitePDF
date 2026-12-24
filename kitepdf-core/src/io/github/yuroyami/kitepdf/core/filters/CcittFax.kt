package io.github.yuroyami.kitepdf.core.filters

import io.github.yuroyami.imagekodec.ImageDecodeException
import io.github.yuroyami.imagekodec.codec.CcittFax
import io.github.yuroyami.imagekodec.codec.CcittOptions
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary

/**
 * CCITTFaxDecode: ITU-T T.4 (Group 3) and T.6 (Group 4) facsimile
 * encoding, used as PDF stream filter `/CCITTFaxDecode` (ISO 32000-1
 * §7.4.7). The dominant encoding for monochrome scanned PDFs.
 *
 * Mode is selected by `/K` in DecodeParms:
 *   - `K < 0`  → Pure 2D ("Group 4", T.6): the modern default
 *   - `K = 0`  → Pure 1D ("Group 3 1D", T.4): common in older scans
 *   - `K > 0`  → Mixed 1D/2D (Group 3, T.4)
 *
 * Output is 1 bit per pixel, packed MSB-first, padded to a byte boundary
 * per row. The bit polarity matches the spec default: 0 = black/foreground,
 * 1 = white/background, unless /BlackIs1 is true.
 */
public object CcittFaxFilter : PdfFilter {
    override val name: String = "CCITTFaxDecode"

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray {
        val k = params?.getInt("K")?.toInt() ?: 0
        val columns = params?.getInt("Columns")?.toInt() ?: 1728
        val rows = params?.getInt("Rows")?.toInt() ?: 0
        val endOfBlock = (params?.get("EndOfBlock") as? PdfBoolean)?.value ?: true
        val blackIs1 = (params?.get("BlackIs1") as? PdfBoolean)?.value ?: false
        val encodedByteAlign = (params?.get("EncodedByteAlign") as? PdfBoolean)?.value ?: false
        val endOfLine = (params?.get("EndOfLine") as? PdfBoolean)?.value ?: false

        val opts = CcittOptions(columns, rows, endOfBlock, blackIs1, encodedByteAlign, endOfLine)
        // The algorithm (T.4/T.6 + the shared G4 core JBIG2's MMR regions use)
        // lives in ImageKodec since the codec consolidation.
        return try {
            CcittFax.decode(input, k, opts)
        } catch (e: ImageDecodeException) {
            val rows = wholeRows(input, k, opts) ?: throw e
            kiteWarn { "filter: a fax ends early, keeping what decoded: ${e.message}" }
            rows
        }
    }

    /**
     * The rows of a Group 3 fax before its damage, or null when the first one is damaged already.
     * ImageKodec returns them for Group 4 and throws for Group 3 (#1296). It also decodes a number of
     * rows that it is told, so the largest number that works is searched for, by doubling and then by
     * halves, which costs a few decodes of the good part.
     */
    private fun wholeRows(input: ByteArray, k: Int, options: CcittOptions): ByteArray? {
        fun rows(count: Int): ByteArray? = try {
            CcittFax.decode(input, k, options.copy(rows = count, endOfBlock = false))
        } catch (_: ImageDecodeException) {
            null
        }
        var good = 0
        var best: ByteArray? = null
        var bad = 1
        while (bad <= MAX_SALVAGED_ROWS) {
            best = rows(bad) ?: break
            good = bad
            bad *= 2
        }
        while (bad - good > 1) {
            val middle = (good + bad) / 2
            val decoded = rows(middle)
            if (decoded != null) {
                good = middle
                best = decoded
            } else {
                bad = middle
            }
        }
        return best
    }

    /** More rows than a page of 100 inches has at 600 dots an inch. */
    private const val MAX_SALVAGED_ROWS = 1 shl 16
}
