package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString

/** Writes a [PdfImage] as an image XObject, with its soft mask and its colour profile as objects of their own. */
internal object ImageObjects {

    /** The colour profiles that are in the file already, each with its number: one stream serves every image with the same profile (#1097). */
    class Profiles {
        private val known = ArrayList<Pair<PdfImageColorSpace.IccBased, Long>>()

        fun numberOf(space: PdfImageColorSpace.IccBased, write: () -> Long): Long =
            known.firstOrNull { (other, _) -> other.alternate === space.alternate && other.profile.contentEquals(space.profile) }?.second
                ?: write().also { known += space to it }
    }

    /** Gives the objects of [image] to [emit], and returns the number of the image. */
    fun write(image: PdfImage, profiles: Profiles, alloc: () -> Long, emit: (Long, PdfObject) -> Unit): Long {
        var smaskRef: PdfReference? = null
        if (image.alpha != null) {
            val smaskN = alloc()
            emit(
                smaskN,
                PdfStreams.flate(
                    image.alpha,
                    linkedMapOf(
                        "Type" to PdfName("XObject"),
                        "Subtype" to PdfName("Image"),
                        "Width" to PdfInt(image.storedWidth.toLong()),
                        "Height" to PdfInt(image.storedHeight.toLong()),
                        "ColorSpace" to PdfName("DeviceGray"),
                        "BitsPerComponent" to PdfInt(8L),
                    ),
                ),
            )
            smaskRef = PdfReference(smaskN, 0)
        }
        val extra = LinkedHashMap<String, PdfObject>()
        extra["Type"] = PdfName("XObject")
        extra["Subtype"] = PdfName("Image")
        extra["Width"] = PdfInt(image.storedWidth.toLong())
        extra["Height"] = PdfInt(image.storedHeight.toLong())
        image.colorSpace?.let { extra["ColorSpace"] = PdfName(it) }
        when (val space = image.space) {
            is PdfImageColorSpace.Indexed -> extra["ColorSpace"] = PdfArray(
                listOf(PdfName("Indexed"), PdfName(space.base.name), PdfInt(space.entries - 1L), PdfString(space.palette)),
            )
            is PdfImageColorSpace.IccBased -> {
                val iccN = profiles.numberOf(space) {
                    alloc().also { emit(it, PdfStreams.flate(space.profile, linkedMapOf("N" to PdfInt(space.components.toLong()), "Alternate" to PdfName(space.alternate.name)))) }
                }
                extra["ColorSpace"] = PdfArray(listOf(PdfName("ICCBased"), PdfReference(iccN, 0)))
            }
            else -> {}
        }
        extra["BitsPerComponent"] = PdfInt(image.bitsPerComponent.toLong())
        image.decode?.let { d ->
            extra["Decode"] = PdfArray(d.map { v -> if (v == kotlin.math.floor(v) && kotlin.math.abs(v) < 1e9) PdfInt(v.toLong()) else PdfReal(v) })
        }
        if (image.interpolate) extra["Interpolate"] = PdfBoolean(true)
        if (smaskRef != null) extra["SMask"] = smaskRef

        val n = alloc()
        val stream = if (image.filter == null) {
            // Raw samples → FlateDecode.
            PdfStreams.flate(image.samples, extra)
        } else {
            // Encoded passthrough (e.g. DCTDecode JPEG): store verbatim.
            extra["Filter"] = PdfName(image.filter)
            PdfStreams.raw(image.samples, extra)
        }
        emit(n, stream)
        return n
    }
}
