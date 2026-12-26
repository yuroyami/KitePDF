package io.github.yuroyami.kitepdf.epub

/**
 * The items of this list from [from] until [to], as [List.subList] gives them. A cut of a cut reads the
 * first list, which `subList` does not do on Kotlin/JS: there a word of many lines, whose rest is cut
 * again for each line, took one more step for every line in every read.
 */
internal fun <T> List<T>.cut(from: Int, to: Int): List<T> {
    if (from < 0 || to > size) throw IndexOutOfBoundsException("$from until $to of $size items")
    require(from <= to) { "$from is after $to" }
    return if (this is ListCut<T>) ListCut(list, this.from + from, this.from + to) else ListCut(this, from, to)
}

private class ListCut<T>(val list: List<T>, val from: Int, val to: Int) : AbstractList<T>(), RandomAccess {
    override val size: Int get() = to - from

    override fun get(index: Int): T {
        if (index < 0 || index >= size) throw IndexOutOfBoundsException("$index of $size items")
        return list[from + index]
    }
}
