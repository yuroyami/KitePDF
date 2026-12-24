package io.github.yuroyami.kitepdf.epub

/**
 * Where the ids of the inline elements of one text block stand in its text, in code points (#1219).
 * A book can put an id on every sentence of a long block, so each run of the text is counted once.
 */
internal class InlineMarks {
    private var ids: ArrayList<Pair<String, Int>>? = null
    private var countedRuns = 0
    private var length = 0

    /** Marks [id] at the end of [runs], after [waiting] more characters. [runs] only grows until [clear]. */
    fun add(id: String, runs: List<InlineRun>, waiting: Int) {
        val list = ids ?: ArrayList<Pair<String, Int>>().also { ids = it }
        list.add(id to lengthOf(runs) + waiting)
    }

    /** The marks in [runs]. With [beforeBlock], those with no text after them are left out: they name the block that follows. */
    fun take(runs: List<InlineRun>, beforeBlock: Boolean): List<Pair<String, Int>> {
        val list = ids ?: return emptyList()
        ids = null
        if (!beforeBlock) return list
        val end = lengthOf(runs)
        return list.filter { it.second < end }
    }

    fun clear() {
        ids = null
        countedRuns = 0
        length = 0
    }

    private fun lengthOf(runs: List<InlineRun>): Int {
        while (countedRuns < runs.size) length += codePointCount(runs[countedRuns++].text)
        return length
    }

    companion object {
        /**
         * Gives [sink] each of [marks] with the top of the line it stands on. Both lists are in the
         * order of the text, so this is one walk over the two.
         */
        fun place(marks: List<Pair<String, Int>>, lines: List<PositionedLine>, sink: (String, Double) -> Unit) {
            if (marks.isEmpty() || lines.isEmpty()) return
            var i = 0
            var line = lines[0]
            for ((id, at) in marks) {
                while (i + 1 < lines.size) {
                    val next = lines[i + 1]
                    if (next.sourceStart > at) break
                    line = next
                    i++
                }
                // A mark whose waiting space a line break swallowed is one ahead of the mark after it.
                while (i > 0 && line.sourceStart > at) line = lines[--i]
                sink(id, line.yTop)
            }
        }
    }
}
