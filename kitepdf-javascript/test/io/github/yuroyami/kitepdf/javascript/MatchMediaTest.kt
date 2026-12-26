package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** `matchMedia` agrees with `@media` (CSSOM View, 4.2; #1261). */
class MatchMediaTest {

    private val queries = listOf(
        "(min-width:100px)", "screen", "all", "(orientation:portrait)", "(orientation:landscape)", "(prefers-color-scheme: dark)",
        "print", "not print", "(width >= 100px)", "(width < 100px)", "(width < 1px) or (width > 1px)", "(100px <= width <= 5000px)", "(hover: none)", "(hover: hover)",
        "(any-pointer: fine)", "(prefers-reduced-motion: no-preference)", "not (unknown)", "screen and (not (width < 1px))", "unknown", "", "screen and (max-width: 10px), all", "(min-width: 5000px)",
    )

    @Test
    fun a_query_gives_the_answer_of_the_style_sheet(): TestResult = scriptTest {
        val markup = "<style>" + queries.withIndex().joinToString("") { (i, q) -> "#q$i { color: rgb(1, 1, 1) } @media $q { #q$i { color: rgb(2, 2, 2) } } " } + "</style>" +
            queries.indices.joinToString("") { "<p id=\"q$it\">x</p>" }
        val script = queries.withIndex().joinToString("\n") { (i, q) ->
            "log(matchMedia('$q').matches + ' ' + (getComputedStyle($('#q$i')).color === 'rgb(2, 2, 2)'));"
        }
        val log = logOf(scripted(markup, script))
        for ((i, q) in queries.withIndex()) log[i].split(' ').let { (script, sheet) -> assertEquals(sheet, script, "'$q'") }
        val answers = queries.zip(log.map { it.startsWith("true") }).toMap()
        assertEquals(setOf("(min-width:100px)", "screen", "all", "not print", "", "screen and (max-width: 10px), all", "(width >= 100px)", "(width < 1px) or (width > 1px)",
            "(100px <= width <= 5000px)", "(hover: none)", "(any-pointer: fine)", "(prefers-reduced-motion: no-preference)", "screen and (not (width < 1px))"), answers.filterValues { it }.keys - "(orientation:portrait)" - "(orientation:landscape)")
        assertEquals(true, answers["(orientation:portrait)"] != answers["(orientation:landscape)"])
    }

    @Test
    fun media_is_the_serialized_list(): TestResult = scriptTest {
        val given = listOf("(MIN-width:100px)", " Screen  and ( max-width : 5em ),print ", "", "(", "screen and", "and", "only screen", "(WIDTH>=600px)", "all and (hover:none)", "((color)or (grid)) or (new  thing)")
        assertEquals(
            listOf("[(min-width: 100px)]", "[screen and (max-width: 5em), print]", "[]", "[not all]", "[not all]", "[not all]", "[only screen]",
                "[(width >= 600px)]", "[(hover: none)]", "[((color) or (grid)) or (new thing)]"),
            logOf(scripted("<p>x</p>", given.joinToString("\n") { "log('[' + matchMedia('$it').media + ']');" })),
        )
    }

    @Test
    fun a_new_page_size_fires_change_where_the_answer_changed(): TestResult = scriptTest {
        val script = """
            var wide = matchMedia('(min-width: 500px)'), tall = matchMedia('(min-height: 5000px)'), old = matchMedia('(min-width: 500px)');
            log(wide.matches);
            addEventListener('resize', function () { log('resize'); });
            wide.addEventListener('change', function (e) { log('change ' + e.matches + ' ' + e.media + ' ' + (e.target === wide) + ' ' + (e instanceof MediaQueryListEvent)); });
            tall.onchange = function () { log('tall'); };
            old.addListener(function (e) { log('listener ' + e.matches); });
        """.trimIndent()
        val book = scripted("<p>x</p>", script)
        val log = logOf(book) { it.attach(book.withPageSize(900.0, 700.0)) }
        assertEquals(listOf("false", "resize", "change true (min-width: 500px) true true", "listener true"), log)
    }
}
