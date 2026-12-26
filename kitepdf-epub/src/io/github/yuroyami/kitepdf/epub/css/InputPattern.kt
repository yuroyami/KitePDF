package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock

/**
 * Matches a value against the `pattern` of an input (HTML, 4.10.5.3.6), all of it, in a number of
 * steps that has a limit (#1255). A page lays out with no script budget around it, and the platform's
 * regular expressions run without end on `(.*a){20}b` and out of stack on `(a|b)*`, so neither the
 * layout nor a script's `validity` uses them here.
 *
 * It reads the syntax of ECMAScript's `v` flag, and that of `u` where the first does not parse.
 */
internal object InputPattern {

    /** [OFF] is a value that does not match. [UNKNOWN] is a pattern that asks for something this matcher does not know. */
    enum class Answer { OK, OFF, UNKNOWN }

    private val lock = KiteLock()

    /** The answers given last, so that the rules and the layouts after the first do not match again. */
    private val answers = LinkedHashMap<Triple<String, String, Int>, Answer>()

    /** Whether [value] is what [pattern] asks for. A pattern that does not parse asks for nothing, as does one that takes too much work. */
    fun match(pattern: String, value: String): Answer = match(pattern, value, listOf(value))

    /** Whether each of [values], the parts of [value], is what [pattern] asks for, in one number of steps for all of them. */
    fun match(pattern: String, value: String, values: List<String>): Answer {
        val key = Triple(pattern, value, values.size)
        val kept = pattern.length + value.length <= MAX_KEPT_LENGTH
        if (kept) lock.withLock { answers[key] }?.let { return it }
        val answer = try {
            val program = compile(pattern)
            var left = MAX_STEPS + value.length * STEPS_FOR_A_LETTER
            if (program == null || values.all { v -> Run(program, codePoints(v), left).let { run -> run.matches().also { left = run.left } } }) Answer.OK else Answer.OFF
        } catch (stop: Stop) {
            stop.answer
        }
        if (kept) {
            lock.withLock {
                if (answers.size >= MAX_KEPT) answers.keys.firstOrNull()?.let(answers::remove)
                answers[key] = answer
            }
        }
        return answer
    }

    private class Stop(val answer: Answer) : Exception()

    /** The pattern does not parse. */
    private class Malformed : Exception()

    private fun compile(pattern: String): Program? {
        for (sets in listOf(true, false)) {
            val parser = Parser(codePoints(pattern), sets)
            val node = try { parser.parse() } catch (_: Malformed) { continue }
            return Compiler(parser.groups).compile(node)
        }
        return null
    }

    private fun codePoints(s: String): IntArray {
        val out = IntArray(s.length)
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i++]
            out[n++] = if (c.isHighSurrogate() && i < s.length && s[i].isLowSurrogate()) {
                0x10000 + ((c.code - 0xD800) shl 10) + (s[i++].code - 0xDC00)
            } else {
                c.code
            }
        }
        return out.copyOf(n)
    }

    /* ---- the pattern as a tree ---- */

    private sealed class Node {
        class Chars(val set: CharSet) : Node()
        class Sequence(val nodes: List<Node>) : Node()
        class Either(val nodes: List<Node>) : Node()
        /** Matches [node] from [min] to [max] times, [max] negative for no end. The groups inside are those from [firstGroup] to [lastGroup]. */
        class Repeat(val node: Node, val min: Int, val max: Int, val greedy: Boolean, val firstGroup: Int, val lastGroup: Int) : Node()
        class Group(val node: Node, val index: Int) : Node()
        class Reference(var index: Int, val name: String?) : Node()
        class Look(val node: Node, val behind: Boolean, val not: Boolean) : Node()
        class Edge(val kind: Int) : Node()
    }

    /** A set of characters. [weight] counts the steps that a look into it takes. */
    private sealed class CharSet(val weight: Int) {
        abstract fun has(c: Int): Boolean

        class Range(val first: Int, val last: Int) : CharSet(0) {
            override fun has(c: Int) = c in first..last
        }

        class Union(val sets: List<CharSet>) : CharSet(sets.sumOf { it.weight + 1 }) {
            override fun has(c: Int) = sets.any { it.has(c) }
        }

        class Not(val set: CharSet) : CharSet(set.weight) {
            override fun has(c: Int) = !set.has(c)
        }

        /** What is in every one of [sets], or in the first and in none of the others for [minus]. */
        class Both(val sets: List<CharSet>, val minus: Boolean) : CharSet(sets.sumOf { it.weight + 1 }) {
            override fun has(c: Int): Boolean {
                if (!sets[0].has(c)) return false
                for (i in 1 until sets.size) if (sets[i].has(c) == minus) return false
                return true
            }
        }

        class Category(val codes: Set<String>) : CharSet(1) {
            override fun has(c: Int): Boolean {
                // Common Kotlin has no category of a character above the first plane.
                if (c > 0xFFFF) throw Stop(Answer.UNKNOWN)
                return c.toChar().category.code.let { it in codes || it.take(1) in codes }
            }
        }
    }

    private class Parser(private val text: IntArray, private val sets: Boolean) {
        private var at = 0
        private var depth = 0
        var groups = 1
            private set
        private val names = HashMap<String, Int>()
        private val references = ArrayList<Node.Reference>()

        fun parse(): Node {
            val node = either()
            if (at < text.size) throw Malformed()
            for (r in references) {
                if (r.name != null) r.index = names[r.name] ?: throw Malformed()
                if (r.index >= groups) throw Malformed()
            }
            return node
        }

        private fun peek(ahead: Int = 0): Int = if (at + ahead < text.size) text[at + ahead] else -1
        private fun looksAt(s: String): Boolean = s.indices.all { peek(it) == s[it].code }
        private fun take(s: String): Boolean = looksAt(s).also { if (it) at += s.length }

        private inline fun <T> deeper(block: () -> T): T {
            if (++depth > MAX_DEPTH) throw Stop(Answer.OK)
            return block().also { depth-- }
        }

        private fun either(): Node = deeper {
            val nodes = arrayListOf(sequence())
            while (take("|")) nodes += sequence()
            if (nodes.size == 1) nodes[0] else Node.Either(nodes)
        }

        private fun sequence(): Node {
            val nodes = ArrayList<Node>()
            while (at < text.size && peek() != '|'.code && peek() != ')'.code) nodes += term()
            return nodes.singleOrNull() ?: Node.Sequence(nodes)
        }

        private fun term(): Node {
            val first = groups
            val atom = when {
                take("^") -> return Node.Edge(START)
                take("$") -> return Node.Edge(END)
                take("\\b") -> return Node.Edge(WORD_EDGE)
                take("\\B") -> return Node.Edge(NO_WORD_EDGE)
                take("(?=") -> return Node.Look(closed(), behind = false, not = false)
                take("(?!") -> return Node.Look(closed(), behind = false, not = true)
                take("(?<=") -> return Node.Look(closed(), behind = true, not = false)
                take("(?<!") -> return Node.Look(closed(), behind = true, not = true)
                take("(?:") -> closed()
                take("(?<") -> {
                    val name = groupName()
                    // The same name may stand in two alternatives, which few patterns use.
                    if (names.put(name, groups) != null) throw Stop(Answer.UNKNOWN)
                    val index = groups++
                    Node.Group(closed(), index)
                }
                // Flags of a group, such as `(?i:`.
                take("(?") -> throw if (peek().let { it == 'i'.code || it == 'm'.code || it == 's'.code || it == '-'.code }) Stop(Answer.UNKNOWN) else Malformed()
                take("(") -> { val index = groups++; Node.Group(closed(), index) }
                take(".") -> Node.Chars(DOT)
                take("[") -> Node.Chars(charClass())
                take("\\") -> reference() ?: Node.Chars(escape(inClass = false))
                else -> {
                    val c = text[at++]
                    if (c < 128 && c.toChar() in "*+?{}]") throw Malformed()
                    Node.Chars(CharSet.Range(c, c))
                }
            }
            return repeated(atom, first)
        }

        private fun closed(): Node = either().also { if (!take(")")) throw Malformed() }

        private fun groupName(): String {
            val name = StringBuilder()
            while (peek() != '>'.code) {
                val c = peek()
                if (c < 0) throw Malformed()
                if (c >= 128 || c == '\\'.code) throw Stop(Answer.UNKNOWN)
                val ch = c.toChar()
                if (!(ch.isLetter() || ch == '_' || ch == '$' || (ch.isDigit() && name.isNotEmpty()))) throw Malformed()
                name.append(ch)
                at++
            }
            at++
            if (name.isEmpty()) throw Malformed()
            return name.toString()
        }

        private fun repeated(atom: Node, firstGroup: Int): Node {
            var min = 0
            var max = -1
            when {
                take("*") -> {}
                take("+") -> min = 1
                take("?") -> max = 1
                take("{") -> {
                    min = number()
                    max = if (!take(",")) min else if (peek() == '}'.code) -1 else number()
                    if (!take("}") || (max in 0 until min)) throw Malformed()
                }
                else -> return atom
            }
            return Node.Repeat(atom, min, max, greedy = !take("?"), firstGroup, groups - 1)
        }

        private fun number(): Int {
            if (peek() !in DIGITS) throw Malformed()
            var n = 0
            while (peek() in DIGITS) n = minOf(n * 10 + (text[at++] - '0'.code), MAX_NUMBER)
            return n
        }

        /** A back reference after its backslash, or null for any other escape. */
        private fun reference(): Node? {
            val c = peek()
            if (take("k")) {
                if (!take("<")) throw Malformed()
                return Node.Reference(0, groupName()).also(references::add)
            }
            if (c !in '1'.code..'9'.code) return null
            return Node.Reference(number(), null).also(references::add)
        }

        /** The character or the class that the escape after a backslash stands for. */
        private fun escape(inClass: Boolean): CharSet {
            if (at >= text.size) throw Malformed()
            val c = text[at++]
            fun one(code: Int) = CharSet.Range(code, code)
            if (c >= 128) throw Malformed()
            return when (val ch = c.toChar()) {
                'd' -> DIGIT
                'D' -> CharSet.Not(DIGIT)
                'w' -> WORD
                'W' -> CharSet.Not(WORD)
                's' -> SPACE
                'S' -> CharSet.Not(SPACE)
                'p', 'P' -> property().let { if (ch == 'P') CharSet.Not(it) else it }
                't' -> one(9)
                'n' -> one(10)
                'v' -> one(11)
                'f' -> one(12)
                'r' -> one(13)
                '0' -> if (peek() in DIGITS) throw Malformed() else one(0)
                'b' -> if (inClass) one(8) else throw Malformed()
                'c' -> {
                    val letter = peek()
                    if (letter !in 'a'.code..'z'.code && letter !in 'A'.code..'Z'.code) throw Malformed()
                    at++
                    one(letter % 32)
                }
                'x' -> one(hex(2))
                'u' -> one(unicode())
                'q' -> if (inClass && sets) throw Stop(Answer.UNKNOWN) else throw Malformed()
                '-' -> if (inClass) one(c) else throw Malformed()
                in SYNTAX -> one(c)
                in SET_PUNCTUATION -> if (inClass && sets) one(c) else throw Malformed()
                else -> throw Malformed()
            }
        }

        private fun hex(digits: Int): Int {
            var n = 0
            repeat(digits) {
                val digit = peek().takeIf { it in 0..127 }?.toChar()?.digitToIntOrNull(16) ?: throw Malformed()
                n = n * 16 + digit
                at++
            }
            return n
        }

        private fun unicode(): Int {
            if (take("{")) {
                var n = 0
                var digits = 0
                while (!take("}")) { n = n * 16 + hex(1); digits++; if (n > 0x10FFFF) throw Malformed() }
                return if (digits == 0) throw Malformed() else n
            }
            val lead = hex(4)
            if (lead in 0xD800..0xDBFF && looksAt("\\u") && peek(2) != '{'.code) {
                val back = at
                at += 2
                val trail = hex(4)
                if (trail in 0xDC00..0xDFFF) return 0x10000 + ((lead - 0xD800) shl 10) + (trail - 0xDC00)
                at = back
            }
            return lead
        }

        private fun property(): CharSet {
            if (!take("{")) throw Malformed()
            val name = StringBuilder()
            while (!take("}")) {
                val c = peek()
                if (c < 0 || c >= 128) throw Malformed()
                name.append(c.toChar())
                at++
            }
            val key = name.toString().removePrefix("General_Category=").removePrefix("gc=")
            if (key == "Any") return CharSet.Range(0, 0x10FFFF)
            if (key == "ASCII") return CharSet.Range(0, 127)
            // Of the other properties and of a wrong name only a script's own RegExp knows.
            return CharSet.Category(CATEGORIES[key] ?: throw Stop(Answer.UNKNOWN))
        }

        /** The rest of a class after its `[`. */
        private fun charClass(): CharSet = deeper {
            val not = take("^")
            val set = if (sets) setClass() else plainClass()
            if (not) CharSet.Not(set) else set
        }

        private fun plainClass(): CharSet {
            val parts = ArrayList<CharSet>()
            fun atom(): CharSet {
                if (at >= text.size) throw Malformed()
                if (take("\\")) return escape(inClass = true)
                val c = text[at++]
                return CharSet.Range(c, c)
            }
            while (!take("]")) {
                val first = atom()
                parts += if (peek() == '-'.code && peek(1) != ']'.code) { at++; between(first, atom()) } else first
            }
            return CharSet.Union(parts)
        }

        private fun between(first: CharSet, last: CharSet): CharSet {
            if (first !is CharSet.Range || last !is CharSet.Range || first.first != first.last || last.first != last.last || last.last < first.first) throw Malformed()
            return CharSet.Range(first.first, last.last)
        }

        /** A class with the set notation of the `v` flag. */
        private fun setClass(): CharSet {
            val parts = ArrayList<CharSet>()
            fun operand(): CharSet {
                if (at >= text.size) throw Malformed()
                if (take("[")) return charClass()
                if (take("\\")) return escape(inClass = true)
                val c = text[at]
                if (c < 128) {
                    val ch = c.toChar()
                    if (ch in "()[]{}/-|" || (ch in DOUBLED && peek(1) == c)) throw Malformed()
                }
                at++
                return CharSet.Range(c, c)
            }
            if (take("]")) return CharSet.Union(emptyList())
            parts += operand()
            for ((sign, minus) in listOf("&&" to false, "--" to true)) if (looksAt(sign)) {
                while (take(sign)) parts += operand()
                if (!take("]")) throw Malformed()
                return CharSet.Both(parts, minus)
            }
            if (peek() == '-'.code) { at++; parts += between(parts.removeAt(0), operand()) }
            while (!take("]")) {
                val first = operand()
                parts += if (peek() == '-'.code && peek(1) != '-'.code) { at++; between(first, operand()) } else first
            }
            return CharSet.Union(parts)
        }
    }

    /* ---- the pattern as a program ---- */

    /** The instructions: each has a code, two numbers and perhaps a set. */
    private class Program(val ops: IntArray, val a: IntArray, val b: IntArray, val sets: Array<CharSet?>, val registers: Int)

    private class Compiler(private val groups: Int) {
        private var size = 0
        private var work = 0
        private var ops = IntArray(64)
        private var a = IntArray(64)
        private var b = IntArray(64)
        private var sets = arrayOfNulls<CharSet>(64)
        private var registers = groups * 2

        fun compile(node: Node): Program {
            emit(node, back = false)
            op(MATCH)
            return Program(ops, a, b, sets, registers)
        }

        private fun op(code: Int, x: Int = 0, y: Int = 0, set: CharSet? = null): Int {
            if (size >= MAX_PROGRAM) throw Stop(Answer.OK)
            if (size == ops.size) {
                ops = ops.copyOf(size * 2); a = a.copyOf(size * 2); b = b.copyOf(size * 2); sets = sets.copyOf(size * 2)
            }
            ops[size] = code; a[size] = x; b[size] = y; sets[size] = set
            return size++
        }

        /** Writes [node], which reads the text backwards for [back], as a look behind does. */
        private fun emit(node: Node, back: Boolean) {
            // Copies of a group with nothing in it write nothing, and still take time.
            if (++work > MAX_PROGRAM) throw Stop(Answer.OK)
            when (node) {
                is Node.Chars -> op(if (back) CHAR_BACK else CHAR, set = node.set)
                is Node.Sequence -> for (n in if (back) node.nodes.asReversed() else node.nodes) emit(n, back)
                is Node.Either -> {
                    val ends = ArrayList<Int>()
                    for ((i, n) in node.nodes.withIndex()) {
                        val split = if (i < node.nodes.lastIndex) op(SPLIT, size + 1) else -1
                        emit(n, back)
                        if (split >= 0) { ends += op(JUMP); b[split] = size }
                    }
                    for (e in ends) a[e] = size
                }
                is Node.Group -> {
                    op(SAVE, node.index * 2 + if (back) 1 else 0)
                    emit(node.node, back)
                    op(SAVE, node.index * 2 + if (back) 0 else 1)
                }
                is Node.Repeat -> repeat(node, back)
                is Node.Reference -> op(if (back) REFERENCE_BACK else REFERENCE, node.index)
                is Node.Look -> {
                    val look = op(if (node.not) LOOK_NOT else LOOK)
                    emit(node.node, node.behind)
                    op(MATCH)
                    a[look] = size
                }
                is Node.Edge -> op(EDGE, node.kind)
            }
        }

        private fun repeat(node: Node.Repeat, back: Boolean) {
            fun once() {
                if (node.lastGroup >= node.firstGroup) op(CLEAR, node.firstGroup * 2, node.lastGroup * 2 + 2)
                emit(node.node, back)
            }
            repeat(node.min) { once() }
            // A round past the least number that matches nothing ends the loop (ECMAScript, 22.2.2.3.1).
            val start = registers++
            fun split(): Int = if (node.greedy) op(SPLIT, size + 1) else op(SPLIT, 0, size + 1)
            fun leaveTo(split: Int, end: Int) { if (node.greedy) b[split] = end else a[split] = end }
            if (node.max < 0) {
                val loop = split()
                op(SAVE, start)
                once()
                op(MOVED, start)
                op(JUMP, loop)
                leaveTo(loop, size)
            } else {
                val splits = ArrayList<Int>()
                repeat(node.max - node.min) {
                    splits += split()
                    op(SAVE, start)
                    once()
                    op(MOVED, start)
                }
                for (s in splits) leaveTo(s, size)
            }
        }
    }

    /** One match of [program] over [text], with its way back in lists of its own and not on the stack. */
    private class Run(private val program: Program, private val text: IntArray, steps: Int) {
        private val registers = IntArray(program.registers) { -1 }
        /** A place to go on from is its instruction and its place in the text, and a register to set back is `-1 - register` and its value. */
        private var way = IntArray(64)
        private var top = 0

        /** The steps that the match may still take. */
        var left = steps
            private set

        fun matches(): Boolean = run(0, 0, whole = true)

        private fun push(x: Int, y: Int) {
            if (top + 2 > way.size) {
                if (way.size >= MAX_WAY) throw Stop(Answer.OK)
                way = way.copyOf(way.size * 2)
            }
            way[top++] = x
            way[top++] = y
        }

        private fun set(register: Int, value: Int) {
            if (registers[register] == value) return
            push(-1 - register, registers[register])
            registers[register] = value
        }

        private fun spend(steps: Int) {
            left -= steps
            if (left < 0) throw Stop(Answer.OK)
        }

        /** Runs from [start] at the place [from], to the end of the text for [whole]. The registers stay as the match set them. */
        private fun run(start: Int, from: Int, whole: Boolean): Boolean {
            val bottom = top
            var pc = start
            var at = from
            while (true) {
                spend(1)
                var ok = true
                when (program.ops[pc]) {
                    CHAR, CHAR_BACK -> {
                        val back = program.ops[pc] == CHAR_BACK
                        val i = if (back) at - 1 else at
                        val set = program.sets[pc]!!
                        spend(set.weight)
                        if (i in text.indices && set.has(text[i])) { at = if (back) i else i + 1; pc++ } else ok = false
                    }
                    SPLIT -> { push(program.b[pc], at); pc = program.a[pc] }
                    JUMP -> pc = program.a[pc]
                    SAVE -> set(program.a[pc++], at)
                    CLEAR -> {
                        spend(program.b[pc] - program.a[pc])
                        for (r in program.a[pc] until program.b[pc]) set(r, -1)
                        pc++
                    }
                    MOVED -> if (registers[program.a[pc]] == at) ok = false else pc++
                    EDGE -> if (edge(program.a[pc], at)) pc++ else ok = false
                    REFERENCE, REFERENCE_BACK -> {
                        val a = registers[program.a[pc] * 2]
                        val b = registers[program.a[pc] * 2 + 1]
                        if (a >= 0 && b >= 0) {
                            val n = b - a
                            spend(n)
                            val i = if (program.ops[pc] == REFERENCE) at else at - n
                            if (i >= 0 && i + n <= text.size && (0 until n).all { text[a + it] == text[i + it] }) {
                                at = if (program.ops[pc] == REFERENCE) i + n else i
                            } else {
                                ok = false
                            }
                        }
                        if (ok) pc++
                    }
                    LOOK, LOOK_NOT -> {
                        val not = program.ops[pc] == LOOK_NOT
                        val inside = top
                        val found = run(pc + 1, at, whole = false)
                        ok = found != not
                        if (found) leaveLook(inside, undo = not)
                        pc = program.a[pc]
                    }
                    else -> if (!whole || at == text.size) return true else ok = false
                }
                if (ok) continue
                // Back to the last place that has another way, with the registers as they were there.
                while (true) {
                    if (top == bottom) return false
                    val y = way[--top]
                    val x = way[--top]
                    if (x >= 0) { pc = x; at = y; break }
                    registers[-1 - x] = y
                }
            }
        }

        /** Drops the other ways through a look that ended, whose way back starts at [from], and sets its registers back for [undo]. */
        private fun leaveLook(from: Int, undo: Boolean) {
            var kept = from
            if (undo) {
                while (top > from) {
                    val y = way[--top]
                    val x = way[--top]
                    if (x < 0) registers[-1 - x] = y
                }
            } else {
                for (i in from until top step 2) if (way[i] < 0) {
                    way[kept++] = way[i]
                    way[kept++] = way[i + 1]
                }
                top = kept
            }
        }

        private fun edge(kind: Int, at: Int): Boolean = when (kind) {
            START -> at == 0
            END -> at == text.size
            else -> {
                fun word(i: Int) = i in text.indices && WORD.has(text[i])
                (word(at - 1) != word(at)) == (kind == WORD_EDGE)
            }
        }
    }

    private const val CHAR = 0
    private const val CHAR_BACK = 1
    private const val SPLIT = 2
    private const val JUMP = 3
    private const val SAVE = 4
    private const val CLEAR = 5
    private const val MOVED = 6
    private const val EDGE = 7
    private const val REFERENCE = 8
    private const val REFERENCE_BACK = 9
    private const val LOOK = 10
    private const val LOOK_NOT = 11
    private const val MATCH = 12

    private const val START = 0
    private const val END = 1
    private const val WORD_EDGE = 2
    private const val NO_WORD_EDGE = 3

    private const val MAX_STEPS = 50_000
    private const val STEPS_FOR_A_LETTER = 16
    private const val MAX_PROGRAM = 20_000

    /** The way back takes 8 MB at most, which a value of some 100,000 letters needs for `(a|b)*`. */
    private const val MAX_WAY = 1 shl 21
    private const val MAX_DEPTH = 100
    private const val MAX_NUMBER = 100_000_000
    private const val MAX_KEPT = 256
    private const val MAX_KEPT_LENGTH = 2_000

    private val DIGITS = '0'.code..'9'.code
    private const val SYNTAX = "^$\\.*+?()[]{}|/"
    private const val SET_PUNCTUATION = "&-!#%,:;<=>@`~"
    private const val DOUBLED = "&!#$%*+,.:;<=>?@^`~"

    private fun set(vararg ranges: IntRange): CharSet = CharSet.Union(ranges.map { CharSet.Range(it.first, it.last) })

    private val DIGIT: CharSet = CharSet.Range('0'.code, '9'.code)
    private val WORD = set('a'.code..'z'.code, 'A'.code..'Z'.code, '0'.code..'9'.code, '_'.code..'_'.code)
    private val SPACE = set(
        9..13, 32..32, 0xA0..0xA0, 0x1680..0x1680, 0x2000..0x200A, 0x2028..0x2029, 0x202F..0x202F, 0x205F..0x205F, 0x3000..0x3000, 0xFEFF..0xFEFF,
    )
    private val DOT: CharSet = CharSet.Not(set(10..10, 13..13, 0x2028..0x2029))

    /** The general categories by their short and long names, as the codes that `Char.category` gives. */
    private val CATEGORIES: Map<String, Set<String>> = buildMap {
        fun add(code: String, long: String) { setOf(code).let { put(code, it); put(long, it) } }
        add("L", "Letter"); add("Lu", "Uppercase_Letter"); add("Ll", "Lowercase_Letter"); add("Lt", "Titlecase_Letter")
        add("Lm", "Modifier_Letter"); add("Lo", "Other_Letter")
        setOf("Lu", "Ll", "Lt").let { put("LC", it); put("Cased_Letter", it) }
        add("M", "Mark"); add("Mn", "Nonspacing_Mark"); add("Mc", "Spacing_Mark"); add("Me", "Enclosing_Mark")
        add("N", "Number"); add("Nd", "Decimal_Number"); add("Nl", "Letter_Number"); add("No", "Other_Number")
        add("P", "Punctuation"); add("Pc", "Connector_Punctuation"); add("Pd", "Dash_Punctuation"); add("Ps", "Open_Punctuation")
        add("Pe", "Close_Punctuation"); add("Pi", "Initial_Punctuation"); add("Pf", "Final_Punctuation"); add("Po", "Other_Punctuation")
        add("S", "Symbol"); add("Sm", "Math_Symbol"); add("Sc", "Currency_Symbol"); add("Sk", "Modifier_Symbol"); add("So", "Other_Symbol")
        add("Z", "Separator"); add("Zs", "Space_Separator"); add("Zl", "Line_Separator"); add("Zp", "Paragraph_Separator")
    }
}
