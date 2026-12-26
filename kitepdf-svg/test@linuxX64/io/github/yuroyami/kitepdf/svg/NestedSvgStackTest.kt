package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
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

    private fun assertDraws(what: String, bytes: ByteArray) {
        assertFits("drawing $what") {
            val page = SvgDocument.open(bytes).pages.single()
            page.renderTo(KiteRasterCanvas(20, 20), KiteMatrix.IDENTITY)
        }
        assertFits("writing $what") { SvgDocument.open(bytes).pages.single().toSvg() }
    }

    @Test
    fun groups_of_every_kind_in_images_in_each_other_leave_room_on_a_small_stack() {
        for (images in listOf(0, 1, 2, 6)) for (kind in NestedSvg.KINDS) assertDraws("$images images of $kind", NestedSvg.source(images, kind))
    }
}
