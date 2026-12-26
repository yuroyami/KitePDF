package io.github.yuroyami.kitepdf.epub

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
 * What the layout of the deepest nesting takes of the stack, measured on the native target that a Linux
 * host runs. A secondary thread on Apple platforms has 512 KB, and a debug build for Kotlin/Native takes
 * several times the stack of a release build (#450, #1192).
 */
@OptIn(ExperimentalForeignApi::class)
class NestedLayoutStackTest {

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

    @Test
    fun a_deeply_nested_fb2_book_opens_on_a_small_stack() {
        for ((name, book) in nestedFb2()) {
            var text = ""
            val used = stackOf { text = EpubDocument.openFb2(book).pages.joinToString(" ") { it.textContent().plainText } }
            println("STACK fb2 $name ${used / 1024}K")
            assertTrue("deep words" in text, name)
            assertTrue(used <= 448 * 1024, "$name takes $used bytes")
        }
    }

    @Test
    fun the_deepest_layout_leaves_room_on_a_small_stack() {
        val used = nestedLayouts.map { (name, body) ->
            val html = "<html><body>$body<p>After.</p></body></html>".encodeToByteArray()
            name to stackOf { EpubDocument.openHtml(html, EpubSettings()).pages.size }
        }
        println(used.joinToString("\n") { (name, bytes) -> "STACK $name ${bytes / 1024}K" })
        // An eighth of the stack stays for the frames of the app below it.
        assertTrue(used.all { it.second <= 400 * 1024 }, used.toString())
    }
}
