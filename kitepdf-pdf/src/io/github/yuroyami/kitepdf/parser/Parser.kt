package io.github.yuroyami.kitepdf.parser

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.Lexer
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.parser.Token

import io.github.yuroyami.kitepdf.core.ByteReader
import io.github.yuroyami.kitepdf.core.PdfFormatException

/**
 * Recursive-descent parser for PDF objects (ISO 32000-1 §7.3).
 *
 * Drives a [Lexer] one token at a time and lexes each token once. An integer
 * can start an "N G R" reference, so arrays and dictionaries hold it until the
 * next token decides, as MuPDF's pdf_parse_array and pdf_parse_dict do. See
 * [readArray] and [readDictionary] for the details.
 *
 * Pass a [resolver] (typically the owning [io.github.yuroyami.kitepdf.PdfDocument]) when
 * parsing in a context where indirect references in stream dictionaries must be
 * resolved during parsing, most importantly when `/Length` is an indirect reference,
 * which MuPDF's pdf_stream_length() handles via pdf_dict_get_int64().
 */
internal class Parser(
    private val lexer: Lexer,
    private val resolver: IndirectResolver? = null,
    /**
     * Where the first "endstream" at or after an offset starts, or -1, for a caller that parses many
     * objects of one file and has every such offset at hand. Without it each stream whose /Length is
     * wrong scans on to the next keyword, which repair paid once per stream (#966).
     */
    private val endstreamAfter: ((Long) -> Long)? = null,
    /**
     * Whether a keyword that is no value reads as null inside an array or a dictionary (#806). A
     * content stream turns it off: there such a keyword is an operator after an unterminated array,
     * and the operator must be found, not swallowed.
     */
    private val keywordsAsNull: Boolean = true,
    /**
     * Whether a stream keeps where its body lies instead of a copy of it, and reads it from a fork
     * of the reader when asked. A document opened from a source sets it, so a stream that no page
     * draws is never fetched (#906).
     */
    private val streamsOnDemand: Boolean = false,
) {

    public constructor(bytes: ByteArray) : this(Lexer(ByteReader(bytes)))
    public constructor(bytes: ByteArray, resolver: IndirectResolver?) : this(Lexer(ByteReader(bytes)), resolver)

    private val reader: ByteReader get() = lexer.reader

    /** Container recursion depth; hostile "[[[[…" must not consume the call stack. */
    private var depth = 0

    /** Read exactly one PDF object from the current position. */
    public fun readObject(): PdfObject {
        return readObject(lexer.nextToken())
    }

    private inline fun <T> nested(read: () -> T): T {
        if (depth >= MAX_NESTING) throw PdfFormatException("Object nesting deeper than $MAX_NESTING")
        depth++
        try {
            return read()
        } finally {
            depth--
        }
    }

    /** Read one object with a token that's already been consumed. */
    private fun readObject(first: Token): PdfObject = when (first) {
        is Token.Integer -> readNumberOrReferenceOrInt(first)
        is Token.Real -> PdfReal(first.value)
        is Token.StringLiteral -> PdfString(first.bytes)
        is Token.Name -> PdfName(first.value)
        Token.ArrayOpen -> readArray()
        Token.DictOpen -> readDictionaryThenMaybeStream()
        is Token.Keyword -> when (first.value) {
            "true" -> PdfBoolean(true)
            "false" -> PdfBoolean(false)
            "null" -> PdfNull
            else -> throw PdfFormatException("Unexpected keyword '${first.value}' at ${first.offset}")
        }
        Token.DictClose, Token.ArrayClose, Token.EndOfFile ->
            throw PdfFormatException("Unexpected token $first")
    }

    /**
     * Read one content stream operand whose first token the caller already lexed.
     * An operand is a direct object and never a stream (ISO 32000-1, 7.8.2), so an
     * integer is a number, and a dictionary is not followed by a stream body.
     */
    public fun readOperand(first: Token): PdfObject = when (first) {
        is Token.Integer -> PdfInt(first.value)
        Token.DictOpen -> readDictionary()
        else -> readObject(first)
    }

    /**
     * A lone object that starts with an integer can be "N G R", so this looks
     * two tokens ahead and rewinds when they are not "G R". Arrays and
     * dictionaries do not call it: they hold the integer until the next token decides.
     */
    private fun readNumberOrReferenceOrInt(first: Token.Integer): PdfObject {
        val checkpoint = reader.posLong()
        val second = lexer.nextToken()
        if (second is Token.Integer) {
            val third = lexer.nextToken()
            if (third is Token.Keyword && third.value == "R") {
                return PdfReference(first.value, second.value.toInt())
            }
            reader.seek(checkpoint)
            return PdfInt(first.value)
        }
        reader.seek(checkpoint)
        return PdfInt(first.value)
    }

    /**
     * Up to two integers wait in `first` and `second` until the next token shows
     * whether they start "N G R". A third integer releases the oldest one.
     */
    private fun readArray(): PdfArray = nested {
        val items = mutableListOf<PdfObject>()
        var first = 0L
        var second = 0L
        var held = 0
        while (true) {
            val tok = lexer.nextToken()
            if (tok is Token.Integer) {
                when (held) {
                    0 -> first = tok.value
                    1 -> second = tok.value
                    else -> {
                        items.add(PdfInt(first))
                        first = second
                        second = tok.value
                    }
                }
                if (held < 2) held++
                continue
            }
            if (held == 2 && tok is Token.Keyword && tok.value == "R") {
                items.add(PdfReference(first, second.toInt()))
                held = 0
                continue
            }
            if (held > 0) items.add(PdfInt(first))
            if (held > 1) items.add(PdfInt(second))
            held = 0
            if (tok == Token.ArrayClose) break
            items.add(readValue(tok))
        }
        PdfArray(items)
    }

    /**
     * A value inside an array or a dictionary. A keyword that is no value, such as `/X Unknown`, reads
     * as null and the rest of the object is kept, as MuPDF keeps it: it threw, and the whole object,
     * a page or the catalog, was lost (ISO 32000-1, 7.3, #806). The keywords that end an object or a
     * stream still end the parse.
     */
    private fun readValue(tok: Token): PdfObject =
        if (keywordsAsNull && tok is Token.Keyword && tok.value !in VALUE_KEYWORDS && tok.value !in STRUCTURE_KEYWORDS) PdfNull
        else readObject(tok)

    /**
     * After an integer value, the next token shows whether the value is "N G R".
     * When it does not, that token is the next key, so it is not lexed again.
     */
    private fun readDictionary(): PdfDictionary = nested {
        val entries = LinkedHashMap<String, PdfObject>()
        var tok = lexer.nextToken()
        while (tok != Token.DictClose) {
            if (tok !is Token.Name) {
                throw PdfFormatException("Dictionary key must be a Name, got $tok")
            }
            val key = tok.value
            val first = lexer.nextToken()
            if (first !is Token.Integer) {
                entries[key] = readValue(first)
                tok = lexer.nextToken()
                continue
            }
            tok = lexer.nextToken()
            if (tok is Token.Integer) {
                val afterSecond = reader.posLong()
                val third = lexer.nextToken()
                if (third is Token.Keyword && third.value == "R") {
                    entries[key] = PdfReference(first.value, tok.value.toInt())
                    tok = lexer.nextToken()
                    continue
                }
                // Not a reference, so the second integer is a key and fails the check above.
                reader.seek(afterSecond)
            }
            entries[key] = PdfInt(first.value)
        }
        PdfDictionary(entries)
    }

    /**
     * After reading a "<<...>>" we have to peek for the optional "stream"
     * keyword that turns it into a [PdfStream]. The byte length of the stream
     * is given by /Length in the dict, which may itself be an indirect
     * reference (MuPDF: pdf_stream_length()). If a [resolver] was provided
     * we follow the reference; otherwise we throw with a clear hint.
     */
    private fun readDictionaryThenMaybeStream(): PdfObject {
        val asWritten = readDictionary()
        val checkpoint = reader.posLong()
        val next = lexer.nextToken()
        if (next !is Token.Keyword || next.value != "stream") {
            reader.seek(checkpoint)
            return asWritten
        }
        val dict = withDirectFilters(asWritten)
        consumeStreamEol()
        val streamStart = reader.posLong()

        // Determine the stream body length. The declared /Length is preferred, but
        // real-world PDFs frequently carry a wrong or missing /Length (or an indirect
        // /Length we can't resolve in this context), so we fall back to scanning for
        // the "endstream" keyword, mirroring MuPDF's pdf_load_raw_stream recovery.
        val declared = resolveStreamLengthOrNull(dict)
        var bodyEnd = -1L
        if (declared != null && declared in 0..(reader.sizeLong - streamStart)) {
            val candidate = streamStart + declared
            if (endstreamAppearsAt(candidate)) bodyEnd = candidate
        }
        if (bodyEnd < 0) {
            val es = endstreamAfter?.invoke(streamStart) ?: reader.indexOf(ENDSTREAM, streamStart)
            if (es < 0) throw PdfFormatException("Stream from $streamStart has no 'endstream'")
            // The EOL immediately before "endstream" is part of the keyword delimiter,
            // not the stream data (§7.3.8.1). Strip one trailing CR, LF, or CRLF.
            var e = es
            if (e > streamStart && reader.byteAt(e - 1) == '\n'.code) {
                e--
                if (e > streamStart && reader.byteAt(e - 1) == '\r'.code) e--
            } else if (e > streamStart && reader.byteAt(e - 1) == '\r'.code) {
                e--
            }
            bodyEnd = e
        }

        val stream = if (streamsOnDemand) {
            val origin = bodyOrigin ?: reader.fork().also { bodyOrigin = it }
            val length = bodyEnd - streamStart
            // A source can start a stream past 2 GiB (#906), but its body becomes one array when it
            // is decoded, so a body that no array holds fails then, as damage, and not at parse time:
            // the object around it and every other object still read.
            PdfStream(
                dict,
                body = {
                    if (length > MAX_BODY) throw PdfFormatException("Stream from $streamStart has $length bytes, more than an array holds")
                    origin.fork().apply { seek(streamStart) }.readBytes(length.toInt())
                },
                pieces = { BodySource(origin.fork(), streamStart, length) },
            )
        } else {
            reader.seek(streamStart)
            PdfStream(dict, reader.readBytes((bodyEnd - streamStart).toInt()))
        }
        reader.seek(bodyEnd)
        // Consume up to and including the "endstream" keyword, leniently.
        skipToAfterEndstream()
        // Optional trailing "endobj" is handled by readIndirectObject.
        return stream
    }

    /**
     * A fork of the reader that never reads, for the streams of [streamsOnDemand] to fork from: a
     * stream that kept the parsing reader would keep the page that reader last read.
     */
    private var bodyOrigin: ByteReader? = null

    /** True if (after optional whitespace) "endstream" starts at/just after [at]. */
    private fun endstreamAppearsAt(at: Long): Boolean {
        var p = at
        // Allow a small run of whitespace between the body and the keyword.
        var slack = 0
        while (p < reader.sizeLong && slack < 3 && Lexer.isWhitespace(reader.byteAt(p))) { p++; slack++ }
        return reader.matches(ENDSTREAM, p)
    }

    /** Advance the reader past the next "endstream" keyword (best effort). */
    private fun skipToAfterEndstream() {
        val es = endstreamAfter?.invoke(reader.posLong()) ?: reader.indexOf(ENDSTREAM, reader.posLong())
        if (es >= 0) reader.seek(es + ENDSTREAM.size)
    }

    /**
     * [dict] with the references of `/Filter` and `/DecodeParms` replaced by what they name. Table 5
     * (ISO 32000-1, 7.3.8.2) gives these entries no exception from 7.3.10, so each may be indirect,
     * and so may an item of either array and a number inside the parameters. A filter chain has no
     * resolver, so such a stream decoded to nothing and its page was blank (#1153).
     */
    private fun withDirectFilters(dict: PdfDictionary): PdfDictionary {
        // A stream inside another object is damage, and resolves nothing here, as its /Length does (#965).
        val refs = resolver?.takeIf { depth == 0 } ?: return dict
        val filter = dict["Filter"]
        val parms = dict["DecodeParms"]
        if (!hasReference(filter) && !hasReference(parms)) return dict
        fun direct(value: PdfObject?): PdfObject? {
            if (value !is PdfReference) return value
            val position = reader.posLong()
            val target = runCatching { refs.resolve(value) }.getOrNull()
            reader.seek(position)
            return target ?: PdfNull // 7.3.10: a missing object is null
        }
        fun directParms(value: PdfObject?): PdfObject? = when (val v = direct(value)) {
            // /JBIG2Globals names a stream (7.4.7, Table 12), which is always indirect.
            is PdfDictionary -> PdfDictionary(v.map.mapValues { (key, entry) -> if (key == "JBIG2Globals") entry else direct(entry) ?: PdfNull })
            else -> v
        }
        fun items(value: PdfObject?, read: (PdfObject?) -> PdfObject?): PdfObject? =
            if (value is PdfArray) PdfArray(value.map { read(it) ?: PdfNull }) else read(value)
        val out = LinkedHashMap(dict.map)
        items(direct(filter), ::direct)?.let { out["Filter"] = it }
        items(direct(parms), ::directParms)?.let { out["DecodeParms"] = it }
        return PdfDictionary(out)
    }

    private fun hasReference(value: PdfObject?): Boolean = when (value) {
        is PdfReference -> true
        is PdfArray -> value.any(::hasReference)
        is PdfDictionary -> value.map.any { (key, entry) -> key != "JBIG2Globals" && entry is PdfReference }
        else -> false
    }

    /** Resolve /Length to a Long, or null if missing/indirect-unresolvable/non-integer. */
    private fun resolveStreamLengthOrNull(dict: PdfDictionary): Long? {
        return when (val raw = dict["Length"]) {
            is PdfInt, is PdfReal -> raw.asLongOrNull()
            is PdfReference -> {
                // A stream is an indirect object (ISO 32000-1, 7.3.8.1), so one inside an array or a
                // dictionary is damage, and its /Length is found by the endstream scan. Resolving it
                // started a parser at depth 0 inside this one, so the nesting cap and the resolution
                // cap multiplied, and 150 KB of such streams needed a 16 MB stack (#965).
                if (depth > 0) return null
                val r = resolver ?: return null
                val resolvedPosBefore = reader.posLong()
                val resolved = runCatching { r.resolve(raw) }.getOrNull()
                // The resolver may have moved the reader; restore our position.
                reader.seek(resolvedPosBefore)
                resolved?.asLongOrNull()
            }
            else -> null
        }
    }

    private fun consumeStreamEol() {
        // ISO 32000-1 §7.3.8.1: "stream" should be followed by CRLF or LF. We are
        // lenient: eat an optional CR and/or LF, but never throw if a producer
        // botched it. The body starts at whatever position the reader reaches.
        // Spaces before the line end belong to the line, as MuPDF's pdf_parse_ind_obj reads them;
        // they and the line end went into the body, and Flate refused it (#1163). Spaces with no
        // line end after them are data.
        var spaces = 0L
        val at = reader.posLong()
        while (reader.byteAt(at + spaces) == ' '.code) spaces++
        if (spaces > 0) {
            val next = reader.byteAt(at + spaces)
            if (next == '\r'.code || next == '\n'.code) reader.seek(at + spaces)
        }
        if (reader.peek() == '\r'.code) reader.readByte()
        if (reader.peek() == '\n'.code) reader.readByte()
    }

    /**
     * Parse a full indirect object: "N G obj <object> endobj".
     * The reader must currently sit at the start of "N G obj".
     */
    public fun readIndirectObject(): IndirectObject {
        val numTok = lexer.nextToken() as? Token.Integer
            ?: throw PdfFormatException("Expected object number")
        val genTok = lexer.nextToken() as? Token.Integer
            ?: throw PdfFormatException("Expected generation number")
        val objTok = lexer.nextToken()
        if (objTok !is Token.Keyword || objTok.value != "obj") {
            throw PdfFormatException("Expected 'obj' keyword, got $objTok")
        }
        val payload = readObject()
        // Some producers omit 'endobj' or put trailing whitespace. We're lenient.
        val checkpoint = reader.posLong()
        val maybeEnd = runCatching { lexer.nextToken() }.getOrNull()
        if (maybeEnd !is Token.Keyword || maybeEnd.value != "endobj") {
            reader.seek(checkpoint)
        }
        return IndirectObject(numTok.value, genTok.value.toInt(), payload)
    }

    private companion object {
        val ENDSTREAM = "endstream".encodeToByteArray()

        /** The longest stream body that one array holds on every platform. */
        const val MAX_BODY = Int.MAX_VALUE - 8L

        /** The keywords that are values (ISO 32000-1, 7.3.2 and 7.3.9). */
        val VALUE_KEYWORDS = setOf("true", "false", "null")

        /** The keywords that end an object or begin a stream, and an R with no reference before it, as MuPDF refuses it. */
        val STRUCTURE_KEYWORDS = setOf("obj", "endobj", "stream", "endstream", "xref", "trailer", "startxref", "R")

        /** Real documents nest containers single digits deep; MuPDF-style cap. */
        const val MAX_NESTING = 256
    }
}

/** An object as it appears in the body: number, generation, and the value. */
public data class IndirectObject(val number: Long, val generation: Int, val value: PdfObject)

/** The [size] bytes of the file of [reader] from [start], for [PdfStream.rawSource]. */
private class BodySource(private val reader: ByteReader, private val start: Long, override val size: Long) : KiteByteSource {
    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        val n = minOf(length.toLong(), size - position).toInt()
        reader.seek(start + position)
        reader.readBytes(n).copyInto(into, offset)
        return n
    }
}
