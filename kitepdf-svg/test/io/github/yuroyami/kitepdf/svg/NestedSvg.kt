package io.github.yuroyami.kitepdf.svg

import kotlin.io.encoding.Base64

/** SVG images with images of their own, nested as deep as the limits let them be, for the tests of the stack (#1412). */
internal object NestedSvg {

    /** The groups that can be nested, each with what takes another way through the renderer. */
    val KINDS = listOf("<g>", "<g opacity='0.9'>", "<g mask='url(#m)'>", "<g clip-path='url(#c)' style='mix-blend-mode:multiply'>", "<g filter='url(#f)'>", "<svg>", "<a>")

    private const val DEFINITIONS = "<defs><mask id='m'><rect width='20' height='20' fill='#fff'/></mask><clipPath id='c'><rect width='20' height='20'/></clipPath>" +
        "<filter id='f'><feOffset dx='0'/></filter></defs>"
    private const val RED = "<rect width='20' height='20' fill='red'/>"

    /** An image of 28 groups of the [kind] around another such image, and so on for [images] of them. The innermost one is red. */
    fun source(images: Int, kind: String): ByteArray {
        val end = "</${kind.drop(1).takeWhile { it.isLetter() }}>"
        var inner = RED
        repeat(images + 1) {
            val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='20' height='20'>$DEFINITIONS${kind.repeat(28)}$inner${end.repeat(28)}</svg>"
            inner = if (it == images) svg else "<image width='20' height='20' href='data:image/svg+xml;base64,${Base64.encode(svg.encodeToByteArray())}'/>"
        }
        return inner.encodeToByteArray()
    }
}
