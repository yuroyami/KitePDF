package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KitePath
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the deepest nesting takes of the stack, measured on the native target that a Linux host runs. A
 * secondary thread on Apple platforms has 512 KB, and a debug build for Kotlin/Native takes several times
 * the stack of a release build (#1069).
 */
@OptIn(ExperimentalForeignApi::class)
class NestedFormsStackTest {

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

    /** Stands for the outline of a host font, so that text can be stroked. */
    private val glyph = KitePath.Builder().apply { rectangle(0.0, 0.0, 500.0, 700.0) }.build()

    @Test
    fun the_deepest_nesting_leaves_room_on_a_small_stack() {
        for (kinds in listOf("f", "g", "p", "t", "m", "x", "k", "s", "gptm", "sm", "a", "b", "c", "hh" + "m".repeat(26), "m".repeat(26) + "hh")) {
            val pdf = deeplyNestedPage(40, kinds)
            assertFits("drawing $kinds") { RasterPage(pdf, scale = 1, hostOutlines = { _, _ -> glyph }) }
        }
    }

    @Test
    fun reading_the_text_of_the_deepest_nesting_leaves_room_on_a_small_stack() {
        val pdf = deeplyNestedPage(40, "f")
        assertFits("reading text") { PdfDocument.open(pdf).pages[0].extractText() }
    }
}
