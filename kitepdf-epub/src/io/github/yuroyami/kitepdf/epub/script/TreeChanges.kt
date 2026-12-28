package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * What follows the changes of a script's tree (#1262): the records of its mutation observers (DOM
 * Standard, 4.3), the boundary points of its live ranges (5) and the references of its node
 * iterators (6.1). [ScriptDom] tells it of each change, so no way to change the tree goes past it.
 */
internal class TreeChanges(private val dom: ScriptDom) {

    /** A place in the tree: before the child, or the UTF-16 code unit, number [offset] of [node]. [TreeChanges.move] moves it to another node. */
    open class Point(node: KiteXmlNode, var offset: Int) {
        var node: KiteXmlNode = node
            internal set
    }

    class LiveRange(val start: Point, val end: Point)

    /** A node iterator, whose reference is its [node]. */
    class Walk(val root: KiteXmlNode, var before: Boolean) : Point(root, 0)

    /** What `observe` was asked for. */
    class Options(
        val childList: Boolean,
        val attributes: Boolean,
        val characterData: Boolean,
        val subtree: Boolean,
        val attributeOldValue: Boolean,
        val characterDataOldValue: Boolean,
        val attributeFilter: Set<String>?,
    )

    /** One registered observer of a node, transient when it comes from [source], which an ancestor of the node had when the node left it. */
    private class Registration(val observer: Int, var options: Options, val source: Registration?)

    /** A `MutationRecord`. */
    class Record(
        val type: String,
        val target: KiteXmlNode,
        val name: String?,
        val namespace: String?,
        val oldValue: String?,
        val added: List<KiteXmlNode>,
        val removed: List<KiteXmlNode>,
        val previous: KiteXmlNode?,
        val next: KiteXmlNode?,
    )

    private val registrations = HashMap<KiteXmlNode, ArrayList<Registration>>()
    private val records = LinkedHashMap<Int, ArrayList<Record>>()

    /** The records that a script took and still holds one of, by the number of their batch. */
    private val batches = HashMap<Int, List<Record>>()
    private val live = HashMap<Int, LiveRange>()
    private val iterators = HashMap<Int, Walk>()
    val ranges: Map<Int, LiveRange> get() = live
    val walks: Map<Int, Walk> get() = iterators
    private var made = 0

    /** Every place that ranges and walks have, by its node, so that a change looks only at those it can move. */
    private val points = HashMap<KiteXmlNode, LinkedHashSet<Point>>()

    private fun <P : Point> placed(p: P): P = p.also { points.getOrPut(it.node) { LinkedHashSet() } += it }

    private fun unplace(p: Point) {
        val there = points[p.node] ?: return
        there.remove(p)
        if (there.isEmpty()) points.remove(p.node)
    }

    /** Moves [p] to [node], and leaves its offset as it is. */
    fun move(p: Point, node: KiteXmlNode) {
        if (p.node === node) return
        unplace(p)
        p.node = node
        placed(p)
    }

    fun newRange(node: KiteXmlNode, offset: Int): Int {
        live[++made] = LiveRange(placed(Point(node, offset)), placed(Point(node, offset)))
        return made
    }

    fun newWalk(root: KiteXmlNode): Int {
        iterators[++made] = placed(Walk(root, true))
        return made
    }

    /** The script let the range, the node iterator or every record of the batch [id] go. */
    fun untrack(id: Int) {
        live.remove(id)?.let { unplace(it.start); unplace(it.end) }
        iterators.remove(id)?.let(::unplace)
        batches.remove(id)
    }

    // ---- mutation observers ----

    /** Whether any node is observed: without one no record is worth making. */
    val observed: Boolean get() = registrations.isNotEmpty()

    fun observe(observer: Int, target: KiteXmlNode, options: Options) {
        val list = registrations.getOrPut(target) { ArrayList() }
        val own = list.firstOrNull { it.observer == observer && it.source == null }
        if (own == null) {
            list += Registration(observer, options, null)
        } else {
            forget { it.source === own }
            own.options = options
            registrations.getOrPut(target) { list }
        }
    }

    fun disconnect(observer: Int) {
        forget { it.observer == observer }
        records.remove(observer)
    }

    private fun forget(which: (Registration) -> Boolean) {
        val lists = registrations.values.iterator()
        while (lists.hasNext()) {
            val list = lists.next()
            list.removeAll(which)
            if (list.isEmpty()) lists.remove()
        }
    }

    /** The observers with records that wait, in the order they got the first. */
    fun waiting(): List<Int> = records.keys.toList()

    /**
     * Takes the records of [observer], and with [notifying] its transient registrations (4.3.3). Answers the
     * number of their batch, which [record] reads and [untrack] lets go, and how many they are.
     */
    fun take(observer: Int, notifying: Boolean): Pair<Int, Int> {
        if (notifying) forget { it.observer == observer && it.source != null }
        val taken = records.remove(observer) ?: return 0 to 0
        batches[++made] = taken
        return made to taken.size
    }

    /** About how many bytes the records, the ranges and the node iterators hold. */
    fun bytes(): Long {
        var sum = (live.size * 2L + iterators.size + registrations.size) * ScriptMemory.HANDLE
        for (lists in listOf(records.values, batches.values)) for (list in lists) for (r in list) {
            sum += ScriptMemory.RECORD + ScriptMemory.of(r.oldValue.orEmpty()) + (r.added.size + r.removed.size) * 8L
        }
        return sum
    }

    /** The record number [index] of [batch]. */
    fun record(batch: Int, index: Int): Record? = batches[batch]?.getOrNull(index)

    /** Queues a record for every observer that is registered for it on [target] or, with its subtree, above it (4.3.2). */
    private fun queue(
        type: String,
        target: KiteXmlNode,
        name: String? = null,
        namespace: String? = null,
        oldValue: String? = null,
        added: List<KiteXmlNode> = emptyList(),
        removed: List<KiteXmlNode> = emptyList(),
        previous: KiteXmlNode? = null,
        next: KiteXmlNode? = null,
    ) {
        if (!observed) return
        val interested = LinkedHashMap<Int, String?>()
        var node: KiteXmlNode? = target
        while (node != null) {
            for (r in registrations[node].orEmpty()) {
                val o = r.options
                if (node !== target && !o.subtree) continue
                val wanted = when (type) {
                    "attributes" -> o.attributes && (o.attributeFilter == null || namespace == null && name in o.attributeFilter)
                    "characterData" -> o.characterData
                    else -> o.childList
                }
                if (!wanted) continue
                val withOld = type == "attributes" && o.attributeOldValue || type == "characterData" && o.characterDataOldValue
                if (withOld) interested[r.observer] = oldValue else if (r.observer !in interested) interested[r.observer] = null
            }
            node = dom.parentOf(node)
        }
        for ((observer, old) in interested) {
            records.getOrPut(observer) { ArrayList() } += Record(type, target, name, namespace, old, added, removed, previous, next)
        }
    }

    fun attribute(target: KiteXmlNode, name: String, namespace: String?, oldValue: String?): Unit =
        queue("attributes", target, name, namespace, oldValue)

    fun children(target: KiteXmlNode, added: List<KiteXmlNode>, removed: List<KiteXmlNode>, previous: KiteXmlNode?, next: KiteXmlNode?) {
        if (added.isNotEmpty() || removed.isNotEmpty()) queue("childList", target, added = added, removed = removed, previous = previous, next = next)
    }

    // ---- the changes ----

    /** A node was put at [index] of [parent], before another. */
    fun inserted(parent: KiteXmlNode.Element, index: Int) {
        for (p in points[parent].orEmpty()) if (p.offset > index) p.offset++
    }

    /** [node] leaves [parent], where it is at [index] and still is during this call (4.2.3, "remove"). */
    fun removing(node: KiteXmlNode, parent: KiteXmlNode.Element, index: Int) {
        for (p in points[parent].orEmpty()) if (p.offset > index) p.offset--
        for (p in pointsIn(node)) if (p is Walk) leave(p, node, parent, index) else {
            move(p, parent)
            p.offset = index
        }
        if (!observed) return
        val transient = ArrayList<Registration>()
        var at: KiteXmlNode? = parent
        while (at != null) {
            for (r in registrations[at].orEmpty()) if (r.options.subtree) transient += Registration(r.observer, r.options, r)
            at = dom.parentOf(at)
        }
        if (transient.isNotEmpty()) registrations.getOrPut(node) { ArrayList() } += transient
    }

    /** Moves the reference of [w] off [node], of the pre-removing steps of a node iterator (6.1). */
    private fun leave(w: Walk, node: KiteXmlNode, parent: KiteXmlNode.Element, index: Int) {
        if (within(w.root, node)) return
        if (w.before) {
            val next = following(node, w.root, skipChildren = true)
            if (next != null) {
                move(w, next)
                return
            }
            w.before = false
        }
        move(w, if (index == 0) parent else lastInside(parent.children[index - 1]))
    }

    /** The places in [top] and what is under it. It looks at the nodes under [top] or at those with a place, whichever are fewer. */
    private fun pointsIn(top: KiteXmlNode): List<Point> {
        if (points.isEmpty()) return emptyList()
        val out = ArrayList<Point>()
        val pending = arrayListOf(top)
        var seen = 0
        while (pending.isNotEmpty()) {
            if (seen++ > points.size) return points.keys.filter { within(it, top) }.flatMap { points.getValue(it) }
            val n = pending.removeAt(pending.lastIndex)
            points[n]?.let(out::addAll)
            if (n is KiteXmlNode.Element) {
                if (n.children.size > points.size) return points.keys.filter { within(it, top) }.flatMap { points.getValue(it) }
                pending += n.children
            }
        }
        return out
    }

    /** The data of [node] has [count] code units at [offset] replaced by [length] others, and was [old] (4.10, "replace data"). */
    fun replacing(node: KiteXmlNode, offset: Int, count: Int, length: Int, old: String) {
        queue("characterData", node, oldValue = old)
        for (p in points[node].orEmpty()) {
            if (p.offset > offset) p.offset = if (p.offset <= offset + count) offset else p.offset + length - count
        }
    }

    /** The text after [offset] of [node], a child of [parent] at [index], is now in the node after it, [rest] (4.11, "split"). */
    fun split(node: KiteXmlNode, rest: KiteXmlNode, offset: Int, parent: KiteXmlNode, index: Int) {
        for (p in points[parent].orEmpty()) if (p.offset == index + 1) p.offset++
        for (p in points[node].orEmpty().toList()) if (p.offset > offset) {
            move(p, rest)
            p.offset -= offset
        }
    }

    /** The text of [node], a child of [parent] at [index], went to the end of [into], which had [length] code units (4.4, "normalize"). */
    fun joining(node: KiteXmlNode, into: KiteXmlNode, length: Int, parent: KiteXmlNode, index: Int) {
        // A node iterator leaves the node when the node leaves the tree.
        for (p in points[node].orEmpty().filter { it !is Walk }) {
            move(p, into)
            p.offset += length
        }
        for (p in points[parent].orEmpty().filter { it !is Walk && it.offset == index }) {
            move(p, into)
            p.offset = length
        }
    }

    /** The script and the document let [node] go. */
    fun purged(node: KiteXmlNode) {
        registrations.remove(node)
    }

    /** The top of every tree that a range or a record still names, which must keep its nodes (#885). */
    fun held(rootOf: (KiteXmlNode) -> KiteXmlNode): Set<KiteXmlNode> {
        if (ranges.isEmpty() && records.isEmpty() && batches.isEmpty()) return emptySet()
        val out = HashSet<KiteXmlNode>()
        for ((node, there) in points) if (there.any { it !is Walk }) out += rootOf(node)
        for (list in records.values + batches.values) for (r in list) {
            out += rootOf(r.target)
            for (n in r.added) out += rootOf(n)
            for (n in r.removed) out += rootOf(n)
            r.previous?.let { out += rootOf(it) }
            r.next?.let { out += rootOf(it) }
        }
        return out
    }

    // ---- the tree ----

    /** Whether [node] is [ancestor] or under it. */
    fun within(node: KiteXmlNode, ancestor: KiteXmlNode): Boolean {
        var at: KiteXmlNode? = node
        while (at != null) {
            if (at === ancestor) return true
            at = dom.parentOf(at)
        }
        return false
    }

    /** The node after [node] in the order of the tree, under [root], or after its whole subtree with [skipChildren]. */
    fun following(node: KiteXmlNode, root: KiteXmlNode, skipChildren: Boolean): KiteXmlNode? {
        if (!skipChildren && node is KiteXmlNode.Element && node.children.isNotEmpty()) return node.children[0]
        var at = node
        while (at !== root) {
            dom.sibling(at, next = true, elementsOnly = false)?.let { return it }
            at = dom.parentOf(at) ?: return null
        }
        return null
    }

    /** The node before [node] in the order of the tree, under [root], which comes last. */
    fun preceding(node: KiteXmlNode, root: KiteXmlNode): KiteXmlNode? {
        if (node === root) return null
        return dom.sibling(node, next = false, elementsOnly = false)?.let(::lastInside) ?: dom.parentOf(node)
    }

    private fun lastInside(node: KiteXmlNode): KiteXmlNode {
        var at = node
        while (at is KiteXmlNode.Element && at.children.isNotEmpty()) at = at.children.last()
        return at
    }

    /** The length of [node]: its children, or the code units of its data; none for a document type. */
    fun lengthOf(node: KiteXmlNode): Int = when {
        node is KiteXmlNode.Element -> node.children.size
        dom.kind(node) == DOCTYPE -> 0
        else -> dom.textOf(node).length
    }

    fun rootOf(node: KiteXmlNode): KiteXmlNode {
        var at = node
        while (true) at = dom.parentOf(at) ?: return at
    }

    /** -1, 0 or 1 as the place [offset] of [node] is before, at or after [otherOffset] of [other], in one tree (5.2). */
    fun compare(node: KiteXmlNode, offset: Int, other: KiteXmlNode, otherOffset: Int): Int {
        if (node === other) return offset.compareTo(otherOffset)
        val place = dom.position(node, other)
        // [other] is in [node]: it is before the place when the child of [node] that holds it is.
        if (place and ScriptDom.CONTAINED_BY != 0) return if (dom.indexOf(childOf(node, other)) < offset) 1 else -1
        if (place and ScriptDom.CONTAINS != 0) return if (dom.indexOf(childOf(other, node)) < otherOffset) -1 else 1
        return if (place and ScriptDom.PRECEDING != 0) 1 else -1
    }

    /** The child of [ancestor] that holds [node]. */
    private fun childOf(ancestor: KiteXmlNode, node: KiteXmlNode): KiteXmlNode {
        var at = node
        while (true) {
            val p = dom.parentOf(at)
            if (p == null || p === ancestor) return at
            at = p
        }
    }

    /** Puts the start of [r], or its end with [end], at [offset] of [node], and the other point there too where it would be on the wrong side or in another tree (5.5). */
    fun set(r: LiveRange, end: Boolean, node: KiteXmlNode, offset: Int) {
        val other = if (end) r.start else r.end
        val order = if (rootOf(other.node) !== rootOf(node)) null else compare(node, offset, other.node, other.offset)
        val moved = if (end) r.end else r.start
        move(moved, node)
        moved.offset = offset
        if (order == null || (if (end) order < 0 else order > 0)) {
            move(other, node)
            other.offset = offset
        }
    }

    /** The nodes that [r] holds whole and whose parent it does not, in the order of the tree (5.5, "contained"). */
    fun contained(r: LiveRange): List<KiteXmlNode> {
        val out = ArrayList<KiteXmlNode>()
        val root = rootOf(r.start.node)
        val s = r.start.node
        // The first node that starts at or after the start: a child of its node, or what follows its node.
        var at: KiteXmlNode? = if (s is KiteXmlNode.Element && r.start.offset < s.children.size) s.children[r.start.offset]
        else following(s, root, skipChildren = true)
        while (at != null) {
            val n: KiteXmlNode = at
            if (compare(n, 0, r.end.node, r.end.offset) >= 0) break
            if (compare(n, lengthOf(n), r.end.node, r.end.offset) < 0) {
                out += n
                at = following(n, root, skipChildren = true)
            } else {
                at = following(n, root, skipChildren = false)
            }
        }
        return out
    }

    /** The text of [r], as its stringifier has it: the data of the text nodes between its points (5.5). */
    fun textOf(r: LiveRange): String {
        val s = r.start
        val e = r.end
        fun data(n: KiteXmlNode): String? = (n as? KiteXmlNode.Text)?.text
        if (s.node === e.node) data(s.node)?.let { return it.substring(s.offset, e.offset) }
        return buildString {
            data(s.node)?.let { append(it, s.offset, it.length) }
            for (top in contained(r)) data(top)?.let(::append) ?: if (top is KiteXmlNode.Element) append(dom.textOf(top)) else Unit
            data(e.node)?.let { append(it, 0, e.offset) }
        }
    }

    private companion object {
        const val DOCTYPE = 10
    }
}
