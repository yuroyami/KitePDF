package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfChoiceSelection
import io.github.yuroyami.kitepdf.PdfFormField
import io.github.yuroyami.kitepdf.PdfFormState
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.script.KiteScriptEngine

/** A message a script asked to show, through `app.alert`. */
public class PdfScriptAlert internal constructor(
    /** The text to show. */
    public val message: String,
    /** The icon Acrobat asks for: 0 error, 1 warning, 2 question, 3 status. */
    public val icon: Int,
    /** The buttons: 0 OK, 1 OK and cancel, 2 yes and no, 3 yes, no and cancel. */
    public val buttons: Int,
    /** The window title, empty when the script gave none. */
    public val title: String,
)

/** A question a script asked, through `app.response`. */
public class PdfScriptPrompt internal constructor(
    public val question: String,
    public val title: String,
    public val defaultValue: String,
    /** True when the script asked for the answer to be masked. */
    public val isPassword: Boolean,
)

/**
 * The Kotlin half of the object model: everything the bundled JavaScript asks the document for.
 *
 * The scripts see Acrobat's objects, which are built in [AcrobatApi]. Those objects call back
 * here, under the name `__kite`, for anything that depends on the file: a field's value, the page
 * count, a timer, a message for the reader. Keeping the split here means the engine never learns
 * about PDF, and the object model can run on any engine that binds functions.
 */
internal class PdfScriptHost(
    private val document: PdfDocument,
    private val state: PdfFormState,
    private val hooks: Hooks,
    /** Reads the text of a page, which a test counts. */
    private val pageText: (io.github.yuroyami.kitepdf.PdfPage) -> String = { it.extractText() },
) {

    /** What the host application does with the things a script asks for. */
    internal class Hooks(
        val onAlert: (PdfScriptAlert) -> Int,
        val onConsole: (String) -> Unit,
        val onRequest: (PdfScriptRequest) -> Unit,
        val onResponse: (PdfScriptPrompt) -> String?,
    )

    /** A timer a script set with `app.setInterval` or `app.setTimeOut`. */
    private class Timer(val id: Int, val code: String, val period: Long, val repeats: Boolean, var dueAt: Long)

    private val timers = LinkedHashMap<Int, Timer>()
    private var nextTimerId = 1

    /** What the last event's script left behind, reported by the JavaScript side. */
    var lastEventResult: EventResult = EventResult(rc = true, value = "", change = "")
        private set

    internal class EventResult(val rc: Boolean, val value: String, val change: String)

    /** The promise that a script ended with, while the script side takes it (#1267). */
    internal var result: Any? = null

    /** Told what a promise that nothing handles was rejected with, as text. */
    internal var rejected: (String) -> Unit = {}

    /**
     * Sets what an event leaves when its script never reports: one that does not compile, or that
     * the engine stops, which skips every `finally` (#751). The event's own values stand then.
     */
    internal fun expectEvent(unchanged: EventResult) {
        lastEventResult = unchanged
    }

    fun bind(engine: KiteScriptEngine) {
        // ISO 32000-1, 12.7.3.2: a field with kids is a field in its own right, named by its own
        // qualified name, and Field.getArray answers the terminal fields under it (#753).
        engine.defineFunction("__kite.findField") { args -> findField(args.str(0)) }
        engine.defineFunction("__kite.fieldKids") { args -> terminalFieldsUnder(args.str(0)) }
        engine.defineFunction("__kite.fieldProp") { args -> fieldProp(args.str(0), args.str(1), args.widget(2)) }
        engine.defineFunction("__kite.setFieldProp") { args ->
            setFieldProp(args.str(0), args.str(1), args.getOrNull(2), args.widget(3))
            null
        }
        engine.defineFunction("__kite.checkBox") { args -> checkBox(args.str(0), args.int(1), args.bool(2)); null }
        engine.defineFunction("__kite.boxState") { args -> boxState(args.str(0), args.int(1), args.bool(2)) }
        engine.defineFunction("__kite.nthFieldName") { args ->
            document.formFields.getOrNull(args.int(0))?.fullyQualifiedName ?: ""
        }
        engine.defineFunction("__kite.itemAt") { args -> itemAt(args.str(0), args.int(1), args.bool(2)) }
        engine.defineFunction("__kite.setItems") { args -> setItems(args.str(0), args.getOrNull(1)); null }
        engine.defineFunction("__kite.insertItem") { args -> insertItem(args.str(0), args.str(1), args.int(3)); null }
        engine.defineFunction("__kite.deleteItem") { args -> deleteItem(args.str(0), args.int(1)); null }
        engine.defineFunction("__kite.docProp") { args -> docProp(args.str(0)) }
        engine.defineFunction("__kite.pageWordCount") { args -> (pageWords(args.int(0))?.words?.size ?: 0).toDouble() }
        engine.defineFunction("__kite.pageWord") { args -> pageWords(args.int(0))?.words?.getOrNull(args.int(1)).orEmpty() }
        engine.defineFunction("__kite.pageBox") { args -> pageBox(args.str(0), args.int(1)) }
        engine.defineFunction("__kite.annots") { args -> annots(args.int(0)) }
        engine.defineFunction("__kite.links") { args -> links(args.int(0)) }
        engine.defineFunction("__kite.ocgs") { ocgs() }
        engine.defineFunction("__kite.wordQuads") { args -> wordQuads(args.int(0), args.int(1)) }
        engine.defineFunction("__kite.result") { result }
        engine.defineFunction("__kite.rejected") { args -> rejected(args.str(0)); null }
        engine.defineFunction("__kite.console") { args -> hooks.onConsole(args.str(0)); null }
        engine.defineFunction("__kite.alert") { args -> alert(args.map(0)).toDouble() }
        engine.defineFunction("__kite.response") { args -> response(args.map(0)) }
        engine.defineFunction("__kite.setTimer") { args ->
            setTimer(args.str(0), args.double(1).toLong(), args.bool(2)).toDouble()
        }
        engine.defineFunction("__kite.clearTimer") { args -> clearTimer(args.double(0).toInt()); null }
        engine.defineFunction("__kite.action") { args -> action(args.str(0), args.map(1)); null }
        engine.defineFunction("__kite.sourceRead") { sourceRead = true; null }
        engine.defineFunction("__kite.eventResult") { args ->
            val map = args.map(0)
            lastEventResult = EventResult(
                rc = map["rc"] as? Boolean ?: true,
                value = map["value"]?.let { text(it) } ?: "",
                change = map["change"]?.let { text(it) } ?: "",
            )
            null
        }
    }

    /* ─── fields ────────────────────────────────────────────────────────── */

    /**
     * What `getField` finds under [name]: the field and -1, or the field and the widget for a name such
     * as `choice.1`, whose last part counts the widgets of the field from 0 (Acrobat JavaScript,
     * Doc.getField; #1256). A field that has the whole name wins, as in PDFium's `ParseFieldName`.
     */
    private fun findField(name: String): List<Any>? {
        if (terminalFieldsUnder(name).isNotEmpty()) return listOf(name, -1.0)
        val last = name.substringAfterLast('.', "")
        if (last.isEmpty() || last.any { it !in '0'..'9' }) return null
        val base = name.substringBeforeLast('.')
        val index = last.toIntOrNull() ?: return null
        val field = document.formField(base) ?: return null
        return if (index in field.widgets.indices) listOf(base, index.toDouble()) else null
    }

    private fun fieldProp(name: String, prop: String, widgetIndex: Int): Any? {
        val field = document.formField(name) ?: return null
        // The one widget a `name.n` field stands for, or the first one of the whole field.
        val widget = field.widgets.getOrNull(widgetIndex.coerceAtLeast(0))
        return when (prop) {
            "value" -> choiceValue(field) ?: state.value(name) ?: ""
            "type" -> typeName(field)
            "readonly" -> state.isReadOnly(name)
            "hidden" -> if (widgetIndex < 0) state.isHidden(name) else state.isHidden(name, widgetIndex)
            "required" -> (field.flags and REQUIRED) != 0
            "multiline" -> field.isMultiline
            "page" -> (if (widgetIndex < 0) document.pageIndexOfField(field) else pageOf(widget))?.toDouble() ?: -1.0
            "rect" -> (widget?.rect ?: field.rect)?.let { listOf(it.left, it.top, it.right, it.bottom) }
            "numItems" -> ((field.choiceOptions.maxOfOrNull { it.index } ?: -1) + 1).toDouble()
            "defaultValue" -> field.defaultValue ?: ""
            "charLimit" -> (field.maxLength ?: 0).toDouble()
            "alignment" -> when (field.quadding) { 1 -> "center"; 2 -> "right"; else -> "left" }
            "comb" -> (field.flags and COMB) != 0
            "editable" -> field.isEditableCombo
            "multipleSelection" -> field.isMultiSelect
            "commitOnSelChange" -> field.commitOnSelectionChange
            "password" -> (field.flags and PASSWORD) != 0
            "caption" -> widget?.caption ?: ""
            "currentValueIndices" -> state.choiceSelection(name)?.indices.orEmpty().let { indices ->
                when (indices.size) { 0 -> -1.0; 1 -> indices.single().toDouble(); else -> indices.map { it.toDouble() } }
            }
            "userName" -> field.tooltip ?: ""
            "textSize" -> textSizeOf(field)
            "borderStyle" -> widget?.borderStyle ?: "solid"
            "lineWidth" -> 1.0
            "textColor" -> state.textColor(name)?.let { c ->
                listOf(when (c.size) { 1 -> "G"; 3 -> "RGB"; else -> "CMYK" }) + c
            }
            "print" -> true
            else -> null
        }
    }

    /** The page that lists [widget] among its annotations, or null. */
    @OptIn(io.github.yuroyami.kitepdf.core.KiteRawApi::class)
    private fun pageOf(widget: PdfFormField.Widget?): Int? {
        val reference = widget?.reference ?: return null
        return document.pages.indexOfFirst { reference in it.annotationReferences }.takeIf { it >= 0 }
    }

    /** Stores a value a script set, and tells the runner, which then calculates and formats (#1269). */
    private fun setValue(name: String, value: String) {
        state.setValue(name, value)
        valueChanged?.invoke(name)
    }

    private fun setChoice(name: String, selection: PdfChoiceSelection) {
        if (state.setChoiceSelection(name, selection)) valueChanged?.invoke(name)
    }

    private fun setFieldProp(name: String, prop: String, value: Any?, widgetIndex: Int) {
        val field = document.formField(name) ?: return
        when (prop) {
            "value" -> if (field.type == PdfFormField.FieldType.Choice) {
                choiceSelection(field, value)?.let { setChoice(name, it) }
            } else setValue(name, text(value))
            "hidden" -> if (widgetIndex < 0) state.setHidden(name, value == true) else state.setHidden(name, widgetIndex, value == true)
            "readonly" -> state.setReadOnly(name, value == true)
            "currentValueIndices" -> {
                val values = if (value is List<*>) value else listOf(value)
                val indices = values.map { entry ->
                    val number = entry as? Double ?: return
                    if (!number.isFinite() || number % 1.0 != 0.0 || number < -1.0 || number > Int.MAX_VALUE) return
                    number.toInt()
                }
                setChoice(name, PdfChoiceSelection(if (indices == listOf(-1)) emptyList() else indices))
            }
            // Acrobat JavaScript, Field.textColor: a colour array, drawn in the field's text (#766).
            "textColor" -> textColorOf(value)?.let { state.setTextColor(name, it.ifEmpty { null }) }
            // The rest are appearance details the renderer does not read yet. A script that sets
            // them must not fail, so they are accepted and ignored.
            else -> Unit
        }
    }

    /**
     * The components of a script colour array: `["G", g]`, `["RGB", r, g, b]` or `["CMYK", c, m, y, k]`.
     * `["T"]`, transparent, is the empty list, which gives the text its `/DA` colour back. Anything
     * else is null and is ignored, as a reader ignores a colour it cannot read.
     */
    private fun textColorOf(value: Any?): List<Double>? {
        val array = value as? List<*> ?: return null
        val size = when (array.firstOrNull()) { "T" -> 0; "G" -> 1; "RGB" -> 3; "CMYK" -> 4; else -> return null }
        if (array.size < size + 1) return null
        return (1..size).map { (array[it] as? Number)?.toDouble() ?: return null }
    }

    /** Acrobat Field.value exposes export strings, with an array only for multiple values. */
    private fun choiceValue(field: PdfFormField): Any? {
        val selection = state.choiceSelection(field.fullyQualifiedName) ?: return null
        val values = field.choiceValues(selection)
        return if (values.size > 1) values else values.singleOrNull().orEmpty()
    }

    private fun choiceSelection(field: PdfFormField, value: Any?): PdfChoiceSelection? {
        if (value !is List<*>) return field.choiceSelectionForValue(text(value))
        if (!field.isMultiSelect && value.size > 1) return null
        val indices = ArrayList<Int>()
        for (entry in value) {
            val option = field.choiceOptions.firstOrNull { it.exportValue == text(entry) && it.index !in indices } ?: return null
            indices.add(option.index)
        }
        return field.validateChoiceSelection(PdfChoiceSelection(indices))
    }

    private fun typeName(field: PdfFormField): String = when (field.type) {
        PdfFormField.FieldType.Text -> "text"
        PdfFormField.FieldType.Signature -> "signature"
        PdfFormField.FieldType.Choice -> if ((field.flags and COMBO) != 0) "combobox" else "listbox"
        PdfFormField.FieldType.Button -> when {
            (field.flags and PUSH_BUTTON) != 0 -> "button"
            (field.flags and RADIO) != 0 -> "radiobutton"
            else -> "checkbox"
        }
        PdfFormField.FieldType.Unknown -> "text"
    }

    /**
     * Whether check box or radio button [index] of the field is on, or is so by default (#1247). Null
     * when the field has no such button. The buttons of one field differ by the name of their on state
     * (ISO 32000-1, 12.7.4.2.4); a field with one button is on for any value but `Off`.
     */
    private fun boxState(name: String, index: Int, byDefault: Boolean): Boolean? {
        val field = boxField(name, index) ?: return null
        val value = (if (byDefault) field.defaultValue else state.value(name)).orEmpty()
        if (value.isEmpty() || value == "Off") return false
        return field.widgets.size == 1 || value == field.widgets[index].onStateName
    }

    /** `checkThisBox`: turns button [index] of the field on, or off when it is the one that is on (#1247). */
    private fun checkBox(name: String, index: Int, on: Boolean) {
        val field = boxField(name, index) ?: return
        if (on) {
            val onState = field.widgets[index].onStateName ?: if (field.widgets.size == 1) "Yes" else return
            setValue(name, onState)
        } else if (boxState(name, index, byDefault = false) == true) {
            setValue(name, "Off")
        }
    }

    /** The check box or radio button field [name], when it has a widget [index]. */
    private fun boxField(name: String, index: Int): PdfFormField? = document.formField(name)?.takeIf {
        it.type == PdfFormField.FieldType.Button && (it.flags and PUSH_BUTTON) == 0 && index in it.widgets.indices
    }

    private fun itemAt(name: String, index: Int, exportValue: Boolean): String {
        val options = document.formField(name)?.choiceOptions ?: return ""
        val option = if (index == -1) options.lastOrNull() else options.firstOrNull { it.index == index }
        return option?.let { if (exportValue) it.exportValue else it.label }.orEmpty()
    }

    /** The size in the field's `/DA` string, or 0 when it asks the viewer to fit the box. */
    private fun textSizeOf(field: PdfFormField): Double {
        val parts = (field.defaultAppearance ?: return 0.0).trim().split(Regex("[ \\t\\n\\u000B\\u000C\\r]+"))
        val index = parts.indexOf("Tf")
        return if (index > 0) parts[index - 1].toDoubleOrNull() ?: 0.0 else 0.0
    }

    /** Choice lists are part of the file rather than of the live state, so changing them waits for the editor. */
    private fun setItems(name: String, items: Any?) = Unit

    private fun insertItem(name: String, item: String, index: Int) = Unit

    private fun deleteItem(name: String, index: Int) = Unit

    /* ─── the document ──────────────────────────────────────────────────── */

    private fun docProp(name: String): Any? = when (name) {
        "numPages" -> document.pageCount.toDouble()
        "numFields" -> document.formFields.size.toDouble()
        "pageNum" -> currentPage.toDouble()
        "title" -> document.info.title ?: ""
        "author" -> document.info.author ?: ""
        "subject" -> document.info.subject ?: ""
        "keywords" -> document.info.keywords ?: ""
        "creator" -> document.info.creator ?: ""
        "producer" -> document.info.producer ?: ""
        "creationDate" -> document.info.creationDate?.toString() ?: ""
        "modDate" -> document.info.modDate?.toString() ?: ""
        "documentFileName" -> fileName
        "path" -> fileName
        "URL" -> ""
        "baseURL" -> ""
        "filesize" -> 0.0
        "viewerVersion" -> 8.0
        "language" -> document.language ?: "ENU"
        "platform" -> "KitePDF"
        "security" -> if (document.isEncrypted) "Password Security" else "None"
        "permStatusReady" -> true
        "info" -> mapOf(
            "Title" to (document.info.title ?: ""),
            "Author" to (document.info.author ?: ""),
            "Subject" to (document.info.subject ?: ""),
            "Keywords" to (document.info.keywords ?: ""),
            "Creator" to (document.info.creator ?: ""),
            "Producer" to (document.info.producer ?: ""),
            "CreationDate" to (document.info.creationDate?.toString() ?: ""),
            "ModDate" to (document.info.modDate?.toString() ?: ""),
        )
        else -> null
    }

    /** The page the reader is on, which a viewer keeps up to date from its own thread. */
    @kotlin.concurrent.Volatile
    var currentPage: Int = 0

    /** The terminal fields named [name], or under the field of that name, in document order. */
    private fun terminalFieldsUnder(name: String): List<String> {
        if (document.formField(name) != null) return listOf(name)
        val prefix = "$name."
        return document.formFields.map { it.fullyQualifiedName }.filter { it.startsWith(prefix) }
    }

    /** The name a host gave the file, for `this.documentFileName`. */
    @kotlin.concurrent.Volatile
    var fileName: String = ""

    /** What the word queries know of one page. The words are found once, and their places when a script asks for one. */
    private class PageWords(val words: List<String>, val quads: Lazy<Map<String, List<List<Double>>>>)

    /**
     * The words of the pages a script asked for last (#1265). Scripts read a page word by word, and its
     * content does not change, so one extraction serves the whole loop.
     */
    private val wordCache = LinkedHashMap<Int, PageWords>()

    private fun pageWords(pageIndex: Int): PageWords? {
        val page = document.pages.getOrNull(pageIndex) ?: return null
        // Taken out and put back, so the page used last is the last to go.
        val kept = wordCache.remove(pageIndex) ?: PageWords(pageWordsOf(pageText(page)), lazy { placedWords(page) })
        wordCache[pageIndex] = kept
        if (wordCache.size > MAX_WORD_PAGES) wordCache.remove(wordCache.keys.first())
        return kept
    }

    /** The pages [pageIndex] names, or every page for -1. */
    private fun pagesOf(pageIndex: Int): List<Pair<Int, io.github.yuroyami.kitepdf.PdfPage>> =
        if (pageIndex < 0) document.pages.mapIndexed { i, p -> i to p } else listOfNotNull(document.pages.getOrNull(pageIndex)?.let { pageIndex to it })

    /**
     * `getAnnots` and `getAnnot`: each annotation of the page, or of every page for -1, but links,
     * popups and widgets, as `[type, rect, page, name, contents, author, modDate, hidden]` (#937).
     * The rectangle is `[x1, y1, x2, y2]` in default user space, as the Acrobat API gives it.
     */
    private fun annots(pageIndex: Int): List<List<Any?>> = pagesOf(pageIndex).flatMap { (index, page) ->
        page.annotations.filter {
            it.subtype != io.github.yuroyami.kitepdf.PdfAnnotation.Subtype.Link &&
                it.subtype != io.github.yuroyami.kitepdf.PdfAnnotation.Subtype.Popup &&
                it.subtype != io.github.yuroyami.kitepdf.PdfAnnotation.Subtype.Widget
        }.map { a ->
            fun text(key: String) = (a.raw[key] as? io.github.yuroyami.kitepdf.core.parser.PdfString)?.asText() ?: ""
            listOf(
                a.raw.getName("Subtype") ?: a.subtype.name,
                listOf(a.rect.left, a.rect.bottom, a.rect.right, a.rect.top),
                index.toDouble(), text("NM"), a.contents, text("T"), text("M"), a.isHidden,
            )
        }
    }

    /** `getLinks`: each link annotation of the page as `[rect, borderColor]`, the colour as `[r, g, b]` or null (#937). */
    private fun links(pageIndex: Int): List<List<Any?>> = pagesOf(pageIndex).flatMap { (_, page) ->
        page.annotations.filter { it.subtype == io.github.yuroyami.kitepdf.PdfAnnotation.Subtype.Link }.map { a ->
            listOf(listOf(a.rect.left, a.rect.bottom, a.rect.right, a.rect.top), a.color?.let { listOf(it.r, it.g, it.b) })
        }
    }

    /** `getOCGs`: each layer as `[name, on]`, `on` its state in the default configuration (#937). */
    private fun ocgs(): List<List<Any?>> {
        val oc = document.optionalContent ?: return emptyList()
        return oc.groups.map { g -> listOf(g.name, g.id !in oc.offByDefault) }
    }

    /**
     * `getPageNthWordQuads(nPage, nWord)`: the quad of the word that `getPageNthWord` gives, as
     * `[x1, y1, x2, y2, x3, y3, x4, y4]`, top left, top right, bottom left and bottom right in
     * default user space (#937). The word is found among the page's placed words as the same
     * occurrence of the same text. Empty when it cannot be placed.
     */
    private fun wordQuads(pageIndex: Int, wordIndex: Int): List<Double> {
        val known = pageWords(pageIndex) ?: return emptyList()
        val word = known.words.getOrNull(wordIndex) ?: return emptyList()
        val occurrence = known.words.subList(0, wordIndex).count { it == word }
        return known.quads.value[word]?.getOrNull(occurrence).orEmpty()
    }

    /** The quads of the page's placed words, by the text of the word and in the order of the page. */
    private fun placedWords(page: io.github.yuroyami.kitepdf.PdfPage): Map<String, List<List<Double>>> {
        val out = HashMap<String, MutableList<List<Double>>>()
        for (block in page.structuredText.blocks) for (line in block.lines) for (span in line.spans) {
            val edges = span.charEdgePoints
            var i = 0
            val text = span.text
            while (i < text.length) {
                if (text[i].isWhitespace() || text[i] == '\u00A0') { i++; continue }
                var j = i
                while (j < text.length && !(text[j].isWhitespace() || text[j] == '\u00A0')) j++
                val x0 = edges?.getOrNull(i)?.first ?: span.bounds.left
                val x1 = edges?.getOrNull(j)?.first ?: span.bounds.right
                val left = minOf(x0, x1)
                val right = maxOf(x0, x1)
                out.getOrPut(text.substring(i, j)) { ArrayList() } +=
                    listOf(left, span.bounds.top, right, span.bounds.top, left, span.bounds.bottom, right, span.bounds.bottom)
                i = j
            }
        }
        return out
    }

    /**
     * `getPageBox(cBox, nPage)`: the Art, Bleed, BBox, Crop, Media or Trim box, Crop for any other
     * name, as `[left, top, right, bottom]`. Each box takes its defaults from ISO 32000-1, 14.11.2,
     * and BBox is the bounds of what the page draws, the crop box here (#787).
     */
    private fun pageBox(which: String, pageIndex: Int): List<Double> {
        val page = document.pages.getOrNull(pageIndex) ?: return listOf(0.0, 0.0, 0.0, 0.0)
        val box = when (which.lowercase()) {
            "media" -> page.mediaBox
            "bleed" -> page.bleedBox
            "trim" -> page.trimBox
            "art" -> page.artBox
            else -> page.cropBox
        }
        return listOf(box.left, box.top, box.right, box.bottom)
    }

    /* ─── what a script asks the host for ───────────────────────────────── */

    private fun alert(options: Map<String, Any?>): Int = hooks.onAlert(
        PdfScriptAlert(
            message = options["message"]?.let { text(it) } ?: "",
            icon = (options["icon"] as? Double)?.toInt() ?: 0,
            buttons = (options["type"] as? Double)?.toInt() ?: 0,
            title = options["title"]?.let { text(it) } ?: "",
        ),
    )

    private fun response(options: Map<String, Any?>): String? = hooks.onResponse(
        PdfScriptPrompt(
            question = options["question"]?.let { text(it) } ?: "",
            title = options["title"]?.let { text(it) } ?: "",
            defaultValue = options["defaultValue"]?.let { text(it) } ?: "",
            isPassword = options["password"] == true,
        ),
    )

    private fun action(kind: String, options: Map<String, Any?>) {
        val request = when (kind) {
            "launchURL" -> PdfScriptRequest.LaunchUrl(options["url"]?.let { text(it) } ?: "")
            "submitForm" -> PdfScriptRequest.SubmitForm(options["url"]?.let { text(it) } ?: "")
            "print" -> PdfScriptRequest.Print
            "mailDoc", "mailForm", "mailMsg" -> PdfScriptRequest.Mail
            "beep" -> PdfScriptRequest.Beep
            "closeDoc", "saveAs" -> PdfScriptRequest.Document(kind)
            "gotoPage" -> PdfScriptRequest.GoTo((options["page"] as? Double)?.toInt(), null)
            "gotoNamedDest" -> PdfScriptRequest.GoTo(null, options["name"]?.let { text(it) })
            "setFocus" -> PdfScriptRequest.Focus(options["field"]?.let { text(it) } ?: "")
            "execMenuItem" -> PdfScriptRequest.MenuItem(options["item"]?.let { text(it) } ?: "")
            "resetForm" -> {
                resetForm(options["fields"])
                return
            }
            "calculateNow" -> {
                calculateNow?.invoke()
                return
            }
            else -> return
        }
        hooks.onRequest(request)
    }

    /** Hands [request] to the host, for a script or for an action that a trigger chains (#1278). */
    fun request(request: PdfScriptRequest): Unit = hooks.onRequest(request)

    /** Set by the runner, because a calculation round is the runner's own job. */
    var calculateNow: (() -> Unit)? = null

    /** Whether a calculate script read `event.source` since the runner last cleared this (#1269). */
    var sourceRead: Boolean = false

    /** Called when a script changed the value of the field it names, or of several fields for null. Set by the runner. */
    var valueChanged: ((String?) -> Unit)? = null

    /**
     * `doc.resetForm`: every field, or the ones named and every field below them, gets its
     * default value back (#439). A single name counts as a list of one.
     */
    private fun resetForm(fields: Any?) {
        val names = when (fields) {
            null -> null
            is List<*> -> fields.mapNotNull { it?.let { v -> text(v) } }
            else -> listOf(text(fields))
        }
        state.resetForm(names)
        valueChanged?.invoke(null)
    }

    /* ─── timers ────────────────────────────────────────────────────────── */

    private fun setTimer(code: String, period: Long, repeats: Boolean): Int {
        // A document has a bounded number of timers, past which a set fails in the script that asked,
        // as a RangeError that the API raises for -1: without it a loop of setInterval made every
        // pump take hundreds of milliseconds (#959).
        if (timers.size >= MAX_TIMERS) return -1
        val id = nextTimerId++
        // Acrobat takes the period in milliseconds and a zero means "as often as you can", which
        // a viewer answers at its own frame rate rather than in a loop. The delay counts from
        // now on the runner's clock, not from the last pump, which may be long ago (#367).
        val safePeriod = if (period <= 0) 0L else period
        timers[id] = Timer(id, code, safePeriod, repeats, clock() + safePeriod)
        hasTimers = true
        timersChanged?.invoke()
        return id
    }

    private fun clearTimer(id: Int) {
        if (timers.remove(id) == null) return
        hasTimers = timers.isNotEmpty()
        timersChanged?.invoke()
    }

    /**
     * The code of the oldest timer due at [now] whose id is not in [ran], and that timer moves on to
     * its next round, or null when none is due. A pump takes them one at a time, so the timers it
     * does not reach in its slice stay due, in order, for the next pump (#959), and a timer that an
     * earlier one of the pump cleared is no longer here to take (HTML, 8.6; #867).
     */
    fun takeDue(now: Long, ran: MutableSet<Int>): String? {
        val timer = timers.values.filter { it.dueAt <= now && it.id !in ran }.minByOrNull { it.dueAt } ?: return null
        ran += timer.id
        if (timer.repeats) timer.dueAt = now + timer.period else timers.remove(timer.id)
        hasTimers = timers.isNotEmpty()
        return timer.code
    }

    /** When the next timer is due, or null when none is waiting. */
    fun nextTimerDue(): Long? = timers.values.minOfOrNull { it.dueAt }

    /** True when a script has a timer waiting. */
    @kotlin.concurrent.Volatile
    var hasTimers: Boolean = false
        private set

    /** The runner's clock, which the timers are measured on. Set by the runner. */
    var clock: () -> Long = { 0L }

    /** Called when a script sets or clears a timer. Set by the runner. */
    var timersChanged: (() -> Unit)? = null

    /* ─── small conversions ─────────────────────────────────────────────── */

    private fun text(value: Any?): String = when (value) {
        null -> ""
        is Double -> if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()
        else -> value.toString()
    }

    private fun List<Any?>.str(index: Int): String = text(getOrNull(index))
    private fun List<Any?>.int(index: Int): Int = (getOrNull(index) as? Double)?.toInt() ?: 0
    private fun List<Any?>.double(index: Int): Double = (getOrNull(index) as? Double) ?: 0.0
    /** A widget index, -1 for the whole field. */
    private fun List<Any?>.widget(index: Int): Int = (getOrNull(index) as? Double)?.toInt() ?: -1
    private fun List<Any?>.bool(index: Int): Boolean = getOrNull(index) == true

    @Suppress("UNCHECKED_CAST")
    private fun List<Any?>.map(index: Int): Map<String, Any?> =
        (getOrNull(index) as? Map<String, Any?>) ?: emptyMap()

    private companion object {
        const val REQUIRED = 1 shl 1
        const val PUSH_BUTTON = 1 shl 16
        const val RADIO = 1 shl 15
        const val COMBO = 1 shl 17
        const val EDITABLE = 1 shl 18
        const val PASSWORD = 1 shl 13
        const val COMB = 1 shl 24
    }
}

/** How many pages the word queries of a script remember (#1265). */
private const val MAX_WORD_PAGES = 4

/** The most timers one document may have set at once (#959). */
private const val MAX_TIMERS = 1000

/**
 * The words of a page's text, as `getPageNumWords` and `getPageNthWord` count them: split at ASCII
 * white space only, so a no-break space stays inside a word, as Acrobat counts it. `\s` also
 * matches the Unicode spaces on Kotlin/JS, so it gave another count in a browser (#883).
 */
internal fun pageWordsOf(text: String): List<String> = text.split(ASCII_SPACES).filter { it.isNotEmpty() }

private val ASCII_SPACES = Regex("[ \\t\\n\\u000B\\u000C\\r]+")
