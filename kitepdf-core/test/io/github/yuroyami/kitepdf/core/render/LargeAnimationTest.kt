package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteAnimation
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.imagekodec.KiteFrame
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An animation whose frames take too much memory at their full size plays all the same (#1453). */
class LargeAnimationTest {

    /** The gray of frame [index], and how long it shows. */
    private fun gray(index: Int) = 20 + index * 3 % 200
    private fun delay(index: Int) = 40 + index % 5 * 10

    private fun animated(width: Int, height: Int, frames: Int, loops: Long): KiteImageAnimation {
        val file = ImageKodec.encodePng(
            KiteAnimation(width, height, List(frames) { KiteFrame(KiteBitmap(width, height, IntArray(width * height).apply { fill((0xFF shl 24) or gray(it) * 0x010101) }), delay(it), delay(it) / 10) }, loops),
        )
        return assertNotNull(KiteImageAnimation.probe(file))
    }

    private fun KiteImageAnimation.drawAt(width: Double, height: Double) = currentFrame(KiteMatrix(width, 0.0, 0.0, -height, 0.0, height))

    private fun shade(image: KiteImageData?): Int = assertNotNull(image).toRgbaBytes()!!.let { it[it.size / 2 / 4 * 4].toInt() and 0xFF }

    @Test
    fun sixty_frames_of_full_hd_play_at_the_size_of_the_draw() {
        val animation = animated(1920, 1080, 60, loops = 3)
        assertFalse(animation.prepare(), "the full size takes 474 MiB")
        animation.drawAt(480.0, 270.0)
        assertTrue(animation.prepare())
        assertEquals(480L * 270 * 4 * 60, animation.frameBytes)
        assertTrue(animation.frameBytes <= KiteImageAnimation.DEFAULT_MAX_BYTES)
        assertEquals(3L, animation.loopCount)
        assertEquals(List(60) { delay(it) }, animation.frameDelays!!.toList())
        assertTrue(animation.advanceTo(100))
        assertEquals(2, animation.frameIndex, "frame 0 shows 40 ms and frame 1 shows 50 ms")
        val shown = assertNotNull(animation.drawAt(480.0, 270.0))
        assertEquals(480 to 270, shown.width to shown.height)
        assertEquals(gray(2), shade(shown))
        animation.release()
        assertFalse(animation.prepare(), "a released animation has no size any more")
    }

    /** Plays [animation] from the start, one step of 10 ms at a time, and returns what shows and for how long. */
    private fun play(animation: KiteImageAnimation, maxBytes: Long, late: Int = 0): List<Pair<Int, Int>> {
        val shown = ArrayList<Pair<Int, Int>>()
        var now = 0L
        var since = 0L
        do {
            // A decode that comes late holds the frame that shows.
            if (late == 0 || now % late == 0L) assertTrue(animation.decodeAhead(maxBytes))
            assertTrue(animation.frameBytes <= maxBytes, "${animation.frameBytes} bytes at $now ms")
            val before = animation.frameIndex
            if (animation.advanceTo(now)) {
                shown += before to (now - since).toInt()
                since = now
            }
            if (animation.frameIndex > 0) assertTrue(abs(gray(animation.frameIndex) - shade(animation.currentFrame())) <= 1)
            now += 10
            check(now < 100_000) { "the animation does not end" }
        } while (!animation.isFinished(now))
        assertTrue(animation.frameIndex == animation.frameCount - 1)
        return shown
    }

    @Test
    fun an_animation_that_does_not_fit_plays_every_frame_of_every_loop() {
        val animation = animated(64, 48, 23, loops = 2)
        val budget = 64L * 48 * 4 * 5
        assertFalse(animation.prepare(budget))
        val whole = List(46) { it % 23 to delay(it % 23) }.dropLast(1)
        assertEquals(whole, play(animation, budget))
        animation.rewind()
        assertEquals(0, animation.frameIndex)
        assertEquals(0L, animation.frameBytes)
        assertEquals(whole, play(animation, budget), "it plays again from the start")
        animation.rewind()
        assertEquals(whole.map { it.first }, play(animation, budget, late = 300).map { it.first }, "a late decode loses no frame")
        animation.release()
        assertNull(animation.currentFrame())
    }

    @Test
    fun one_decode_goes_on_while_the_player_makes_room() {
        val animation = animated(64, 48, 23, loops = 2)
        var now = 0L
        var most = 0L
        val shown = arrayListOf(0)
        val done = animation.decodeAhead(64L * 48 * 4 * 5) {
            most = maxOf(most, animation.frameBytes)
            now += 10
            if (animation.advanceTo(now)) shown += animation.frameIndex
            true
        }
        assertTrue(done)
        while (!animation.isFinished(now)) {
            now += 10
            if (animation.advanceTo(now)) shown += animation.frameIndex
        }
        assertEquals(List(46) { it % 23 }, shown)
        assertEquals(64L * 48 * 4 * 5, most)
    }

    @Test
    fun frames_too_large_for_four_of_them_decode_smaller() {
        val animation = animated(64, 48, 6, loops = 1)
        val budget = 64L * 48 * 4
        assertEquals(6, play(animation, budget).size + 1)
        assertTrue(animation.frameBytes in 1..budget)
        assertTrue(animation.currentFrame()!!.width in 24..32)
    }

    @Test
    fun a_check_that_throws_and_a_broken_file_end_the_decode() {
        val animation = animated(64, 48, 23, loops = 0)
        var checks = 0
        assertFailsWith<IllegalStateException> { animation.decodeAhead(100_000L, { if (++checks > 3) error("gone") }) }
        assertTrue(animation.decodeAhead(100_000L), "a stopped decode can start again")
        animation.release()

        val file = ImageKodec.encodeWebpLossless(KiteBitmap(8, 8, IntArray(64)))
        assertNull(KiteImageAnimation.probe(file))
        val png = ImageKodec.encodePng(KiteAnimation(64, 48, List(9) { KiteFrame(KiteBitmap(64, 48, IntArray(64 * 48) { i -> (0xFF shl 24) or i * 991 * (it + 1) and 0xFFFFFF }), 50, 5) }, 1))
        val cut = assertNotNull(KiteImageAnimation.probe(png.copyOf(png.size / 2)))
        var plays = true
        var now = 0L
        while (plays && now < 5000) {
            plays = cut.decodeAhead(64L * 48 * 4 * 4)
            cut.advanceTo(now)
            now += 10
        }
        assertFalse(plays)
        assertEquals(0, cut.frameIndex)
        assertTrue(cut.isFinished(now))
    }
}
