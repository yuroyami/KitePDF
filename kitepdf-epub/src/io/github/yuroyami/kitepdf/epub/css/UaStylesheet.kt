package io.github.yuroyami.kitepdf.epub.css

/**
 * The EPUB user-agent default stylesheet, the lowest cascade layer, under all
 * author CSS. This is what makes headings big and bold, lists indented and
 * bulleted, `<b>`/`<em>` styled, `<pre>` monospace, and so on, with no
 * hard-coded tag logic in the layout walker.
 *
 * The rules are the default rendering the specs call for: CSS 2.1, Appendix D
 * gives a default style sheet for HTML 4, and the HTML Standard's Rendering
 * section carries the modern form. Every engine's defaults look alike because
 * those documents dictate them. This one is trimmed to the properties this
 * engine actually honours, and checked against MuPDF, which is the EPUB
 * difftest oracle, so the two agree on what a book should look like.
 *
 * The sides are flow-relative, as in HTML's own sheet, so a paragraph keeps its gaps in vertical
 * text and a list in a right-to-left one makes room for its markers on the right (#1181, #1237).
 *
 * Not covered yet, so the rules or properties are ignored rather than honoured:
 * `@page` and detailed border painting. The `unicode-bidi` of `[dir]`, `bdi` and `bdo`
 * (HTML, 15.3.5) is applied in StyleResolver.compute, under any author rule (#932).
 */
internal object UaStylesheet {

    val rules: List<StyleRule> by lazy { CssParser.parse(CSS, Origin.UA) }

    private val LISTS = listOf("dir", "menu", "ol", "ul")

    /** A list with bullets at the third level or deeper (HTML, 15.3.7; #1217). */
    private val SQUARE_LISTS = LISTS.flatMap { a -> LISTS.flatMap { b -> (LISTS - "ol").map { "$a $b $it" } } }.joinToString(",")

    /** A list inside another list, which has no margins of its own (HTML, 15.3.7; #1217). */
    private val NESTED_LISTS = (LISTS + "dl").let { all -> all.flatMap { a -> all.map { "$a $it" } } }.joinToString(",")

    private val CSS = """
        a:link{color:blue;text-decoration:underline}
        address{display:block;font-style:italic}
        article,aside,footer,header,hgroup,main,nav,section{display:block}
        b,strong{font-weight:bold}
        blockquote{display:block;margin-block:1em;margin-inline:40px}
        body{display:block;margin:1em}
        caption,figcaption{display:block;text-align:center}
        center{display:block;text-align:center}
        cite,dfn,em,i,var{font-style:italic}
        code,kbd,samp,tt{font-family:monospace}
        col{display:table-column}
        colgroup{display:table-column-group}
        datalist{display:none}
        dd{display:block;margin-inline-start:40px}
        del,s,strike{text-decoration:line-through}
        dialog{display:none}
        dialog[open]{display:block}
        div{display:block}
        dl{display:block;margin-block:1em}
        dt{display:block;font-weight:bold}
        figure{display:block;margin-block:1em;margin-inline:40px}
        h1{display:block;font-size:2em;font-weight:bold;margin-block:0.67em}
        h2{display:block;font-size:1.5em;font-weight:bold;margin-block:0.83em}
        h3{display:block;font-size:1.17em;font-weight:bold;margin-block:1em}
        h4{display:block;font-size:1em;font-weight:bold;margin-block:1.33em}
        h5{display:block;font-size:0.83em;font-weight:bold;margin-block:1.67em}
        h6{display:block;font-size:0.67em;font-weight:bold;margin-block:2.33em}
        head{display:none}
        [hidden]{display:none}
        hr{border-style:solid;border-width:1px;display:block;margin-block:0.5em;margin-inline:auto;text-align:center}
        html{display:block;overflow-wrap:break-word}
        ins,u{text-decoration:underline}
        li{display:list-item}
        mark{background-color:yellow}
        noembed{display:none}
        noframes{display:none}
        ol{display:block;list-style-type:decimal;margin-block:1em;padding-inline-start:30pt}
        p{display:block;margin-block:1em}
        pre{display:block;font-family:monospace;margin-block:1em;white-space:pre}
        q::before{content:open-quote}
        q::after{content:close-quote}
        rp{display:none}
        rtc{display:none}
        script{display:none}
        small{font-size:0.83em}
        style{display:none}
        sub{font-size:0.83em;vertical-align:sub}
        sup{font-size:0.83em;vertical-align:super}
        table{display:table;box-sizing:border-box}
        thead,tbody,tfoot,table > tr{vertical-align:middle}
        tr,td,th{vertical-align:inherit}
        tbody{display:table-row-group}
        td{display:table-cell;padding:1px}
        tfoot{display:table-footer-group}
        th{display:table-cell;font-weight:bold;padding:1px;text-align:center}
        template{display:none}
        thead{display:table-header-group}
        title{display:none}
        tr{display:table-row}
        dir,menu,ul{display:block;list-style-type:disc;margin-block:1em;padding-inline-start:30pt}
        dir dir,dir menu,dir ul,menu dir,menu menu,menu ul,ol dir,ol menu,ol ul,ul dir,ul menu,ul ul{list-style-type:circle}
        $SQUARE_LISTS{list-style-type:square}
        $NESTED_LISTS{margin-block:0}
    """
}
