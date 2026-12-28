package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock

/**
 * What the windows of a book that closed left in it, in bytes: the changed chapters stay for as long
 * as the book does, or until live windows need the room. Every session over the book counts them.
 */
internal class ScriptLeftovers {
    private class Left(val bytes: Long, val drop: (() -> Unit)?)

    private val lock = KiteLock()

    /** By the name of each window's document, the one that closed first first. */
    private val left = LinkedHashMap<String, Left>()

    /** How many windows each document has open, over all sessions. */
    private val live = HashMap<String, Int>()

    val sum: Long get() = lock.withLock { left.values.sumOf { it.bytes } }

    /** Notes that the window of [document] closed and left [bytes], which [drop] lets go, unless it is null. */
    fun leave(document: String, bytes: Long, drop: (() -> Unit)?) = lock.withLock {
        live[document] = (live[document] ?: 1) - 1
        left.remove(document)
        if (bytes > 0) left[document] = Left(bytes, drop)
    }

    /** Forgets what the last window of [document] left, whose tree a new window makes again. */
    fun reopen(document: String) = lock.withLock {
        live[document] = (live[document] ?: 0) + 1
        left.remove(document)
        Unit
    }

    /**
     * Lets go what closed windows left, the first to close first, until [bytes] are free, and answers
     * whether anything went. Such a chapter shows its own markup until it opens again, as a chapter
     * that a reading system unloads does.
     */
    fun release(bytes: Long): Boolean {
        val drops = lock.withLock {
            val out = ArrayList<() -> Unit>()
            var free = 0L
            val all = left.entries.iterator()
            while (free < bytes && all.hasNext()) {
                val (document, it) = all.next()
                if (it.drop == null || (live[document] ?: 0) > 0) continue
                free += it.bytes
                out += it.drop
                all.remove()
            }
            out
        }
        for (drop in drops) drop()
        return drops.isNotEmpty()
    }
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

    /** A window of a live chapter. */
    interface Window {
        /** What it holds now, in bytes. */
        fun bytes(): Long

        /**
         * Lets go what no page and no script needs, and with [caches] also what can be made again.
         * Answers whether there was any.
         */
        fun trim(caches: Boolean): Boolean
    }

    private val windows = ArrayList<Pair<Window, Long>>()

    /** What the last measure found, and what calls were about to write since. */
    private var measured = 0L
    private var since = 0L

    /** Whether the last call was refused, so that a loop of them is one failure to tell of. */
    var isFull: Boolean = false
        private set

    /** Whether the live windows hold more than half of what the scripts may. */
    val isCrowded: Boolean get() = limit > 0 && windows.sumOf(::made) > limit / 2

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
            since = 0
            // A little room is none, or the next few calls would each measure again.
            val room = maxOf(bytes, limit / ROOM)
            fun fits(): Boolean { measured = leftovers.sum + windows.sumOf(::made); return measured + room <= limit }
            fun trimmed(caches: Boolean) = windows.count { it.first.trim(caches) } > 0
            val fits = fits() || (trimmed(caches = false) && fits()) || (trimmed(caches = true) && fits()) ||
                (leftovers.release(maxOf(measured + room - limit, limit / 8)) && fits())
            if (!fits) return refuse()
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
        /** The limit unless the app sets one: half of the heap of a small phone. */
        const val DEFAULT_LIMIT: Long = 96L * 1024 * 1024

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
