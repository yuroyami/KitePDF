package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** `document.cookie` over the attributes of a cookie (RFC 6265, 5; #1250). */
class CookieTest {

    private suspend fun run(script: String): List<String> = logOf(scripted("<p>Text</p>", script))

    @Test
    fun a_cookie_is_deleted_by_its_date_and_by_its_age(): TestResult = scriptTest {
        assertEquals(
            listOf("a=1", "[]", "a=2", "[]", "[]"),
            run(
                """
                document.cookie = 'a=1; path=/'; log(document.cookie);
                document.cookie = 'a=; expires=Thu, 01 Jan 1970 00:00:00 GMT'; log('[' + document.cookie + ']');
                document.cookie = 'a=2'; log(document.cookie);
                document.cookie = 'a=; Max-Age=0; path=/'; log('[' + document.cookie + ']');
                document.cookie = 'a=3; expires=Thu, 01-Jan-70 00:00:01 GMT'; log('[' + document.cookie + ']');
                """,
            ),
        )
    }

    @Test
    fun the_age_wins_over_the_date_and_a_later_date_keeps_it(): TestResult = scriptTest {
        assertEquals(
            listOf("a=1; b=2; c=3; d=4=4"),
            run(
                """
                document.cookie = 'a=1; max-age=60; expires=Thu, 01 Jan 1970 00:00:00 GMT';
                document.cookie = 'b=0'; document.cookie = 'c=3; expires=Fri, 31 Dec 9999 23:59:59 GMT';
                document.cookie = ' b = 2 ; expires=never';
                document.cookie = 'd=4=4; max-age=soon'; document.cookie = 'e=5; HttpOnly'; document.cookie = 'nothing';
                log(document.cookie);
                """,
            ),
        )
    }
}
