package io.github.yuroyami.kitepdf.document

import kotlin.test.Test
import kotlin.test.assertEquals

/** A FictionBook 2 file is known by its root element, wherever it starts and however it is written (#1187). */
class KiteDocFb2Test {

    private val body = "<body><section><p>a</p></section></body>"
    private val ns = "http://www.gribuser.ru/xml/fictionbook/2.0"

    @Test
    fun odd_beginnings() {
        val utf16 = "\uFEFF<?xml version=\"1.0\" encoding=\"utf-16\"?><FictionBook xmlns=\"$ns\">$body</FictionBook>"
        val files = listOf(
            ByteArray(utf16.length * 2) { i -> (utf16[i / 2].code ushr (if (i % 2 == 0) 0 else 8)).toByte() },
            "<?xml version=\"1.0\"?><!-- ${"licence ".repeat(1000)} --><FictionBook xmlns=\"$ns\">$body</FictionBook>".encodeToByteArray(),
            "<fb:FictionBook xmlns:fb=\"$ns\">$body</fb:FictionBook>".encodeToByteArray(),
        )
        for ((i, bytes) in files.withIndex()) assertEquals(KiteDocFormat.Fb2, KiteDoc.formatOf(bytes), "file $i")
        val page = "<!DOCTYPE html><html><body><p>about <FictionBook></p></body></html>"
        assertEquals(KiteDocFormat.Html, KiteDoc.formatOf(page.encodeToByteArray()))
    }
}
