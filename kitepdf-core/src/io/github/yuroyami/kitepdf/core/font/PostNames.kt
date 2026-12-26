package io.github.yuroyami.kitepdf.core.font

/**
 * The glyph names of an sfnt `post` table (OpenType 1.9, `post`), from which a simple TrueType font
 * takes a glyph that its `cmap` does not list (ISO 32000-1, 9.6.6.4; #1140).
 *
 * Format 1 gives the glyphs the 258 names of the Macintosh order, and format 2 an index for each
 * glyph into those names and then into its own. Format 3 has no names. A table that is cut off keeps
 * the names before the cut.
 */
internal object PostNames {

    /** The glyph of each name in [table]; the first glyph wins when two share one. */
    fun parse(table: ByteArray, numGlyphs: Int): Map<String, Int> {
        if (table.size < HEADER) return emptyMap()
        val reader = TtfReader(table)
        val out = HashMap<String, Int>()
        when (reader.u32()) {
            0x00010000L -> MACINTOSH.take(numGlyphs).forEachIndexed { gid, name -> out.getOrPut(name) { gid } }
            0x00020000L -> {
                if (table.size < HEADER + 2) return emptyMap()
                reader.seek(HEADER)
                val count = minOf(reader.u16(), (table.size - HEADER - 2) / 2)
                val index = IntArray(count) { reader.u16() }
                // Bytes after the last name that a glyph asks for are no names.
                val wanted = (index.maxOrNull() ?: 0) - MACINTOSH.size + 1
                val own = ArrayList<String>()
                while (own.size < wanted && reader.pos() < table.size) {
                    val length = reader.u8()
                    if (reader.pos() + length > table.size) break
                    own += CharArray(length) { reader.u8().toChar() }.concatToString()
                }
                for (gid in index.indices) {
                    val name = MACINTOSH.getOrNull(index[gid]) ?: own.getOrNull(index[gid] - MACINTOSH.size) ?: continue
                    out.getOrPut(name) { gid }
                }
            }
        }
        return out
    }

    /** The bytes before the names: the version, the italic angle, the underline, and the memory hints. */
    private const val HEADER = 32

    private val MACINTOSH: List<String> by lazy { MACINTOSH_ORDER.split(' ') }

    private const val MACINTOSH_ORDER: String =
        ".notdef .null nonmarkingreturn space exclam quotedbl numbersign dollar percent ampersand quotesingle " +
        "parenleft parenright asterisk plus comma hyphen period slash zero one two three four five six seven " +
        "eight nine colon semicolon less equal greater question at A B C D E F G H I J K L M N O P Q R S T U " +
        "V W X Y Z bracketleft backslash bracketright asciicircum underscore grave a b c d e f g h i j k l m " +
        "n o p q r s t u v w x y z braceleft bar braceright asciitilde Adieresis Aring Ccedilla Eacute Ntilde " +
        "Odieresis Udieresis aacute agrave acircumflex adieresis atilde aring ccedilla eacute egrave " +
        "ecircumflex edieresis iacute igrave icircumflex idieresis ntilde oacute ograve ocircumflex odieresis " +
        "otilde uacute ugrave ucircumflex udieresis dagger degree cent sterling section bullet paragraph " +
        "germandbls registered copyright trademark acute dieresis notequal AE Oslash infinity plusminus " +
        "lessequal greaterequal yen mu partialdiff summation product pi integral ordfeminine ordmasculine " +
        "Omega ae oslash questiondown exclamdown logicalnot radical florin approxequal Delta guillemotleft " +
        "guillemotright ellipsis nonbreakingspace Agrave Atilde Otilde OE oe endash emdash quotedblleft " +
        "quotedblright quoteleft quoteright divide lozenge ydieresis Ydieresis fraction currency " +
        "guilsinglleft guilsinglright fi fl daggerdbl periodcentered quotesinglbase quotedblbase perthousand " +
        "Acircumflex Ecircumflex Aacute Edieresis Egrave Iacute Icircumflex Idieresis Igrave Oacute " +
        "Ocircumflex apple Ograve Uacute Ucircumflex Ugrave dotlessi circumflex tilde macron breve dotaccent " +
        "ring cedilla hungarumlaut ogonek caron Lslash lslash Scaron scaron Zcaron zcaron brokenbar Eth eth " +
        "Yacute yacute Thorn thorn minus multiply onesuperior twosuperior threesuperior onehalf onequarter " +
        "threequarters franc Gbreve gbreve Idotaccent Scedilla scedilla Cacute cacute Ccaron ccaron dcroat"
}
