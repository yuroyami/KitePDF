package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.StandardAdvances
import io.github.yuroyami.kitepdf.epub.css.GenericFont

/** The advances of text in a font that the book does not embed, which [StandardAdvances] gives, by the generic family of CSS. */
internal object FontMetrics {

    /** Advance of [cp] in 1/1000 em for the selected base-14 face. */
    fun advance1000(cp: Int, bold: Boolean = false, italic: Boolean = false, family: GenericFont = GenericFont.SERIF): Int =
        StandardAdvances.advance1000(
            cp,
            when (family) {
                GenericFont.MONO -> KiteFontFamily.Monospace
                GenericFont.SANS -> KiteFontFamily.SansSerif
                GenericFont.SERIF -> KiteFontFamily.Serif
            },
            bold, italic,
        )

    /** See [StandardAdvances.isWide]. */
    fun isWide(cp: Int): Boolean = StandardAdvances.isWide(cp)

    /** Advance of [cp] in points at [fontSize]. */
    fun advancePt(cp: Int, fontSize: Double, bold: Boolean = false, italic: Boolean = false, family: GenericFont = GenericFont.SERIF): Double =
        advance1000(cp, bold, italic, family) * fontSize / 1000.0
}
