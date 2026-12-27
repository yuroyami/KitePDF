package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteRole

import io.github.yuroyami.kitepdf.svg.SvgImage

import io.github.yuroyami.kitepdf.core.css.CssValues
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

import io.github.yuroyami.kitepdf.epub.css.CssPosition
import io.github.yuroyami.kitepdf.epub.css.BorderStyle
import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.CssClear
import io.github.yuroyami.kitepdf.epub.css.CssColor
import io.github.yuroyami.kitepdf.epub.css.CssFloat
import io.github.yuroyami.kitepdf.epub.css.CssVAlign
import io.github.yuroyami.kitepdf.epub.css.Direction
import io.github.yuroyami.kitepdf.epub.css.Display
import io.github.yuroyami.kitepdf.epub.css.TextAlign
import io.github.yuroyami.kitepdf.epub.css.WritingMode
import io.github.yuroyami.kitepdf.epub.css.Edge
import io.github.yuroyami.kitepdf.epub.css.FormStates
import io.github.yuroyami.kitepdf.epub.script.ScriptDom
import io.github.yuroyami.kitepdf.epub.css.Emphasis
import io.github.yuroyami.kitepdf.epub.css.ListType
import io.github.yuroyami.kitepdf.epub.css.ObjectFit
import io.github.yuroyami.kitepdf.epub.css.PseudoContent
import io.github.yuroyami.kitepdf.epub.css.PseudoSide
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import io.github.yuroyami.kitepdf.epub.css.TextTransform
import io.github.yuroyami.kitepdf.epub.css.WhiteSpaceMode
import io.github.yuroyami.kitepdf.epub.css.WordBreak
import io.github.yuroyami.kitepdf.epub.css.isAsciiWhitespace
import io.github.yuroyami.kitepdf.core.render.KiteImageData

/**
 * Builds the CSS [LayoutBox] tree from the DOM, driven by the cascade
 * ([StyleResolver]). Each block-level element becomes a [BlockBox]; its inline
 * content (text + inline elements) is gathered into anonymous [TextBlockBox]
 * children, interleaved with nested block boxes and images. `display:none`
 * subtrees are dropped; list-item markers come from `list-style-type` + an
 * ordinal. Whitespace collapses except under `white-space: pre*`.
 */
internal class BoxBuilder(
    private val resolver: StyleResolver,
    /** Zip path of the document being built; the base for `#fragment` links. */
    private val docPath: String = "",
    /** The media type that the manifest gives a zip path, for an `<object>` without a `type` (#40). */
    private val mediaTypeOf: (String) -> String? = { null },
    /**
     * True in a chapter that scripts run in: each text run then keeps the element its text belongs
     * to, so a tap finds the element a script listens on (#41). Off elsewhere, where a run that
     * spans two elements stays one run.
     */
    private val tracksElements: Boolean = false,
    /** The pixels that scripts wrote into canvases, by the href that a canvas's drawing names (#610). */
    private val canvasImages: (String) -> KiteImageData? = { null },
    /** Whether the book holds a file at a zip path or data URL, so that an object shows it and not its fallback (#612). */
    private val hasFile: (String) -> Boolean = { false },
    /** Whether the picture at a zip path or URL decodes, or keeps a place until it lands, so that its `alt` text does not show (#1215). */
    private val showsPicture: (String) -> Boolean = { true },
    private val resolveHref: (String) -> String,
) {
    fun build(root: KiteXmlNode.Element): BlockBox =
        buildBlock(root, resolver.initial(), emptyList(), marker = null, markerColor = CssColor.BLACK, isRoot = true)

    /**
     * [build] as a [Run] of steps, each the next child of a block element or the end of a block,
     * so that a caller can stop between two steps and go on later (#389).
     */
    fun start(root: KiteXmlNode.Element): Run = Run(root)

    /** One build of [start], a step at a time. */
    inner class Run internal constructor(root: KiteXmlNode.Element) {
        private val frames = arrayListOf(BuildFrame(root, resolver.initial(), emptyList(), marker = null, markerColor = CssColor.BLACK, isRoot = true))

        /** The root's box, once [step] has returned true. */
        var box: BlockBox? = null
            private set

        /** Takes the next step, and returns true once [box] is built. */
        fun step(): Boolean {
            if (box == null) box = stepFrames(frames)
            return box != null
        }
    }

    private fun buildBlock(
        el: KiteXmlNode.Element,
        style: ComputedStyle,
        ancestors: List<KiteXmlNode.Element>,
        marker: String?,
        markerColor: CssColor,
        isRoot: Boolean = false,
        parentSem: BoxSemantics? = null,
        anonymous: Boolean = false,
    ): BlockBox {
        val frames = arrayListOf(BuildFrame(el, style, ancestors, marker, markerColor, isRoot, parentSem, anonymous))
        while (true) stepFrames(frames)?.let { return it }
    }

    /**
     * One step of [frames]: the next child of the innermost block element, or the end of that
     * block, which its parent then hoists. A block child opens a frame of its own instead of a
     * call, so a [Run] can stop between any two steps (#389). Returns the outermost box once its
     * frame has closed.
     */
    private fun stepFrames(frames: ArrayList<BuildFrame>): BlockBox? {
        val frame = frames.last()
        val children = frame.el.children
        if (frame.next < children.size) {
            frame.place(children[frame.next++])?.let(frames::add)
            return null
        }
        frames.removeAt(frames.lastIndex)
        val box = frame.close()
        val parent = frames.lastOrNull() ?: return box
        parent.land(box.style, listOf(box))
        return null
    }

    /**
     * A block element whose children are building: what [buildBlock] kept in its locals. A block
     * or list-item child opens a frame of its own, and its box joins this one's children as
     * [hoist] puts it, once that frame has closed.
     */
    private inner class BuildFrame(
        val el: KiteXmlNode.Element,
        private val style: ComputedStyle,
        private val ancestors: List<KiteXmlNode.Element>,
        marker: String?,
        private val markerColor: CssColor,
        private val isRoot: Boolean = false,
        /** The ancestor's semantics: `aria-hidden` and `epub:type` reach down. */
        parentSem: BoxSemantics? = null,
        /** An anonymous box: [el] is a stand-in, so it is no ancestor of its children and has no pseudo. */
        private val anonymous: Boolean = false,
        /** The block around this one, when its first line and letter are those of this one (CSS 2.1, 5.12.1 and 5.12.2). */
        outer: BuildFrame? = null,
    ) {
        private val children = ArrayList<LayoutBox>()
        private val inl = Inline()

        /** The style of the block's first line, until that has come, or null (#1188). */
        private var firstLine: ComputedStyle? = null
        private var pendingMarker = marker
        private val childAncestors = if (isRoot || anonymous) ancestors else listOf(el) + ancestors
        /** The marker that stands beside the first line of a block inside the item (CSS Lists 3, 3; #1214). */
        private var childMarker: String? = null
        // HTML, 4.4.5: a reversed list counts down from the number of its items (#1218).
        private val step = if (el.tag == "ol" && "reversed" in el.attrs) -1 else 1
        private var ordinal = el.attrs["start"]?.trim()?.toIntOrNull()
            ?: if (step > 0) 1 else el.children.count { it is KiteXmlNode.Element && it.tag == "li" }
        // Ids seen on inline descendants (they get no box of their own). The
        // first block-level box hoisted after an id claims it, so a footnote
        // target like <span id><div>note</div></span> anchors to the note
        // itself; ids still waiting at the end attach to this block, as they
        // always did.
        private val pendingAnchors = ArrayList<String>()

        // The element's own accessibility facts, shared by every box it makes.
        private val sem = BoxSemantics.of(el.tag, el.attrs, parentSem)

        /** The index of the next child of [el] to place. */
        var next = 0

        /** How much text [el] itself had in the children placed so far. */
        private var ownText = 0

        init {
            // A pronunciation on the block covers the text it holds itself (#39).
            speechHint(el, ancestors)?.let(inl::beginSpeech)
            // The block's text carries the ids of the block and the elements around it (#36).
            inl.beginIds((listOf(el) + ancestors).asReversed().mapNotNull { e -> e.attrs["id"]?.takeIf { it.isNotBlank() } })
            // Text right inside the block belongs to the block (#41).
            if (tracksElements && !isRoot && !anonymous) inl.beginElement(el)
            inl.beginCombine(style.textCombineUpright)
            val inherited = outer?.takeIf { (it.firstLine != null || it.inl.letter?.done == false) && it.opens }
            val inLine = inherited?.firstLine?.let { resolver.compute(el, ancestors, it) }
            val lineRules = if (isRoot || anonymous) null else resolver.fragmentRules(el, ancestors, PseudoSide.FIRST_LINE)
            firstLine = lineRules?.let { resolver.fragmentStyle(it, inLine ?: style) } ?: inLine
            firstLine?.let { inl.beginFirstLine(style, it) }
            // The rules of the innermost block win, as in browsers.
            inl.letter = (if (isRoot || anonymous) null else firstLetterOf(el, ancestors)) ?: inherited?.inl?.letter
            injectPseudo(PseudoSide.BEFORE)
        }

        /** Whether nothing of the block stands before what comes next, so that its first line and letter are still to come. */
        private val opens: Boolean
            get() = style.display != Display.FLEX && style.display != Display.GRID && !inl.hasContent() && children.all { it is BlockBox && !hasLine(it) }

        /** The first line has come: what follows is not on it. */
        private fun endOpening() {
            firstLine = null
            inl.endFirstLine()
            inl.letter?.done = true
        }

        /** Ends the text so far. [beforeBlock] when a block follows, which claims the ids that no text came after. */
        fun flush(beforeBlock: Boolean = false) {
            if (inl.hasContent()) {
                val marks = inl.takeMarks(beforeBlock)
                children.add(TextBlockBox(style, inl.take(), pendingMarker, markerColor).also { it.semantics = sem; it.marks = marks; it.firstLineStyle = firstLine })
                endOpening()
                pendingMarker = null
            } else {
                inl.splitFrames()
                // Floats and absolute boxes with no text around them are children of the block itself.
                children.addAll(inl.takeAsides())
                inl.reset()
            }
        }

        /**
         * Puts [boxes], built of one element of [cs], in the block: a float or an absolute box
         * stands in the text where its element does and does not split it (CSS 2.1, 9.5; #1192).
         */
        fun land(cs: ComputedStyle, boxes: List<LayoutBox>) {
            if (cs.outOfFlow && style.display != Display.FLEX && style.display != Display.GRID) inl.addAsides(boxes) else hoist(boxes)
        }

        // CSS 2.1, 9.2.1.1: a block inside an inline splits the inline. The
        // pending inline runs flush first (keeping document order), the block
        // lands as a sibling, and the inline flow resumes after it. Ids that
        // were waiting on an inline are claimed by this block so a fragment
        // link lands on the block, not on the top of this container.
        fun hoist(boxes: List<LayoutBox>) {
            flush(beforeBlock = true)
            if (pendingAnchors.isNotEmpty()) {
                (boxes.firstOrNull() as? BlockBox)?.let {
                    it.anchors += pendingAnchors
                    pendingAnchors.clear()
                }
                (boxes.firstOrNull() as? TableBox)?.let {
                    it.anchors += pendingAnchors
                    pendingAnchors.clear()
                }
            }
            if ((firstLine != null || inl.letter?.done == false) && boxes.any { it !is BlockBox || hasLine(it) }) endOpening()
            if (pendingMarker != null && boxes.any(::hasLine)) { childMarker = pendingMarker; pendingMarker = null }
            children.addAll(boxes)
        }

        /** The marker of [item], whose number `value` sets, and the next item's number after it (HTML, 4.4.8; #1218). */
        private fun nextMarker(item: KiteXmlNode.Element, cs: ComputedStyle): String? {
            item.attrs["value"]?.trim()?.toIntOrNull()?.let { ordinal = it }
            return marker(cs, ordinal).also { ordinal += step }
        }

        // ::before generated content precedes the element's own children. A
        // block-display pseudo becomes a synthetic block child; anything else
        // flows inline.
        private fun injectPseudo(side: PseudoSide) {
            if (isRoot || anonymous) return
            val pc = resolver.computePseudo(el, ancestors, style, side, inl.firstLineOf(style)) ?: return
            val isItem = pc.text.isEmpty() && pc.style.display != Display.NONE && (style.display == Display.FLEX || style.display == Display.GRID)
            if (isItem || pc.style.display in BLOCK_LEVEL) land(pc.style, listOf(pseudoBlock(pc)))
            else appendPseudo(pc, style, inl, null)
        }

        /** Places [child]. A block or list-item element comes back as the frame that builds it. */
        fun place(child: KiteXmlNode): BuildFrame? {
            if (child is KiteXmlNode.Text) { inl.appendText(child.text, style, ownText); ownText += child.text.length }
            if (child !is KiteXmlNode.Element || placeReplaced(child)) return null
            val cs = resolver.compute(child, childAncestors, style)
            when (cs.display) {
                // A mark of a printed page shows nothing in many books, and still has a place (#1219).
                Display.NONE -> if (isPageMark(child)) child.attrs["id"]?.let { pendingAnchors.add(it); inl.mark(it) }
                Display.INLINE, Display.INLINE_BLOCK -> processInline(child, cs, childAncestors, inl, pendingAnchors, ::hoist, sem, style)
                Display.TABLE -> buildTable(child, cs, childAncestors, sem).let { boxes ->
                    val isItem = style.display == Display.FLEX || style.display == Display.GRID
                    // A table and its captions are one item (CSS Flexbox 1, 4).
                    land(cs, if (isItem && boxes.size > 1) listOf(BlockBox(resolver.anonymous(style, Display.BLOCK).copy(flex = cs.flex, grid = cs.grid), boxes)) else boxes)
                }
                Display.LIST_ITEM -> return BuildFrame(child, cs, childAncestors, nextMarker(child, cs).takeIf { cs.visible }, cs.ink, parentSem = sem, outer = this.takeIf { !cs.outOfFlow })
                // BLOCK, plus stray table parts outside a table: treat as blocks (no text lost).
                else -> return BuildFrame(child, cs, childAncestors, null, CssColor.BLACK, parentSem = sem, outer = this.takeIf { !cs.outOfFlow })
            }
            return null
        }

        /**
         * Places [child] when it is a break, a picture or another replaced element, and returns whether it was one.
         * It is apart from [place], whose frame is on the stack once for each level of nested inline-blocks (#450).
         */
        private fun placeReplaced(child: KiteXmlNode.Element): Boolean {
            if (child.tag == "br") { lineBreak(child, childAncestors, style, inl); return true }
            if (child.tag == "img" || child.tag == "image") {
                // An image's id is an anchor, as an inline element's is, so a link or a fragment finds its page (#36).
                child.attrs["id"]?.takeIf { it.isNotBlank() }?.let { pendingAnchors += it; inl.mark(it) }
                val src = pictureAddress(child)
                if (src != null && src.isNotBlank()) {
                    val cs = resolver.compute(child, childAncestors, style)
                    // A hidden image generates no box: it is not decoded, drawn or given room
                    // (CSS Display 3, 2.5, #424).
                    if (cs.display == Display.NONE) return true
                    // img is inline by default (CSS): it flows on the line
                    // unless the author blocks or floats it.
                    if ((cs.display == Display.INLINE || cs.display == Display.INLINE_BLOCK) &&
                        cs.cssFloat == CssFloat.NONE
                    ) {
                        addPicture(child, ImageBox(cs, resolveHref(src)), style, inl, sem)
                    } else {
                        landKeepingIds(cs, pictureBox(child, ImageBox(cs, resolveHref(src)), sem))
                    }
                }
                return true
            }
            if (child.tag == "video" || child.tag == "audio") {
                val cs = resolver.compute(child, childAncestors, style)
                if (cs.display != Display.NONE) mediaBox(child, cs, sem)?.let { box -> landKeepingIds(cs, box) }
                return true
            }
            if (child.tag == "math") {
                val cs = resolver.compute(child, childAncestors, style)
                if (cs.display == Display.NONE) return true
                child.attrs["id"]?.takeIf { it.isNotBlank() }?.let { pendingAnchors += it; inl.mark(it) }
                val math = MathParser.parse(child)
                when {
                    // The layout sets formulas horizontally only, so vertical text keeps the linear text.
                    style.writingMode != WritingMode.HORIZONTAL -> inl.appendText(math.readingText, cs)
                    math.display || cs.display == Display.BLOCK -> landKeepingIds(cs, mathBlock(math, cs, inl, child.attrs["id"]))
                    else -> inl.addMath(math, cs, child.attrs["id"])
                }
                return true
            }
            if (child.tag == "iframe" || child.tag == "object") {
                val cs = resolver.compute(child, childAncestors, style)
                if (cs.display == Display.NONE) return true
                val box = embedBox(child, cs, childAncestors, sem)
                if (box != null) {
                    box.source = child
                    landKeepingIds(cs, box)
                    return true
                }
                // Any other object shows its fallback children, as it did.
            }
            canvasDrawing(child)?.let { drawing ->
                // A canvas where scripts run shows what they drew, as an svg shows its picture (#501).
                val cs = resolver.compute(child, childAncestors, style)
                if (cs.display == Display.NONE) return true
                child.attrs["id"]?.takeIf { it.isNotBlank() }?.let { pendingAnchors += it; inl.mark(it) }
                val svg = SvgImage.fromElement(drawing, null, canvasImages) ?: return true
                val w = canvasSizePt(drawing, "width")
                val h = canvasSizePt(drawing, "height")
                if ((cs.display == Display.INLINE || cs.display == Display.INLINE_BLOCK) && !cs.outOfFlow) {
                    inl.addImage(ImageBox(cs, "", svg, attrWidth = w, attrHeight = h), style, alt = "", element = child.takeIf { tracksElements })
                } else {
                    landKeepingIds(cs, ImageBox(cs, "", svg, attrWidth = w, attrHeight = h).also { it.source = child })
                }
                return true
            }
            if (child.tag == "svg") { // inline SVG: paint as a vector image box
                // No `object-fit`: the drawing fits itself in its box by its preserveAspectRatio.
                val cs = resolver.compute(child, childAncestors, style).copy(objectFit = ObjectFit.FILL)
                // An svg is inline, as an img is (CSS 2.1, 10.3.2), so it flows on the line (#580, #1467).
                if ((cs.display == Display.INLINE || cs.display == Display.INLINE_BLOCK) && !cs.outOfFlow) {
                    SvgImage.fromElement(child, resolver.svgSiblings(child))?.let { svg ->
                        for (id in svgIds(child)) { pendingAnchors += id; inl.mark(id) }
                        val svgSem = svgSemantics(child, sem)
                        inl.addImage(
                            ImageBox(cs, "", svg), style,
                            alt = if (svgSem.hidden) "" else svgSem.label, element = child.takeIf { tracksElements },
                        )
                    }
                    return true
                }
                // A hidden sprite sheet or glyph cache generates no box (CSS 2.1, 9.2.4, #275).
                if (cs.display != Display.NONE) SvgImage.fromElement(child, resolver.svgSiblings(child))?.let {
                    // Its width and height attributes are its intrinsic size, as on the line (#565).
                    val image = ImageBox(cs, "", it)
                    image.anchors += svgIds(child)
                    landKeepingIds(cs, image.also { box -> box.semantics = svgSemantics(child, sem); box.source = child })
                }
                return true
            }
            return false
        }

        /** [land] for a replaced element, whose own id is already waiting for the block that holds it. */
        private fun landKeepingIds(cs: ComputedStyle, box: LayoutBox) {
            if (cs.outOfFlow) return land(cs, listOf(box))
            flush()
            endOpening()
            children.add(box)
        }

        /** Ends the block: its ::after content, its last text, and its box. */
        fun close(): BlockBox {
            injectPseudo(PseudoSide.AFTER)
            flush()
            // An item with no line of its own has one for its marker (CSS Lists 3, 3; #1214).
            pendingMarker?.let { children.add(0, TextBlockBox(style, emptyList(), it, markerColor)) }
            return BlockBox(style, children).also { box ->
                childMarker?.let { box.marker = it; box.markerColor = markerColor }
                if (!isRoot && !anonymous) box.source = el
                if (!isRoot && !anonymous && (el.tag == "html" && ancestors.isEmpty() || el.tag == "body" && ancestors.size <= 1)) box.pageElement = el.tag
                el.attrs["id"]?.let(box.anchors::add)
                if (el.tag == "a") el.attrs["name"]?.let(box.anchors::add) // legacy anchor
                // A block-level link, such as a flex item or `a { display: block }`, covers its whole box (#33).
                if (el.tag == "a") el.attrs["href"]?.takeIf { it.isNotBlank() }?.let { box.linkHref = resolveLink(it) }
                box.anchors += pendingAnchors
                box.semantics = sem
            }
        }
    }

    /**
     * The box of a `<video>` or an `<audio>` element (#29). The poster fills it, else a placeholder
     * does. The element's children are the path for a reader that plays nothing, so they are not
     * built. An audio element without controls is not rendered (HTML, 4.8.10).
     */
    private fun mediaBox(el: KiteXmlNode.Element, cs: ComputedStyle, parentSem: BoxSemantics?): ImageBox? {
        val video = el.tag == "video"
        if (!video && "controls" !in el.attrs) return null
        fun href(src: String) = if (MEDIA_SCHEME.containsMatchIn(src)) src.trim() else resolveHref(src)
        val sources = buildList {
            el.attrs["src"]?.takeIf { it.isNotBlank() }?.let { add(EpubMediaSource(href(it), el.attrs["type"])) }
            for (source in el.children) {
                if (source !is KiteXmlNode.Element || source.tag != "source") continue
                source.attrs["src"]?.takeIf { it.isNotBlank() }?.let { add(EpubMediaSource(href(it), source.attrs["type"])) }
            }
        }
        val tracks = el.children.mapNotNull { track ->
            if (track !is KiteXmlNode.Element || track.tag != "track") return@mapNotNull null
            val src = track.attrs["src"]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            EpubMediaTrack(
                href(src), trackKind(track.attrs["kind"]), track.attrs["srclang"]?.trim()?.takeIf { it.isNotEmpty() },
                track.attrs["label"]?.takeIf { it.isNotBlank() }, isDefault = "default" in track.attrs,
            )
        }
        val poster = el.attrs["poster"]?.takeIf { video && it.isNotBlank() }?.let { resolveHref(it) }
        val aw = el.attrs["width"]?.trim()?.removeSuffix("px")?.toDoubleOrNull()?.times(0.75)
        val ah = el.attrs["height"]?.trim()?.removeSuffix("px")?.toDoubleOrNull()?.times(0.75)
        return ImageBox(cs, poster ?: "", attrWidth = aw, attrHeight = ah).also {
            it.media = MediaInfo(
                if (video) EpubMediaKind.VIDEO else EpubMediaKind.AUDIO, sources, poster,
                controls = "controls" in el.attrs, autoplay = "autoplay" in el.attrs,
                loop = "loop" in el.attrs, muted = "muted" in el.attrs, id = el.attrs["id"], tracks = tracks,
            )
            it.semantics = BoxSemantics.of(el.tag, el.attrs, parentSem)
            it.source = el
        }
    }

    /** The kind of a `<track>`: subtitles without the attribute, metadata for a keyword HTML does not know (HTML, the track element). */
    private fun trackKind(value: String?): EpubTrackKind = when (value?.trim()?.lowercase()) {
        null -> EpubTrackKind.SUBTITLES
        "subtitles" -> EpubTrackKind.SUBTITLES
        "captions" -> EpubTrackKind.CAPTIONS
        "descriptions" -> EpubTrackKind.DESCRIPTIONS
        "chapters" -> EpubTrackKind.CHAPTERS
        else -> EpubTrackKind.METADATA
    }

    /**
     * The box of an `<iframe>`, or of an `<object>` that embeds an HTML or XHTML document, else
     * null (#40). A frame's box paints its document when the page paints (#528), and so does the
     * box of an object whose document is in the book (#612). Any other object's box holds its
     * fallback children, and is at least as large as the element asks. Both default to
     * 300 by 150 CSS pixels, as in a browser.
     */
    private fun embedBox(
        el: KiteXmlNode.Element,
        cs: ComputedStyle,
        ancestors: List<KiteXmlNode.Element>,
        parentSem: BoxSemantics?,
    ): LayoutBox? {
        val frame = el.tag == "iframe"
        val raw = (if (frame) el.attrs["src"] else el.attrs["data"])?.trim().orEmpty()
        val url = MEDIA_SCHEME.containsMatchIn(raw)
        val href = if (raw.isEmpty() || url) raw else resolveHref(raw)
        val type = el.attrs["type"]?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: href.takeIf { it.isNotEmpty() && !url }?.let { mediaTypeOf(it.substringBefore('#')) }?.lowercase()
        if (!frame && type !in EMBED_DOCUMENT_TYPES && !(type == null && isDocumentPath(href))) return null
        val aw = el.attrs["width"]?.trim()?.removeSuffix("px")?.toDoubleOrNull()?.times(0.75)
        val ah = el.attrs["height"]?.trim()?.removeSuffix("px")?.toDoubleOrNull()?.times(0.75)
        val info = EmbedInfo(if (frame) EpubEmbedKind.FRAME else EpubEmbedKind.OBJECT, href, type, el.attrs["id"])
        // An object whose document is in the book shows it in place of its fallback, as a frame does (HTML, 4.8.7, #612).
        val inBook = href.isNotEmpty() && (!url || KiteDataUrl.isDataUrl(href)) &&
            hasFile(if (KiteDataUrl.isDataUrl(href)) href else href.substringBefore('#'))
        if (frame || inBook) {
            return ImageBox(cs, "", attrWidth = aw, attrHeight = ah).also {
                it.embed = info
                it.semantics = BoxSemantics.of(el.tag, el.attrs, parentSem)
            }
        }
        val w = cs.pageWidthPt ?: cs.attrWidth(aw) ?: EMBED_DEFAULT_WIDTH_PT
        val h = cs.pageHeightPt ?: cs.attrHeight(ah) ?: EMBED_DEFAULT_HEIGHT_PT
        val turned = cs.flow != WritingMode.HORIZONTAL
        val sized = cs.copy(display = Display.BLOCK, widthPt = if (turned) h else w, heightPt = if (turned) w else h)
        return buildBlock(el, sized, ancestors, null, CssColor.BLACK, parentSem = parentSem).also { it.embed = info }
    }

    /**
     * The pronunciation [el] gives its text, `ssml:ph`, in the alphabet of the nearest
     * `ssml:alphabet` on it or above it, or null (#39). The parser keeps local names, so the
     * attributes read as `ph` and `alphabet`.
     */
    private fun speechHint(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>): SpeechHint? {
        val phoneme = el.attrs["ph"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val alphabet = (el.attrs["alphabet"] ?: ancestors.firstNotNullOfOrNull { it.attrs["alphabet"] })?.trim()
        return SpeechHint(phoneme, alphabet?.takeIf { it.isNotEmpty() })
    }

    /** An image announces its `alt` (or `aria-label`); `alt=""` means decorative. */
    private fun imageSemantics(el: KiteXmlNode.Element, parentSem: BoxSemantics?): BoxSemantics {
        val base = BoxSemantics.of(el.tag, el.attrs, parentSem)
        val alt = el.attrs["alt"]
        return BoxSemantics(
            role = KiteRole.IMAGE,
            label = base?.label ?: alt?.takeIf { it.isNotBlank() },
            epubType = base?.epubType,
            hidden = base?.hidden == true || alt?.isEmpty() == true,
        )
    }

    /** The ids in [svg], its own first, in document order (#523). */
    private fun svgIds(svg: KiteXmlNode.Element): List<String> {
        val out = ArrayList<String>()
        val pending = arrayListOf(svg)
        while (pending.isNotEmpty()) {
            val el = pending.removeAt(pending.lastIndex)
            el.attrs["id"]?.takeIf { it.isNotBlank() }?.let(out::add)
            for (i in el.children.indices.reversed()) (el.children[i] as? KiteXmlNode.Element)?.let(pending::add)
        }
        return out
    }

    /**
     * An `<svg>` reads as an image with the name of SVG-AAM: its `aria-labelledby`, its `aria-label`,
     * its own `<title>`, and else its `<desc>`, which is how an SVG chapter announces itself (#26, #1390).
     */
    private fun svgSemantics(el: KiteXmlNode.Element, parentSem: BoxSemantics?): BoxSemantics {
        val base = BoxSemantics.of(el.tag, el.attrs, parentSem)
        val said = svgSaid(el)
        return BoxSemantics(
            role = KiteRole.IMAGE,
            label = said.name ?: said.description,
            epubType = base?.epubType,
            hidden = base?.hidden == true,
            description = said.description.takeIf { said.name != null },
        )
    }

    /** The `<svg>` that a snapshot put inside a canvas, a check box or a radio button where scripts run, or null for any other element (#501). */
    private fun canvasDrawing(el: KiteXmlNode.Element): KiteXmlNode.Element? {
        val drawn = el.tag == "canvas" && FormStates.STATE + ScriptDom.CANVAS_STATE in el.attrs || el.attrs[FormStates.STATE + ScriptDom.CONTROL_STATE] == "mark"
        if (!drawn) return null
        return el.children.firstOrNull { it is KiteXmlNode.Element && it.tag == "svg" } as? KiteXmlNode.Element
    }

    /** The box of the `<img>` [el] outside a line: [image], or its `alt` text in a block when the picture does not show (#1215). */
    private fun pictureBox(el: KiteXmlNode.Element, image: ImageBox, parentSem: BoxSemantics?): LayoutBox {
        val alt = missingAlt(el, image)
        val box = if (alt == null) image.also { it.semantics = imageSemantics(el, parentSem) } else altBlock(alt, image.style, parentSem)
        box.source = el
        return box
    }

    /** Puts the `<img>` [el] on the line of an element of [outer]: [image], or its `alt` text when the picture does not show (#1215). */
    private fun addPicture(el: KiteXmlNode.Element, image: ImageBox, outer: ComputedStyle, inl: Inline, parentSem: BoxSemantics?) {
        val cs = image.style
        val alt = missingAlt(el, image)
        when {
            alt == null -> inl.addImage(image, outer, el.attrs["alt"], el.takeIf { tracksElements })
            // A size of the picture still keeps a box, with the text in it.
            (cs.widthPt != null || cs.heightPt != null) && cs.writingMode == WritingMode.HORIZONTAL && !inl.inBox ->
                inl.addBlock(altBlock(alt, cs, parentSem).also { it.source = el }, outer)
            else -> {
                val previous = inl.beginSpan(cs, outer)
                val framed = inl.beginFrame(cs)
                inl.appendText(alt, cs)
                if (framed) inl.endFrame()
                inl.endSpan(previous)
            }
        }
    }

    private fun altBlock(alt: String, cs: ComputedStyle, parentSem: BoxSemantics?): BlockBox {
        val inl = Inline()
        inl.appendText(alt, cs)
        return BlockBox(cs, listOf(TextBlockBox(cs, inl.take()).also { it.semantics = parentSem }))
    }

    /**
     * The `alt` text of [el] when its picture has no image, which then stands for it, or null
     * (HTML, 15.4.2). A remote picture sized on both sides keeps its box until it lands (#38).
     */
    private fun missingAlt(el: KiteXmlNode.Element, image: ImageBox): String? {
        val alt = el.attrs["alt"]?.takeIf { it.isNotBlank() } ?: return null
        val waits = isRemoteUrl(image.zipPath) && (image.style.widthPt ?: 0.0) > 0.0 && (image.style.heightPt ?: 0.0) > 0.0
        return alt.takeIf { !waits && !showsPicture(image.zipPath) }
    }

    /** Whether [box] has a line in normal flow for the marker of the item that holds it (#1214). */
    private fun hasLine(box: LayoutBox): Boolean = when (box) {
        is TextBlockBox -> true
        is BlockBox -> !box.style.outOfFlow && box.children.any(::hasLine)
        is TableBox -> !box.style.outOfFlow && box.rows.any { row -> row.cells.any(::hasLine) }
        else -> false
    }

    /** A canvas's size in points: its `width` or `height` in CSS pixels, at 0.75 point each. */
    private fun canvasSizePt(drawing: KiteXmlNode.Element, name: String): Double? = drawing.attrs[name]?.toDoubleOrNull()?.times(0.75)

    private val COLLAPSING = setOf(WhiteSpaceMode.NORMAL, WhiteSpaceMode.NOWRAP)

    /** The displays of generated content that has a block of its own. */
    private val BLOCK_LEVEL = setOf(Display.BLOCK, Display.FLEX, Display.GRID, Display.TABLE, Display.LIST_ITEM)

    /** A synthetic block child holding a `display:block` pseudo's content. */
    private fun pseudoBlock(pc: PseudoContent): BlockBox {
        // White space alone makes no line, as in the clearfix of many books.
        if (pc.text.isEmpty() || pc.style.whiteSpace in COLLAPSING && pc.text.all(::isAsciiWhitespace)) return BlockBox(pc.style, emptyList())
        val run = InlineRun(
            text = pc.text, fontSizePt = pc.style.fontSizePt,
            bold = pc.style.bold, fontWeight = pc.style.fontWeight, italic = pc.style.italic, family = pc.style.fontFamily,
            color = pc.style.color, colorAlpha = pc.style.colorAlpha, visible = pc.style.visible, underline = pc.style.underline,
            fontFamilyNames = pc.style.fontFamilyNames,
            synthesis = pc.style.synthesis,
            lineThrough = pc.style.lineThrough,
            overline = pc.style.overline,
            emphasis = emphasisOf(pc.style),
        )
        return BlockBox(pc.style, listOf(TextBlockBox(pc.style, listOf(run))))
    }

    /**
     * Build a `display:table` element, flattening row groups. Its first header
     * group comes first and its first footer group last, wherever they stand
     * in the file (CSS 2.1, 17.2; #1228). Returns the [TableBox] with the
     * caption blocks above it, or below it for `caption-side: bottom`; `<col>`/`<colgroup>` widths pin their columns; under
     * `border-collapse: collapse` each shared cell edge is painted once.
     */
    private fun buildTable(
        el: KiteXmlNode.Element,
        given: ComputedStyle,
        ancestors: List<KiteXmlNode.Element>,
        parentSem: BoxSemantics? = null,
    ): List<LayoutBox> {
        val header = ArrayList<TableRowBox>()
        val body = ArrayList<TableRowBox>()
        val footer = ArrayList<TableRowBox>()
        var rows = body
        val captions = ArrayList<BlockBox>()
        // The margins of a table are around its captions too, and add to theirs (CSS 2.1, 17.4).
        val apart = given.outOfFlow || given.percents?.keys.orEmpty().any { it == "margin-top" || it == "margin-bottom" }
        val lastCaption = el.children.lastOrNull { it is KiteXmlNode.Element && it.tag == "caption" }
        var topMoved = false
        var bottomMoved = false
        val tableIds = ArrayList<String>()
        el.attrs["id"]?.takeIf { it.isNotBlank() }?.let(tableIds::add)
        val childAncestors = listOf(el) + ancestors
        // A row group passes its own style down, so its rows inherit from it (CSS 2.1, 6.2, #463).
        fun addRowsFrom(container: KiteXmlNode.Element, containerAncestors: List<KiteXmlNode.Element>, containerStyle: ComputedStyle) {
            val anc = listOf(container) + containerAncestors
            // A run of children that are not rows goes in one anonymous row (CSS 2.1, 17.2.1, #453).
            val stray = ArrayList<KiteXmlNode>()
            /** The rows of the row group [c], whose id starts at the first of them (#1227). */
            fun group(c: KiteXmlNode.Element, cs: ComputedStyle, into: ArrayList<TableRowBox>) {
                val outer = rows
                rows = into
                val from = into.size
                addRowsFrom(c, anc, cs)
                rows = outer
                c.attrs["id"]?.takeIf { it.isNotBlank() }?.let { id -> (into.getOrNull(from)?.anchors ?: tableIds).add(id) }
            }
            fun flushStray() {
                if (stray.any { !it.isTableWhiteSpace() }) {
                    val rowStyle = resolver.anonymous(containerStyle, Display.TABLE_ROW)
                    rows.add(TableRowBox(rowStyle, rowCells(stray, anc, rowStyle, parentSem)))
                }
                stray.clear()
            }
            for (c in container.children) {
                if (c !is KiteXmlNode.Element) { stray.add(c); continue }
                if (c.tag == "caption") {
                    var cs = resolver.compute(c, anc, containerStyle)
                    if (container === el && !apart && cs.display != Display.NONE) {
                        if (!cs.captionBottom && !topMoved) { cs = cs.copy(marginTopPt = cs.marginTopPt + given.marginTopPt); topMoved = true }
                        if (cs.captionBottom && c === lastCaption) { cs = cs.copy(marginBottomPt = cs.marginBottomPt + given.marginBottomPt); bottomMoved = true }
                    }
                    captions.add(buildBlock(c, cs, anc, null, CssColor.BLACK, parentSem = parentSem))
                    continue
                }
                val cs = resolver.compute(c, anc, containerStyle)
                when (cs.display) {
                    Display.NONE -> {}
                    Display.TABLE_ROW -> { flushStray(); rows.add(buildRow(c, cs, anc, parentSem)) }
                    Display.TABLE_ROW_GROUP -> { flushStray(); group(c, cs, rows) }
                    Display.TABLE_HEADER_GROUP -> { flushStray(); group(c, cs, if (container === el && header.isEmpty()) header else rows) }
                    Display.TABLE_FOOTER_GROUP -> { flushStray(); group(c, cs, if (container === el && footer.isEmpty()) footer else rows) }
                    else -> stray.add(c)
                }
            }
            flushStray()
        }
        addRowsFrom(el, ancestors, given)
        val style = if (!topMoved && !bottomMoved) given else given.copy(
            marginTopPt = if (topMoved) 0.0 else given.marginTopPt, marginBottomPt = if (bottomMoved) 0.0 else given.marginBottomPt,
        )
        fun beside(part: List<TableRowBox>) = if (body.isEmpty()) part else part.map { TableRowBox(it.style, it.cells, it.anchors, growing = false) }
        rows = ArrayList(beside(header) + body + beside(footer))
        placeCells(rows)
        val table = if (style.borderCollapse) {
            // The table's own border joins the collapse, and a collapsed table has no padding (CSS 2.1, 17.6.2).
            TableBox(
                style.copy(
                    borderTop = Edge.NONE, borderRight = Edge.NONE, borderBottom = Edge.NONE, borderLeft = Edge.NONE,
                    paddingTopPt = 0.0, paddingRightPt = 0.0, paddingBottomPt = 0.0, paddingLeftPt = 0.0,
                ).withContentSizes(),
                collapseBorders(rows, style),
                scanColWidths(el, style, childAncestors),
            )
        } else {
            TableBox(style, rows, scanColWidths(el, style, childAncestors))
        }
        table.source = el
        table.anchors += tableIds
        val (below, above) = captions.partition { it.style.captionBottom }
        return above + table + below
    }

    /** `<col span width>` / `<colgroup width>` -> column index -> width (pt). */
    private fun scanColWidths(el: KiteXmlNode.Element, style: ComputedStyle, ancestors: List<KiteXmlNode.Element>): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        var idx = 0
        fun widthOf(c: KiteXmlNode.Element): Double? =
            resolver.compute(c, ancestors, style).widthPt
                ?: c.attrs["width"]?.trim()?.removeSuffix("px")?.toDoubleOrNull()?.let { it * 0.75 }
        fun scan(container: KiteXmlNode.Element) {
            for (c in container.children) {
                if (c !is KiteXmlNode.Element) continue
                when (c.tag) {
                    "col" -> {
                        val span = c.attrs["span"]?.toIntOrNull()?.coerceIn(1, MAX_COLSPAN) ?: 1
                        val w = widthOf(c)
                        repeat(span) { if (w != null) out[idx] = w; idx++ }
                    }
                    "colgroup" -> {
                        if (c.children.any { it is KiteXmlNode.Element && it.tag == "col" }) scan(c)
                        else {
                            val span = c.attrs["span"]?.toIntOrNull()?.coerceIn(1, MAX_COLSPAN) ?: 1
                            val w = widthOf(c)
                            repeat(span) { if (w != null) out[idx] = w; idx++ }
                        }
                    }
                }
            }
        }
        scan(el)
        return out
    }

    /**
     * `border-collapse: collapse` (CSS 2.1, 17.6.2.1). Where two cells share an edge, one
     * border shows, chosen by [collapsedWins]; the other side drops its border. An edge on
     * the outside of the grid meets the table's own border in [table] instead, and takes
     * the winner of the two, since the table paints no border of its own. A side that
     * meets several cells keeps its border when it wins against at least one of them, so a
     * spanning cell leaves no gap. Cells are rebuilt with the adjusted styles (styles are
     * immutable).
     */
    private fun collapseBorders(rows: List<TableRowBox>, table: ComputedStyle): List<TableRowBox> {
        // Grid of covering cells (spans fill every slot they touch).
        val grid = HashMap<Long, BlockBox>()
        fun key(r: Int, c: Int) = (r.toLong() shl 32) or c.toLong()
        var rowCount = 0
        var colCount = 0
        for (row in rows) for (cell in row.cells) {
            for (dr in 0 until cell.rowspan) for (dc in 0 until cell.colspan) {
                grid.getOrPut(key(cell.gridRow + dr, cell.gridCol + dc)) { cell }
            }
            rowCount = maxOf(rowCount, cell.gridRow + cell.rowspan)
            colCount = maxOf(colCount, cell.gridCol + cell.colspan)
        }
        /** The distinct cells other than [cell] in the slots [slots]. */
        fun neighbours(cell: BlockBox, slots: List<Long>): List<BlockBox> =
            slots.mapNotNull { grid[it] }.filter { it !== cell }.distinct()

        /**
         * The border that [cell] shows on one side: [own] when it wins against at least one
         * of the [facing] edges, which hold ties since they lie above or to the left when
         * [facingHoldsTies]; the table's [outer] edge decides on the outside of the grid.
         */
        fun resolve(own: Edge, facing: List<Edge>, facingHoldsTies: Boolean, outer: Edge?): Edge = when {
            facing.isNotEmpty() -> {
                val wins = facing.any { other -> if (facingHoldsTies) collapsedWins(own, other) else !collapsedWins(other, own) }
                if (wins) own else Edge.NONE
            }
            // A cell's border wins a tie against the table's.
            outer != null -> if (collapsedWins(outer, own)) outer else own
            else -> own
        }

        return rows.map { row ->
            TableRowBox(
                row.style, anchors = row.anchors, growing = row.growing,
                cells = row.cells.map { cell ->
                    val s = cell.style
                    val cols = (cell.gridCol until cell.gridCol + cell.colspan).toList()
                    val rowsSpanned = (cell.gridRow until cell.gridRow + cell.rowspan).toList()
                    val above = neighbours(cell, cols.map { key(cell.gridRow - 1, it) })
                    val below = neighbours(cell, cols.map { key(cell.gridRow + cell.rowspan, it) })
                    // The first column of a right-to-left table is the one at the right (CSS 2.1, 17.5; #1222).
                    val before = neighbours(cell, rowsSpanned.map { key(it, cell.gridCol - 1) })
                    val after = neighbours(cell, rowsSpanned.map { key(it, cell.gridCol + cell.colspan) })
                    val rtl = table.direction == Direction.RTL
                    val left = if (rtl) after else before
                    val right = if (rtl) before else after
                    val firstCol = cell.gridCol == 0
                    val lastCol = cell.gridCol + cell.colspan == colCount
                    val ns = s.copy(
                        borderTop = resolve(s.borderTop, above.map { it.style.borderBottom }, true, table.borderTop.takeIf { cell.gridRow == 0 }),
                        borderLeft = resolve(s.borderLeft, left.map { it.style.borderRight }, !rtl, table.borderLeft.takeIf { if (rtl) lastCol else firstCol }),
                        borderBottom = resolve(
                            s.borderBottom, below.map { it.style.borderTop }, false,
                            table.borderBottom.takeIf { cell.gridRow + cell.rowspan == rowCount },
                        ),
                        borderRight = resolve(
                            s.borderRight, right.map { it.style.borderLeft }, rtl,
                            table.borderRight.takeIf { if (rtl) firstCol else lastCol },
                        ),
                    ).withContentSizes()
                    if (ns == s) cell else BlockBox(ns, cell.children).also {
                        it.colspan = cell.colspan; it.rowspan = cell.rowspan
                        it.gridRow = cell.gridRow; it.gridCol = cell.gridCol
                        it.anchors += cell.anchors
                        it.source = cell.source
                    }
                },
            )
        }
    }

    /** Assign each cell a grid (row, col), skipping cells occupied by rowspans from above. */
    private fun placeCells(rows: List<TableRowBox>) {
        // A slot key of row times 100,000 plus column let a row past 100,000 columns collide with the
        // next row's slots (#986); the row now takes the high 32 bits.
        val occupied = HashSet<Long>()
        fun key(r: Int, c: Int) = (r.toLong() shl 32) or c.toLong()
        for ((r, row) in rows.withIndex()) {
            var col = 0
            for (cell in row.cells) {
                while (occupied.contains(key(r, col))) col++
                // HTML, 4.9.12.1, forming a table: a cell that spans past the last row ends there.
                cell.rowspan = cell.rowspan.coerceAtMost(rows.size - r)
                // Past a ceiling of grid slots a cell takes one slot, so a few thousand wide cells in
                // many rows cannot make the grid itself the cost of the layout.
                if (occupied.size.toLong() + cell.rowspan.toLong() * cell.colspan > MAX_GRID_SLOTS) {
                    cell.rowspan = 1; cell.colspan = 1
                }
                cell.gridRow = r; cell.gridCol = col
                for (dr in 0 until cell.rowspan) for (dc in 0 until cell.colspan) occupied.add(key(r + dr, col + dc))
                col += cell.colspan
            }
        }
    }

    private fun buildRow(
        el: KiteXmlNode.Element,
        style: ComputedStyle,
        ancestors: List<KiteXmlNode.Element>,
        parentSem: BoxSemantics? = null,
    ): TableRowBox {
        val row = TableRowBox(style, rowCells(el.children, listOf(el) + ancestors, style, parentSem))
        el.attrs["id"]?.takeIf { it.isNotBlank() }?.let(row.anchors::add)
        return row
    }

    /**
     * The cells of a row whose children are [nodes]. A run of children that are not cells goes in
     * one anonymous cell, and white space between cells makes no box (CSS 2.1, 17.2.1, #453).
     */
    private fun rowCells(
        nodes: List<KiteXmlNode>,
        ancestors: List<KiteXmlNode.Element>,
        rowStyle: ComputedStyle,
        parentSem: BoxSemantics?,
    ): List<BlockBox> {
        val cells = ArrayList<BlockBox>()
        val stray = ArrayList<KiteXmlNode>()
        fun flushStray() {
            if (stray.any { !it.isTableWhiteSpace() }) {
                val holder = KiteXmlNode.Element("", emptyMap(), ArrayList(stray))
                val cellStyle = resolver.anonymous(rowStyle, Display.TABLE_CELL)
                cells.add(buildBlock(holder, cellStyle, ancestors, null, CssColor.BLACK, parentSem = parentSem, anonymous = true))
            }
            stray.clear()
        }
        for (c in nodes) {
            if (c !is KiteXmlNode.Element) { stray.add(c); continue }
            val cs = resolver.compute(c, ancestors, rowStyle)
            when (cs.display) {
                Display.NONE -> {}
                Display.TABLE_CELL -> {
                    flushStray()
                    cells.add(buildBlock(c, cs, ancestors, null, CssColor.BLACK, parentSem = parentSem).also { cell ->
                        // HTML, 4.9.11: a colspan above 1000 counts as 1000 and a rowspan above 65534 as
                        // 65534, as the DOM that scripts see already clamps them. Unbounded, one
                        // attribute ran the layout out of memory (#986).
                        cell.colspan = c.attrs["colspan"]?.toIntOrNull()?.coerceIn(1, MAX_COLSPAN) ?: 1
                        cell.rowspan = c.attrs["rowspan"]?.toIntOrNull()?.coerceIn(1, MAX_ROWSPAN) ?: 1
                    })
                }
                else -> stray.add(c)
            }
        }
        flushStray()
        return cells
    }

    /** Text of CSS white space only, which a table drops between its parts (CSS 2.1, 17.2.1, step 1). */
    private fun KiteXmlNode.isTableWhiteSpace(): Boolean =
        this is KiteXmlNode.Text && text.all { it == ' ' || it == '\t' || it == '\n' || it == '\r' || it == '\u000C' }

    /**
     * Whether [el] holds anything that is not inline: a block, a table, a list item, a break, or an
     * inline-block that holds one in turn. Since this builder hoists such content out of the line,
     * such an inline-block lays out as a block of its own on the line instead of as runs (#840).
     */
    private fun hasBlockContent(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, style: ComputedStyle, depth: Int = 0): Boolean {
        if (depth > 32) return true
        // A form control that shows its value is a box of its own, so that a tap anywhere in it finds it (#1280).
        if (style.display == Display.INLINE_BLOCK && el.attrs[FormStates.STATE + ScriptDom.CONTROL_STATE]?.let { it != "mark" } == true) return true
        val childAncestors = listOf(el) + ancestors
        for (child in el.children) {
            if (child !is KiteXmlNode.Element) continue
            if (child.tag == "br") return true
            val cs = resolver.compute(child, childAncestors, style)
            when (cs.display) {
                Display.NONE -> {}
                Display.INLINE, Display.INLINE_BLOCK -> if (hasBlockContent(child, childAncestors, cs, depth + 1)) return true
                else -> return true
            }
        }
        return false
    }

    /** Whether the inline-block [el] holds nothing and still takes room, by its size, its padding or a border (CSS 2.1, 10.3.9 and 10.6.6). */
    private fun isEmptyBox(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, style: ComputedStyle): Boolean {
        for (c in el.children) if (c is KiteXmlNode.Element || (c is KiteXmlNode.Text && !c.text.all(::isAsciiWhitespace))) return false
        return takesRoom(style) && !resolver.mayGenerate(el, ancestors)
    }

    private fun takesRoom(style: ComputedStyle): Boolean {
        val sizes = listOf(style.widthPt, style.heightPt, style.minWidthPt, style.minHeightPt)
        val around = listOf(style.paddingTopPt, style.paddingRightPt, style.paddingBottomPt, style.paddingLeftPt) +
            listOf(style.borderTop, style.borderRight, style.borderBottom, style.borderLeft).map { it.effective }
        return sizes.any { it != null && it > 0.0 } || around.any { it > 0.0 }
    }

    private fun processInline(
        el: KiteXmlNode.Element,
        style: ComputedStyle,
        ancestors: List<KiteXmlNode.Element>,
        inl: Inline,
        anchorSink: MutableList<String>,
        hoist: (List<LayoutBox>) -> Unit,
        parentSem: BoxSemantics? = null,
        /** The style of the element around it. */
        outerStyle: ComputedStyle,
    ) {
        // Inline elements never get a box; their ids wait for the next hoisted
        // block, and attach to the enclosing block when none follows.
        el.attrs["id"]?.let { anchorSink.add(it); inl.mark(it) }
        if (el.tag == "a") el.attrs["name"]?.let { anchorSink.add(it); inl.mark(it) }
        if (el.tag == "wbr") inl.addWordBreak(outerStyle)

        val link = if (el.tag == "a") el.attrs["href"]?.takeIf { it.isNotBlank() }?.let(::resolveLink) else null
        if (link != null) inl.beginLink(link)
        val speech = speechHint(el, ancestors)
        if (speech != null) inl.beginSpeech(speech)
        val id = el.attrs["id"]?.takeIf { it.isNotBlank() }
        if (id != null) inl.beginId(id)
        if (tracksElements) inl.beginElement(el)
        val bidiScope = inl.beginBidi(style)
        inl.beginCombine(style.textCombineUpright)
        // An inline-block is one unit of its line (#840). With inline content it gets a box of its
        // own around its runs. With a block or a break inside, which this builder would hoist out
        // of the line, it is a block formatting context of its own that sits on the line as one
        // cell (CSS 2.1, 9.2.4 and 10.3.9).
        val inlineBlock = style.display == Display.INLINE_BLOCK && style.cssFloat == CssFloat.NONE && !inl.inBox
        val hasBlocks = inlineBlock && (hasBlockContent(el, ancestors, style) || isEmptyBox(el, ancestors, style))
        val blockContent = hasBlocks && el.tag != "ruby"
        val atom = if (inlineBlock && !hasBlocks) inl.boxOf(style, link != null) else null
        val outerBox = atom?.let { inl.beginBox(it) }
        inl.beginFirstLine(style, inl.firstLineOf(outerStyle)?.let { resolver.compute(el, ancestors, it) })
        val outerSpan = if (atom != null) inl.resetSpan() else if (blockContent) inl.span else inl.beginSpan(style, outerStyle)
        val outerSpanInLine = inl.beginSpanInLine(style, outerStyle, atom != null)
        val framed = atom == null && !blockContent && inl.beginFrame(style, link != null)
        // The first letter in an inline-block is its own, and none of the block around it (CSS 2.1, 5.12.2).
        val outerLetter = inl.letter
        if (atom != null || blockContent) inl.letter = if (atom != null) firstLetterOf(el, ancestors) else null
        try {
            if (blockContent) {
                val box = buildBlock(el, style, ancestors, null, CssColor.BLACK, parentSem = parentSem)
                if (box.linkHref == null) inl.activeLink?.let { box.linkHref = it }
                inl.addBlock(box, style)
                return
            }
            if (el.tag == "ruby") { processRuby(el, style, ancestors, inl, anchorSink, hoist, parentSem); return }
            // Inline generated content flows with the element's own runs (a
            // block-display pseudo inside an inline element is treated inline).
            resolver.computePseudo(el, ancestors, style, PseudoSide.BEFORE, inl.firstLineOf(style))?.let { appendPseudo(it, style, inl, hoist) }
            val childAncestors = listOf(el) + ancestors
            var ownText = 0
            for (child in el.children) when (child) {
                is KiteXmlNode.Text -> { inl.appendText(child.text, style, ownText); ownText += child.text.length }
                is KiteXmlNode.Comment -> {}
                is KiteXmlNode.Element -> {
                    if (inlineReplaced(child, style, childAncestors, inl, anchorSink, hoist, parentSem)) continue
                    val cs = resolver.compute(child, childAncestors, style)
                    when (cs.display) {
                        // A mark of a printed page shows nothing in many books, and still has a place (#1219).
                        Display.NONE -> if (isPageMark(child)) child.attrs["id"]?.let { anchorSink.add(it); inl.mark(it) }
                        Display.INLINE, Display.INLINE_BLOCK ->
                            processInline(child, cs, childAncestors, inl, anchorSink, hoist, parentSem, style)
                        Display.TABLE -> land(cs, linked(buildTable(child, cs, childAncestors, parentSem), inl), inl, hoist)
                        // CSS 2.1, 9.2.1.1: a block inside an inline is hoisted
                        // to a sibling box; the inline runs resume after it. A
                        // list item hoisted from inline flow gets no marker, a
                        // deliberate simplification (a bare <li> inside a
                        // <span> is not a list).
                        else -> land(cs, linked(listOf(buildBlock(child, cs, childAncestors, null, CssColor.BLACK, parentSem = parentSem)), inl), inl, hoist)
                    }
                }
            }
            resolver.computePseudo(el, ancestors, style, PseudoSide.AFTER, inl.firstLineOf(style))?.let { appendPseudo(it, style, inl, hoist) }
        } finally {
            if (framed) inl.endFrame()
            if (atom != null) inl.endBox(outerBox)
            if (atom != null || blockContent) { outerLetter?.done = true; inl.letter = outerLetter }
            inl.endSpan(outerSpan)
            inl.spanInLine = outerSpanInLine
            inl.endFirstLine(style)
            inl.endCombine()
            if (bidiScope) inl.endBidi()
            if (tracksElements) inl.endElement()
            if (id != null) inl.endId()
            if (speech != null) inl.endSpeech()
            if (link != null) inl.endLink()
        }
    }

    /**
     * Places [child] of an inline element of [style] when it is a break, a picture or another replaced element, and
     * returns whether it was one. It is apart from [processInline], whose frame is on the stack once for each level (#450).
     */
    private fun inlineReplaced(
        child: KiteXmlNode.Element,
        style: ComputedStyle,
        childAncestors: List<KiteXmlNode.Element>,
        inl: Inline,
        anchorSink: MutableList<String>,
        hoist: (List<LayoutBox>) -> Unit,
        parentSem: BoxSemantics?,
    ): Boolean {
        if (child.tag == "br") { lineBreak(child, childAncestors, style, inl); return true }
        if (child.tag == "img" || child.tag == "image") {
            // Inline image: flows on the line, bottom on the baseline.
            child.attrs["id"]?.takeIf { it.isNotBlank() }?.let { anchorSink += it; inl.mark(it) }
            val src = pictureAddress(child)
            if (src != null && src.isNotBlank()) {
                val cs = resolver.compute(child, childAncestors, style)
                // A hidden image generates no box, in inline content too (#424).
                if (cs.display == Display.NONE) return true
                val image = ImageBox(cs, resolveHref(src))
                // A floated picture leaves the line, inside a link or an em too (#1192).
                if (cs.outOfFlow) inl.addAsides(linked(listOf(pictureBox(child, image, parentSem)), inl))
                else addPicture(child, image, style, inl, parentSem)
            }
            return true
        }
        if (child.tag == "video" || child.tag == "audio") {
            // A media element takes a block of its own, as a block image does.
            val cs = resolver.compute(child, childAncestors, style)
            if (cs.display != Display.NONE) mediaBox(child, cs, parentSem)?.let { land(cs, listOf(it), inl, hoist) }
            return true
        }
        if (child.tag == "math") {
            val cs = resolver.compute(child, childAncestors, style)
            if (cs.display == Display.NONE) return true
            child.attrs["id"]?.takeIf { it.isNotBlank() }?.let { anchorSink += it; inl.mark(it) }
            val math = MathParser.parse(child)
            when {
                style.writingMode != WritingMode.HORIZONTAL -> inl.appendText(math.readingText, cs)
                // A display formula inside a paragraph takes a block of its own, centred.
                math.display || cs.display == Display.BLOCK -> land(cs, listOf(mathBlock(math, cs, inl, child.attrs["id"])), inl, hoist)
                else -> inl.addMath(math, cs, child.attrs["id"])
            }
            return true
        }
        if (child.tag == "iframe" || child.tag == "object") {
            // An embedded document takes a block of its own, as a media element does.
            val cs = resolver.compute(child, childAncestors, style)
            if (cs.display == Display.NONE) return true
            val box = embedBox(child, cs, childAncestors, parentSem)
            if (box != null) {
                box.source = child
                land(cs, linked(listOf(box), inl), inl, hoist)
                return true
            }
        }
        val drawing = canvasDrawing(child)
        if (drawing != null) {
            val cs = resolver.compute(child, childAncestors, style)
            if (cs.display != Display.NONE) SvgImage.fromElement(drawing, null, canvasImages)?.let { svg ->
                child.attrs["id"]?.takeIf { it.isNotBlank() }?.let { anchorSink += it; inl.mark(it) }
                val image = ImageBox(cs, "", svg, attrWidth = canvasSizePt(drawing, "width"), attrHeight = canvasSizePt(drawing, "height"))
                if (cs.outOfFlow) {
                    image.source = child
                    inl.addAsides(linked(listOf(image), inl))
                } else inl.addImage(image, style, alt = "", element = child.takeIf { tracksElements })
            }
            return true
        }
        if (child.tag == "svg") {
            // An <svg> in inline content is an inline replaced element, like an
            // <img>: it flows on the line (CSS 2.1, 10.3.2, #275).
            // No `object-fit`: the drawing fits itself in its box by its preserveAspectRatio.
            val cs = resolver.compute(child, childAncestors, style).copy(objectFit = ObjectFit.FILL)
            if (cs.display != Display.NONE) SvgImage.fromElement(child, resolver.svgSiblings(child))?.let { svg ->
                // Its ids are an inline element's: the block that holds the line claims them (#523).
                for (id in svgIds(child)) { anchorSink += id; inl.mark(id) }
                val sem = svgSemantics(child, parentSem)
                val image = ImageBox(cs, "", svg)
                if (cs.outOfFlow) {
                    image.semantics = sem
                    image.source = child
                    inl.addAsides(linked(listOf(image), inl))
                } else inl.addImage(image, style, alt = if (sem.hidden) "" else sem.label, element = child.takeIf { tracksElements })
            }
            return true
        }
        return false
    }

    /**
     * A `<br>`: it breaks the line unless it generates no box, and with a `clear` the text after it
     * goes below the floats on that side (HTML, 15.3.4; #1176).
     */
    private fun lineBreak(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>, parent: ComputedStyle, inl: Inline) {
        val cs = resolver.compute(el, ancestors, parent)
        if (cs.display != Display.NONE) inl.addBreak(cs.clear)
    }

    /** Generated content inside an inline element: text on its line, or a box that leaves the line when it floats (#1192). */
    private fun appendPseudo(pc: PseudoContent, outer: ComputedStyle, inl: Inline, hoist: ((List<LayoutBox>) -> Unit)?) {
        when {
            pc.style.outOfFlow -> inl.addAsides(listOf(pseudoBlock(pc)))
            pc.text.isNotEmpty() || pc.style.display == Display.INLINE -> inl.appendGenerated(pc, outer)
            pc.style.display == Display.INLINE_BLOCK && !inl.inBox && (takesRoom(pc.style) || pc.style.marginLeftPt != 0.0 || pc.style.marginRightPt != 0.0) ->
                inl.addBlock(linked(listOf(pseudoBlock(pc)), inl).single() as BlockBox, outer)
            hoist != null && !inl.inBox && pc.style.display in BLOCK_LEVEL && takesRoom(pc.style) -> land(pc.style, listOf(pseudoBlock(pc)), inl, hoist)
        }
    }

    /** Puts [boxes] of an element of [cs] inside an inline element: in its text when they leave the flow, else between the blocks. */
    private fun land(cs: ComputedStyle, boxes: List<LayoutBox>, inl: Inline, hoist: (List<LayoutBox>) -> Unit) {
        linked(boxes, inl).let { if (cs.outOfFlow) inl.addAsides(it) else hoist(it) }
    }

    /** Blocks lifted out of an inline `<a href>` stay part of that link (#214). */
    private fun linked(boxes: List<LayoutBox>, inl: Inline): List<LayoutBox> {
        inl.activeLink?.let { href -> for (b in boxes) if (b.linkHref == null) b.linkHref = href }
        return boxes
    }

    /**
     * Resolve an `<a href>`: external URLs (any scheme) stay verbatim; a bare
     * `#fragment` targets this document; a relative path resolves against the
     * document's directory, keeping its fragment.
     */
    private fun resolveLink(href: String): String = resolveLinkHref(href, docPath, resolveHref)

    /**
     * `<ruby>`: the base (text / `<rb>` / other inline children) flows normally
     * but tagged as one ruby group; every `<rt>` contributes to the reading
     * painted above it; `<rp>` fallback punctuation is dropped. Multiple `<rt>`
     * segments (jukugo ruby) merge into one reading over the whole base, a
     * documented simplification.
     */
    private fun processRuby(
        el: KiteXmlNode.Element,
        style: ComputedStyle,
        ancestors: List<KiteXmlNode.Element>,
        inl: Inline,
        anchorSink: MutableList<String>,
        hoist: (List<LayoutBox>) -> Unit,
        parentSem: BoxSemantics? = null,
    ) {
        val childAncestors = listOf(el) + ancestors
        val reading = StringBuilder()
        // Which chars of the reading paint: a hidden part of it keeps its room (CSS 2.1, 11.2; #1197).
        val shown = ArrayList<Boolean>()
        fun collectText(e: KiteXmlNode.Element, above: List<KiteXmlNode.Element>, parent: ComputedStyle) {
            val s = resolver.compute(e, above, parent)
            // An element that generates no box leaves the reading (CSS Display 3, 2.6; #1388).
            if (s.display == Display.NONE) return
            for (c in e.children) when (c) {
                is KiteXmlNode.Text -> for (ch in c.text) {
                    // White space collapses to one space, and the reading starts with none.
                    val space = ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C'
                    if (space && (reading.isEmpty() || reading.last() == ' ')) continue
                    reading.append(if (space) ' ' else ch)
                    shown += s.visible
                }
                is KiteXmlNode.Comment -> {}
                is KiteXmlNode.Element -> if (c.tag != "rp") collectText(c, listOf(e) + above, s)
            }
        }
        for (c in el.children) if (c is KiteXmlNode.Element && c.tag == "rt") collectText(c, childAncestors, style)
        val readingText = reading.trimEnd().toString()
        // One entry for each code point: the second half of a surrogate pair has none.
        val painted = if (shown.all { it }) null else readingText.indices.filterNot { readingText[it].isLowSurrogate() && it > 0 && readingText[it - 1].isHighSurrogate() }.map { shown[it] }

        inl.beginRuby(readingText.takeIf { it.isNotEmpty() }, painted)
        try {
            var ownText = 0
            for (c in el.children) when (c) {
                is KiteXmlNode.Text -> { inl.appendText(c.text, style, ownText); ownText += c.text.length }
                is KiteXmlNode.Comment -> {}
                is KiteXmlNode.Element -> when {
                    c.tag == "rt" || c.tag == "rp" -> {}
                    c.tag == "br" -> lineBreak(c, childAncestors, style, inl)
                    else -> {
                        val cs = resolver.compute(c, childAncestors, style)
                        if (cs.display != Display.NONE) processInline(c, cs, childAncestors, inl, anchorSink, hoist, parentSem, style)
                    }
                }
            }
        } finally {
            inl.endRuby()
        }
    }

    /** A `::first-letter` whose letter is still to come, unless it is [done]. [styleIn] gives its style in an element of a style. */
    private class FirstLetter(val styleIn: (ComputedStyle) -> ComputedStyle) {
        var done = false

        /** The text of its box, when it floats. */
        val runs = ArrayList<InlineRun>()

        private var begun = false

        /**
         * The part of [text], the next text of the block, that is the first letter or, with the letter
         * still to come, the punctuation before it. Null when there is none (CSS Pseudo-Elements 4, 2.3.1).
         */
        fun within(text: String): IntRange? {
            var at = 0
            while (at < text.length && isSpace(text[at])) at++
            if (at == text.length) return null
            val start = if (begun) 0 else at
            while (at < text.length) {
                val cp = codePointAt(text, at)
                if (!isPunctuation(cp) && !isSpace(text[at])) break
                at += charCount(cp)
            }
            if (at == text.length) {
                while (isSpace(text[at - 1])) at--
                begun = true
                return start until at
            }
            done = true
            at += charCount(codePointAt(text, at))
            while (at < text.length) {
                val cp = codePointAt(text, at)
                // The marks and joined signs of the letter, the vowels and final consonants of a jamo, and the punctuation after it.
                val mark = when (GeneralCategory.of(cp)) {
                    CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> true
                    CharCategory.START_PUNCTUATION, CharCategory.DASH_PUNCTUATION -> false
                    else -> cp == 0x200D || cp in 0x1160..0x11FF || isPunctuation(cp)
                }
                if (!mark) break
                at += charCount(cp)
            }
            return start until at
        }

        private fun isSpace(c: Char): Boolean = c.isWhitespace()

        private fun isPunctuation(cp: Int): Boolean = when (GeneralCategory.of(cp)) {
            CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
            CharCategory.OTHER_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.CONNECTOR_PUNCTUATION -> true
            else -> false
        }
    }

    /** Per-block inline-run accumulator with HTML whitespace collapsing. */
    private class Inline {
        private var runs = ArrayList<InlineRun>()
        private var pendingSpace = false
        private var pendingSpaceRun: InlineRun? = null
        // Whether the pending white space holds a segment break, and the character before it,
        // for the segment break rules of CSS Text 3, 4.1.3 (#834).
        private var pendingBreak = false
        private var lastCp = 0
        private var box: InlineBox? = null

        /** Whether the runs made now are inside an inline-block's box, which a nested one does not split (#840). */
        val inBox: Boolean get() = box != null

        /**
         * Runs made until [endBox] are inside [b], an inline-block's box, whose `vertical-align`
         * moves the whole box and not its text (#840).
         */
        fun beginBox(b: InlineBox): InlineBox? {
            val previous = box
            box = b
            return previous
        }

        /** The inline element around the text, when it sets the text apart (#1204, #1213). */
        var span: InlineSpan? = null
            private set

        /** Runs made until [endSpan] are in the inline element of [style], inside an element of [outer]. */
        fun beginSpan(style: ComputedStyle, outer: ComputedStyle): InlineSpan? {
            val previous = span
            if (setsApart(style, outer)) span = InlineSpan(style, previous)
            return previous
        }

        private fun setsApart(style: ComputedStyle, outer: ComputedStyle): Boolean =
            style.verticalAlign != CssVAlign.BASELINE || style.position == CssPosition.RELATIVE ||
                style.fontSizePt != outer.fontSizePt || style.lineHeightPt != outer.lineHeightPt

        /** Runs made until [endSpan] are in the text of an inline-block's box itself. */
        fun resetSpan(): InlineSpan? = span.also { span = null }

        fun endSpan(previous: InlineSpan?) { span = previous }

        /** Generated content of an element, inline in its text. */
        fun appendGenerated(pc: PseudoContent, outer: ComputedStyle) = within(pc.style, pc.firstLineStyle, outer) { appendText(pc.text, pc.style) }

        /** Runs [text] in an inline element of [style], which has the style [inLine] on a first line of its own style. */
        private inline fun within(style: ComputedStyle, inLine: ComputedStyle?, outer: ComputedStyle, text: () -> Unit) {
            beginFirstLine(style, inLine)
            val previous = beginSpan(style, outer)
            val previousInLine = beginSpanInLine(style, outer, false)
            val framed = beginFrame(style)
            text()
            if (framed) endFrame()
            endSpan(previous)
            spanInLine = previousInLine
            endFirstLine(style)
        }

        // On the first line of a block with a ::first-line, the style of each element around the
        // text, innermost last, next to the one it has elsewhere (#1188).
        private val firstLines = ArrayList<Pair<ComputedStyle, ComputedStyle?>>()

        /** [span] on the first line. */
        var spanInLine: InlineSpan? = null

        /** The text of an element of [style] has the style [inLine] on the first line. */
        fun beginFirstLine(style: ComputedStyle, inLine: ComputedStyle?) {
            if (inLine != null || firstLines.isNotEmpty()) firstLines += style to inLine
        }

        fun endFirstLine(style: ComputedStyle) {
            if (firstLines.lastOrNull()?.first === style) firstLines.removeAt(firstLines.lastIndex)
        }

        /** The first line has come. */
        fun endFirstLine() { firstLines.clear(); spanInLine = null }

        /** What an element of [style] around the text looks like on the first line, or null when it looks as it does elsewhere. */
        fun firstLineOf(style: ComputedStyle): ComputedStyle? = firstLines.lastOrNull { it.first === style }?.second

        /** [beginSpan] for the first line, or [resetSpan] with [reset]. */
        fun beginSpanInLine(style: ComputedStyle, outer: ComputedStyle, reset: Boolean): InlineSpan? {
            val previous = spanInLine
            if (reset) spanInLine = null
            else firstLineOf(style)?.let { if (setsApart(it, firstLineOf(outer) ?: outer)) spanInLine = InlineSpan(it, previous) }
            return previous
        }

        /** The first letter that the text here is to have, or null (#1188). */
        var letter: FirstLetter? = null

        /**
         * Text of an element of [style]. The first letter of the block, with the punctuation around it,
         * comes out of it with the style of `::first-letter`: a run of its own, or a float (CSS 2.1, 5.12.2).
         * [raw] starts at [origin] in the text of the element at hand, or is generated for -1.
         */
        fun appendText(raw: String, style: ComputedStyle, origin: Int = -1) {
            val first = letter
            if (first == null || first.done) return appendPlain(raw, style, origin)
            val part = first.within(raw) ?: return appendPlain(raw, style, origin)
            fun from(at: Int) = if (origin < 0) -1 else origin + at
            appendPlain(raw.substring(0, part.first), style, origin)
            val text = raw.substring(part.first, part.last + 1)
            val own = first.styleIn(style)
            val inLine = firstLineOf(style)?.let(first.styleIn)
            if (own.cssFloat == CssFloat.NONE) within(own, inLine, style) { appendPlain(text, own, from(part.first)) }
            else floatLetter(first, text, (inLine ?: own).copy(display = Display.BLOCK), from(part.first))
            appendPlain(raw.substring(part.last + 1), style, from(part.last + 1))
        }

        /** Puts [text], which starts at [origin] as in [appendText], in the box of [first], which floats at the start of the text. */
        private fun floatLetter(first: FirstLetter, text: String, style: ComputedStyle, origin: Int) {
            val origins = if (origin >= 0 && element != null) Origins(text.length) else null
            val shown = transformPre(text, style.textTransform, style.fullWidth, style.language) { at, count -> origins?.add(origin + at, count) }
            val run = makeRun(shown, style, origins).copy(span = null, firstLine = null, box = null, frame = null)
            if (first.runs.isEmpty()) {
                addAsides(listOf(BlockBox(style, listOf(TextBlockBox(style, first.runs)))))
                runs.last().aside?.spaceBefore = false
            }
            first.runs += run
            // The letter is text before what follows: a space there stands, and no new word starts.
            blockHasContent = true; pendingSpace = false; lastWasBreak = false; lastCp = 0
        }

        fun endBox(previous: InlineBox?) { box = previous }

        private var frame: InlineFrame? = null

        /** Runs made until [endFrame] are in the inline element of [style], when it paints a box or takes room beside its text; returns whether it does. */
        fun beginFrame(style: ComputedStyle, isLink: Boolean = false): Boolean {
            if (!InlineFrame.of(style)) return false
            frame = InlineFrame(boxOf(style, isLink), frame, span, box)
            return true
        }

        fun endFrame() {
            val ended = frame
            anchor()
            // The element that ends is empty. One around it that has had nothing else goes on.
            val at = ended?.anchoredAt ?: -1
            val start = runs.getOrNull(at)
            if (ended != null && start?.anchor == true && start.opensText && at >= anchorsFrom()) {
                val goesOn = generateSequence(ended.parent) { it.parent }.any { it.anchoredAt == at && it.hasSides }
                if (!goesOn) runs[at] = start.copy(opensText = false, firstLine = start.firstLine?.copy(opensText = false))
            }
            frame = ended?.parent
        }

        // Up to where [anchorsFrom] has looked, and what it found.
        private var anchorsSeen = 0
        private var anchorsStart = 0

        /** Where the places of empty elements at the end of the text start. */
        private fun anchorsFrom(): Int {
            if (anchorsSeen > runs.size) { anchorsSeen = 0; anchorsStart = 0 }
            var i = runs.size
            while (i > anchorsSeen && runs[i - 1].anchor) i--
            if (i > anchorsSeen) anchorsStart = i
            anchorsSeen = runs.size
            return anchorsStart
        }

        /**
         * Gives the elements that have had nothing yet a place in the text, for the sides beside it, when what comes
         * next is no letter: their end, white space or a line break (#1470).
         */
        private fun anchor() {
            val inner = frame?.takeIf { it.isFresh } ?: return
            if (generateSequence(inner) { it.parent }.takeWhile { it.isFresh }.none { it.hasSides }) return
            if (pendingSpace && blockHasContent && !lastWasBreak) {
                runs.add(pendingSpaceRun ?: makeRun(" ", inner.box.style))
                spaceStands = true
            }
            pendingSpace = false
            fun place(run: InlineRun) = run.copy(anchor = true, opensText = true, backgroundColor = null)
            for (f in generateSequence(inner) { it.parent }.takeWhile { it.isFresh }) f.anchoredAt = runs.size
            runs.add(place(makeRun("", inner.box.style)).let { it.copy(firstLine = it.firstLine?.let(::place)) })
            begun()
        }

        /** The elements around the text at hand have something in it. */
        private fun begun() {
            var f = frame
            while (f != null && f.isFresh) { f.isFresh = false; f = f.parent }
        }

        // Whether the last white space is a run already, with no text after it, so that more of it collapses into that.
        private var spaceStands = false

        /** The text up to here is a block of its own: the elements around it go on in the text after it, and have started with or without text before it. */
        fun splitFrames() {
            fun rest(f: InlineFrame): InlineFrame {
                f.ends = false
                return InlineFrame(f.box, f.parent?.let(::rest), f.span, f.inside, starts = false)
            }
            frame = frame?.let(::rest)
        }

        private var blockHasContent = false
        private var lastWasBreak = false
        // Active <ruby> group: runs made between beginRuby/endRuby carry the id +
        // reading so the layout can keep the base together and paint the reading.
        private var rubyGroup = -1
        private var rubyText: String? = null
        private var rubyShown: List<Boolean>? = null
        private var nextRubyId = 0

        fun beginRuby(reading: String?, shown: List<Boolean>?) {
            if (reading != null) { rubyGroup = nextRubyId++; rubyText = reading; rubyShown = shown }
        }

        fun endRuby() { rubyGroup = -1; rubyText = null }

        // The element whose text sets in one em down a column: each such element is a
        // composition of its own, a child that inherits the property included (#508).
        private val combineStack = ArrayDeque<Int>()
        private var combineGroup = -1
        private var nextCombineId = 0

        fun beginCombine(on: Boolean) { combineStack.addLast(combineGroup); combineGroup = if (on) nextCombineId++ else -1 }

        fun endCombine() { combineGroup = combineStack.removeLastOrNull() ?: -1 }

        // Active <a href>: nested anchors save/restore the enclosing target.
        private val linkStack = ArrayDeque<String?>()
        private var linkHref: String? = null

        fun beginLink(href: String) { linkStack.addLast(linkHref); linkHref = href }

        fun endLink() { linkHref = linkStack.removeLastOrNull() }

        // Active ssml:ph: the element's pronunciation, one instance per element (#39).
        private val speechStack = ArrayDeque<SpeechHint?>()
        private var speech: SpeechHint? = null

        fun beginSpeech(hint: SpeechHint) { speechStack.addLast(speech); speech = hint }

        fun endSpeech() { speech = speechStack.removeLastOrNull() }

        // The innermost element around the text, in a chapter that scripts run in (#41).
        private val elementStack = ArrayDeque<KiteXmlNode.Element?>()
        private var element: KiteXmlNode.Element? = null

        /** The box of the element that has just begun. */
        fun boxOf(style: ComputedStyle, isLink: Boolean): InlineBox = InlineBox(style, element, linkHref, isLink)

        fun beginElement(el: KiteXmlNode.Element) { elementStack.addLast(element); element = el }

        // The bidi scopes of the inline elements around the text, outermost first (#932).
        private var bidi: List<BidiScope> = emptyList()

        /** Opens the scope of an inline element whose `unicode-bidi` is not `normal`; true when it did. */
        fun beginBidi(style: ComputedStyle): Boolean {
            if (style.unicodeBidi == io.github.yuroyami.kitepdf.epub.css.UnicodeBidi.NORMAL) return false
            bidi = bidi + BidiScope(style.unicodeBidi, style.direction == io.github.yuroyami.kitepdf.epub.css.Direction.RTL)
            return true
        }

        fun endBidi() { bidi = bidi.dropLast(1) }

        fun endElement() { element = elementStack.removeLastOrNull() }

        // The ids of the elements around the text, one list per element, outermost first (#36).
        private val idStack = ArrayDeque<List<String>>()
        private var ids: List<String> = emptyList()

        fun beginIds(base: List<String>) { ids = base }

        fun beginId(id: String) { idStack.addLast(ids); ids = ids + id }

        fun endId() { ids = idStack.removeLastOrNull() ?: ids }

        /** The `<a href>` target in force, which a block lifted out of the link inherits. */
        val activeLink: String? get() = linkHref

        /** The ids of the inline elements since the last block, each with where in the text it starts (#1219). */
        private val marks = InlineMarks()

        fun mark(id: String) {
            // A space that waits belongs before what follows the mark, so it stands before the mark too.
            if (id.isNotBlank()) marks.add(id, runs, waiting = if (pendingSpace && blockHasContent && !lastWasBreak) 1 else 0)
        }

        fun takeMarks(beforeBlock: Boolean): List<Pair<String, Int>> = marks.take(runs, beforeBlock)

        /** Takes the ids and the pronunciation that the text at the end of [other] has, for a block that is lifted out of it (#1195). */
        fun follow(other: Inline) {
            ids = other.ids
            speech = other.speech
        }

        fun hasContent() = runs.any { it.text.isNotEmpty() || it.hardBreak || it.anchor }

        fun take(): List<InlineRun> {
            val r = runs; splitFrames(); runs = ArrayList(); reset(); return r
        }

        fun reset() {
            marks.clear()
            runs = ArrayList(); pendingSpace = false; pendingSpaceRun = null; blockHasContent = false; lastWasBreak = false
            pendingBreak = false; lastCp = 0; spaceStands = false
        }

        /**
         * Puts [boxes], which leave the flow, at this place of the text; the white space around them collapses as if they
         * were not there. White space that starts a line goes away, so it does not stand before a box (#1192).
         */
        fun addAsides(boxes: List<LayoutBox>) {
            for (b in boxes) {
                b.spaceBefore = pendingSpace && blockHasContent && !lastWasBreak
                runs.add(InlineRun("", fontSizePt = 0.0, aside = b, frame = frame))
            }
        }

        /** The boxes of [addAsides] since the last text, when no text came. */
        fun takeAsides(): List<LayoutBox> = runs.mapNotNull { it.aside }

        fun addBreak(clear: CssClear = CssClear.NONE) {
            letter?.done = true
            anchor()
            spaceStands = false
            runs.add(InlineRun("", fontSizePt = 0.0, hardBreak = true, clear = clear))
            pendingSpace = false; lastWasBreak = true; lastCp = 0
        }

        /** A `<wbr>`, where the line can break also in text that does not wrap (HTML, 4.5.28). */
        fun addWordBreak(style: ComputedStyle) {
            val run = makeRun("", style)
            runs.add(run.copy(wordBreak = true, firstLine = run.firstLine?.copy(wordBreak = true)))
        }

        /** A `<math>` element: one U+FFFC run carrying the formula (#32). */
        fun addMath(math: MathRoot, style: ComputedStyle, id: String? = null) {
            if (pendingSpace && blockHasContent && !lastWasBreak) {
                runs.add(pendingSpaceRun ?: makeRun(" ", style))
            }
            begun()
            pendingSpace = false; spaceStands = false; lastWasBreak = false; blockHasContent = true; lastCp = 0
            letter?.done = true
            runs.add(makeRun("\uFFFC", style).let { it.copy(math = math, firstLine = null, ids = if (id.isNullOrBlank()) it.ids else it.ids + id) })
        }

        /** An inline-block that holds blocks: one U+FFFC run carrying its block formatting context, which the layout places as one cell (#840). */
        fun addBlock(box: BlockBox, style: ComputedStyle) {
            if (pendingSpace && blockHasContent && !lastWasBreak) {
                runs.add(pendingSpaceRun ?: makeRun(" ", style))
            }
            begun()
            pendingSpace = false; spaceStands = false; lastWasBreak = false; blockHasContent = true; lastCp = 0
            letter?.done = true
            runs.add(makeRun("￼", style).copy(block = box, firstLine = null))
        }

        /**
         * An inline picture in an element of [style]: one U+FFFC run that carries it. [element] is
         * the `<img>`, `<svg>` or `<canvas>` itself, in a chapter that scripts run in (#41).
         */
        fun addImage(picture: ImageBox, style: ComputedStyle, alt: String?, element: KiteXmlNode.Element?) {
            if (pendingSpace && blockHasContent && !lastWasBreak) {
                runs.add(pendingSpaceRun ?: makeRun(" ", style))
            }
            begun()
            pendingSpace = false; spaceStands = false; lastWasBreak = false; blockHasContent = true; lastCp = 0
            letter?.done = true
            runs.add(
                makeRun("￼", style).copy(
                    picture = picture, firstLine = null, imageAlt = alt, visible = picture.style.visible, element = element ?: this.element,
                ),
            )
        }

        /** Adds [raw], which starts at [origin] in the text of the element at hand, or is generated for -1. */
        private fun appendPlain(raw: String, style: ComputedStyle, origin: Int) {
            if (raw.isEmpty()) return
            val origins = if (origin >= 0 && element != null) Origins(raw.length) else null
            if (style.whiteSpace == WhiteSpaceMode.PRE || style.whiteSpace == WhiteSpaceMode.PRE_WRAP || style.whiteSpace == WhiteSpaceMode.PRE_LINE) {
                val places = if (origins != null && style.whiteSpace == WhiteSpaceMode.PRE_LINE) Origins(raw.length) else null
                val kept = if (style.whiteSpace == WhiteSpaceMode.PRE_LINE) collapsePreLine(raw, lineStart = !blockHasContent || lastWasBreak, places) else raw
                if (kept.isEmpty()) return
                val text = transformPre(kept, style.textTransform, style.fullWidth, style.language) { at, count ->
                    origins?.add(origin + (places?.get(at) ?: at), count)
                }
                runs.add(makeRun(text, style, origins))
                begun()
                spaceStands = false; blockHasContent = true; pendingSpace = false; lastWasBreak = false
                return
            }
            val b = StringBuilder(raw.length)
            val sigmas = ArrayList<Int>(0)
            var at = 0
            while (at < raw.length) {
                val from = at
                val cp = codePointAt(raw, at)
                at += charCount(cp)
                if (collapsible(cp)) {
                    if (b.isEmpty()) runs.lastOrNull()?.aside?.spaceAfter = true
                    if (b.isEmpty()) anchor()
                    if (spaceStands) continue
                    if (!pendingSpace) { pendingSpaceRun = makeRun(" ", style); pendingBreak = false }
                    pendingSpace = true
                    if (cp == '\n'.code || cp == '\r'.code) pendingBreak = true
                } else {
                    // CSS Text 3, 4.1.3: a segment break between two East Asian wide characters,
                    // neither Hangul, goes away instead of becoming a space (#834).
                    if (pendingSpace && pendingBreak && eastAsianNoSpace(lastCp) && eastAsianNoSpace(cp)) pendingSpace = false
                    lastCp = cp
                    // Word boundary BEFORE consuming pendingSpace: capitalize needs it,
                    // and it must survive across appendText calls (runs split mid-word).
                    val boundary = pendingSpace || spaceStands || !blockHasContent || lastWasBreak
                    if (pendingSpace && blockHasContent && !lastWasBreak) {
                        // A space between two elements paints with the element that holds
                        // it, so it needs a run of its own only when its lines or background
                        // differ from the text after it. Otherwise it joins that text, which
                        // keeps the line height and the copied space unchanged (#259).
                        val space = pendingSpaceRun
                        if (b.isEmpty() && space != null && !samePaint(space, makeRun("", style))) runs.add(space)
                        else { b.append(' '); origins?.add(-1, 1) }
                    }
                    pendingSpace = false; lastWasBreak = false; spaceStands = false
                    begun()
                    if (cp == CAPITAL_SIGMA && style.textTransform == TextTransform.LOWERCASE) sigmas.add(b.length)
                    val shown = transform(cp, style.textTransform, style.fullWidth, boundary, style.language)
                    b.append(shown); blockHasContent = true
                    origins?.add(origin + from, codePointCount(shown))
                }
            }
            finalSigmas(b, sigmas)
            if (b.isNotEmpty()) runs.add(makeRun(b.toString(), style, origins))
        }

        /** A growing list of numbers for [InlineRun.origins]. */
        private class Origins(room: Int) {
            private var list = IntArray(room)
            private var size = 0

            fun add(origin: Int, count: Int) {
                if (size + count > list.size) list = list.copyOf(maxOf(size + count, list.size * 2))
                repeat(count) { list[size++] = origin }
            }

            operator fun get(at: Int): Int = list[at]

            fun toArray(): IntArray = if (size == list.size) list else list.copyOf(size)
        }

        /**
         * Where [b] holds a lowered capital sigma, at [at]: one that ends a word after a letter is
         * the final form ς (Unicode, 3.13, Final_Sigma; CSS Text 3, 2.1.1; #873).
         */
        private fun finalSigmas(b: StringBuilder, at: List<Int>) {
            for (i in at) {
                val before = i > 0 && b[i - 1].isLetter()
                val after = i + 1 < b.length && b[i + 1].isLetter()
                if (before && !after) b[i] = '\u03C2'
            }
        }

        /**
         * The case of [cp] that [tt] asks for, by the full mappings and those of [language], so a
         * letter outside the BMP changes too (#322) and `ß` becomes `SS` (#873), then its
         * full-width form when [wide] asks for it (#508).
         */
        private fun transform(cp: Int, tt: TextTransform, wide: Boolean, wordBoundary: Boolean, language: String?): String {
            val cased = when (tt) {
                TextTransform.NONE -> null
                TextTransform.UPPERCASE -> CaseMapping.uppercaseFull(cp, language)
                TextTransform.LOWERCASE -> CaseMapping.lowercaseFull(cp, language)
                TextTransform.CAPITALIZE -> if (wordBoundary) CaseMapping.titlecaseFull(cp, language) else null
            }
            if (cased == null) return if (wide) codePointText(FullWidth.of(cp)) else codePointText(cp)
            if (!wide) return cased
            val sb = StringBuilder(cased.length)
            var k = 0
            while (k < cased.length) {
                val c = codePointAt(cased, k)
                k += charCount(c)
                appendCodePoint(sb, FullWidth.of(c))
            }
            return sb.toString()
        }

        private fun codePointText(cp: Int): String = StringBuilder(2).also { appendCodePoint(it, cp) }.toString()

        /**
         * True for white space that collapses: U+0020, the tab and the line breaks (CSS Text 3,
         * 4.1.1). A no-break space, an ideographic space and the other space separators keep
         * their width wherever they stand (#577).
         */
        private fun collapsible(cp: Int): Boolean =
            cp < 0x10000 && cp.toChar().isWhitespace() && (cp == 0x20 || cp.toChar().category != CharCategory.SPACE_SEPARATOR)

        /**
         * `white-space: pre-line` keeps only the segment breaks: a run of spaces and tabs collapses
         * to one space, and the spaces next to a break or at the start of a line go (CSS Text 3,
         * 4.1.1 and 4.1.2; #846). [places] takes where each kept char was.
         */
        private fun collapsePreLine(raw: String, lineStart: Boolean, places: Origins? = null): String {
            val sb = StringBuilder(raw.length)
            var atLineStart = lineStart
            var pending = false
            for ((at, ch) in raw.withIndex()) {
                when (ch) {
                    ' ', '\t' -> pending = true
                    '\n' -> { sb.append('\n'); places?.add(at, 1); pending = false; atLineStart = true }
                    '\r' -> {}
                    else -> {
                        if (pending && !atLineStart) { sb.append(' '); places?.add(at, 1) }
                        sb.append(ch); places?.add(at, 1); pending = false; atLineStart = false
                    }
                }
            }
            if (pending && !atLineStart) { sb.append(' '); places?.add(raw.length - 1, 1) }
            return sb.toString()
        }

        /** Transform preserved-whitespace text: word boundaries follow whitespace. [placed] hears of each char of [raw] and how many code points it became. */
        private inline fun transformPre(raw: String, tt: TextTransform, wide: Boolean, language: String?, placed: (at: Int, count: Int) -> Unit): String {
            val sb = StringBuilder(raw.length)
            val sigmas = ArrayList<Int>(0)
            var boundary = true
            var at = 0
            while (at < raw.length) {
                val from = at
                val cp = codePointAt(raw, at)
                at += charCount(cp)
                if (cp == CAPITAL_SIGMA && tt == TextTransform.LOWERCASE) sigmas.add(sb.length)
                val shown = transform(cp, tt, wide, boundary, language)
                sb.append(shown)
                placed(from, codePointCount(shown))
                boundary = cp < 0x10000 && cp.toChar().isWhitespace()
            }
            finalSigmas(sb, sigmas)
            return sb.toString()
        }

        // A space outside a composition stays out of it, and one outside a nowrap run stays a
        // place to break (#845).
        private fun samePaint(a: InlineRun, b: InlineRun): Boolean =
            a.underline == b.underline && a.lineThrough == b.lineThrough && a.overline == b.overline && a.backgroundColor == b.backgroundColor &&
                a.box === b.box && a.frame === b.frame && a.visible == b.visible &&
                a.combineGroup == b.combineGroup && a.noWrap == b.noWrap &&
                // A space outside an element's bidi scope stays out of it, as its order there differs (#932).
                a.bidi == b.bidi

        private fun makeRun(text: String, style: ComputedStyle, origins: Origins? = null): InlineRun {
            val run = makeRun(text, style, span, null, origins)
            val inLine = firstLineOf(style) ?: return run
            return run.copy(firstLine = makeRun(inLineText(text, inLine), inLine, spanInLine, firstLines.first().second?.backgroundColor, origins))
        }

        /** [text] with the case that the first line gives it. The case that makes two letters of one stays out, so that both texts count alike. */
        private fun inLineText(text: String, style: ComputedStyle): String {
            if (style.textTransform != TextTransform.UPPERCASE && style.textTransform != TextTransform.LOWERCASE) return text
            val sb = StringBuilder(text.length)
            var at = 0
            while (at < text.length) {
                val cp = codePointAt(text, at)
                at += charCount(cp)
                appendCodePoint(sb, if (style.textTransform == TextTransform.UPPERCASE) CaseMapping.uppercase(cp) else CaseMapping.lowercase(cp))
            }
            return sb.toString()
        }

        private fun makeRun(text: String, style: ComputedStyle, span: InlineSpan?, backgroundColor: CssColor?, origins: Origins?) = InlineRun(
            text = text, fontSizePt = style.fontSizePt,
            bold = style.bold, fontWeight = style.fontWeight, italic = style.italic, family = style.fontFamily,
            span = span,
            color = style.color, colorAlpha = style.colorAlpha, visible = style.visible, underline = style.underline,
            fontFamilyNames = style.fontFamilyNames,
            rubyGroup = rubyGroup, rubyText = rubyText, rubyShown = rubyShown,
            href = linkHref,
            speech = speech,
            ids = ids,
            element = element,
            origins = origins?.toArray(),
            bidi = bidi,
            letterSpacingPt = style.letterSpacingPt, wordSpacingPt = style.wordSpacingPt,
            smallCaps = style.smallCaps, synthesis = style.synthesis,
            // Both break only where white space lets a line wrap, which nowrap does not (CSS Text 3, 5.5; #845).
            overflowWrap = (style.overflowWrap || style.wordBreak == WordBreak.BREAK_WORD) && style.whiteSpace != WhiteSpaceMode.NOWRAP,
            breakAll = style.wordBreak == WordBreak.BREAK_ALL && style.whiteSpace != WhiteSpaceMode.NOWRAP,
            keepAll = style.wordBreak == WordBreak.KEEP_ALL,
            // No line breaks inside an inline-block's box, which is one unit (#840).
            noWrap = style.whiteSpace == WhiteSpaceMode.NOWRAP || box != null,
            tabSpaces = style.tabSpaces,
            tabLengthPt = style.tabLengthPt,
            language = style.language,
            lineBreak = style.lineBreak,
            textOrientation = style.textOrientation,
            lineThrough = style.lineThrough,
            overline = style.overline,
            emphasis = emphasisOf(style),
            combineGroup = combineGroup,
            // The box of the element paints its background (#840, #1466), but not the one that a first line gives it.
            backgroundColor = style.backgroundColor.takeIf { style.display == Display.INLINE && style.backgroundColor != frame?.box?.background } ?: backgroundColor,
            box = box,
            frame = frame,
        )
    }

    /** The `::first-letter` of the block [el], or null when no rule has one (#1188). */
    private fun firstLetterOf(el: KiteXmlNode.Element, ancestors: List<KiteXmlNode.Element>): FirstLetter? =
        resolver.fragmentRules(el, ancestors, PseudoSide.FIRST_LETTER)?.let { rules -> FirstLetter { resolver.fragmentStyle(rules, it) } }

    /** A display formula: a block of its own, the formula centred on its line (#32). */
    private fun mathBlock(math: MathRoot, cs: ComputedStyle, around: Inline, id: String?): BlockBox {
        val inl = Inline().also { it.follow(around) }
        inl.addMath(MathRoot(math.body, display = true, alt = math.alt), cs, id)
        // Half an em above and below, as a reading system sets display math apart, unless the book
        // sets more. A text block has no margins of its own, so a block around it holds them.
        val room = cs.fontSizePt * 0.5
        val block = cs.copy(display = Display.BLOCK, marginTopPt = maxOf(cs.marginTopPt, room), marginBottomPt = maxOf(cs.marginBottomPt, room))
        return BlockBox(block, listOf(TextBlockBox(cs.copy(display = Display.BLOCK, textAlign = TextAlign.CENTER), inl.take())))
    }

    private fun marker(style: ComputedStyle, ordinal: Int): String? = when (style.listType) {
        ListType.NONE -> null
        ListType.DISC -> "•"
        ListType.CIRCLE -> "◦"
        ListType.SQUARE -> "▪"
        ListType.DECIMAL -> "$ordinal."
        ListType.LOWER_ROMAN -> roman(ordinal).lowercase() + "."
        ListType.UPPER_ROMAN -> roman(ordinal) + "."
        ListType.LOWER_ALPHA -> alpha(ordinal).lowercase() + "."
        ListType.UPPER_ALPHA -> alpha(ordinal) + "."
    }

    private fun roman(n: Int): String = io.github.yuroyami.kitepdf.epub.css.CounterStyles.roman(n)

    private fun alpha(n: Int): String = io.github.yuroyami.kitepdf.epub.css.CounterStyles.alpha(n)

    private companion object {
        const val CAPITAL_SIGMA = 0x3A3
        val WHITESPACE = Regex("[ \\t\\n\\u000B\\u000C\\r]+")
    }
}

/**
 * An `<a href>` as the layout stores it: `zipPath#fragment` for a place in the book,
 * and the href itself for an external URL. [docPath] is the document the link sits in,
 * and [resolveHref] resolves a relative path against that document's folder.
 */
internal fun resolveLinkHref(href: String, docPath: String, resolveHref: (String) -> String): String {
    val h = href.trim()
    if (URI_SCHEME.containsMatchIn(h)) return h
    val path = h.substringBefore('#')
    val frag = h.substringAfter('#', "")
    val resolved = if (path.isEmpty()) docPath else resolveHref(path)
    return if (frag.isEmpty()) resolved else "$resolved#$frag"
}

/**
 * The address of the picture that an `<img>`, or an `<image>` of SVG, shows. An `<img>` with a `srcset`
 * and no `src` shows the first candidate of it (HTML, 4.8.4.3.7), since each is the same picture (#1200).
 */
internal fun pictureAddress(el: KiteXmlNode.Element): String? =
    el.attrs["src"] ?: el.attrs["href"] ?: el.attrs["xlink:href"]
        ?: el.attrs["srcset"]?.trimStart { it.isWhitespace() || it == ',' }?.takeWhile { !it.isWhitespace() }?.trimEnd(',')?.takeIf { it.isNotEmpty() }

/** A URI scheme prefix (`https:`, `mailto:`, ...): the href is external. */
private val URI_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

/**
 * Whether [challenger] shows instead of [holder] where two collapsed borders meet
 * (CSS 2.1, 17.6.2.1). `hidden` wins over everything, and `none` loses to everything.
 * Then the wider border wins, then the style listed first in [BorderStyle]. A full tie
 * leaves [holder], which is the border above or to the left, or the cell's own border
 * against the table's.
 */
internal fun collapsedWins(challenger: Edge, holder: Edge): Boolean = when {
    holder.style == BorderStyle.HIDDEN -> false
    challenger.style == BorderStyle.HIDDEN -> true
    !challenger.visible -> false
    !holder.visible -> true
    challenger.width != holder.width -> challenger.width > holder.width
    else -> challenger.style.ordinal < holder.style.ordinal
}

/** A media source with a scheme, such as https, which stays a URL instead of a zip path. */
private val MEDIA_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

/** The emphasis marks [style] puts over its text, or null when it puts none (CSS Text Decoration 3, 3, #508). */
private fun emphasisOf(style: ComputedStyle): Emphasis? =
    style.emphasisStyle?.let { Emphasis(it, style.emphasisColor, style.emphasisPosition) }

/** Whether [el] marks where a page of the print edition starts (EPUB 3 Structural Semantics Vocabulary, `pagebreak`). */
private fun isPageMark(el: KiteXmlNode.Element): Boolean =
    "pagebreak" in el.attrs["type"].orEmpty().split(' ') || "doc-pagebreak" in el.attrs["role"].orEmpty().split(' ')

/** Whether [href] names an HTML or XHTML document by its extension. */
internal fun isDocumentPath(href: String): Boolean {
    val path = href.substringBefore('#').substringBefore('?').lowercase()
    return path.endsWith(".xhtml") || path.endsWith(".html") || path.endsWith(".htm") || path.endsWith(".xht")
}

/** The largest colspan, and span of col and colgroup, HTML counts (4.9.11, 4.9.3, #986). */
private const val MAX_COLSPAN = 1000

/** The largest rowspan HTML counts (4.9.11, #986). */
private const val MAX_ROWSPAN = 65534

/** The most grid slots the spanning cells of one table may cover. */
private const val MAX_GRID_SLOTS = 1_000_000L
