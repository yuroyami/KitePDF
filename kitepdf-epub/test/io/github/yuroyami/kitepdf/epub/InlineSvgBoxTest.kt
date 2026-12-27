package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An inline `<svg>` of a book is a box of the page: its opacity applies once, its `overflow` clips, and its lengths count from the text around it. */
class InlineSvgBoxTest {
    /** The first page of a book of [body] without a margin, with one pixel for each CSS pixel. */
    private fun page(
        body: String, extra: List<Pair<String, ByteArray>> = emptyList(),
        settings: EpubSettings = EpubSettings(pageWidth = SIZE * 0.75, pageHeight = SIZE * 0.75, margin = 0.0),
        rules: String = "svg,img{display:block}",
    ): KiteRaster {
        val css = "<style>body,p,div{margin:0} $rules</style>"
        val page = EpubDocument.open(EpubFixtures.epub(css + body, extra), settings).pages.first()
        val canvas = KiteRasterCanvas(SIZE, SIZE)
        canvas.clear(RgbColor.WHITE)
        page.renderTo(canvas, KiteMatrix(4 / 3.0, 0.0, 0.0, -4 / 3.0, 0.0, SIZE.toDouble()))
        return canvas.toRaster()
    }

    private fun KiteRaster.assertPixel(rgb: Int, x: Int, y: Int, what: String) {
        val at = this[x, y]
        val near = listOf(16, 8, 0).all { abs((at shr it and 255) - (rgb shr it and 255)) <= 2 }
        assertTrue(near, "$what at ($x, $y): ${(at and 0xffffff).toString(16)}, not ${rgb.toString(16)}")
    }

    /** The first and the last column of row [y], or row of column [x], that is not white, or null for none. */
    private fun KiteRaster.inkAcross(y: Int): IntRange? = (0 until SIZE).filter { this[it, y] and 0xffffff != 0xffffff }.let { if (it.isEmpty()) null else it.first()..it.last() }
    private fun KiteRaster.inkDown(x: Int): IntRange? = (0 until SIZE).filter { this[x, it] and 0xffffff != 0xffffff }.let { if (it.isEmpty()) null else it.first()..it.last() }

    private fun svg(attrs: String, inner: String, size: Int = 40) = "<svg xmlns='http://www.w3.org/2000/svg' width='$size' height='$size' $attrs>$inner</svg>"

    private val square = "<rect width='40' height='40' fill='red'/>"

    /** Wider than the picture, inside a group with opacity. */
    private val wide = "<g opacity='.5'><rect y='10' width='80' height='20' fill='red'/></g>"

    @Test
    fun the_opacity_of_an_svg_applies_once() {
        for ((what, body) in listOf(
            "a rule" to "<style>.o{opacity:.5}</style>${svg("class='o'", square)}",
            "a style" to svg("style='opacity:.5'", square),
            "an attribute" to svg("opacity='.5'", square),
            "an inline svg" to "<div style='font-size:0;line-height:0'>${svg("style='opacity:.5;display:inline'", square)}</div>",
            "an svg beside text" to "<div>${svg("style='opacity:.5;display:inline'", square)} text</div>",
            "an svg with a frame beside text" to "<div>${svg("style='opacity:.5;display:inline;background:blue'", square)} text</div>",
        )) page(body).assertPixel(0xff7f7f, 20, 20, what)
    }

    @Test
    fun the_opacity_of_a_picture_beside_text_applies() {
        val file = "OEBPS/art.svg" to svg("", square).encodeToByteArray()
        page("<div><img src='art.svg' alt='' style='opacity:.5;display:inline'/> text</div>", listOf(file)).assertPixel(0xff7f7f, 20, 20, "an img")
    }

    @Test
    fun an_svg_clips_what_is_outside_its_box() {
        for ((what, attrs) in listOf("no overflow" to "", "hidden" to "overflow='hidden'", "auto" to "style='overflow:auto'", "a viewBox" to "viewBox='0 0 40 40'")) {
            assertEquals(0..39, page(svg(attrs, "<rect x='-20' y='10' width='80' height='20' fill='red'/>")).inkAcross(20), what)
        }
        val padded = page(svg("style='padding:5px'", "<rect x='-20' y='10' width='80' height='20' fill='red'/>"))
        assertEquals(5..44, padded.inkAcross(25), "the box of the content, not the padding")
    }

    @Test
    fun a_visible_overflow_shows_a_group_whole() {
        val text = "<g opacity='.5'><rect y='10' width='80' height='20' fill='red'/><text x='5' y='20' font-size='4'>a</text></g>"
        for ((what, body) in listOf(
            "a rule" to "<style>.v{overflow:visible}</style>${svg("class='v'", wide)}",
            "a style" to svg("style='overflow:visible'", wide),
            "an attribute" to svg("overflow='visible'", wide),
            "a viewBox" to svg("overflow='visible' viewBox='0 0 40 40'", wide),
            "a group with text" to svg("overflow='visible'", text),
        )) {
            val page = page(body)
            assertEquals(0..79, page.inkAcross(28), what)
            page.assertPixel(0xff7f7f, 70, 28, what)
        }
    }

    @Test
    fun the_overflow_that_an_svg_computes_to_counts() {
        for ((what, body) in listOf(
            "inherit in a style" to "<div style='overflow:visible'>${svg("style='overflow:inherit'", wide)}</div>",
            "inherit in a rule" to "<style>svg{overflow:inherit}</style>${svg("", wide)}",
            "inherit in the attribute" to svg("overflow='inherit'", wide),
            "both longhands" to svg("style='overflow-x:visible;overflow-y:visible'", wide),
            "both longhands in a rule" to "<style>svg{overflow-x:visible;overflow-y:visible}</style>${svg("", wide)}",
            "a style over a rule" to "<style>svg{overflow:hidden}</style>${svg("style='overflow:visible'", wide)}",
            "initial" to svg("style='overflow:initial'", wide),
            "a variable" to "<div style='--o:visible'>${svg("style='overflow:var(--o)'", wide)}</div>",
        )) assertEquals(0..79, page(body).inkAcross(28), what)
        for ((what, body) in listOf(
            "inherit from a box that clips" to "<div style='overflow:hidden'>${svg("style='overflow:inherit'", wide)}</div>",
            "one longhand" to svg("style='overflow-x:visible'", wide),
            "one longhand that clips" to svg("style='overflow:visible;overflow-y:hidden'", wide),
            "an unknown word" to svg("style='overflow:shown'", wide),
        )) assertEquals(0..39, page(body).inkAcross(28), what)
    }

    /** The size of the svg and what is in it count from one font size, so the drawing fills its box at its own scale. */
    @Test
    fun an_svg_sized_by_its_font_is_not_scaled() {
        fun em(size: String, inner: String, attrs: String = "") = "<svg xmlns='http://www.w3.org/2000/svg' width='$size' height='$size' $attrs>$inner</svg>"
        val one = "<rect width='1em' height='1em'/>"
        for ((what, body) in listOf(
            "em" to "<div style='font-size:40px'>${em("2em", one)}</div>",
            "ex" to "<div style='font-size:40px'>${em("5ex", one)}</div>",
            "calc" to "<div style='font-size:40px'>${em("calc(1em + 30px)", one)}</div>",
            "rem" to "<style>html{font-size:40px}</style><div style='font-size:10px'>${em("2rem", "<rect width='1rem' height='1rem'/>")}</div>",
            "its own font size" to "<div style='font-size:10px'>${em("2em", one, "style='font-size:40px'")}</div>",
            "its own font size as an attribute" to "<div style='font-size:10px'>${em("2em", one, "font-size='40px'")}</div>",
            "a px length" to "<div style='font-size:40px'>${em("2em", "<rect width='40' height='40'/>")}</div>",
            "beside text" to "<div style='font-size:40px;line-height:0'>${em("2em", one, "style='display:inline;vertical-align:top'")}</div>",
        )) {
            val page = page(body)
            assertEquals(0..39, page.inkAcross(3), what)
            assertEquals(0..39, page.inkDown(3), what)
        }
        val fixed = page("<div style='font-size:40px'>${em("20", "<rect width='20' height='20'/>")}</div>")
        assertEquals(0..19, fixed.inkAcross(3), "an svg in px")
        // With no CSS at all the reader's own size counts: 18 points are 24 px.
        val settings = EpubSettings(pageWidth = SIZE * 0.75, pageHeight = SIZE * 0.75, margin = 0.0, fontSize = 18.0)
        val read = page("<style>div{font-size:1em}</style><div>${em("2em", one)}</div>", settings = settings)
        assertEquals(0..23, read.inkAcross(3), "the size of the reader")
        assertEquals(0..23, read.inkDown(3), "the size of the reader")
    }

    @Test
    fun an_em_counts_from_the_font_size_around_the_svg() {
        val em = svg("", "<rect width='1em' height='1em'/>", 100)
        for ((what, body) in listOf(
            "a style" to "<div style='font-size:40px'>$em</div>",
            "a rule" to "<style>.big{font-size:40px}</style><div class='big'><p>$em</p></div>",
            "a rem" to "<style>html{font-size:20px}</style><div style='font-size:2rem'>$em</div>",
            "an em of an em" to "<div style='font-size:20px'><div style='font-size:2em'>$em</div></div>",
            "a variable" to "<div style='--s:40px;font-size:var(--s)'>$em</div>",
            "the svg's own size" to "<div style='font-size:20px'>${svg("style='font-size:2em'", "<rect width='1em' height='1em'/>", 100)}</div>",
            "a rem in the svg" to "<style>html{font-size:40px}</style><div style='font-size:10px'>${svg("", "<rect width='1rem' height='1rem'/>", 100)}</div>",
            "an svg beside text" to "<div style='font-size:40px;line-height:0'><svg xmlns='http://www.w3.org/2000/svg' width='100' height='100' style='display:inline;vertical-align:top'><rect width='1em' height='1em'/></svg></div>",
        )) {
            val page = page(body)
            assertEquals(0..39, page.inkAcross(3), what)
            assertEquals(0..39, page.inkDown(3), what)
        }
    }

    @Test
    fun an_em_that_an_svg_inherits_counts_from_where_it_was_declared() {
        val line = svg("style='font-size:10px'", "<path d='M0 20H80' stroke='black'/>", 100)
        for ((what, body) in listOf(
            "a style" to "<div style='font-size:40px;stroke-width:.1em'>$line</div>",
            "a rule" to "<style>.a{font-size:40px;stroke-width:.1em}</style><div class='a'>$line</div>",
            "a size above" to "<div style='font-size:40px'><div style='stroke-width:.1em'><p style='font-size:5px'>$line</p></div></div>",
            "a calc" to "<div style='font-size:40px;stroke-width:calc(.05em + 2px)'>$line</div>",
        )) assertEquals(18..21, page(body).inkDown(40), what)
        val dashes = page("<div style='font-size:40px;stroke-dasharray:.5em 1em;stroke-width:4px'>$line</div>")
        assertEquals(listOf(0, 20, 60), (0 until 80).filter { x -> dashes[x, 20] and 0xffffff != (if (x == 0) 0xffffff else dashes[x - 1, 20] and 0xffffff) }, "dashes")
    }

    @Test
    fun an_svg_file_counts_from_sixteen_pixels() {
        val file = "OEBPS/art.svg" to svg("", "<rect width='1em' height='1rem'/>", 100).encodeToByteArray()
        val page = page("<style>html{font-size:30px}</style><div style='font-size:40px'><img src='art.svg' alt=''/></div>", listOf(file))
        assertEquals(0..15, page.inkAcross(3))
        assertEquals(0..15, page.inkDown(3))
    }

    /** What a style or the attribute transforms is the box of the svg, once, about its middle (#1463). The places are Chromium's. */
    @Test
    fun a_transform_moves_the_box_once() {
        for ((what, body) in listOf(
            "a rule" to "<style>.m{transform:translate(20px,0)}</style>${svg("class='m'", square)}",
            "a style" to svg("style='transform:translate(20px,0)'", square),
            "the attribute" to svg("transform='translate(20 0)'", square),
            "calc" to svg("style='transform:translate(calc(5px + 3 * 5px), calc(1px - 1px))'", square),
            "translate" to "<style>.m{translate:20px}</style>${svg("class='m'", square)}",
            "beside text" to "<div style='font-size:0;line-height:0'>${svg("style='transform:translate(20px,0);display:inline'", square)}</div>",
        )) assertEquals(20..59, page(body).inkAcross(20), what)
        // CSS Transforms 2, 9: translate, rotate and scale, then transform, whatever their order in the style.
        page(svg("style='transform:translate(10px,0);scale:.5;translate:40px 20px'", square)).let {
            assertEquals(55..74, it.inkAcross(40), "all together")
            assertEquals(30..49, it.inkDown(60), "all together")
        }
        val half = "<rect width='20' height='40' fill='red'/>"
        for ((what, attrs) in listOf("a style" to "style='transform:rotate(90deg)'", "rotate" to "style='rotate:z 90deg'", "the attribute" to "transform='rotate(90)'")) {
            val page = page(svg(attrs, half))
            assertEquals(0..39, page.inkAcross(10), what)
            assertEquals(0..19, page.inkDown(20), what)
        }
    }

    @Test
    fun a_rule_clips_masks_and_filters_the_svg() {
        val clip = "<clipPath id='c'><rect width='20' height='40'/></clipPath>"
        val mask = "<mask id='m'><rect width='20' height='40' fill='white'/></mask>"
        assertEquals(0..19, page("<style>svg{clip-path:url(#c)}</style>${svg("", clip + square)}").inkAcross(20), "clip-path")
        assertEquals(0..19, page("<style>svg{mask:url(#m)}</style>${svg("", mask + square)}").inkAcross(20), "mask")
        for (attrs in listOf("", "viewBox='0 0 80 80'")) {
            val shape = page("<style>svg{clip-path:circle(10px at 20px 20px)}</style>${svg(attrs, "<rect width='80' height='80'/>")}")
            assertEquals(10..29, shape.inkAcross(20), "a circle $attrs")
        }
        page("<style>svg{filter:grayscale(1)}</style>${svg("", square)}").assertPixel(0x363636, 20, 20, "filter")
        // The region of the filter counts from the box of the svg, not from what it draws.
        val offset = "<filter id='f'><feOffset dx='10'/></filter><rect width='20' height='40' fill='red'/>"
        assertEquals(10..29, page("<style>svg{filter:url(#f)}</style>${svg("", offset)}").inkAcross(20), "a filter that moves")
    }

    /** The attribute hides an outermost svg too, and any `display` of a style beats it. The page's own rule here is `display: block`. */
    @Test
    fun the_display_attribute_of_an_svg_counts_below_its_styles() {
        assertEquals(null, page("<div>${svg("display='none'", square)}</div><p>.</p>", rules = "").inkDown(38))
        assertEquals(0..39, page(svg("display='none'", square)).inkAcross(20))
        assertEquals(null, page(svg("style='display:none'", square) + "<p>.</p>").inkDown(38))
    }

    /** The places are Chromium's. */
    @Test
    fun a_transform_attribute_reads_as_svg_writes_it() {
        fun across(attrs: String) = page(svg(attrs, square)).inkAcross(20)
        for (attrs in listOf("transform='translate(30-10)'", "transform='translate(30,-10)'", "transform=' translate ( 30 , -10 ) '", "transform='translate(25),translate(5 -10)'")) {
            assertEquals(30..69, across(attrs), attrs)
        }
        // One in error does nothing.
        for (error in listOf("translate(20,10) foo", "rotate(30 30)", "rotate(30deg)", "translate(20px)", "translate(20 10", "TRANSLATE(20)", "translate(20,)", "translate(20),")) {
            assertEquals(0..39, across("transform='$error'"), error)
        }
        val half = "<rect width='20' height='40' fill='red'/>"
        assertEquals(10..29, page(svg("transform='rotate(90)' transform-origin='10 20'", half)).inkDown(20), "an origin")
        page(svg("transform='${"scale(".repeat(100_000)}'", square)).assertPixel(0xff0000, 20, 20, "a long one")
    }

    @Test
    fun a_transform_applies_in_vertical_writing() {
        for ((mode, at) in listOf("vertical-rl" to 160, "vertical-lr" to 0)) for (style in listOf("display:inline;vertical-align:top", "display:block")) {
            fun moved(transform: String) = page("<style>html{writing-mode:$mode}</style><div style='font-size:0;line-height:0'>${svg("style='$style;$transform'", square)}</div>")
            val still = moved("")
            assertEquals(at..at + 39, still.inkAcross(20), "$mode $style")
            val shifted = moved("transform:translate(${if (at == 0) 20 else -20}px,10px)")
            assertEquals(if (at == 0) 20..59 else 140..179, shifted.inkAcross(30), "$mode $style")
            assertEquals(10..49, shifted.inkDown(if (at == 0) 30 else 150), "$mode $style")
        }
    }

    /** They count in the pixels of the box, outside the viewBox, as in Chromium. */
    @Test
    fun a_clip_a_mask_and_a_filter_count_in_the_pixels_of_the_box() {
        val rect = "<rect x='10' y='10' width='20' height='10' fill='white'/>"
        val all = "<rect width='80' height='80'/>"
        for (box in listOf("", "viewBox='0 0 40 40'", "viewBox='0 0 20 20'")) for ((what, attrs, def) in listOf(
            Triple("clip-path", "clip-path='url(#a)'", "<clipPath id='a'>$rect</clipPath>"),
            Triple("mask", "mask='url(#a)'", "<mask id='a'>$rect</mask>"),
            Triple("a filter's region", "filter='url(#a)'", "<filter id='a' filterUnits='userSpaceOnUse' x='10' y='10' width='20' height='10'><feOffset/></filter>"),
        )) {
            val page = page(svg("$box $attrs", def + all))
            assertEquals(10..29, page.inkAcross(15), "$what $box")
            assertEquals(10..19, page.inkDown(15), "$what $box")
        }
    }

    @Test
    fun a_switch_of_an_svg_is_not_one_of_epub() {
        val inner = "<switch><g requiredExtensions='http://ns.adobe.com/x'><rect width='9' height='9'/></g><g>$square</g></switch>"
        page(svg("", inner)).assertPixel(0xff0000, 20, 20, "the fallback")
    }

    @Test
    fun a_text_in_an_svg_has_the_font_around_it() {
        fun font(around: String, attrs: String = ""): FontSpec {
            val canvas = RecordingCanvas()
            EpubDocument.open(EpubFixtures.epub(around.replace("%", svg(attrs, "<text y='20'>AB</text>")))).pages[0].renderTo(canvas)
            return canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().single().fontSpec
        }
        val plain = font("<div>%</div>")
        assertTrue(!plain.bold && !plain.italic, "$plain")
        val styled = font("<div style='font:italic bold 20px monospace'>%</div>")
        assertTrue(styled.bold && styled.italic && styled.family == KiteFontFamily.Monospace, "$styled")
        assertTrue(font("<div style='font:oblique 10deg bolder 20px serif'>%</div>").let { it.bold && it.italic }, "bolder and oblique")
        assertEquals(KiteFontFamily.Serif, plain.family, "the font of the page")
        assertTrue(font("<h1>%</h1>").bold, "a heading")
        assertTrue(!font("<h1>%</h1>", "font-weight='normal'").bold, "the svg's own weight")
    }

    private companion object {
        const val SIZE = 200
    }
}
