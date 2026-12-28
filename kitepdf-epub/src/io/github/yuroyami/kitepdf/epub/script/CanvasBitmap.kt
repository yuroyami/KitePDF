package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.KitePath.Segment
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.abs
import kotlin.math.roundToLong

/** One clip of a context, a path in canvas pixels and its fill rule. A clip region is a list of them, intersected. */
internal class CanvasClip(val path: KitePath, val evenOdd: Boolean)

/**
 * What a canvas shows, kept as SVG that the page paints as it paints an inline `<svg>` (#501).
 *
 * Drawings go into chunks. An erase, which `clearRect` and `destination-out` make, goes into a
 * list of erasers instead of wrapping what came before, and each chunk is masked once by every
 * eraser after it. So a script that clears part of the canvas on each frame never nests the tree
 * deeper. A composite operation that needs what is already drawn as an image folds the chunks
 * into one group first.
 *
 * The operations that fold nest the content one step deeper each time, and the SVG painter draws
 * nothing past a depth of its own. [depth] counts the steps, so that [CanvasContext] turns the
 * content into pixels before it gets that deep (#1245). [clipImage] draws the area that many clips
 * leave as an image, and answers its href.
 *
 * After that the content is one image and what a script draws over it. A composite operation then
 * works on the pixels themselves, so [replaceWith] takes a function that makes the image, and calls
 * it only when the content is read as SVG or drawn on.
 *
 * A canvas also becomes one image when its list gets long, since each paint draws all of it again.
 * [weight] counts the list, and [frames] how often it was shown and then drawn on, so that a
 * drawing made once stays shapes for longer than an animation that never clears the canvas.
 *
 * An element is never changed once a snapshot holds it, so the layout may keep a snapshot while a
 * script goes on drawing.
 */
internal class CanvasBitmap(var width: Int, var height: Int, private val clipImage: (List<CanvasClip>) -> String) {

    private class Chunk(val items: ArrayList<KiteXmlNode.Element>, val erasersFrom: Int)

    private var defs = ArrayList<KiteXmlNode.Element>()
    private var chunks = ArrayList<Chunk>()
    private var erasers = ArrayList<KiteXmlNode.Element>()
    private var openGroup: KiteXmlNode.Element? = null
    private var openClip: List<CanvasClip>? = null
    private val clipIds = HashMap<CanvasClip, String>()
    private var nextId = 0
    private var blends = false

    /** Makes the image that is the whole content, until something needs it. */
    private var late: (() -> String)? = null

    /** Whether the content is an image, which `clear` ends, and not only shapes. */
    var isPixels: Boolean = false
        private set

    /** How deep each definition is, by its id, with what it refers to. */
    private val defDepths = HashMap<String, Int>()
    private val clipMasks = HashMap<CanvasClip, String>()

    /** How deep the content nests, through the definitions that it refers to. */
    var depth: Int = 0
        private set

    /**
     * What the content costs to paint and to hold: one for each element, one more for each
     * [WEIGHT_CHARS] characters of its attributes, one for each eraser in each mask, and one for
     * each [WEIGHT_PIXELS] pixels of a canvas image, once for each image.
     */
    val weight: Int get() = (drawn + defined + pictured + chunks.size.toLong() * erasers.size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /** About how many bytes the shapes hold. The pixels are the host's. */
    val bytes: Long get() = (drawn + defined) * WEIGHT_BYTES

    /** What the drawings and the erasers weigh, and what the definitions do. */
    private var drawn = 0L
    private var defined = 0L

    /** What the canvas images weigh, and the hrefs of those that count in it. */
    private var pictured = 0L
    private val pictures = HashSet<String>()

    /** Whether the content has text, which some hosts cannot draw into pixels. */
    var hasText: Boolean = false
        private set

    /** How often the content was shown or read as pixels, after a change, since the canvas was last blank or one image. */
    var frames: Int = 0
        private set
    private var shownVersion = -1

    /** Moves on every change, so the page knows to paint the canvas again. */
    var version: Int = 0
        private set

    /** Whether [replaceWith] has an image that nothing asked for yet. */
    val isLate: Boolean get() = late != null

    /** [weight] after the last [flattenRuns]. */
    private var weightOfRuns = 0

    /** Whether so much was drawn since the last [flattenRuns] that another one can pay. */
    val hasNewRuns: Boolean get() = weight > 2 * weightOfRuns

    /** Whether the content is several images the size of this canvas, which is large, so that one of all takes less. */
    val hasManyLargeImages: Boolean get() = width.toLong() * height >= LARGE_PIXELS && holdsImages(MAX_LARGE_IMAGES)

    /** Whether the images in the content have more pixels than [count] images the size of this canvas. */
    fun holdsImages(count: Int): Boolean = pictured > count * (width.toLong() * height / WEIGHT_PIXELS)

    /** Whether no pixel lets the page through, as after an opaque fill of all of it. False when that is not known. */
    var isOpaque: Boolean = false

    val isBlank: Boolean get() = chunks.isEmpty() && late == null

    /** A fresh id inside this canvas. */
    fun id(): String = "k${nextId++}"

    /** Adds [el] to the definitions under a fresh id, and answers the id. */
    fun define(el: KiteXmlNode.Element): String {
        val id = id()
        el.attrs = el.attrs + ("id" to id)
        defs.add(el)
        defDepths[id] = depthOf(el)
        defined += weightOf(el)
        look(el)
        return id
    }

    /** Notes the text and the canvas images of [el], which is new here. */
    private fun look(el: KiteXmlNode.Element) {
        if (el.tag == "text") hasText = true
        if (el.tag == "image") el.attrs["href"]?.takeIf { it.startsWith(CanvasImages.SCHEME) && pictures.add(it) }?.let {
            val pixels = (el.attrs["width"]?.toDoubleOrNull() ?: 0.0) * (el.attrs["height"]?.toDoubleOrNull() ?: 0.0)
            pictured += (pixels / WEIGHT_PIXELS).toLong()
        }
        for (c in el.children) if (c is KiteXmlNode.Element) look(c)
    }

    /** Wipes the canvas, as setting its size or `clearRect` over all of it does. */
    fun clear() {
        defs = ArrayList()
        chunks = ArrayList()
        erasers = ArrayList()
        openGroup = null
        openClip = null
        clipIds.clear()
        clipMasks.clear()
        defDepths.clear()
        depth = 0
        late = null
        isPixels = false
        isOpaque = false
        blends = false
        drawn = 0
        defined = 0
        pictured = 0
        pictures.clear()
        hasText = false
        frames = 0
        weightOfRuns = 0
        version++
    }

    /** Whether to draw inside [clip] makes an image of the area it leaves first. */
    fun masksWithImage(clip: List<CanvasClip>): Boolean = clip.size > MAX_CLIPS && clip.last() !in clipMasks

    /**
     * Makes each long run of drawings without text one image, and leaves the texts, and what blends with
     * the drawings under it, as they are. [draw] draws a run, which comes as an `<svg>`, and answers the
     * href of its image, or null to leave it.
     */
    fun flattenRuns(draw: (KiteXmlNode.Element) -> String?) {
        settle()
        openGroup = null
        openClip = null
        // An image must weigh much less than what it replaces.
        val least = maxOf(MIN_RUN_WEIGHT, 2 * (width.toLong() * height / WEIGHT_PIXELS))
        val byId = defs.associateBy { it.attrs["id"] }
        val ownPlaces = HashMap<String, Boolean>()
        fun hasOwnPlace(el: KiteXmlNode.Element): Boolean = el.tag == "text" || "mix-blend-mode" in el.attrs["style"].orEmpty() ||
            el.children.any { it is KiteXmlNode.Element && hasOwnPlace(it) } ||
            // A composite operation moves what it works on into the definitions.
            el.attrs.any { (name, value) ->
                val id = referenceIn(name, value)
                id != null && (ownPlaces[id] ?: (byId[id]?.let(::hasOwnPlace) == true).also { ownPlaces[id] = it })
            }
        fun thinned(items: List<KiteXmlNode>): List<KiteXmlNode> {
            val out = ArrayList<KiteXmlNode>()
            val run = ArrayList<KiteXmlNode.Element>()
            fun end() {
                val href = if (run.sumOf { weightOf(it) } <= least) null else draw(alone(element("g").also { it.children.addAll(run) }))
                if (href == null) out.addAll(run) else out.add(imageOf(href))
                run.clear()
            }
            for (item in items) {
                if (item is KiteXmlNode.Element && !hasOwnPlace(item)) { run.add(item); continue }
                end()
                // The groups of a clip hold what a script drew in it.
                val isClip = item is KiteXmlNode.Element && item.tag == "g" && item.attrs.keys.all { it == "clip-path" || it == "mask" }
                out.add(if (isClip) KiteXmlNode.Element("g", (item as KiteXmlNode.Element).attrs).also { it.children.addAll(thinned(item.children)) } else item)
            }
            end()
            return out
        }
        chunks = chunks.mapTo(ArrayList()) { chunk -> Chunk(thinned(chunk.items).mapTo(ArrayList()) { it as KiteXmlNode.Element }, chunk.erasersFrom) }
        dropUnusedDefs()
        // Everything counts anew.
        drawn = chunks.sumOf { c -> c.items.sumOf { weightOf(it) } } + erasers.sumOf { weightOf(it) }
        defined = defs.sumOf { weightOf(it) }
        pictured = 0
        pictures.clear()
        hasText = false
        for (el in defs) look(el)
        for (c in chunks) c.items.forEach(::look)
        erasers.forEach(::look)
        weightOfRuns = weight
        version++
    }

    /** Forgets the definitions that no drawing refers to any more. */
    private fun dropUnusedDefs() {
        val byId = defs.associateBy { it.attrs["id"] }
        val used = HashSet<String>()
        val open = ArrayList<KiteXmlNode.Element>()
        for (c in chunks) open.addAll(c.items)
        open.addAll(erasers)
        while (open.isNotEmpty()) {
            val el = open.removeAt(open.lastIndex)
            for (c in el.children) if (c is KiteXmlNode.Element) open.add(c)
            for ((name, value) in el.attrs) {
                val id = referenceIn(name, value) ?: continue
                if (used.add(id)) byId[id]?.let(open::add)
            }
        }
        defs = defs.filterTo(ArrayList()) { it.attrs["id"] in used }
        clipIds.values.retainAll(used)
        clipMasks.values.retainAll(used)
    }

    /** The id that the attribute [name] with [value] refers to, or null. */
    private fun referenceIn(name: String, value: String): String? = when {
        name == "href" && value.startsWith("#") -> value.substring(1)
        "url(#" in value -> value.substringAfter("url(#").substringBefore(')')
        else -> null
    }

    /** The image [href] over the whole canvas. */
    private fun imageOf(href: String): KiteXmlNode.Element = element(
        "image", "href" to href, "x" to "0", "y" to "0", "width" to "$width", "height" to "$height", "preserveAspectRatio" to "none",
    )

    /**
     * Replaces everything with an image that covers the canvas pixel for pixel, as `putImageData`
     * leaves it (#610). [image] makes it and answers its href, at the latest when the next drawing comes.
     */
    fun replaceWith(image: () -> String) {
        clear()
        late = image
        isPixels = true
    }

    /** Puts the image of [replaceWith] into the content, under what is drawn next. */
    private fun settle() {
        val href = (late ?: return)()
        late = null
        chunks.add(Chunk(arrayListOf(imageOf(href)), erasers.size))
        depth = 1
    }

    /** [el] on a canvas of its own with the definitions of this one, to draw it alone. */
    fun alone(el: KiteXmlNode.Element): KiteXmlNode.Element = root().also { svg ->
        svg.children.add(element("defs").also { it.children.addAll(defs) })
        svg.children.add(el)
    }

    /** Adds to [out] the href of each `<image>` of this canvas that names a canvas image. */
    fun canvasImages(out: MutableSet<String>) {
        for (el in defs) imagesIn(el, out)
        for (chunk in chunks) for (el in chunk.items) imagesIn(el, out)
        for (el in erasers) imagesIn(el, out)
    }

    /** Notes that a drawing blends with what is under it, so the canvas paints as an isolated group. */
    fun noteBlend() { blends = true }

    /** How deep [el] nests, itself included, through the definitions that it refers to. */
    private fun depthOf(el: KiteXmlNode.Element): Int {
        // Another canvas drawn here brings its own definitions, which come before what uses them.
        if (el.tag == "defs") {
            for (d in el.children) if (d is KiteXmlNode.Element) d.attrs["id"]?.let { defDepths[it] = depthOf(d) }
            return 0
        }
        var deepest = 0
        for (c in el.children) if (c is KiteXmlNode.Element) deepest = maxOf(deepest, depthOf(c))
        for ((name, value) in el.attrs) {
            val id = referenceIn(name, value) ?: continue
            deepest = maxOf(deepest, defDepths[id] ?: 0)
        }
        return deepest + 1
    }

    /** Draws [el] over what is there, inside [clip]. */
    fun draw(el: KiteXmlNode.Element, clip: List<CanvasClip>) {
        settle()
        val chunk = chunks.lastOrNull()?.takeIf { it.erasersFrom == erasers.size }
            ?: Chunk(ArrayList(), erasers.size).also { chunks.add(it); openGroup = null; openClip = null }
        if (clip.isEmpty()) {
            chunk.items.add(el)
            openGroup = null
            openClip = null
        } else if (clip === openClip && openGroup != null) {
            openGroup!!.children.add(el)
        } else if (clip.size > MAX_CLIPS) {
            val g = maskedByClips(clip)
            g.children.add(el)
            chunk.items.add(g)
            openGroup = g
            openClip = clip
        } else {
            var outer: KiteXmlNode.Element? = null
            var inner: KiteXmlNode.Element? = null
            for (c in clip) {
                val g = element("g", "clip-path" to "url(#${clipId(c)})")
                if (inner == null) outer = g else inner.children.add(g)
                inner = g
            }
            inner!!.children.add(el)
            chunk.items.add(outer!!)
            openGroup = inner
            openClip = clip
        }
        depth = maxOf(depth, depthOf(el) + clip.size.coerceAtMost(MAX_CLIPS))
        drawn += weightOf(el)
        look(el)
        version++
    }

    /** Draws [el] under everything already drawn, as `destination-over` does. */
    fun drawUnder(el: KiteXmlNode.Element, clip: List<CanvasClip>) {
        val all = fold()
        chunks = ArrayList()
        erasers = ArrayList()
        depth = 0
        draw(el, clip)
        if (all != null) draw(all, emptyList())
    }

    /**
     * Takes away what [silhouette] covers, by its alpha: [silhouette] is black where it erases, so
     * a mask of white with it on top keeps the rest (`destination-out`, `clearRect`).
     */
    fun erase(silhouette: KiteXmlNode.Element, clip: List<CanvasClip>) {
        isOpaque = false
        settle()
        if (chunks.isEmpty()) return
        val eraser = wrapClip(silhouette, clip)
        erasers.add(eraser)
        drawn += weightOf(eraser)
        look(eraser)
        // The mask around the content that it erases is one step more.
        depth = maxOf(depth, depthOf(eraser)) + if (erasers.size == 1) 1 else 0
        openGroup = null
        openClip = null
        version++
    }

    /**
     * Replaces the whole content with what [compose] builds from it, for the composite operations
     * that read the canvas as an image. [compose] gets the content folded into one group, or null
     * when the canvas is blank, and answers the new content.
     */
    fun recompose(compose: (KiteXmlNode.Element?) -> KiteXmlNode.Element?) {
        isOpaque = false
        val all = fold()
        chunks = ArrayList()
        erasers = ArrayList()
        openGroup = null
        openClip = null
        depth = 0
        compose(all)?.let { draw(it, emptyList()) }
        version++
    }

    /** Wraps [el] in one group for each clip of [clip]. */
    fun wrapClip(el: KiteXmlNode.Element, clip: List<CanvasClip>): KiteXmlNode.Element {
        if (clip.size > MAX_CLIPS) return maskedByClips(clip).also { it.children.add(el) }
        var out = el
        for (c in clip.asReversed()) out = element("g", "clip-path" to "url(#${clipId(c)})").also { it.children.add(out) }
        return out
    }

    /**
     * An empty group masked by the area that all of [clip] leaves, drawn as one image, for more clips
     * than groups can nest. The last clip of a list names the list, as a context only ever adds one.
     */
    private fun maskedByClips(clip: List<CanvasClip>): KiteXmlNode.Element {
        val id = clipMasks.getOrPut(clip.last()) {
            val mask = element(
                "mask", "maskUnits" to "userSpaceOnUse", "maskContentUnits" to "userSpaceOnUse",
                "x" to "0", "y" to "0", "width" to "$width", "height" to "$height", "style" to "mask-type:alpha",
            )
            mask.children.add(
                element("image", "href" to clipImage(clip), "x" to "0", "y" to "0", "width" to "$width", "height" to "$height", "preserveAspectRatio" to "none"),
            )
            define(mask)
        }
        return element("g", "mask" to "url(#$id)")
    }

    private fun clipId(c: CanvasClip): String = clipIds.getOrPut(c) {
        val def = element("clipPath", "clipPathUnits" to "userSpaceOnUse")
        def.children.add(element("path", "d" to pathData(c.path), "clip-rule" to if (c.evenOdd) "evenodd" else "nonzero"))
        define(def)
    }

    /**
     * The content as one group, each chunk masked by the erasers after it, or null when blank. The
     * masks go into [masks] under ids that start with [prefix].
     */
    private fun fold(masks: MutableList<KiteXmlNode.Element>, prefix: String): KiteXmlNode.Element? {
        if (chunks.isEmpty()) return null
        val g = element("g")
        for (chunk in chunks) {
            if (chunk.erasersFrom >= erasers.size) { g.children.addAll(chunk.items); continue }
            val id = prefix + masks.size
            val mask = element(
                "mask", "id" to id, "maskUnits" to "userSpaceOnUse", "maskContentUnits" to "userSpaceOnUse",
                "x" to "0", "y" to "0", "width" to "$width", "height" to "$height",
            )
            mask.children.add(element("rect", "x" to "0", "y" to "0", "width" to "$width", "height" to "$height", "fill" to "#ffffff"))
            for (i in chunk.erasersFrom until erasers.size) mask.children.add(erasers[i])
            masks.add(mask)
            g.children.add(element("g", "mask" to "url(#$id)").also { it.children.addAll(chunk.items) })
        }
        return g
    }

    /** The content folded for good: its masks join the definitions. */
    private fun fold(): KiteXmlNode.Element? {
        settle()
        val masks = ArrayList<KiteXmlNode.Element>()
        val g = fold(masks, "f${nextId++}m")
        defs.addAll(masks)
        // The drawings count again where the folded group goes, and the erasers in each mask.
        defined += masks.sumOf { weightOf(it) }
        drawn = 0
        return g
    }

    /**
     * The canvas as an `<svg>` its size, for the layout. Later drawings start new groups, so the
     * tree it answers does not change after.
     */
    fun snapshot(): KiteXmlNode.Element {
        openGroup = null
        openClip = null
        if (shownVersion != version) {
            shownVersion = version
            frames++
        }
        return root().also { svg -> content()?.let { svg.children.add(it) } }
    }

    private fun root(): KiteXmlNode.Element = element(
        "svg", "xmlns" to SVG_NS, "width" to "$width", "height" to "$height",
        "viewBox" to "0 0 $width $height", "preserveAspectRatio" to "none",
    )

    /**
     * The content as one group with its definitions inside, clipped to the canvas, for drawing
     * this canvas onto another. Its ids start with [prefix], so they do not meet the other canvas's.
     */
    fun copyFor(prefix: String): KiteXmlNode.Element? = content()?.let { rename(it, prefix) }

    private fun content(): KiteXmlNode.Element? {
        settle()
        if (chunks.isEmpty()) return null
        val masks = ArrayList<KiteXmlNode.Element>()
        val body = fold(masks, "s") ?: return null
        val frame = element("clipPath", "id" to "frame", "clipPathUnits" to "userSpaceOnUse")
        frame.children.add(element("rect", "x" to "0", "y" to "0", "width" to "$width", "height" to "$height"))
        val g = element("g", "clip-path" to "url(#frame)")
        if (blends) g.attrs = g.attrs + ("style" to "isolation:isolate")
        val defsEl = element("defs")
        defsEl.children.add(frame)
        defsEl.children.addAll(defs)
        defsEl.children.addAll(masks)
        g.children.add(defsEl)
        g.children.addAll(body.children)
        return g
    }

    companion object {
        const val SVG_NS = "http://www.w3.org/2000/svg"

        /** How many characters of an element's attributes weigh as much as the element. */
        private const val WEIGHT_CHARS = 512

        /** What one of [weight] holds: an element with its map of attributes, or the characters that weigh as much. */
        private const val WEIGHT_BYTES = 512L

        /** About how many bytes [el] and all in it hold. */
        fun bytesOf(el: KiteXmlNode.Element): Long = weightOf(el) * WEIGHT_BYTES

        /** How many pixels of a canvas image do. */
        private const val WEIGHT_PIXELS = 4096

        /** What [el] and all in it cost, as [weight] counts it. */
        private fun weightOf(el: KiteXmlNode.Element): Long {
            var chars = 0L
            for (v in el.attrs.values) chars += v.length
            var sum = 1 + chars / WEIGHT_CHARS
            for (c in el.children) sum += if (c is KiteXmlNode.Element) weightOf(c) else 1
            return sum
        }

        /** The least weight of a run that [flattenRuns] makes an image. */
        private const val MIN_RUN_WEIGHT = 64L

        /** The pixels from which a canvas counts as large, and the images of its size that it may then hold. */
        private const val LARGE_PIXELS = 250_000L
        private const val MAX_LARGE_IMAGES = 1

        /** The clips that become groups, one in the other. More of them become one mask. */
        private const val MAX_CLIPS = 4

        fun element(tag: String, vararg attrs: Pair<String, String>): KiteXmlNode.Element =
            KiteXmlNode.Element(tag, linkedMapOf(*attrs))

        /** [v] in SVG, to a thousandth of a pixel, the same on every platform. */
        fun num(v: Double): String {
            if (!v.isFinite()) return "0"
            val scaled = (v.coerceIn(-1e12, 1e12) * 1000.0).roundToLong()
            val negative = scaled < 0
            val a = abs(scaled)
            val whole = a / 1000
            val frac = a % 1000
            val body = if (frac == 0L) whole.toString() else whole.toString() + "." + frac.toString().padStart(3, '0').trimEnd('0')
            return if (negative && (whole != 0L || frac != 0L)) "-$body" else body
        }

        fun matrix(m: KiteMatrix): String = "matrix(${num6(m.a)} ${num6(m.b)} ${num6(m.c)} ${num6(m.d)} ${num(m.e)} ${num(m.f)})"

        /** A matrix entry, to a millionth, since a scale of 0.001 matters. */
        private fun num6(v: Double): String {
            if (!v.isFinite()) return "0"
            val scaled = (v.coerceIn(-1e9, 1e9) * 1_000_000.0).roundToLong()
            val a = abs(scaled)
            val whole = a / 1_000_000
            val frac = a % 1_000_000
            val body = if (frac == 0L) whole.toString() else whole.toString() + "." + frac.toString().padStart(6, '0').trimEnd('0')
            return if (scaled < 0) "-$body" else body
        }

        /** [path] as SVG path data. */
        fun pathData(path: KitePath, m: KiteMatrix? = null): String = buildString {
            fun p(x: Double, y: Double) {
                append(num(m?.transformX(x, y) ?: x)).append(' ').append(num(m?.transformY(x, y) ?: y))
            }
            for (s in path.segments) {
                if (isNotEmpty()) append(' ')
                when (s) {
                    is Segment.MoveTo -> { append('M'); p(s.x, s.y) }
                    is Segment.LineTo -> { append('L'); p(s.x, s.y) }
                    is Segment.QuadTo -> { append('Q'); p(s.x1, s.y1); append(' '); p(s.x2, s.y2) }
                    is Segment.CurveTo -> { append('C'); p(s.x1, s.y1); append(' '); p(s.x2, s.y2); append(' '); p(s.x3, s.y3) }
                    Segment.Close -> append('Z')
                }
            }
        }

        /** Adds to [out] the href of each `<image>` in [el] that names a canvas image. */
        fun imagesIn(el: KiteXmlNode.Element, out: MutableSet<String>) {
            if (el.tag == "image") el.attrs["href"]?.takeIf { it.startsWith(CanvasImages.SCHEME) }?.let(out::add)
            for (c in el.children) if (c is KiteXmlNode.Element) imagesIn(c, out)
        }

        /** A deep copy of [el] whose ids, and the references to them, start with [prefix]. */
        fun rename(el: KiteXmlNode.Element, prefix: String): KiteXmlNode.Element {
            val attrs = LinkedHashMap<String, String>()
            for ((k, v) in el.attrs) {
                attrs[k] = when {
                    k == "id" -> prefix + v
                    v.contains("url(#") -> v.replace("url(#", "url(#$prefix")
                    k == "href" && v.startsWith("#") -> "#" + prefix + v.drop(1)
                    else -> v
                }
            }
            val out = KiteXmlNode.Element(el.tag, attrs)
            for (c in el.children) out.children.add(if (c is KiteXmlNode.Element) rename(c, prefix) else c)
            return out
        }
    }
}
