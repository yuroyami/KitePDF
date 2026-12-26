package io.github.yuroyami.kitepdf.text

import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.render.OptionalContentVisibility
import io.github.yuroyami.kitepdf.PageContents
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.content.ContentStreamParser
import io.github.yuroyami.kitepdf.content.Operation
import io.github.yuroyami.kitepdf.core.font.PdfFont
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.missingAsNull
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import io.github.yuroyami.kitepdf.render.ExtGStateFont
import io.github.yuroyami.kitepdf.render.formDrawCost

/**
 * Linear text extraction (ISO 32000-1 §9.4).
 *
 * Walks content-stream operations for text-showing operators:
 *   - `Tj`  : show a string
 *   - `TJ`  : show an array of strings/spacing adjustments
 *   - `'`   : move to next line and show
 *   - `"`   : set spacing, move to next line, and show
 *
 * Show strings are decoded through the *current font* (set by `Tf`), so each
 * font's `/Encoding` and `/ToUnicode` CMap apply. This is what makes composite
 * Type 0 fonts (Identity-H, 2-byte codes) and embedded CJK extract correctly
 * rather than byte-for-byte. When no font is resolvable the bytes fall back to
 * `PdfString.asText()` (PDFDocEncoding / UTF-16BE BOM detection).
 *
 * Line breaks are inserted on `BT/ET`, `Td`, `TD`, `T*`, `Tm` heuristics
 * because PDF text positioning is geometric, not line-based. Those
 * size-scaled heuristics read the `Tf` size times the `Tm` scale, since a
 * producer may set `Tf` to 1 and carry the real size in the matrix. Where the
 * widths of the font tell where a show starts and ends, its place on the page
 * decides instead: a show on the baseline of the one before stays on its line,
 * after a space when a gap lies between them, and one off that baseline starts
 * a line, whichever way the text is turned (#1121).
 *
 * A form XObject that the page draws with `Do` adds its text in place, read with the form's
 * own fonts (ISO 32000-1, 8.10, #459). A marked-content sequence with `/ActualText` adds that
 * text in place of the text it encloses (14.9.4, #468).
 *
 * A label that the page draws twice in one place reads once (#644). A fake bold fills a label
 * and then strokes it, or fills it again a fraction of a point aside, and a halo strokes it in
 * white under its fill, each pass a text-showing operator of its own (9.4.3). So the walk also
 * moves a pen as the renderer does, through the text matrix, the advance of each glyph and the
 * CTM (9.4.2 and 9.4.4), and skips a show when an earlier show that stayed drew the same text
 * there: at the same size within a tenth, in the same direction, and with both ends less than a
 * tenth of an em away. [RedrawnText] makes the same test glyph by glyph for the structured text.
 * This walk compares whole shows, so a second pass that splits its text into other shows than
 * the first reads twice here. Shows that follow each other along a line never match each other,
 * and a space never matches, so double letters in tight type and the gap after a leader stay.
 *
 * This is the cheap linear path: the order is the order of the content stream. [PdfPage.structuredText] gives positions and reading order.
 */
public object TextExtractor {

    public fun extract(page: PdfPage): String {
        // The renderer's colour spaces, so inline images end at the same byte (#266).
        val colorSpaces = ContentStreamParser.colorSpaces(page.resources, page.internalDocument)
        val ops = page.operations(colorSpaces)
        val sb = StringBuilder()
        Walk(page.internalDocument, page.resources, sb).apply { run(ops, page.resources, depth = 0, Pen(Placement())); finishLine() }
        return tidy(sb)
    }

    /**
     * Font-blind overload for callers that have operations but no resources: it draws no forms.
     * Without the widths of a font it cannot tell where a show ends, so it skips no second pass.
     */
    public fun extract(ops: List<Operation>): String {
        val sb = StringBuilder()
        Walk(null, null, sb).apply { run(ops, null, depth = 0, Pen(Placement())); finishLine() }
        return tidy(sb)
    }

    private fun tidy(sb: StringBuilder): String = sb.toString()
        .replace(SPACES_RUN, " ")
        .replace(BLANK_LINES_RUN, "\n\n")
        .trim()

    /** One extraction: the text so far, and the state that spans form XObjects. */
    private class Walk(
        private val document: PdfDocument?,
        /** A form without resources of its own reads the page's (ISO 32000-1, 7.8.3). */
        private val pageResources: PdfDictionary?,
        private val sb: StringBuilder,
    ) {
        /** Operations left to read, forms included, so repeated forms cannot multiply without end. */
        private var budget = MAX_OPS

        /** Forms being read, so a form that draws itself stops. */
        private val openForms = HashSet<Long>()

        /** Open `/ActualText` sequences: their own text replaces what they enclose. */
        private var replacing = 0

        /**
         * Open marked-content sequences of an optional content group that the default configuration
         * turns off. Their text is not drawn, so it is not read either (ISO 32000-1, 8.11.2; #822).
         */
        private var hidden = 0

        /**
         * Line breaks not written yet. A break waits for the next text, so a skipped show leaves
         * no blank line: the breaks on each side of it make one run, as long as the longer side.
         */
        private var breaks = 0
        private var heldBreaks = 0
        private var skippedSinceText = false

        /** Whether a `T*`, `'` or `"` asked for a break, which stays wherever the next show stands. */
        private var nextLineAsked = false

        /** Where the text written last stands, or null when the walk cannot tell. */
        private var lastPlaced: Shown? = null

        /**
         * The line being written: where it starts in the text, and the [Chain]s of its shows. A
         * producer that writes right-to-left text in logical order places each glyph left of the
         * one before; one that writes it in visual order, as most do, places the glyphs left to
         * right, and such text is turned into logical order when its line ends (#913). Many place
         * the words from right to left and the letters inside each one from left to right, so each
         * chain has an order of its own and the chains keep theirs.
         */
        private var lineStart = 0
        private val chains = ArrayList<Chain>()

        /**
         * Where the `/ActualText` replacements of this line stand in the text. Each one reads in
         * logical order, but they follow the glyphs they stand for, so a producer that marks each
         * letter or word on its own leaves them in visual order among each other (#1394).
         */
        private val replacements = ArrayList<IntRange>()

        /** Ends the line being written: what of it is right-to-left in visual order turns into logical order. */
        fun finishLine() {
            val start = lineStart.coerceAtMost(sb.length)
            if (!LogicalOrder.hasRtl(sb.subSequence(start, sb.length))) {
                // It reads as it stands.
            } else if (chains.size > 1) {
                val line = StringBuilder(sb.length - start)
                var at = start
                for (chain in chains) {
                    if (!chain.readsVisual || chain.start < at || !LogicalOrder.hasRtl(sb.subSequence(chain.start, chain.end))) continue
                    replacementsToVisual(chain.start, chain.end)
                    val text = sb.substring(chain.start, chain.end)
                    line.append(sb.substring(at, chain.start))
                    at = chain.end
                    val body = text.trim()
                    val lead = text.indexOf(body)
                    // The space on the left of a word stands after it.
                    line.append(text.substring(lead + body.length)).append(LogicalOrder.fromVisual(body)).append(text.substring(0, lead))
                }
                line.append(sb.substring(at))
                sb.setLength(start)
                sb.append(line)
            } else if (if (replacements.isEmpty()) chains.none { it.backward } else chains.any { it.readsVisual }) {
                replacementsToVisual(start, sb.length)
                val line = sb.substring(start)
                // Spaces at either end stay where they are.
                val body = line.trim()
                val lead = line.indexOf(body)
                val reordered = line.substring(0, lead) + LogicalOrder.fromVisual(body) + line.substring(lead + body.length)
                sb.setLength(start)
                sb.append(reordered)
            }
            lineStart = sb.length
            chains.clear()
            replacements.clear()
        }

        /**
         * Puts the replacements between [from] and [to] in visual order at the level of that text: they
         * join visual characters, so they stand as these do before the text turns.
         */
        private fun replacementsToVisual(from: Int, to: Int) {
            if (replacements.isEmpty()) return
            val level = LogicalOrder.levelOf(sb.subSequence(from, to))
            for (r in replacements) {
                if (r.first < from || r.last >= to) continue
                sb.setRange(r.first, r.last + 1, LogicalOrder.toVisual(sb.substring(r), level))
            }
        }

        /**
         * Adds the show at [at], whose text is the last [length] characters, to the chain before it or to
         * a new one. The characters of a replacement ([replaced]) are in logical order themselves.
         */
        private fun track(at: Shown, length: Int, replaced: Boolean = false) {
            val from = at.x0 * at.ux + at.y0 * at.uy
            val to = at.x1 * at.ux + at.y1 * at.uy
            val low = min(from, to)
            val high = max(from, to)
            val slack = at.size * RedrawnText.MAX_DIST
            val rtl = LogicalOrder.hasRtl(sb.subSequence(sb.length - length, sb.length))
            var chain = chains.lastOrNull()
            // A show that lies left of all the others starts a chain. A mark lies over its letter and does not.
            if (chain == null || chain.backward || to < from || (high <= chain.low + slack && low < chain.low - slack)) {
                chain = Chain(sb.length - length, low, high, backward = to < from).also { chains += it }
            } else {
                if (low >= chain.high - slack) chain.visual = true
                if (rtl && chain.lastRtl) { if (from < chain.lastStart) chain.rtlMoves-- else chain.rtlMoves++ }
                chain.low = min(chain.low, low)
                chain.high = max(chain.high, high)
            }
            if (replaced) chain.replaced = true else if (at.glyphs > 1 && !chain.backward) chain.visual = true
            chain.lastStart = from
            chain.lastRtl = rtl
            chain.end = sb.length
        }

        /** The shows that stayed, by their text, the latest first. */
        private val shown = HashMap<String, Shown>()

        /**
         * Counts the moves that set the pen. The shows of one count follow each other along a line,
         * so they never match each other, as the glyphs of one run never do in [RedrawnText].
         */
        private var chain = 0

        /** Whether the last show was skipped, and its [chain], so that a space after it goes with it. */
        private var lastSkipped = false
        private var lastChain = -1

        /** The text of one `TJ`, built before the walk knows whether it stays. */
        private val arrayText = StringBuilder()

        /** The outermost `/ActualText` sequence while it is open, and the shows it stands for. */
        private var replacement: Replacement? = null

        fun run(ops: List<Operation>, resources: PdfDictionary?, depth: Int, pen: Pen) {
            val fonts = Fonts(resources)
            val stateFonts by lazy(LazyThreadSafetyMode.NONE) { document?.let { ExtGStateFont.allOf(resources, it) } ?: emptyMap() }
            // Each entry says whether that marked-content sequence opened an ActualText replacement.
            val marked = ArrayList<Boolean>()
            // Each entry says whether that marked-content sequence hides its content.
            val hiding = ArrayList<Boolean>()
            var inText = false
            // The font and its size are graphics state, which q and Q save and restore and a form
            // starts from (ISO 32000-1, 8.4.2, 9.3.1 and 8.10.1), so they live in the pen (#825).

            // Text-line baseline Y in text space (origin of the current line, per the
            // text-line matrix Tlm). A pure-horizontal Td/Tm keeps the same Y, so no
            // newline is emitted; only a genuine vertical move opens a new line.
            var lineY = Double.NaN
            var haveLine = false
            // Tm Y-basis length. Producers that write `/F1 1 Tf` carry the real font
            // size here, so the size-scaled heuristics below need it (#22).
            var tmScaleY = 1.0

            for (op in ops) {
                if (--budget < 0) break
                when (op.operator) {
                    // The pen follows the graphics state, which the line breaks do not read.
                    "q" -> { pen.save(); chain++ }
                    "Q" -> { pen.restore(); chain++ }
                    "cm" -> { pen.transform(matrix(op.operands)); chain++ }
                    "Do" -> {
                        val name = (op.operands.firstOrNull() as? PdfName)?.value
                        chain++
                        if (name != null && depth < MAX_FORM_DEPTH && hidden == 0) form(name, resources, depth, pen)
                        chain++
                    }
                    "BDC" -> {
                        val actual = actualText(op.operands.getOrNull(1), resources)
                        if (actual != null && replacing == 0) replace(actual)
                        marked.add(actual != null)
                        if (actual != null) replacing++
                        val off = (op.operands.firstOrNull() as? PdfName)?.value == "OC" && isHidden(op.operands.getOrNull(1), resources)
                        hiding.add(off)
                        if (off) hidden++
                    }
                    "BMC" -> { marked.add(false); hiding.add(false) }
                    "EMC" -> {
                        if (hiding.isNotEmpty() && hiding.removeAt(hiding.lastIndex)) hidden--
                        if (marked.isNotEmpty() && marked.removeAt(marked.lastIndex) && --replacing == 0) replaced()
                    }
                    "BT" -> {
                        inText = true
                        lineY = 0.0
                        haveLine = false
                        tmScaleY = 1.0 // Tm resets to identity at BT.
                        pen.beginText()
                        chain++
                    }
                    "ET" -> {
                        if (inText) lineBreak()
                        inText = false
                        haveLine = false
                    }
                    "Tf" -> {
                        val named = (op.operands.firstOrNull() as? PdfName)?.let { fonts[it.value] }
                        pen.placement.font = named
                        val size = op.operands.getOrNull(1)
                        if (size is PdfReal || size is PdfInt) pen.placement.size = number(size)
                    }
                    // A graphics state sets a font as Tf does (ISO 32000-1, 8.4.5, Table 58, #1070).
                    "gs" -> (op.operands.firstOrNull() as? PdfName)?.let { stateFonts[it.value] }?.let { entry ->
                        pen.placement.font = fonts.load(entry.font)
                        pen.placement.size = entry.size
                    }
                    "Tc" -> pen.placement.charSpacing = number(op.operands.firstOrNull())
                    "Tw" -> pen.placement.wordSpacing = number(op.operands.firstOrNull())
                    "Tz" -> pen.placement.scale = number(op.operands.firstOrNull()) / 100.0
                    "TL" -> pen.placement.leading = number(op.operands.firstOrNull())
                    "Ts" -> pen.placement.rise = number(op.operands.firstOrNull())
                    "Td", "TD" -> {
                        // tx ty relative to the current line origin, in PRE-Tm units,
                        // so scale it to keep lineY in the same space as Tm's f. Only
                        // a vertical shift beyond the threshold counts as a new line.
                        val ty = number(op.operands.getOrNull(1))
                        val newY = (if (haveLine) lineY else 0.0) + ty * tmScaleY
                        maybeBreakLine(inText, newY, lineY, haveLine, pen.placement.size * tmScaleY)
                        lineY = newY
                        haveLine = true
                        pen.move(number(op.operands.firstOrNull()), ty, setLeading = op.operator == "TD")
                        chain++
                    }
                    "Tm" -> {
                        // a b c d e f: f is the new line-origin Y in text space, and
                        // c/d give the Y-basis length (the scale the size rides on).
                        val c = number(op.operands.getOrNull(2))
                        val d = number(op.operands.getOrNull(3))
                        val scale = sqrt(c * c + d * d)
                        tmScaleY = if (scale.isFinite() && scale > 0.0) scale else 1.0
                        val newY = number(op.operands.getOrNull(5))
                        maybeBreakLine(inText, newY, lineY, haveLine, pen.placement.size * tmScaleY)
                        lineY = newY
                        haveLine = true
                        pen.setMatrix(matrix(op.operands))
                        chain++
                    }
                    "T*" -> {
                        // Always advances to the next line (by leading).
                        if (inText) lineBreak()
                        nextLineAsked = true
                        haveLine = true
                        pen.nextLine()
                        chain++
                    }
                    "Tj" -> {
                        val s = op.operands.firstOrNull() as? PdfString ?: continue
                        val at = pen.show(s, chain)
                        if (hidden > 0) continue
                        if (replacing == 0) show(decode(s, pen.placement.font), at) else enclosed(at)
                    }
                    "'" -> {
                        lineBreak()
                        nextLineAsked = true
                        pen.nextLine()
                        chain++
                        val s = op.operands.firstOrNull() as? PdfString ?: continue
                        val at = pen.show(s, chain)
                        if (hidden > 0) continue
                        if (replacing == 0) show(decode(s, pen.placement.font), at) else enclosed(at)
                    }
                    "\"" -> {
                        lineBreak()
                        nextLineAsked = true
                        pen.placement.wordSpacing = number(op.operands.getOrNull(0))
                        pen.placement.charSpacing = number(op.operands.getOrNull(1))
                        pen.nextLine()
                        chain++
                        // operands: aw ac string. The string is last.
                        val s = op.operands.lastOrNull() as? PdfString ?: continue
                        val at = pen.show(s, chain)
                        if (hidden > 0) continue
                        if (replacing == 0) show(decode(s, pen.placement.font), at) else enclosed(at)
                    }
                    "TJ" -> {
                        val arr = op.operands.firstOrNull() as? PdfArray ?: continue
                        val at = pen.show(arr, chain)
                        if (hidden > 0) continue
                        if (replacing > 0) {
                            enclosed(at)
                            continue
                        }
                        // TJ numbers are in thousandths of a text-space em, applied to
                        // the pen before the font-size scale. A negative adjustment
                        // moves the pen forward (a gap). Scale the word-break threshold
                        // with the effective font size so a large font needs a
                        // proportionally larger gap to read as a space.
                        val emThreshold = wordGapThreshold(pen.placement.size * tmScaleY)
                        arrayText.setLength(0)
                        for (item in arr) {
                            when (item) {
                                is PdfString -> arrayText.append(decode(item, pen.placement.font))
                                is PdfReal -> {
                                    if (item.value <= emThreshold) arrayText.append(' ')
                                }
                                is PdfInt -> {
                                    if (item.value.toDouble() <= emThreshold) arrayText.append(' ')
                                }
                                else -> { /* ignore */ }
                            }
                        }
                        show(arrayText.toString(), at)
                    }
                }
            }
            // A sequence this stream left open ends with it.
            for (opened in marked) if (opened && --replacing == 0) replaced()
        }

        /**
         * Writes [text], the text of one show, unless a show that stayed drew the same text in
         * its place. [at] is where [Pen.show] placed it, or null when the walk cannot tell.
         */
        private fun show(text: String, at: Shown?) {
            val blank = RedrawnText.blank(text)
            // A space paints nothing and never matches, but it goes with a skipped show before it on its line.
            val again = if (blank) lastSkipped && lastChain == chain else at != null && drawnBefore(text, at)
            lastSkipped = again
            lastChain = chain
            if (again) {
                skip()
                return
            }
            if (at != null && !blank) remember(text, at)
            if (text.isEmpty()) return
            place(at)
            write(text)
            lastPlaced = at
            if (at != null && !blank) track(at, text.length)
        }

        /**
         * Settles how the show at [at] joins the text before it. On the same baseline, the breaks that
         * the operators suggested go, and a gap wider than [StructuredTextTuning.SPACE_GAP] reads as a
         * space. Off it, a line starts. A show over the one before keeps the breaks it has.
         */
        private fun place(at: Shown?) {
            val before = lastPlaced
            if (at == null || before == null || at.chain == before.chain || nextLineAsked) return
            if (at.vx * before.vx + at.vy * before.vy < RedrawnText.SAME_DIRECTION) return
            val off = abs((at.lineX - before.lineX) * at.vy - (at.lineY - before.lineY) * at.vx)
            // A script is smaller than its text and lies farther off its baseline than two lines of one size may.
            val larger = max(at.size, before.size)
            val script = min(at.size, before.size) <= larger * StructuredTextTuning.SCRIPT_SIZE
            if (off > larger * if (script) SCRIPT_TOLERANCE else BASELINE_TOLERANCE) {
                if (breaks == 0 && heldBreaks == 0) lineBreak()
                return
            }
            fun along(x: Double, y: Double) = x * at.vx + y * at.vy
            val a0 = along(at.x0, at.y0)
            val a1 = along(at.x1, at.y1)
            val b0 = along(before.x0, before.y0)
            val b1 = along(before.x1, before.y1)
            // Right-to-left text in logical order goes backwards along the line.
            val gap = max(min(a0, a1) - max(b0, b1), min(b0, b1) - max(a0, a1))
            // A show that lies over most of the one before, or over most of itself, is no next word.
            val narrower = min(abs(a1 - a0), abs(b1 - b0))
            if (gap < 0 && -gap > min(narrower, at.size) / 2) return
            breaks = 0
            heldBreaks = 0
            val space = max(StructuredTextTuning.SPACE_GAP_MIN_PT, before.size * StructuredTextTuning.SPACE_GAP)
            if (gap > space && sb.isNotEmpty() && !sb.last().isWhitespace()) sb.append(' ')
        }

        /** The `/ActualText` [text] of a sequence that opens. Its first show places it. */
        private fun replace(text: String) {
            if (RedrawnText.blank(text)) {
                write(text)
                replacement = null
            } else {
                replacement = Replacement(text)
            }
        }

        /** Writes the text of [r], whose first show is at [at], and keeps what its end needs to take it back. */
        private fun writeReplacement(r: Replacement, at: Shown?) {
            r.mark = sb.length
            r.breaks = breaks
            r.heldBreaks = heldBreaks
            r.written = true
            place(at)
            write(r.text)
            r.end = sb.length
            replacements.add(r.end - r.text.length until r.end)
        }

        /** A show inside the open replacement, which stands for it. */
        private fun enclosed(at: Shown?) {
            val r = replacement ?: return
            if (!r.written) writeReplacement(r, at)
            if (at == null) r.lost = true
            if (r.first == null) r.first = at
            r.last = at
        }

        /**
         * The outermost replacement ends. Its text reads as one show from the start of its first
         * show to the end of its last, so two passes that carry the same `/ActualText` read once.
         * Nothing is written while a replacement is open, so a second pass takes its text back.
         */
        private fun replaced() {
            val r = replacement ?: return
            replacement = null
            if (!r.written) writeReplacement(r, null)
            val first = r.first
            val last = r.last
            val at = if (r.lost || first == null || last == null) null
            else Shown(first.x0, first.y0, last.x1, last.y1, first.size, first.ux, first.uy, first.chain, first.lineX, first.lineY, first.vx, first.vy, first.glyphs)
            val again = at != null && sb.length == r.end && drawnBefore(r.text, at)
            lastSkipped = again
            lastChain = chain
            if (again) {
                // As if the text had never been written and the replacement were a skipped show.
                sb.setLength(r.mark)
                replacements.removeLastOrNull()
                heldBreaks = max(r.heldBreaks, r.breaks)
                skippedSinceText = true
            } else {
                lastPlaced = at
                if (at != null) {
                    remember(r.text, at)
                    if (sb.length == r.end) track(at, r.text.length, replaced = true)
                }
            }
        }

        private fun remember(text: String, at: Shown) {
            at.next = shown[text]
            shown[text] = at
        }

        /**
         * Whether a show that stayed drew [text] in the place of [at], by the test of
         * [RedrawnText]: the same size within a tenth, the same direction, and a start and an
         * end less than a tenth of an em away on each axis. The end keeps a pass in a font of
         * other widths, which drifts away along the label, as [RedrawnText] keeps such a run.
         */
        private fun drawnBefore(text: String, at: Shown): Boolean {
            val reach = RedrawnText.MAX_DIST * at.size
            var e = shown[text]
            var candidates = MAX_CANDIDATES
            while (e != null && --candidates >= 0) {
                if (e.chain != at.chain &&
                    abs(e.x0 - at.x0) < reach && abs(e.y0 - at.y0) < reach &&
                    abs(e.x1 - at.x1) < reach && abs(e.y1 - at.y1) < reach &&
                    abs(e.size - at.size) <= RedrawnText.MAX_DIST * max(e.size, at.size) &&
                    e.ux * at.ux + e.uy * at.uy >= RedrawnText.SAME_DIRECTION
                ) {
                    return true
                }
                e = e.next
            }
            return false
        }

        /**
         * Emit a line break only when the baseline moved vertically beyond a
         * threshold. TJ kerning re-positions text horizontally on the same line,
         * so a same-baseline Td/Tm must not spray a newline.
         */
        private fun maybeBreakLine(
            inText: Boolean,
            newY: Double,
            oldY: Double,
            haveLine: Boolean,
            effectiveFontSize: Double,
        ) {
            if (!inText || !haveLine) return
            // Threshold scales with font size (fall back to a small absolute value
            // when the size is unknown). A move smaller than this is intra-line
            // kerning/subscript jitter, not a new line.
            val tol = if (effectiveFontSize > 0.0) effectiveFontSize * BASELINE_TOLERANCE else 1.0
            if (abs(newY - oldY) > tol) lineBreak()
        }

        private fun lineBreak() {
            breaks++
        }

        /** Writes [text] after the line breaks that wait for it. */
        private fun write(text: String) {
            if (text.isEmpty()) return
            val count = if (skippedSinceText) max(heldBreaks, breaks) else breaks
            if (count > 0) finishLine()
            repeat(count) { sb.append('\n') }
            if (count > 0) lineStart = sb.length
            breaks = 0
            heldBreaks = 0
            skippedSinceText = false
            nextLineAsked = false
            sb.append(text)
        }

        /** A skipped show: the breaks before it and the breaks after it make one run. */
        private fun skip() {
            heldBreaks = max(heldBreaks, breaks)
            breaks = 0
            skippedSinceText = true
        }

        /** Reads the form XObject [name] of [resources] in place, with its own resources. */
        private fun form(name: String, resources: PdfDictionary?, depth: Int, pen: Pen) {
            val doc = document ?: return
            val entry = resources?.getDict("XObject", doc)?.get(name) ?: return
            val stream = runCatching { entry.resolve(doc) }.getOrNull() as? PdfStream ?: return
            if (stream.dict.getName("Subtype") != "Form") return
            // A form whose own /OC is off is not drawn (ISO 32000-1, 8.11.3.3).
            val oc = doc.layers
            if (oc != null) stream.dict["OC"]?.let { if (!OptionalContentVisibility.isVisible(it, oc, doc)) return }
            val number = (entry as? PdfReference)?.objectNumber
            if (budget <= 0 || (number != null && !openForms.add(number))) return
            budget -= formDrawCost(depth + 1)
            try {
                val own = stream.dict.getDict("Resources", doc)
                val formResources = own ?: pageResources
                val colorSpaces = ContentStreamParser.colorSpaces(formResources, doc)
                val parse = {
                    val content = PageContents.decodeNested(stream, "form XObject")
                    // A form of blanks or comments has work in its bytes and none in its operations.
                    budget -= content.size / BYTES_PER_OP
                    ContentStreamParser.parse(content, colorSpaces)
                }
                // A form with resources of its own parses the same way wherever it is drawn (#118).
                val ops = if (own != null && number != null) doc.operations(number, parse) else parse()
                // The form matrix maps form space to the user space of the `Do` (ISO 32000-1, 8.10.1).
                val formMatrix = missingAsNull { stream.dict.getArray("Matrix", doc)?.map { it.resolve(doc) } }?.let { matrix(it) } ?: KiteMatrix.IDENTITY
                run(ops, formResources, depth + 1, Pen(pen.placementFor(formMatrix)))
            } finally {
                if (number != null) openForms.remove(number)
            }
        }

        /** Whether the `/OC` operand of a `BDC`, a group or membership dictionary given inline or named in `/Properties`, is off. */
        private fun isHidden(operand: Any?, resources: PdfDictionary?): Boolean {
            val doc = document ?: return false
            val oc = doc.layers ?: return false
            val target = when (operand) {
                // A form without the name in its own resources reads the page's, as the renderer does (#56).
                is PdfName -> resources?.getDict("Properties", doc)?.get(operand.value)
                    ?: pageResources?.getDict("Properties", doc)?.get(operand.value)
                is PdfObject -> operand
                else -> null
            } ?: return false
            return !OptionalContentVisibility.isVisible(target, oc, doc)
        }

        /** The `/ActualText` of a `BDC` property list, given inline or named in `/Properties`, or null. */
        private fun actualText(operand: Any?, resources: PdfDictionary?): String? {
            val doc = document
            val props = when (operand) {
                is PdfDictionary -> operand
                is PdfName -> doc?.let { resources?.getDict("Properties", it)?.getDict(operand.value, it) }
                else -> null
            } ?: return null
            val value = props["ActualText"]?.let { v -> if (doc != null) runCatching { v.resolve(doc) }.getOrNull() else v }
            return (value as? PdfString)?.asText()
        }

        /**
         * The `/Font` entries of [resources], each read when a `Tf` first names it, through the cache the
         * renderer uses. A dictionary that all pages share can name every font of the file (#1055).
         */
        private inner class Fonts(resources: PdfDictionary?) {
            private val entries = document?.let { resources?.getDict("Font", it) }
            private val loaded = HashMap<String, PdfFont>()

            operator fun get(name: String): PdfFont? {
                val ref = entries?.get(name) ?: return null
                loaded[name]?.let { return it }
                return load(ref)?.also { loaded[name] = it }
            }

            fun load(ref: PdfObject): PdfFont? {
                val doc = document ?: return null
                return (ref as? PdfReference)?.let { reference -> doc.font(reference.objectNumber) { PdfFont.from(ref, doc) } } ?: PdfFont.from(ref, doc)
            }
        }
    }

    /**
     * The part of the graphics state that places text: the CTM and the text state parameters,
     * which `q` and `Q` save and restore (ISO 32000-1, 8.4.1 and 9.3.1). [scale] is `Tz` over 100.
     * The font here is also the one that decodes the text, so text after a `Q` or inside a form
     * reads through the font the renderer draws it with (#825).
     */
    private class Placement(
        var ctm: KiteMatrix = KiteMatrix.IDENTITY,
        var font: PdfFont? = null,
        var size: Double = 0.0,
        var charSpacing: Double = 0.0,
        var wordSpacing: Double = 0.0,
        var scale: Double = 1.0,
        var leading: Double = 0.0,
        var rise: Double = 0.0,
    ) {
        fun copy() = Placement(ctm, font, size, charSpacing, wordSpacing, scale, leading, rise)
    }

    /**
     * Where the shows of one content stream draw, moved as the renderer moves it: the
     * [placement], and the text matrix and line matrix of the open text object (ISO 32000-1,
     * 9.4.2). The pen is lost after a show whose advance the walk cannot tell, in a Type 3
     * font, whose widths are in glyph space (9.6.5), or with no font, until a move sets it again.
     */
    private class Pen(var placement: Placement) {
        private var tm = KiteMatrix.IDENTITY
        private var tlm = KiteMatrix.IDENTITY
        private var known = true

        /** What a `q` saved. The renderer keeps the text matrices in its graphics state, so a `Q` restores them too. */
        private class Saved(val placement: Placement, val tm: KiteMatrix, val tlm: KiteMatrix, val known: Boolean)

        private val saved = ArrayList<Saved>()

        /** The saves past [MAX_SAVES], which the renderer does not keep, so their `Q`s restore nothing (#49). */
        private var overflow = 0

        fun save() {
            if (saved.size >= MAX_SAVES) {
                overflow++
                return
            }
            saved.add(Saved(placement.copy(), tm, tlm, known))
        }

        /** A `Q` with nothing saved in its own content stream changes nothing, as in the renderer (#48). */
        fun restore() {
            if (overflow > 0) {
                overflow--
                return
            }
            val last = saved.removeLastOrNull() ?: return
            placement = last.placement
            tm = last.tm
            tlm = last.tlm
            known = last.known
        }

        fun transform(m: KiteMatrix) {
            placement.ctm = placement.ctm.concat(m)
        }

        fun beginText() {
            tm = KiteMatrix.IDENTITY
            tlm = KiteMatrix.IDENTITY
            known = true
        }

        fun setMatrix(m: KiteMatrix) {
            tm = m
            tlm = m
            known = true
        }

        /** `Td` and `TD`: the offset is in text space, under the line matrix (ISO 32000-1, 9.4.2). */
        fun move(tx: Double, ty: Double, setLeading: Boolean = false) {
            if (setLeading) placement.leading = -ty
            tlm = tlm.concat(KiteMatrix.translation(tx, ty))
            tm = tlm
            known = true
        }

        fun nextLine() = move(0.0, -placement.leading)

        /** The placement that a form XObject drawn here starts with: this one, with the form matrix on the CTM. */
        fun placementFor(formMatrix: KiteMatrix): Placement = placement.copy().also { it.ctm = placement.ctm.concat(formMatrix) }

        /**
         * Moves the pen over [operand], a string or a `TJ` array, by the displacement of each
         * glyph and each adjustment (ISO 32000-1, 9.4.3 and 9.4.4), and gives where the show
         * starts and ends on the page, its size and its direction, or null when the walk cannot
         * tell. A glyph moves the pen by `(w0 x Tfs + Tc + Tw) x Th` along the line, a `TJ`
         * number by `-n / 1000 x Tfs x Th`, and in a font that writes top to bottom the pen
         * moves down the column by `w1y x Tfs + Tc + Tw`, without `Th` (9.7.4.3).
         */
        fun show(operand: Any, chain: Int): Shown? {
            val p = placement
            val font = p.font
            if (!known || font == null || font.subtype == "Type3") {
                known = false
                return null
            }
            val vertical = font.isVertical
            glyphs = 0
            // Along the line before Th, or down the column, in text space.
            var pen = 0.0
            when (operand) {
                is PdfString -> pen += advance(operand.bytes, font, vertical)
                is PdfArray -> for (item in operand) {
                    when (item) {
                        is PdfString -> pen += advance(item.bytes, font, vertical)
                        is PdfReal, is PdfInt -> pen -= number(item) / 1000.0 * p.size
                        else -> { /* ignore */ }
                    }
                }
            }
            if (!pen.isFinite()) {
                known = false
                return null
            }
            // Text space to the page, with Th and Ts in front of Tm, as the renderer draws a run.
            val m = p.ctm.concat(tm.concat(KiteMatrix(p.scale, 0.0, 0.0, 1.0, 0.0, p.rise)))
            tm = tm.concat(if (vertical) KiteMatrix.translation(0.0, pen) else KiteMatrix.translation(pen * p.scale, 0.0))
            // RedrawnText's size of a glyph: the expansion of its text rendering matrix.
            val size = abs(p.size) * sqrt(abs(m.a * m.d - m.b * m.c))
            val length = sqrt(m.a * m.a + m.b * m.b)
            if (!size.isFinite() || size <= 0.0 || !length.isFinite() || length <= 0.0) return null
            val endX = if (vertical) 0.0 else pen
            val endY = if (vertical) pen else 0.0
            val ux = m.a / length
            val uy = m.b / length
            // A column runs against the text space y axis.
            val down = sqrt(m.c * m.c + m.d * m.d)
            val column = vertical && down > 0.0
            return Shown(
                m.e, m.f, m.transformX(endX, endY), m.transformY(endX, endY), size, ux, uy, chain,
                m.e - m.c * p.rise, m.f - m.d * p.rise, if (column) -m.c / down else ux, if (column) -m.d / down else uy, glyphs,
            )
        }

        /** The glyphs of the show that [show] measures. */
        private var glyphs = 0

        /** How far [bytes] move the pen, or NaN for a column whose glyphs have no vertical metrics. */
        private fun advance(bytes: ByteArray, font: PdfFont, vertical: Boolean): Double {
            val p = placement
            var pen = 0.0
            if (!vertical) {
                font.forEachGlyphAdvance(bytes) { width, isWordSpace ->
                    glyphs++
                    pen += width * p.size / 1000.0 + p.charSpacing + (if (isWordSpace) p.wordSpacing else 0.0)
                }
                return pen
            }
            val metrics = font.verticalMetrics(bytes) ?: return Double.NaN
            var i = 0
            font.forEachGlyphAdvance(bytes) { _, isWordSpace ->
                val v = metrics.getOrNull(i++)
                pen += if (v == null) Double.NaN else v.displacement * p.size / 1000.0 + p.charSpacing + (if (isWordSpace) p.wordSpacing else 0.0)
            }
            return if (i == metrics.size) pen else Double.NaN
        }
    }

    /**
     * An open `/ActualText` (ISO 32000-1, 14.9.4): its [text], the length of the output and the
     * waiting line breaks before it, the length after it, and the first and last show inside it.
     * [lost] says that the walk could not place one of them.
     */
    private class Replacement(val text: String) {
        var written = false
        var mark = 0
        var breaks = 0
        var heldBreaks = 0
        var end = 0
        var first: Shown? = null
        var last: Shown? = null
        var lost = false
    }

    /**
     * Where one show drew its text: from [x0], [y0] to [x1], [y1] on the page, at [size], along
     * the baseline direction [ux], [uy], with the pen moves counted at [chain]. Its line goes
     * through [lineX], [lineY], which leaves a rise out, in the direction [vx], [vy]. It drew
     * [glyphs] glyphs. Once it stays, [next] is the show before it with the same text.
     */
    private class Shown(
        val x0: Double,
        val y0: Double,
        val x1: Double,
        val y1: Double,
        val size: Double,
        val ux: Double,
        val uy: Double,
        val chain: Int,
        val lineX: Double,
        val lineY: Double,
        val vx: Double,
        val vy: Double,
        val glyphs: Int,
    ) {
        var next: Shown? = null
    }

    /**
     * Shows of one line that follow each other to the right: their text is from [start] until [end] of
     * the output, and they lie from [low] to [high] along the line. [visual] says that glyphs stand in
     * it from left to right, and [backward] that its one show runs to the left.
     */
    private class Chain(val start: Int, var low: Double, var high: Double, val backward: Boolean) {
        var end = start
        var visual = false

        /** Whether a replacement text is in it, so its characters alone do not tell the order. */
        var replaced = false

        /**
         * The moves between two shows that both hold right-to-left letters, right minus left. In a chain of
         * both directions with a replacement, these moves alone tell visual order from logical order (#1394).
         */
        var rtlMoves = 0
        var lastStart = 0.0
        var lastRtl = false

        val readsVisual: Boolean get() = if (replaced && rtlMoves != 0) rtlMoves > 0 else visual
    }

    private fun number(v: Any?): Double = when (v) {
        is PdfReal -> v.value
        is PdfInt -> v.value.toDouble()
        else -> 0.0
    }

    /** The matrix `a b c d e f` of six operands, with 0 for each one missing. */
    private fun matrix(values: List<Any?>): KiteMatrix = KiteMatrix(
        number(values.getOrNull(0)), number(values.getOrNull(1)), number(values.getOrNull(2)),
        number(values.getOrNull(3)), number(values.getOrNull(4)), number(values.getOrNull(5)),
    )

    /**
     * TJ inter-glyph gap threshold, in raw TJ units (thousandths of a text-space
     * em). A negative adjustment ≤ this magnitude implies a word space. Fixed in
     * TJ units (0.20 em ⇒ -200) because the array values are already normalised
     * to the em; the effective device gap then scales with font size when the
     * renderer multiplies by the font size, so word detection holds across sizes.
     */
    private fun wordGapThreshold(effectiveFontSize: Double): Double {
        // Larger fonts tolerate slightly larger kerning before a gap reads as a
        // space; smaller fonts should trip sooner. Anchor at -200 (0.20 em) and
        // nudge with size so the visual gap needed stays roughly constant.
        val base = -200.0
        return when {
            effectiveFontSize <= 0.0 -> base
            effectiveFontSize >= 18.0 -> base * 1.2   // large font ⇒ need a wider gap
            effectiveFontSize <= 6.0 -> base * 0.75   // tiny font ⇒ trip sooner
            else -> base
        }
    }

    /**
     * The text of [s] in [font], with a Latin ligature presentation form written as its letters, as
     * PDFium, Poppler and MuPDF's default give it: a glyph named `fi` reads as "fi", not U+FB01 (#807).
     */
    private fun decode(s: PdfString, font: PdfFont?): String {
        val text = font?.decode(s.bytes) ?: s.asText()
        if (text.none { it in '\uFB00'..'\uFB06' }) return text
        val sb = StringBuilder(text.length + 4)
        for (c in text) sb.append(if (c in '\uFB00'..'\uFB06') LIGATURE_LETTERS[c.code - 0xFB00] else c.toString())
        return sb.toString()
    }

    private val LIGATURE_LETTERS = arrayOf("ff", "fi", "fl", "ffi", "ffl", "st", "st")

    /** Form nesting and operations read per page, the renderer's bounds. */
    private const val MAX_FORM_DEPTH = 28

    /** How far a baseline moves, in ems of the show, before a new line starts: a script stays on its line. */
    private const val BASELINE_TOLERANCE = 0.3

    /** As [BASELINE_TOLERANCE], between two shows of which one is a script: TeX raises an exponent of 7 pt by up to 4.1 pt. */
    private const val SCRIPT_TOLERANCE = 0.45

    private const val MAX_OPS = 20_000_000L

    /** How many bytes of the content of a form cost as much as one operation of [MAX_OPS]. */
    private const val BYTES_PER_OP = 8

    /** The depth of the renderer's graphics state stack, MuPDF's limit. */
    private const val MAX_SAVES = 4096

    /**
     * How many earlier shows of one text a show compares with at most, the latest first. A
     * page that repeats one word in many places costs a bounded lookup per show.
     */
    private const val MAX_CANDIDATES = 64

    // Compiled once, not per extract() call.
    private val SPACES_RUN = Regex("[ \\t]+")
    private val BLANK_LINES_RUN = Regex("\\n{3,}")
}
