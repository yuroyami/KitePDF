package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock

/**
 * What the windows of a book that closed left in it, in bytes by the path of each window's
 * document: the changed chapters stay for as long as the book does. Every session over the book
 * counts them.
 */
internal class ScriptLeftovers {
    private val lock = KiteLock()
    private val bytes = HashMap<String, Long>()

    val sum: Long get() = lock.withLock { bytes.values.sum() }

    /** Notes that the window of [document] closed and left [left] bytes. */
    fun leave(document: String, left: Long) = lock.withLock { if (left > 0) bytes[document] = left else bytes.remove(document) }

    /** Forgets what the last window of [document] left, whose tree a new window makes again. */
    fun reopen(document: String) = lock.withLock { bytes.remove(document); Unit }
}

/**
 * Counts what the scripts of a book hold outside their engines, in the tree, the canvases, the blobs
 * and the messages, against [limit] bytes, or no limit when it is not positive.
 *
 * It cannot see what a script lets go, so it adds up what each call is about to write, and measures
 * the windows for real when that sum reaches the limit. A page that writes the same text over and
 * over is thus measured now and then, and never stopped for what it no longer holds.
 */
internal class ScriptMemory(val limit: Long, private val leftovers: ScriptLeftovers) {

    /** What a window holds now, in bytes. */
    fun interface Window {
        fun bytes(): Long
    }

    private val windows = ArrayList<Pair<Window, Long>>()

    /** What the last measure found, and what calls were about to write since. */
    private var measured = 0L
    private var since = 0L

    /** Whether the last call was refused, so that a loop of them is one failure to tell of. */
    var isFull: Boolean = false
        private set

    /** Counts [window] from now on, without what it holds already, which is the book's own. */
    fun open(window: Window) {
        if (limit > 0) windows += window to window.bytes()
    }

    /** Stops counting [window], and answers what its scripts made, or null when it never counted. */
    fun close(window: Window): Long? {
        val i = windows.indexOfFirst { it.first === window }
        return if (i < 0) null else windows.removeAt(i).let(::made)
    }

    private fun made(window: Pair<Window, Long>): Long = (window.first.bytes() - window.second).coerceAtLeast(0)

    /** Whether the scripts may hold [bytes] more, which then count. */
    fun take(bytes: Long): Boolean {
        if (limit <= 0) return true
        if (bytes > limit) return refuse()
        since += bytes
        if (measured + since > limit) {
            measured = leftovers.sum + windows.sumOf(::made)
            since = 0
            // A little room is none, or the next few calls would each measure again.
            if (measured + maxOf(bytes, limit / ROOM) > limit) return refuse()
            since = bytes
        }
        isFull = false
        return true
    }

    private fun refuse(): Boolean {
        isFull = true
        return false
    }

    companion object {
        /** The limit unless the app sets one: a third of the heap of a small phone. */
        const val DEFAULT_LIMIT: Long = 64L * 1024 * 1024

        /** The share of the limit below which what is left counts as nothing. */
        private const val ROOM = 64

        /** What a call answers that the limit refused, which the prelude throws as a `QuotaExceededError`. */
        const val REFUSED = "\u0000quota"

        // Rough sizes on a 64-bit heap, with the maps that each thing is in.
        const val ELEMENT = 512L
        const val LEAF = 160L
        const val CHAR = 2L
        const val ATTRIBUTE = 64L
        const val PIXEL = 4L
        const val SEGMENT = 48L
        const val STATE = 512L
        const val HANDLE = 128L
        const val RECORD = 128L

        /** What [text] holds. */
        fun of(text: String): Long = text.length * CHAR
    }
}
