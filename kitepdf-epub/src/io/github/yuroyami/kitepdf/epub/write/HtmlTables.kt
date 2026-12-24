package io.github.yuroyami.kitepdf.epub.write

/** What HTML allows where, as the content models of the HTML standard and EPUB 3.3, 6.1 give it. */
internal object HtmlTables {

    private fun words(s: String): Set<String> = s.split(' ', '\n').filter { it.isNotEmpty() }.toSet()

    val VOID = words("area base br col embed hr img input link meta param source track wbr")

    /** The elements that stand only where flow content may. */
    val FLOW_ONLY = words(
        "address article aside blockquote center details dialog dir div dl fieldset figure footer form h1 h2 h3 h4 h5 h6 header hgroup hr " +
            "listing main menu nav noframes ol p plaintext pre search section table ul xmp",
    )

    /** The elements that hold what the element around them may (HTML, 3.2.5.3). */
    val TRANSPARENT = words("a ins del map object video audio noscript canvas slot")

    val HEADINGS = words("h1 h2 h3 h4 h5 h6")

    val PHRASING = words(
        "a abbr area audio b bdi bdo br button canvas cite code data datalist del dfn em embed i iframe img input ins kbd label link map mark " +
            "math meter meta noscript object output picture progress q ruby s samp script select slot small span strong sub sup svg template " +
            "textarea time u var video wbr",
    )

    /** The elements that stand only inside certain others. */
    val PARTS = words(
        "li dt dd caption colgroup col thead tbody tfoot tr td th figcaption legend summary rb rt rtc rp option optgroup source track param " +
            "html head body title base style",
    )

    val KNOWN = FLOW_ONLY + PHRASING + PARTS - words("center dir listing noframes plaintext xmp")

    private val GLOBAL = words(
        "accesskey autocapitalize autofocus class contenteditable dir draggable enterkeyhint hidden id inert inputmode is itemid itemprop " +
            "itemref itemscope itemtype lang nonce part popover role slot spellcheck style tabindex title translate typeof about property resource vocab prefix datatype content rel rev",
    ) - words("content rel rev")

    private val OWN: Map<String, Set<String>> = mapOf(
        "a" to words("href target download ping rel hreflang type referrerpolicy"),
        "area" to words("alt coords shape href target download ping rel referrerpolicy hreflang type"),
        "audio" to words("src crossorigin preload autoplay loop muted controls"),
        "video" to words("src crossorigin poster preload autoplay playsinline loop muted controls width height"),
        "base" to words("href target"),
        "blockquote" to words("cite"), "q" to words("cite"),
        "ins" to words("cite datetime"), "del" to words("cite datetime"),
        "button" to words("disabled form formaction formenctype formmethod formnovalidate formtarget name popovertarget popovertargetaction type value"),
        "canvas" to words("width height"),
        "col" to words("span"), "colgroup" to words("span"),
        "data" to words("value"), "time" to words("datetime"),
        "details" to words("open name"), "dialog" to words("open"),
        "embed" to words("src type width height"),
        "fieldset" to words("disabled form name"),
        "form" to words("accept-charset action autocomplete enctype method name novalidate target rel"),
        "html" to words("xmlns prefix manifest"), "head" to words("prefix profile"),
        "iframe" to words("src srcdoc name sandbox allow allowfullscreen width height referrerpolicy loading"),
        "img" to words("alt src srcset sizes crossorigin usemap ismap width height referrerpolicy decoding loading fetchpriority"),
        "input" to words("accept alt autocomplete checked dirname disabled form formaction formenctype formmethod formnovalidate formtarget height list max maxlength min minlength multiple name pattern placeholder readonly required size src step type value width"),
        "label" to words("for form"), "li" to words("value"),
        "link" to words("href crossorigin rel media integrity hreflang type referrerpolicy sizes imagesrcset imagesizes as blocking color disabled fetchpriority"),
        "map" to words("name"),
        "meta" to words("name http-equiv content charset media scheme"),
        "meter" to words("value min max low high optimum"),
        "object" to words("data type name form width height typemustmatch usemap"),
        "ol" to words("reversed start type"),
        "optgroup" to words("disabled label"), "option" to words("disabled label selected value"),
        "output" to words("for form name"), "param" to words("name value"),
        "progress" to words("value max"),
        "script" to words("src type async defer crossorigin integrity referrerpolicy nomodule blocking fetchpriority charset"),
        "select" to words("autocomplete disabled form multiple name required size"),
        "source" to words("src type srcset sizes media width height"),
        "style" to words("media type scoped blocking"),
        "table" to words("border"),
        "td" to words("colspan rowspan headers"), "th" to words("colspan rowspan headers scope abbr"),
        "textarea" to words("autocomplete cols dirname disabled form maxlength minlength name placeholder readonly required rows wrap"),
        "track" to words("default kind label src srclang"),
    )

    fun allows(tag: String, attribute: String): Boolean =
        attribute in GLOBAL || OWN[tag]?.contains(attribute) == true || attribute.startsWith("data-") || attribute.startsWith("aria-") ||
            attribute.startsWith("on") && attribute.length > 2

    /** The attributes that converted books keep, of those that [allows] accepts. */
    private val KEPT_GLOBAL = words("class dir hidden id lang style title")
    private val KEPT: Map<String, Set<String>> = mapOf(
        "a" to words("href"), "area" to words("alt coords shape href"), "audio" to words("src controls loop"),
        "video" to words("src poster controls loop width height"), "col" to words("span"), "colgroup" to words("span"),
        "details" to words("open"), "html" to words("xmlns"), "img" to words("alt src usemap width height"), "li" to words("value"),
        "link" to words("href rel media type"), "map" to words("name"), "meta" to words("name content charset"), "ol" to words("reversed start type"),
        "source" to words("src type"), "style" to words("media type"), "table" to words("border"),
        "td" to words("colspan rowspan"), "th" to words("colspan rowspan scope"),
    )

    fun keeps(tag: String, attribute: String): Boolean = attribute in KEPT_GLOBAL || KEPT[tag]?.contains(attribute) == true

    /** How a browser shows an element, for one that takes the place of it (HTML, 15.3). */
    val LOOK: Map<String, String> = mapOf(
        "b" to "font-weight: bold", "strong" to "font-weight: bold", "i" to "font-style: italic", "em" to "font-style: italic",
        "cite" to "font-style: italic", "var" to "font-style: italic", "dfn" to "font-style: italic", "address" to "font-style: italic",
        "u" to "text-decoration: underline", "ins" to "text-decoration: underline", "s" to "text-decoration: line-through",
        "strike" to "text-decoration: line-through", "del" to "text-decoration: line-through", "small" to "font-size: smaller",
        "big" to "font-size: larger", "tt" to "font-family: monospace", "code" to "font-family: monospace", "kbd" to "font-family: monospace",
        "samp" to "font-family: monospace", "sub" to "vertical-align: sub; font-size: smaller", "sup" to "vertical-align: super; font-size: smaller",
        "mark" to "background-color: yellow", "center" to "text-align: center", "nobr" to "white-space: nowrap",
        "h1" to "font-weight: bold; font-size: 2em", "h2" to "font-weight: bold; font-size: 1.5em", "h3" to "font-weight: bold; font-size: 1.17em",
        "h4" to "font-weight: bold", "h5" to "font-weight: bold; font-size: 0.83em", "h6" to "font-weight: bold; font-size: 0.67em",
        "th" to "font-weight: bold; text-align: center", "blockquote" to "margin: 1em 40px", "dd" to "margin-left: 40px", "pre" to "white-space: pre; font-family: monospace",
    )

    /** The `display` that a block has when a `span` takes its place. */
    fun displayOf(tag: String): String = when (tag) {
        "li" -> "list-item"
        "table" -> "table"
        "caption" -> "table-caption"
        "tr" -> "table-row"
        "td", "th" -> "table-cell"
        "thead" -> "table-header-group"
        "tbody" -> "table-row-group"
        "tfoot" -> "table-footer-group"
        else -> "block"
    }

    /** SVG 2, 4.1: the names that HTML's parser gives back their case (HTML, 13.2.6.5). */
    val SVG_TAGS: Map<String, String> = (
        "altGlyph altGlyphDef altGlyphItem animateColor animateMotion animateTransform clipPath feBlend feColorMatrix feComponentTransfer " +
            "feComposite feConvolveMatrix feDiffuseLighting feDisplacementMap feDistantLight feDropShadow feFlood feFuncA feFuncB feFuncG feFuncR " +
            "feGaussianBlur feImage feMerge feMergeNode feMorphology feOffset fePointLight feSpecularLighting feSpotLight feTile feTurbulence " +
            "foreignObject glyphRef linearGradient radialGradient textPath"
        ).split(' ').associateBy { it.lowercase() }

    val SVG_ATTRIBUTES: Map<String, String> = (
        "attributeName attributeType baseFrequency baseProfile calcMode clipPathUnits diffuseConstant edgeMode filterUnits glyphRef gradientTransform " +
            "gradientUnits kernelMatrix kernelUnitLength keyPoints keySplines keyTimes lengthAdjust limitingConeAngle markerHeight markerUnits " +
            "markerWidth maskContentUnits maskUnits numOctaves pathLength patternContentUnits patternTransform patternUnits pointsAtX pointsAtY " +
            "pointsAtZ preserveAlpha preserveAspectRatio primitiveUnits refX refY repeatCount repeatDur requiredExtensions requiredFeatures " +
            "specularConstant specularExponent spreadMethod startOffset stdDeviation stitchTiles surfaceScale systemLanguage tableValues targetX " +
            "targetY textLength viewBox viewTarget xChannelSelector yChannelSelector zoomAndPan"
        ).split(' ').associateBy { it.lowercase() }
}
