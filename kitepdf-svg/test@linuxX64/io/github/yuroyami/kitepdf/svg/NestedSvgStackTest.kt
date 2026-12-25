package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import platform.posix.free
import platform.posix.memset
import platform.posix.posix_memalign
import platform.posix.pthread_attr_destroy
import platform.posix.pthread_attr_init
import platform.posix.pthread_attr_setstack
import platform.posix.pthread_attr_t
import platform.posix.pthread_create
import platform.posix.pthread_join
import platform.posix.pthread_tVar

/**
 * What the deepest nesting of an SVG takes of the stack, on the native target that a Linux host runs, as
 * `NestedFormsStackTest` of kitepdf-pdf measures it for a PDF (#1412).
 */
@OptIn(ExperimentalForeignApi::class)
class NestedSvgStackTest {

    /**
     * The bytes of stack that [block] takes on a thread of its own: its stack starts full of a pattern,
     * and the deepest byte that changed tells.
     */
    private fun stackOf(block: () -> Unit): Int = memScoped {
        val size = 16 * 1024 * 1024
        val memory = alloc<COpaquePointerVar>()
        assertEquals(0, posix_memalign(memory.ptr, 65536.convert(), size.convert()))
        val stack = memory.value!!.reinterpret<ByteVar>()
        memset(stack, 0x5A, size.convert())
        val attributes = alloc<pthread_attr_t>()
        pthread_attr_init(attributes.ptr)
        assertEquals(0, pthread_attr_setstack(attributes.ptr, stack, size.convert()))
        val thread = alloc<pthread_tVar>()
        val job = StableRef.create(block)
        val run = staticCFunction { argument: COpaquePointer? -> argument!!.asStableRef<() -> Unit>().get()(); null as COpaquePointer? }
        assertEquals(0, pthread_create(thread.ptr, attributes.ptr, run, job.asCPointer()))
        pthread_join(thread.value, null)
        job.dispose()
        pthread_attr_destroy(attributes.ptr)
        var untouched = 0
        while (untouched < size && stack[untouched] == 0x5A.toByte()) untouched++
        free(stack)
        size - untouched
    }

    /** Fails when [block] leaves less than a quarter of the stack that a secondary thread of an Apple platform has. */
    private fun assertFits(what: String, block: () -> Unit) {
        val used = stackOf(block)
        assertTrue(used <= 384 * 1024, "$what took $used bytes of stack")
    }

    private fun svg(body: String) = """<svg xmlns="http://www.w3.org/2000/svg" width="20" height="20">$body</svg>"""

    private fun assertDraws(what: String, source: String) {
        val bytes = source.encodeToByteArray()
        assertFits("drawing $what") {
            val page = SvgDocument.open(bytes).pages.single()
            page.renderTo(KiteRasterCanvas(20, 20), KiteMatrix.IDENTITY)
        }
        assertFits("writing $what") { SvgDocument.open(bytes).pages.single().toSvg() }
    }

    @Test
    fun groups_of_every_kind_in_images_in_each_other_leave_room_on_a_small_stack() {
        val definitions = """<defs><mask id="m"><rect width="20" height="20" fill="#fff"/></mask><clipPath id="c"><rect width="20" height="20"/></clipPath>""" +
            """<filter id="f"><feOffset dx="0"/></filter></defs>"""
        val kinds = listOf("g" to "<g>", "g" to "<g opacity='0.9'>", "g" to "<g mask='url(#m)'>", "g" to "<g clip-path='url(#c)' style='mix-blend-mode:multiply'>", "g" to "<g filter='url(#f)'>", "svg" to "<svg>", "a" to "<a>")
        for (images in listOf(0, 1, 2, 6)) for ((tag, open) in kinds) {
            var inner = svg("<rect width='20' height='20' fill='red'/>")
            repeat(images + 1) { level ->
                val image = if (level == 0) "<rect width='20' height='20' fill='red'/>" else "<image width='20' height='20' href='data:image/svg+xml;base64,${Base64.encode(inner.encodeToByteArray())}'/>"
                inner = svg(definitions + open.repeat(28) + image + "</$tag>".repeat(28))
            }
            assertDraws("$images images of $open", inner)
        }
    }
}
