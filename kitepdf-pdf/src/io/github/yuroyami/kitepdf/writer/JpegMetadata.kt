package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder

/** What the APP segments of a JPEG file say about its look: the EXIF orientation and the ICC profile (#1097). */
internal object JpegMetadata {

    private const val EXIF = "Exif\u0000\u0000"
    private const val ICC = "ICC_PROFILE\u0000"

    /**
     * The orientation, 1 to 8, that the EXIF data of [jpeg] gives in tag 0x0112 of its first image
     * directory (Exif 2.32, 4.6.4 and 4.7.2), or 1 when it gives none or a wrong one.
     */
    fun orientation(jpeg: ByteArray): Int {
        segments(jpeg) { marker, from, to -> if (marker == 0xE1 && starts(jpeg, from, to, EXIF)) return orientationOf(jpeg, from + EXIF.length, to) }
        return 1
    }

    /**
     * The ICC profile of [jpeg], joined from its APP2 segments (ICC.1:2010, B.4), or null when it has
     * none, a part is missing, or it is no profile for [components] components.
     */
    fun iccProfile(jpeg: ByteArray, components: Int): ByteArray? {
        val parts = HashMap<Int, IntRange>()
        var count = 0
        segments(jpeg) { marker, from, to ->
            val data = from + ICC.length + 2
            if (marker == 0xE2 && data <= to && starts(jpeg, from, to, ICC)) {
                parts.getOrPut(jpeg[data - 2].toInt() and 0xFF) { data until to }
                count = jpeg[data - 1].toInt() and 0xFF
            }
        }
        if (count == 0) return null
        val out = ByteArrayBuilder(1024)
        for (i in 1..count) out.append(jpeg.copyOfRange((parts[i] ?: return null).first, parts.getValue(i).last + 1))
        val profile = out.toByteArray()
        if (profile.size < 128 || profile.decodeToString(36, 40) != "acsp") return null
        val expected = when (components) { 1 -> "GRAY"; 3 -> "RGB "; 4 -> "CMYK"; else -> return null }
        return profile.takeIf { it.decodeToString(16, 20) == expected }
    }

    private fun starts(b: ByteArray, from: Int, to: Int, text: String): Boolean =
        to - from >= text.length && text.indices.all { b[from + it].toInt() == text[it].code }

    /** Calls [action] with the marker and the body of each segment before the scan (ITU-T T.81, B.1.1.4). */
    private inline fun segments(b: ByteArray, action: (marker: Int, from: Int, to: Int) -> Unit) {
        var i = 2
        while (i + 3 < b.size && (b[i].toInt() and 0xFF) == 0xFF) {
            val marker = b[i + 1].toInt() and 0xFF
            if (marker == 0xFF) { i++; continue } // a fill byte
            if (marker == 0x01 || marker in 0xD0..0xD8) { i += 2; continue }
            if (marker == 0xD9 || marker == 0xDA) return
            val length = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (length < 2 || i + 2 + length > b.size) return
            action(marker, i + 4, i + 2 + length)
            i += 2 + length
        }
    }

    /** The orientation in the TIFF data of [b] from [from] to [to], or 1. */
    private fun orientationOf(b: ByteArray, from: Int, to: Int): Int {
        if (to - from < 8) return 1
        val little = when (b[from].toInt()) { 'I'.code -> true; 'M'.code -> false; else -> return 1 }
        fun u8(at: Int) = b[at].toInt() and 0xFF
        fun u16(at: Int) = if (little) u8(at) or (u8(at + 1) shl 8) else (u8(at) shl 8) or u8(at + 1)
        fun u32(at: Int) = if (little) u16(at).toLong() or (u16(at + 2).toLong() shl 16) else (u16(at).toLong() shl 16) or u16(at + 2).toLong()
        val offset = u32(from + 4)
        if (offset > to - from - 2) return 1
        val directory = from + offset.toInt()
        for (k in 0 until u16(directory)) {
            val entry = directory + 2 + 12 * k
            if (entry + 12 > to) return 1
            // One SHORT, whose value stands in the entry itself.
            if (u16(entry) == 0x0112) return if (u16(entry + 2) == 3) u16(entry + 8).takeIf { it in 1..8 } ?: 1 else 1
        }
        return 1
    }
}
