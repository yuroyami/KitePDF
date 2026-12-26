package io.github.yuroyami.kitepdf.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PageContents
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfPageImage
import io.github.yuroyami.kitepdf.content.ContentStreamParser
import io.github.yuroyami.kitepdf.content.Operation
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.getName
import io.github.yuroyami.kitepdf.missingAsNull

/** The walk behind [PdfPage.images]: the matrix and the layers of the content, and no painting (#1241). */
internal class PageImages(private val document: PdfDocument, private val page: PdfPage) {

    private val found = ArrayList<PdfPageImage>()
    private val openForms = HashSet<Long>()
    private var operations = 0L

    /** The operations of the last form that has no resources of its own, as it is often drawn many times in a row. */
    private var parsed: Pair<Long, List<Operation>>? = null

    fun find(): List<PdfPageImage> {
        val spaces = colorSpaces(page.resources)
        run(page.operations(ContentStreamParser.colorSpaces(page.resources, document)), page.resources, spaces, KiteMatrix.IDENTITY, depth = 0)
        return found
    }

    /** The colour spaces the renderer reads images in: those of [resources], and the output intent (ISO 32000-1, 8.6.5.6). */
    private fun colorSpaces(resources: PdfDictionary?): Map<String, KiteColorSpace> {
        val declared = ContentStreamParser.colorSpaces(resources, document)
        val intent = document.cmykOutputIntent ?: return declared
        if (declared["DefaultCMYK"]?.let { DefaultColorSpaces.isUsable(it, KiteColorSpace.DeviceCMYK) } == true) return declared
        return declared + ("DefaultCMYK" to intent.space)
    }

    private fun run(ops: List<Operation>, resources: PdfDictionary?, spaces: Map<String, KiteColorSpace>, start: KiteMatrix, depth: Int) {
        var ctm = start
        val saved = ArrayList<KiteMatrix>()
        // Whether each open marked-content section hides what it holds.
        val hiding = ArrayList<Boolean>()
        var hidden = 0
        for (op in ops) {
            if (found.size >= MAX_IMAGES || ++operations > MAX_OPERATIONS) return
            when (op.operator) {
                "q" -> if (saved.size < MAX_SAVED) saved += ctm
                "Q" -> if (saved.isNotEmpty()) ctm = saved.removeAt(saved.lastIndex)
                "cm" -> ctm = ctm.concat(matrix(op.operands))
                "BMC" -> hiding += false
                "BDC" -> {
                    val off = (op.operands.firstOrNull() as? PdfName)?.value == "OC" && !isVisible(property(op.operands.getOrNull(1), resources))
                    hiding += off
                    if (off) hidden++
                }
                "EMC" -> if (hiding.isNotEmpty() && hiding.removeAt(hiding.lastIndex)) hidden--
                "BI" -> if (hidden == 0) {
                    op.inlineImage?.let { InlineImages.read(it, spaces) }?.let { found += PdfPageImage(document, it, spaces, null, ctm) }
                }
                "Do" -> if (hidden == 0) (op.operands.firstOrNull() as? PdfName)?.let { draw(it.value, resources, spaces, ctm, depth) }
            }
        }
    }

    private fun draw(name: String, resources: PdfDictionary?, spaces: Map<String, KiteColorSpace>, ctm: KiteMatrix, depth: Int) {
        val entry = resources?.getDict("XObject", document)?.get(name) ?: return
        val stream = missingAsNull { entry.resolve(document) } as? PdfStream ?: return
        // An XObject whose own /OC is off is not drawn (ISO 32000-1, 8.11.3.3).
        if (!isVisible(stream.dict["OC"])) return
        val reference = entry as? PdfReference
        when (stream.dict.getName("Subtype", document)) {
            "Image" -> found += PdfPageImage(document, stream, spaces, reference, ctm)
            "Form" -> form(stream, reference?.objectNumber, ctm, depth)
        }
    }

    /** Walks a form XObject in place, in its own space and with its own resources (8.10.1). */
    private fun form(stream: PdfStream, number: Long?, ctm: KiteMatrix, depth: Int) {
        if (depth >= MAX_DEPTH || operations > MAX_OPERATIONS || (number != null && !openForms.add(number))) return
        try {
            val own = stream.dict.getDict("Resources", document)
            val resources = own ?: page.resources
            val parse = {
                val content = PageContents.decodeNested(stream, "form XObject")
                // A form of blanks or comments has work in its bytes and none in its operations.
                operations += content.size / BYTES_PER_OPERATION
                ContentStreamParser.parse(content, ContentStreamParser.colorSpaces(resources, document))
            }
            val ops = when {
                number == null -> parse()
                own != null -> document.operations(number, parse)
                else -> parsed?.takeIf { it.first == number }?.second ?: parse().also { parsed = number to it }
            }
            val matrix = missingAsNull { stream.dict.getArray("Matrix", document) }?.let { matrix(it.items) } ?: KiteMatrix.IDENTITY
            run(ops, resources, colorSpaces(resources), ctm.concat(matrix), depth + 1)
        } finally {
            if (number != null) openForms.remove(number)
        }
    }

    /** The property list [operand] of a `BDC`, given inline or by its name in `/Properties`, the page's when a form lacks it (#56). */
    private fun property(operand: PdfObject?, resources: PdfDictionary?): PdfObject? = when (operand) {
        is PdfName -> resources?.getDict("Properties", document)?.get(operand.value) ?: page.resources?.getDict("Properties", document)?.get(operand.value)
        else -> operand
    }

    private fun isVisible(membership: PdfObject?): Boolean {
        val layers = document.layers ?: return true
        return membership == null || OptionalContentVisibility.isVisible(membership, layers, document)
    }

    private fun matrix(values: List<PdfObject>): KiteMatrix {
        fun number(i: Int): Double = when (val v = missingAsNull { values.getOrNull(i)?.resolve(document) }) {
            is PdfInt -> v.value.toDouble()
            is PdfReal -> v.value
            else -> 0.0
        }
        return KiteMatrix(number(0), number(1), number(2), number(3), number(4), number(5))
    }

    private companion object {
        /** How deep forms may nest, as in the renderer. */
        const val MAX_DEPTH = 28

        /** The operations that one page may run, as in the renderer: forms that draw each other twice grow without end. */
        const val MAX_OPERATIONS = 20_000_000L

        /** How many bytes of the content of a form cost as much as one operation of [MAX_OPERATIONS]. */
        const val BYTES_PER_OPERATION = 8
        const val MAX_IMAGES = 100_000
        const val MAX_SAVED = 4096
    }
}
