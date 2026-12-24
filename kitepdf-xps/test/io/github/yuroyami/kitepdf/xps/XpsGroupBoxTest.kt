package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The layer of an element with Opacity is as large as what the element paints (#1368). */
class XpsGroupBoxTest {
    /** Draws [content] with the boxes that the renderer gives its groups, and again with the box of the whole canvas. */
    private fun assertSamePixels(what: String, content: (KiteCanvas) -> Unit): List<KiteRectangle> {
        val boxes = ArrayList<KiteRectangle>()
        fun drawn(whole: Boolean): KiteRaster {
            val raster = KiteRasterCanvas(WIDTH, HEIGHT)
            raster.clear(RgbColor.WHITE)
            content(object : KiteCanvas by raster {
                override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
                    val box = KitePath.Builder().apply { rectangle(bbox.left, bbox.bottom, bbox.width, bbox.height) }.build().rectangleBounds(ctm)!!
                    if (!whole) boxes += box
                    raster.beginTransparencyGroup(if (whole) KiteRectangle(0.0, 0.0, WIDTH.toDouble(), HEIGHT.toDouble()) else box, KiteMatrix.IDENTITY, isolated, knockout, alpha, blendMode)
                }
            })
            return raster.toRaster()
        }
        val tight = drawn(false)
        val large = drawn(true)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) assertEquals(large[x, y], tight[x, y], "$what at ($x, $y)")
        return boxes
    }

    private fun assertBox(l: Double, b: Double, r: Double, t: Double, actual: KiteRectangle, what: String) = assertTrue(
        listOf(l - actual.left, b - actual.bottom, actual.right - r, actual.top - t).all { it in -1e-6..1.0 }, "$what: $actual",
    )

    /** The boxes of the groups of [body], on a page of one pixel for each XPS unit. */
    private fun boxes(body: String): List<KiteRectangle> {
        val document = XpsDocument.open(XpsFixtures.packageBytes(body))
        return assertSamePixels(body) { document.pages.single().renderTo(it, KiteMatrix.scaling(4.0 / 3.0, 4.0 / 3.0)) }
    }

    @Test
    fun a_group_has_the_box_of_its_paint() {
        val square = """<Path Fill="#f00" Data="M40,20L60,20 60,35 40,35Z"/>"""
        assertBox(40.0, 20.0, 60.0, 35.0, boxes("""<Canvas Opacity="0.5">$square</Canvas>""").single(), "a small canvas")
        assertBox(90.0, 20.0, 110.0, 35.0, boxes("""<Canvas Opacity="0.5" RenderTransform="1,0,0,1,50,0">$square</Canvas>""").single(), "a moved canvas")
        val stroked = """<Path Opacity="0.5" Fill="#f00" Stroke="#00f" StrokeThickness="8" StrokeLineJoin="Round" Data="M40,20L60,20 60,35 40,35Z"/>"""
        assertBox(36.0, 16.0, 64.0, 39.0, boxes(stroked).single(), "a thick stroke")
        val nested = boxes("""<Canvas Opacity="0.5"><Path Fill="#0f0" Data="M100,60L110,60 110,70Z"/><Canvas Opacity="0.5">$square</Canvas></Canvas>""")
        assertBox(40.0, 20.0, 110.0, 70.0, nested[0], "the outer group")
        assertBox(40.0, 20.0, 60.0, 35.0, nested[1], "the inner group")
        val caps = """<Path Opacity="0.5" Stroke="#00f" StrokeThickness="9" StrokeStartLineCap="Square" StrokeEndLineCap="Triangle" Data="M40,40L70,60"/>"""
        assertTrue(boxes(caps).single().width < 50.0)
    }

    @Test
    fun a_group_with_text_or_resources_keeps_the_page() {
        val text = """<Glyphs Fill="#000" FontRenderingEmSize="12" OriginX="10" OriginY="12" UnicodeString="a" FontUri="missing"/>"""
        val own = """<Canvas><Canvas.Resources><ResourceDictionary/></Canvas.Resources><Path Fill="#f00" Data="M40,20L60,20 60,35Z"/></Canvas>"""
        for (body in listOf(text, own)) assertTrue(boxes("""<Canvas Opacity="0.5">$body</Canvas>""").single().width >= WIDTH.toDouble(), body)
    }

    private companion object {
        const val WIDTH = 192
        const val HEIGHT = 96
    }
}
