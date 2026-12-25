package io.github.yuroyami.kitepdf.svg

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The selectors that find elements to edit (#1376). */
class SvgSelectorTest {

    private val editor = SvgDocument.open(
        """
        <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" id="root">
          <g id="a" class="warm big"><path id="b" lang="en-GB"/><rect id="c" fill="red"/><path id="d" class="warm"/></g>
          <g id="e"><g id="f"><path id="g" d="M0 0"/></g><!-- note --><use id="h" xlink:href="#g"/></g>
          <text id="i">Hi</text><path id="j.k"/>
        </svg>""".encodeToByteArray(),
    ).edit()

    private fun ids(selector: String) = editor.select(selector).map { it.id }.joinToString(" ")

    @Test
    fun each_selector_takes_the_elements_that_css_says() {
        for ((selector, expected) in listOf(
            "path" to "b d g j.k", "*" to "root a b c d e f g h i j.k", "#c" to "c", ".warm" to "a d", "path.warm" to "d", ".warm.big" to "a", "#j\\.k" to "j.k",
            "g path" to "b d g", "g > path" to "b d g", "#e path" to "g", "#e > path" to "", "rect + path" to "d", "path + path" to "", "path ~ path" to "d", "svg > g > *" to "b c d f h",
            "path, rect" to "b c d g j.k", "[fill]" to "c", "[fill=red]" to "c", "[fill='RED' i]" to "c", "[id^=\"j\"]" to "j.k", "[id$=k]" to "j.k", "[id*='.']" to "j.k", "[class~=big]" to "a", "[lang|=en]" to "b",
            "[xlink:href='#g']" to "h", "[xlink|href]" to "h", "path:first-child" to "b g", "path:last-child" to "d g j.k", ":only-child" to "root g", "g > :nth-child(2)" to "c h", "g > :nth-child(odd)" to "b d f g",
            "g > :nth-child(-n+1)" to "b f g", "path:not(.warm)" to "b g j.k", "g:not(#a, #e)" to "f", ":is(rect, use)" to "c h", "path:first-of-type" to "b g j.k", "path:nth-of-type(2)" to "d", ":nth-last-of-type(2)" to "a b", "rect:only-of-type" to "c", ":root" to "root", "text:empty" to "", "svg text" to "i",
        )) assertEquals(expected, ids(selector), selector)
    }

    @Test
    fun a_link_and_the_escapes_of_a_name_are_read() {
        val more = SvgDocument.open(
            """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><a id="123" href="#x"/><a id="b"/><a id="c" xlink:href="y"/><g id="&#x1F600;" class="a b"/></svg>""".encodeToByteArray(),
        ).edit()
        for ((selector, expected) in listOf(
            ":link" to "123 c", "a:not(:any-link)" to "b", "#\\31 23" to "123", "#\\00003123" to "123", "#\\62" to "b", "[id='\\62 ']" to "b", "[id=B i]" to "b", "[id=\"B\"i]" to "b", "[id=b s]" to "b", "[id=B s]" to "",
            "#\\1F600" to "\uD83D\uDE00",
        )) assertEquals(expected, more.select(selector).map { it.id }.joinToString(" "), selector)
    }

    @Test
    fun what_is_no_selector_is_refused_with_its_place() {
        for (bad in listOf("", "path >", "[a", "[a=", ":hover", "a b,", "g:not(", ".", "#", "a!", ":nth-child(x)", "path::before", ":is(rect, :hover)", ":not(".repeat(100_000), ":not(".repeat(9) + "rect" + ")".repeat(9))) assertFailsWith<IllegalArgumentException>(bad) { ids(bad) }
        assertEquals("\":hover\" is no selector: the pseudo-class :hover is not known at 7", assertFailsWith<IllegalArgumentException> { ids(":hover") }.message)
    }

    /** A tree of numbers: each is under [up] and beside [beside], and [asked] counts the questions. */
    private class Counted(val up: (Int) -> Int?, val beside: List<Int>) : SelectorTree<Int> {
        var asked = 0
        var lists = 0
        override fun isNamed(e: Int, type: String): Boolean { asked++; return type == "x" }
        override fun nameOf(e: Int): String = "x"
        override fun hasId(e: Int, id: String): Boolean = false
        override fun hasClass(e: Int, name: String): Boolean = false
        override fun attribute(e: Int, name: String): String? = null
        override fun parent(e: Int): Int? = up(e)
        override fun siblings(e: Int): List<Int> { lists++; return beside }
        override fun isEmpty(e: Int): Boolean = true
        override fun isLink(e: Int): Boolean = false
    }

    @Test
    fun a_chain_of_ancestors_asks_each_of_them_a_few_times_for_each_part() {
        val tree = Counted({ if (it > 0) it - 1 else null }, emptyList())
        assertEquals(false, SvgSelector.of("y " + "x ".repeat(12) + "x", tree).matches(200))
        // An answer is kept for every sixteenth element of a walk, so a question looks at no more than that many.
        assertTrue(tree.asked <= 16 * 14 * 200, "${tree.asked} questions")
        // Neither the parser nor the matcher calls itself for each part.
        assertEquals(true, SvgSelector.of("x" + " > x".repeat(30_001), tree).matches(30_001))
        val nested = ":is(x x ".repeat(8) + "x" + ")".repeat(8)
        tree.asked = 0
        assertEquals(true, SvgSelector.of("$nested, y", tree).matches(200))
        assertTrue(tree.asked < 20_000, "${tree.asked} questions")
    }

    @Test
    fun the_places_among_many_siblings_are_counted_once() {
        val all = List(5_000) { it }
        val tree = Counted({ null }, all)
        val round = SelectorRound(tree)
        val selector = SvgSelector.of(":nth-child(3n+1):nth-last-of-type(even):not(:only-child)", tree)
        assertEquals(all.count { it % 3 == 0 && (5_000 - it) % 2 == 0 }, all.count { selector.matches(it, round) })
        assertEquals(1, tree.lists)
    }

    @Test
    fun a_chain_over_many_siblings_costs_its_length_times_their_number() {
        val all = List(5_000) { it }
        // One that every element matches, one that none does, and one that only the first element decides.
        for ((chain, matching) in listOf("x" + " ~ x".repeat(9) to 4_991, "y" + " ~ x".repeat(9) to 0, "x:first-child ~ x" to 4_999)) {
            val tree = Counted({ null }, all)
            val round = SelectorRound(tree)
            val selector = SvgSelector.of(chain, tree)
            assertEquals(matching, all.count { selector.matches(it, round) }, chain)
            assertTrue(tree.asked < 20 * 10 * all.size, "$chain: ${tree.asked} questions")
        }
    }

    /** Elements of a random tree against what each combinator means, asked in any order and with one memory for all. */
    @Test
    fun a_chain_matches_what_its_combinators_say() {
        class Node(val name: String, val up: Node?) { val under = ArrayList<Node>() }
        val tree = object : SelectorTree<Node> {
            override fun isNamed(e: Node, type: String) = e.name == type
            override fun nameOf(e: Node) = e.name
            override fun hasId(e: Node, id: String) = false
            override fun hasClass(e: Node, name: String) = false
            override fun attribute(e: Node, name: String): String? = null
            override fun parent(e: Node) = e.up
            override fun siblings(e: Node) = e.up?.under ?: listOf(e)
            override fun isEmpty(e: Node) = e.under.isEmpty()
            override fun isLink(e: Node) = false
        }
        fun matches(e: Node, names: List<String>, combinators: List<Char>): Boolean {
            if (names.last() != "*" && names.last() != e.name) return false
            if (combinators.isEmpty()) return true
            val beside = e.up?.under.orEmpty().takeWhile { it !== e }
            val before = when (combinators.last()) {
                '>' -> listOfNotNull(e.up)
                '+' -> beside.takeLast(1)
                '~' -> beside
                else -> generateSequence(e.up) { it.up }.toList()
            }
            return before.any { matches(it, names.dropLast(1), combinators.dropLast(1)) }
        }
        val random = Random(7)
        var matched = 0
        repeat(60) { run ->
            val all = arrayListOf(Node("a", null))
            // Long rows and long lines of ancestors, so that the walks pass more elements than a mark is apart from the next.
            while (all.size < 150) {
                val up = when (run % 3) { 0 -> all[random.nextInt(all.size)]; 1 -> all[random.nextInt(minOf(3, all.size))]; else -> all[all.size - 1 - random.nextInt(minOf(3, all.size))] }
                all += Node(if (random.nextInt(4) == 0) "b" else if (random.nextInt(20) == 0) "c" else "a", up).also { up.under += it }
            }
            val round = SelectorRound(tree)
            repeat(20) {
                val names = List(random.nextInt(2, 6)) { listOf("a", "b", "c", "*").random(random) }
                val combinators = List(names.size - 1) { " >+~".random(random) }
                val text = names.first() + combinators.indices.joinToString("") { " ${combinators[it]} ${names[it + 1]}" }
                val selector = SvgSelector.of(text, tree)
                for (e in all.shuffled(random)) {
                    val expected = matches(e, names, combinators)
                    if (expected) matched++
                    assertEquals(expected, selector.matches(e, round), "$text in tree $run")
                }
            }
        }
        assertTrue(matched > 10_000, "$matched matches")
    }
}
