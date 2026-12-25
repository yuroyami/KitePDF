package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * An annotation with NoRotate stays upright on a turned page, with the upper-left corner of its
 * /Rect in place (ISO 32000-1, 12.5.3, Table 165, bit 5, #1080).
 */
class NoRotateAnnotationTest {

    private val red = 0xFF0000
    private val blue = 0x0000FF
    private val grey = 0x808080

    /** A stamp over (20, 20) to (80, 80): red, with a blue bar at the left of its foot. */
    private fun pdf(rotate: Int, flags: Int, size: Int = 60) = smallPage(
        "0.5 g 0 0 100 100 re f",
        extra = listOf(form("1 0 0 rg 0 0 $size $size re f 0 0 1 rg 0 0 ${size / 2} ${size / 3} re f", bbox = "0 0 $size $size")),
        pageEntries = "/Rotate $rotate /Annots [<< /Type /Annot /Subtype /Stamp /Rect [20 20 80 80] /F $flags /AP << /N 5 0 R >> >>]",
    )

    /** The page as a reader sees it, one pixel a point, y down. */
    private fun shown(pdf: ByteArray): KiteRaster {
        val page = PdfDocument.open(pdf).pages[0]
        val canvas = KiteRasterCanvas(100, 100)
        canvas.clear(RgbColor.WHITE)
        page.renderTo(canvas, page.pageToDeviceBase())
        return canvas.toRaster()
    }

    private fun KiteRaster.expect(color: Int, x: Int, y: Int, what: String) = assertEquals(color, this[x, y] and 0xFFFFFF, "$what at ($x, $y)")

    /** Where the upper-left corner of the /Rect stands on the turned page. */
    private val corners = mapOf(0 to (20 to 20), 90 to (80 to 20), 180 to (80 to 80), 270 to (20 to 80))

    /** Checks that [page] shows the stamp upright from the corner, [size] points a side, as far as it is on the page. */
    private fun expectUpright(page: KiteRaster, rotate: Int, size: Int, what: String) {
        val (x, y) = corners.getValue(rotate)
        fun check(color: Int, dx: Int, dy: Int) {
            if (x + dx < 100 && y + dy < 100) page.expect(color, x + dx, y + dy, what)
        }
        check(red, 3, 3)
        check(red, size - 3, 3)
        check(blue, 3, size - 3)
        check(red, size - 3, size - 3)
        check(grey, size + 3, 3)
        check(grey, 3, size + 3)
        if (x > 3) page.expect(grey, x - 3, minOf(y + 3, 99), "$what, left of it")
        page.expect(grey, minOf(x + 3, 99), y - 3, "$what, above it")
    }

    @Test
    fun the_appearance_stays_upright_on_a_turned_page() {
        for (rotate in corners.keys) expectUpright(shown(pdf(rotate, flags = 4 + 16)), rotate, 60, "/Rotate $rotate")
    }

    @Test
    fun with_no_zoom_it_also_keeps_its_own_size() {
        for (rotate in corners.keys) expectUpright(shown(pdf(rotate, flags = 4 + 8 + 16, size = 12)), rotate, 12, "NoZoom, /Rotate $rotate")
    }

    @Test
    fun without_the_flag_it_turns_with_the_page() {
        val page = shown(pdf(90, flags = 4))
        page.expect(blue, 23, 23, "the foot of the stamp is at the left")
        page.expect(red, 77, 77, "and the rest beside it")
    }

    @Test
    fun a_flattened_page_shows_the_same() {
        for (rotate in corners.keys) for ((flags, size) in listOf(20 to 60, 28 to 12)) {
            val flat = PdfDocument.open(pdf(rotate, flags, size)).edit().apply { flatten() }.saveRewritten()
            expectUpright(shown(flat), rotate, size, "flattened, /Rotate $rotate, /F $flags")
        }
    }

    @Test
    fun a_tap_finds_the_area_that_is_drawn() {
        val pdf = smallPage(
            "",
            extra = listOf(
                form("1 0 0 rg 0 0 30 10 re f", bbox = "0 0 30 10"),
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (a) /Rect [20 50 50 60] /F 20 /AP << /N 5 0 R >> >>",
            ),
            pageEntries = "/Rotate 90 /Annots [6 0 R]",
            catalogEntries = "/AcroForm << /Fields [6 0 R] >>",
        )
        val page = PdfDocument.open(pdf).pages[0]
        // The /Rect is (20, 50) to (50, 60). Turned a quarter to the left about (20, 60), it covers (20, 60) to (30, 90).
        assertNotNull(page.widgetAt(25.0, 85.0), "in the drawn area")
        assertNull(page.widgetAt(45.0, 55.0), "in the /Rect, where nothing shows")
        val hit = assertNotNull(page.widgetAt(25.0, 65.0))
        assertEquals(page.annotationArea(page.annotations.single()), hit.widget.rect)
    }

    @Test
    fun a_redaction_of_the_drawn_area_takes_the_annotation() {
        // On the page turned by 90 the stamp draws over (20, 80) to (80, 140), of which the page shows (20, 80) to (80, 100).
        val doc = PdfDocument.open(pdf(90, flags = 20))
        val edit = doc.edit()
        edit.redactRegion(doc.pages[0], io.github.yuroyami.kitepdf.core.KiteRectangle(30.0, 90.0, 40.0, 95.0))
        assertEquals(0, PdfDocument.open(edit.saveRewritten()).pages[0].annotations.size, "above the /Rect, where the stamp shows")
    }
}
