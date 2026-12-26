package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.KitePDF
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Symbol and ZapfDingbats draw the signs of their built-in encodings (ISO 32000-1, Annex D.5 and D.6; #1111). */
class SymbolTextTest {

    private fun bytes(font: StandardFont, text: String) = PdfText.encodeContentString(text, font).map { it.toInt() and 0xFF }

    @Test
    fun a_sign_has_the_code_of_its_font() {
        assertEquals(listOf(0x34, 0x20, 0x6E), bytes(StandardFont.ZapfDingbats, "\u2714 \u25A0"))
        assertEquals(listOf(0x61, 0x20, 0xA3, 0x20, 0x62), bytes(StandardFont.Symbol, "\u03B1 \u2264 \u03B2"))
        // Both the letters and the signs that look the same.
        assertEquals(listOf(0x44, 0x44, 0x57, 0x57, 0x6D, 0x6D), bytes(StandardFont.Symbol, "\u0394\u2206\u03A9\u2126\u03BC\u00B5"))
        assertEquals(listOf(0xD2, 0xB4), bytes(StandardFont.Symbol, "\u00AE\u00D7"))
    }

    @Test
    fun the_codes_of_the_letters_go_on_working() {
        assertEquals("4lnu".map { it.code }, bytes(StandardFont.ZapfDingbats, "4lnu"))
        assertEquals("abg".map { it.code }, bytes(StandardFont.Symbol, "abg"))
    }

    @Test
    fun a_character_that_the_font_lacks_is_a_question_mark_or_a_space() {
        assertEquals(listOf('?'.code), bytes(StandardFont.Symbol, "\u4E00"))
        assertEquals(listOf(' '.code), bytes(StandardFont.ZapfDingbats, "\u4E00"))
    }

    @Test
    fun a_latin_font_writes_what_it_wrote() {
        val text = "caf\u00E9 \u2019 \u2714"
        for (font in listOf(StandardFont.Helvetica, StandardFont.TimesRoman)) assertContentEquals(PdfText.encodeContentString(text), PdfText.encodeContentString(text, font))
    }

    @Test
    fun the_page_reads_back_what_was_written() {
        val pdf = PdfBuilder().page {
            text(StandardFont.Symbol, 20.0, 50.0, 700.0, "\u03B1 \u2264 \u03B2")
            save(); text(StandardFont.Helvetica, 20.0, 50.0, 680.0, "a"); restore()
            text(StandardFont.ZapfDingbats, 20.0, 50.0, 650.0, "4 \u2714")
        }.build()
        assertEquals("\u03B1 \u2264 \u03B2\na\n\u2714 \u2714", KitePDF.open(pdf).pages[0].extractText().trim())
    }

    /** The widths of the Adobe font metrics files, by code. */
    @Test
    fun the_width_is_the_one_of_the_sign() {
        for ((font, metrics) in listOf(StandardFont.Symbol to symbol, StandardFont.ZapfDingbats to dingbats)) {
            val symbols = SymbolText.of(font)!!
            for ((code, width) in metrics.split(' ').map { it.split('=') }) assertEquals(width.toInt(), symbols.width(code.toInt()), "${font.baseFont} $code")
        }
        assertEquals(31.8, StandardFont.Symbol.stringWidth("abg", 20.0), 0.1)
        assertEquals(16.9, StandardFont.ZapfDingbats.stringWidth("4", 20.0), 0.1)
        assertEquals(StandardFont.ZapfDingbats.stringWidth("4", 20.0), StandardFont.ZapfDingbats.stringWidth("\u2714", 20.0))
    }

    private companion object {
        const val symbol =
            "32=250 33=333 34=713 35=500 36=549 37=833 38=778 39=439 40=333 41=333 42=500 43=549 44=250 45=549 46=250 " +
            "47=278 48=500 49=500 50=500 51=500 52=500 53=500 54=500 55=500 56=500 57=500 58=278 59=278 60=549 61=549 " +
            "62=549 63=444 64=549 65=722 66=667 67=722 68=612 69=611 70=763 71=603 72=722 73=333 74=631 75=722 76=686 " +
            "77=889 78=722 79=722 80=768 81=741 82=556 83=592 84=611 85=690 86=439 87=768 88=645 89=795 90=611 91=333 " +
            "92=863 93=333 94=658 95=500 96=500 97=631 98=549 99=549 100=494 101=439 102=521 103=411 104=603 105=329 " +
            "106=603 107=549 108=549 109=576 110=521 111=549 112=549 113=521 114=549 115=603 116=439 117=576 118=713 " +
            "119=686 120=493 121=686 122=494 123=480 124=200 125=480 126=549 160=750 161=620 162=247 163=549 164=167 " +
            "165=713 166=500 167=753 168=753 169=753 170=753 171=1042 172=987 173=603 174=987 175=603 176=400 177=549 " +
            "178=411 179=549 180=549 181=713 182=494 183=460 184=549 185=549 186=549 187=549 188=1000 189=603 190=1000 " +
            "191=658 192=823 193=686 194=795 195=987 196=768 197=768 198=823 199=768 200=768 201=713 202=713 203=713 " +
            "204=713 205=713 206=713 207=713 208=768 209=713 210=790 211=790 212=890 213=823 214=549 215=250 216=713 " +
            "217=603 218=603 219=1042 220=987 221=603 222=987 223=603 224=494 225=329 226=790 227=790 228=786 229=713 " +
            "230=384 231=384 232=384 233=384 234=384 235=384 236=494 237=494 238=494 239=494 241=329 242=274 243=686 " +
            "244=686 245=686 246=384 247=384 248=384 249=384 250=384 251=384 252=494 253=494 254=494"

        const val dingbats =
            "32=278 33=974 34=961 35=974 36=980 37=719 38=789 39=790 40=791 41=690 42=960 43=939 44=549 45=855 46=911 " +
            "47=933 48=911 49=945 50=974 51=755 52=846 53=762 54=761 55=571 56=677 57=763 58=760 59=759 60=754 61=494 " +
            "62=552 63=537 64=577 65=692 66=786 67=788 68=788 69=790 70=793 71=794 72=816 73=823 74=789 75=841 76=823 " +
            "77=833 78=816 79=831 80=923 81=744 82=723 83=749 84=790 85=792 86=695 87=776 88=768 89=792 90=759 91=707 " +
            "92=708 93=682 94=701 95=826 96=815 97=789 98=789 99=707 100=687 101=696 102=689 103=786 104=787 105=713 " +
            "106=791 107=785 108=791 109=873 110=761 111=762 112=762 113=759 114=759 115=892 116=892 117=788 118=784 " +
            "119=438 120=138 121=277 122=415 123=392 124=392 125=668 126=668 128=390 129=390 130=317 131=317 132=276 " +
            "133=276 134=509 135=509 136=410 137=410 138=234 139=234 140=334 141=334 161=732 162=544 163=544 164=910 " +
            "165=667 166=760 167=760 168=776 169=595 170=694 171=626 172=788 173=788 174=788 175=788 176=788 177=788 " +
            "178=788 179=788 180=788 181=788 182=788 183=788 184=788 185=788 186=788 187=788 188=788 189=788 190=788 " +
            "191=788 192=788 193=788 194=788 195=788 196=788 197=788 198=788 199=788 200=788 201=788 202=788 203=788 " +
            "204=788 205=788 206=788 207=788 208=788 209=788 210=788 211=788 212=894 213=838 214=1016 215=458 216=748 " +
            "217=924 218=748 219=918 220=927 221=928 222=928 223=834 224=873 225=828 226=924 227=924 228=917 229=930 " +
            "230=931 231=463 232=883 233=836 234=836 235=867 236=867 237=696 238=696 239=874 241=874 242=760 243=946 " +
            "244=771 245=865 246=771 247=888 248=967 249=888 250=831 251=873 252=927 253=970 254=918"
    }
}
