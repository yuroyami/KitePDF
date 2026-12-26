package io.github.yuroyami.kitepdf.cbz

/** A page that needs a name: the one it has, or the one that the caller would like, and its extension. */
internal class PageName(val current: String?, val wish: String?, val extension: String)

/**
 * Names for the pages of a comic, so that the reader, which sorts by name, shows them in the wanted
 * order. Every decision asks [order], the comparator of the reader, and none repeats its rules.
 */
internal class PageNames(private val order: Comparator<String> = NaturalOrder) {

    /**
     * A name for each of [pages], in their order. As many pages as possible keep the name they
     * have. The others get one between their neighbours, in the folder of the page before.
     * [taken] holds the names of the other files in lowercase, because a file system that ignores
     * case could not unpack two names that differ in nothing else.
     */
    fun assign(pages: List<PageName>, taken: Set<String>): List<String> {
        val names = arrayOfNulls<String>(pages.size)
        for (i in keepable(pages, taken)) names[i] = pages[i].current
        val used = HashSet(taken)
        for (n in names) if (n != null) used.add(n.lowercase())

        var from = 0
        while (true) {
            while (from < names.size && names[from] != null) from++
            if (from == names.size) break
            var to = from
            while (to < names.size && names[to] == null) to++
            while (true) {
                val before = names.getOrNull(from - 1)
                val after = names.getOrNull(to)
                val fit = between(pages.subList(from, to), before, after, used)
                if (fit != null) {
                    for ((i, name) in fit.withIndex()) { names[from + i] = name; used.add(name.lowercase()) }
                    break
                }
                // No room between the two names, so a neighbour gives its name up, and in the end every page is numbered again.
                when {
                    after != null -> { used.remove(after.lowercase()); names[to] = null; while (to < names.size && names[to] == null) to++ }
                    before != null -> { used.remove(before.lowercase()); names[from - 1] = null; from-- }
                    else -> error("The pages of the comic cannot be numbered")
                }
            }
        }
        return names.map { it!! }
    }

    /** The longest run of pages whose names already sort as the pages do. */
    private fun keepable(pages: List<PageName>, taken: Set<String>): List<Int> {
        val tails = ArrayList<Int>()
        val previous = IntArray(pages.size) { -1 }
        for (i in pages.indices) {
            val name = pages[i].current ?: continue
            if (name.lowercase() in taken) continue
            var lo = 0
            var hi = tails.size
            while (lo < hi) {
                val mid = (lo + hi) / 2
                if (order.compare(pages[tails[mid]].current!!, name) < 0) lo = mid + 1 else hi = mid
            }
            if (lo > 0) previous[i] = tails[lo - 1]
            if (lo == tails.size) tails.add(i) else tails[lo] = i
        }
        val out = ArrayList<Int>(tails.size)
        var i = tails.lastOrNull() ?: -1
        while (i >= 0) { out.add(i); i = previous[i] }
        return out.asReversed()
    }

    /** Names for [run] that sort between [before] and [after], or null when none of the usual forms fits. */
    private fun between(run: List<PageName>, before: String?, after: String?, used: Set<String>): List<String>? {
        val n = run.size
        fun attempt(stem: (Int) -> String) = fit(run, before, after, used) { i -> "${stem(i)}.${run[i].extension}" }

        if (run.all { it.wish != null }) fit(run, before, after, used) { run[it].wish!! }?.let { return it }
        if (before != null) {
            val stem = stemOf(before)
            // page07 is followed by page08, and by page07_1 where page08 is there already.
            Number.endOf(stem)?.let { last -> attempt { last.plus(it + 1L) }?.let { return it } }
            val width = n.toString().length
            return attempt { "${stem}_${(it + 1).toString().padStart(width, '0')}" }
        }
        if (after != null) {
            val stem = stemOf(after)
            val first = Number.endOf(stem)
            if (first != null) {
                if (first.value >= n) attempt { first.plus(it - n.toLong()) }?.let { return it }
                val width = n.toString().length
                if (first.value > 0) return attempt { "${first.plus(-1)}_${(it + 1).toString().padStart(width, '0')}" }
                return null
            }
            return attempt { folderOf(after) + numbered(it, n) }
        }
        val folder = run.mapNotNull { it.current }.map(::folderOf).distinct().singleOrNull().orEmpty()
        return attempt { folder + numbered(it, n) } ?: attempt { numbered(it, n) }
    }

    private inline fun fit(run: List<PageName>, before: String?, after: String?, used: Set<String>, name: (Int) -> String): List<String>? {
        val out = ArrayList<String>(run.size)
        val here = HashSet<String>()
        var last = before
        for (i in run.indices) {
            val candidate = name(i)
            if (!isSafeName(candidate) || !isPageName(candidate)) return null
            if (last != null && order.compare(last, candidate) >= 0) return null
            if (after != null && order.compare(candidate, after) >= 0) return null
            val key = candidate.lowercase()
            if (key in used || !here.add(key)) return null
            out.add(candidate)
            last = candidate
        }
        return out
    }

    /** The digits that end a file name without its extension. */
    private class Number(private val head: String, private val width: Int, val value: Long) {
        fun plus(n: Long): String = head + (value + n).toString().padStart(width, '0')

        companion object {
            fun endOf(stem: String): Number? {
                val head = stem.trimEnd { it in '0'..'9' }
                val digits = stem.substring(head.length)
                // Longer ones do not fit in a Long, and are no page numbers.
                return if (digits.isEmpty() || digits.length > 17) null else Number(head, digits.length, digits.toLong())
            }
        }
    }

    companion object {
        /** The name of page [index] of [count]: a number with zeros in front, so that a program that sorts by character agrees. */
        fun numbered(index: Int, count: Int): String = (index + 1).toString().padStart(maxOf(3, count.toString().length), '0')

        fun folderOf(name: String): String = name.substring(0, name.lastIndexOf('/') + 1)

        private fun stemOf(name: String): String = name.substring(0, name.lastIndexOf('.'))

        fun isPageName(name: String): Boolean = !isJunkEntry(name) && name.substringAfterLast('.').lowercase() in CBZ_IMAGE_EXTENSIONS

        /** Whether [name] is a relative path that every system can hold, which an archive may be written with. */
        fun isSafeName(name: String): Boolean = name.isNotEmpty() && safeName(name) == name

        /**
         * [name] without what a path in an archive must not have: a root, a drive, a `.` or `..`
         * step, a backslash or a control character. A tar archive often starts each name with `./`.
         */
        fun safeName(name: String): String = name.replace('\\', '/').split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/") { step -> step.map { if (it.isISOControl() || it == ':') '_' else it }.joinToString("") }
            .ifEmpty { "file" }

        /** [name] with an extension that says what the image is: its own when that is right, else [extension]. */
        fun withExtension(name: String, extension: String): String {
            val base = name.substringAfterLast('/')
            val own = base.substringAfterLast('.', "").lowercase()
            return when {
                own.isNotEmpty() && kindOf(own) == kindOf(extension) -> name
                own in CBZ_IMAGE_EXTENSIONS -> name.substring(0, name.length - own.length) + extension
                else -> "$name.$extension"
            }
        }

        private fun kindOf(extension: String): String = when (val e = extension.lowercase()) {
            "jpeg", "jfif" -> "jpg"
            "tiff" -> "tif"
            else -> e
        }
    }
}
