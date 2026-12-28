package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock

/**
 * What the windows of a book that closed left in it, in bytes: the changed chapters stay for as long
 * as the book does, or until live windows need the room. Every session over the book counts them.
 *
 * It also knows whose tree the book shows for each document, so that the canvas images and the blobs
 * of a window go once nothing shows them: when its tree goes, or when it closes after another
 * window's tree took the place of its own.
 */
internal class ScriptLeftovers {

    /** What one window put in the book beside its engine. It holds no part of the window itself. */
    interface Work {
        val chapter: Int

        /** Whether the markup of the document can show again in place of the tree. */
        val canDrop: Boolean

        /** Puts the markup of the document in place of the tree. */
        fun drop()

        /** Lets go the canvas images and the blobs that only the tree named. */
        fun free()
    }

    /** The tree that a document shows, and with [counts] the [bytes] that its closed window left. */
    private class Shown(val work: Work, var bytes: Long = 0, var counts: Boolean = false)

    private val lock = KiteLock()

    /** By the name of each document, the one whose window closed first first. */
    private val shown = LinkedHashMap<String, Shown>()

    /** The open windows of each document, over all sessions. */
    private val open = HashMap<String, List<Work>>()

    /** The chapters that each viewer keeps on screen. */
    private val kept = HashMap<Any, Set<Int>>()

    val sum: Long get() = lock.withLock { shown.values.sumOf { if (it.counts) it.bytes else 0L } }

    /** Never drops the tree of one of [chapters], which [viewer] shows now. */
    fun keep(viewer: Any, chapters: Set<Int>) = lock.withLock {
        if (chapters.isEmpty()) kept.remove(viewer) else kept[viewer] = chapters
        Unit
    }

    /** Notes a new window of [document], which counts for itself what the last one left. */
    fun open(document: String, work: Work) = lock.withLock {
        open[document] = open[document].orEmpty() + work
        shown[document]?.counts = false
    }

    /** Notes that the book shows the tree of [work] for [document] now. */
    fun landed(document: String, work: Work) {
        val before = lock.withLock {
            val last = shown[document]?.work
            if (last === work) return
            shown[document] = Shown(work)
            last?.takeIf { it !in open[document].orEmpty() }
        }
        before?.free()
    }

    /** Notes that the window of [document] closed and left [bytes] with its [work]. */
    fun leave(document: String, work: Work, bytes: Long) {
        val isGone = lock.withLock {
            val others = open[document].orEmpty() - work
            if (others.isEmpty()) open.remove(document) else open[document] = others
            val now = shown[document]
            if (now?.work === work) {
                shown.remove(document)
                shown[document] = Shown(work, bytes, counts = true)
            } else if (now != null && now.work !in others) {
                now.counts = true
            }
            now?.work !== work
        }
        if (isGone) work.free()
    }

    /**
     * Lets go what closed windows left, the first to close first, until [bytes] are free, and answers
     * whether anything went. Such a chapter shows its own markup until it opens again, as a chapter
     * that a reading system unloads does. A chapter on screen stays.
     */
    fun release(bytes: Long): Boolean {
        val gone = lock.withLock {
            val onScreen = kept.values.flatMapTo(HashSet()) { it }
            val out = ArrayList<Work>()
            var free = 0L
            val all = shown.entries.iterator()
            while (free < bytes && all.hasNext()) {
                val (document, it) = all.next()
                if (!it.counts || it.bytes <= 0 || !it.work.canDrop || it.work.chapter in onScreen || document in open) continue
                free += it.bytes
                out += it.work
                all.remove()
            }
            out
        }
        for (work in gone) {
            work.drop()
            work.free()
        }
        return gone.isNotEmpty()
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

    /** Whether the live windows hold more than half of what the scripts may, once they let go what can be made again. */
    fun isCrowded(): Boolean {
        fun crowded() = limit > 0 && windows.sumOf(::made) > limit / 2
        for (caches in listOf(false, true)) {
            if (!crowded()) return false
            windows.forEach { it.first.trim(caches) }
        }
        return crowded()
    }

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
