package io.github.yuroyami.kitepdf.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** What every writer that takes a whole document asks its plan (#1412). */
class KiteDocumentPlanTest {

    @Test
    fun an_address_gets_what_it_lacks() {
        for ((given, address) in listOf(
            "https://example.org/a?b=c#d" to "https://example.org/a?b=c#d", "www.example.org" to "http://www.example.org", "WWW.example.org/a b" to "http://WWW.example.org/a%20b",
            " https://example.org/a b\n" to "https://example.org/a%20b", "https://exam\r\n\tple.org" to "https://example.org", "mailto:ada@example.org" to "mailto:ada@example.org",
            "notes.html" to null, "#place" to null, "www." to null, "https:" to null, "" to null, " " to null,
            "https://e.com/?q=1&b=<2>\"'\\|" to "https://e.com/?q=1&b=%3C2%3E%22'%5C%7C", "https://e.com/\u00E9?a=%20" to "https://e.com/\u00E9?a=%20",
            "java\nscript:alert(1)" to null, " JavaScript:alert(1)" to null, "vbscript:x" to null, "data:text/html,x" to null,
        )) assertEquals(address, KiteDocumentPlan.addressOf(given), given)
    }
}
