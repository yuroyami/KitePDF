package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.withLock

/**
 * The live values of a document's form fields, while the reader has it open.
 *
 * A file's own values are what [PdfFormField.value] reports, and they never
 * change. This holds what the form looks like now: what the reader typed, what
 * a script wrote, which box is ticked. A viewer draws from it, a script reads
 * and writes it, and [io.github.yuroyami.kitepdf.writer.PdfEditor] saves it.
 *
 * Nothing here touches the file. Saving is a separate step, so a reader can fill
 * a form, change its mind, and close without writing anything.
 *
 * ```kotlin
 * val state = PdfFormState(doc)
 * state.setValue("total", "42")
 * state.value("total")          // "42"
 * doc.formField("total")?.value // still what the file says
 * ```
 *
 * A viewer keeps one for as long as the document is open, and reads [revision] to know when to
 * redraw. Reads and writes are safe from two threads, because a document's scripts run on a
 * thread of their own while the viewer draws on its own: the engine that runs the scripts is
 * confined to one thread, but the values it writes are read by another.
 */
public class PdfFormState(private val document: PdfDocument) {

    private val lock = io.github.yuroyami.kitepdf.core.KiteLock()
    private val values = HashMap<String, String>()
    private val choices = HashMap<String, PdfChoiceSelection>()
    private val fieldChanges = HashMap<String, Int>()
    private val hidden = HashMap<String, Boolean>()

    /** What [setHidden] said of single widgets, by field and widget index. */
    private val hiddenWidgets = HashMap<String, Map<Int, Boolean>>()
    private val readOnly = HashMap<String, Boolean>()
    private val textColors = HashMap<String, List<Double>>()
    private val formatted = HashMap<String, String>()
    private val listeners = ArrayList<(Change) -> Unit>()

    /**
     * How many changes this state has seen. A viewer that keeps a drawn page can
     * compare it with the number it drew at to know whether anything moved. It is read
     * under the same lock that guards the writes, so a thread that did not write it still
     * sees the latest number (#364).
     */
    public val revision: Int get() = lock.withLock { changes }

    private var changes = 0

    /**
     * Captures the accepted values, choice selections and field flags at one instant. A
     * renderer can keep this copy through a suspended or repeated draw, so a script cannot
     * change the form halfway through constructing its appearances (ISO 32000-1, 12.7.3.3).
     * All state and revision counters are copied together under the same lock.
     *
     * The copy can be edited and reset independently. It starts with the same [revision]
     * and [fieldRevision] values, but has no change listeners. It still reads unchanged
     * fields and their defaults from the same document, which must remain open while the
     * copy is used; this does not clone or save the document.
     */
    public fun snapshot(): PdfFormState = lock.withLock {
        PdfFormState(document).also { copy ->
            copy.values.putAll(values)
            copy.choices.putAll(choices)
            copy.fieldChanges.putAll(fieldChanges)
            copy.hidden.putAll(hidden)
            copy.hiddenWidgets.putAll(hiddenWidgets)
            copy.readOnly.putAll(readOnly)
            copy.textColors.putAll(textColors)
            copy.formatted.putAll(formatted)
            copy.changes = changes
        }
    }

    /** What changed, for a listener that redraws only the widgets that moved. */
    public class Change internal constructor(
        /** The fully qualified name of the field that changed. */
        public val fieldName: String,
        /** What the field shows now. */
        public val value: String,
        /** True when the change was visibility or read-only rather than the value. */
        public val flagsOnly: Boolean = false,
    ) {
        /** The complete choice value when this change belongs to a choice field. */
        public val choiceSelection: PdfChoiceSelection? get() = typedChoice
        internal var typedChoice: PdfChoiceSelection? = null
    }

    /** Changes and reset requests for this field alone; useful for discarding a stale edit. */
    public fun fieldRevision(fieldName: String): Int = lock.withLock { fieldChanges[fieldName] ?: 0 }

    /**
     * Cancels a pending choice edit only while its [expectedRevision] is still current.
     * This advances the field revision without changing its value or requesting a redraw,
     * so an Escape during validation can prevent the eventual store (ISO 32000-1, 12.6.3
     * and 12.7.4.4). If the edit already committed or another change intervened, returns
     * false and leaves that newer state intact.
     */
    public fun cancelChoiceTransaction(fieldName: String, expectedRevision: Int): Boolean {
        if (choiceField(fieldName) == null) return false
        return lock.withLock {
            if ((fieldChanges[fieldName] ?: 0) != expectedRevision) false
            else { invalidate(fieldName); true }
        }
    }

    internal fun choiceField(fieldName: String): PdfFormField? = document.formField(fieldName)?.takeIf {
        it.type == PdfFormField.FieldType.Choice
    }

    /** The complete live choice value, falling back to the unchanged source file. */
    public fun choiceSelection(fieldName: String): PdfChoiceSelection? =
        lock.withLock { choices[fieldName] } ?: choiceField(fieldName)?.choiceSelection

    /**
     * Stores one validated selection and publishes one revision. Returns false for a missing
     * field or an invalid value. Programmatic writes, like [setValue], may update read-only
     * fields. A user transaction should use the overload with an expected field revision.
     */
    public fun setChoiceSelection(fieldName: String, selection: PdfChoiceSelection): Boolean =
        setChoice(fieldName, selection, expectedRevision = null, sourceValue = false)

    /**
     * Commits only if the field has not changed since [expectedRevision] and remains visible
     * and writable. The revision check and update share one lock, so a late script cannot
     * replace a newer choice or one whose flags changed while the script ran.
     * This overload can also restore the exact parsed source or default selection, including
     * unresolved source values, when an editor cancels an edit. Arbitrary unresolved values
     * remain invalid; user commits should first call [PdfFormField.validateChoiceSelection].
     */
    public fun setChoiceSelection(fieldName: String, selection: PdfChoiceSelection, expectedRevision: Int): Boolean =
        setChoice(fieldName, selection, expectedRevision, sourceValue = false)

    private fun setChoice(
        fieldName: String, selection: PdfChoiceSelection, expectedRevision: Int?, sourceValue: Boolean,
        invalidateOnNoChange: Boolean = false,
    ): Boolean {
        val field = choiceField(fieldName) ?: return false
        val restoresSource = expectedRevision != null &&
            (selection == field.choiceSelection || selection == field.defaultChoiceSelection)
        val valid = if (sourceValue || restoresSource) selection else field.validateChoiceSelection(selection)
        if (valid == null) {
            io.github.yuroyami.kitepdf.core.kiteWarn { "form: refused invalid choice for $fieldName" }
            return false
        }
        // A visibility that changes after this moves the field's revision, which the lock below checks.
        val hiddenNow = isHidden(fieldName)
        val scalar = field.choiceValues(valid).firstOrNull() ?: ""
        var event: Change? = null
        val accepted = lock.withLock {
            if (expectedRevision != null && ((fieldChanges[fieldName] ?: 0) != expectedRevision ||
                    (readOnly[fieldName] ?: field.isReadOnly) || hiddenNow)) return@withLock false
            if ((choices[fieldName] ?: field.choiceSelection) != valid) {
                choices[fieldName] = valid
                values[fieldName] = scalar
                changed(fieldName)
                event = Change(fieldName, scalar).also { it.typedChoice = valid }
            } else if (invalidateOnNoChange) {
                invalidate(fieldName)
            }
            true
        }
        event?.let(::publish)
        return accepted
    }

    private fun changed(fieldName: String) {
        changes++
        invalidate(fieldName)
    }

    /** A reset cancels pending edits even when it has no visible value to replace. */
    private fun invalidate(fieldName: String) {
        fieldChanges[fieldName] = (fieldChanges[fieldName] ?: 0) + 1
    }

    /**
     * The live scalar value, or the file's own value. For choices this is a lossy view: the
     * first selected export in option order, never a joined list. Use [choiceSelection] for
     * multiple selections and to distinguish an empty selection from an empty export.
     */
    public fun value(fieldName: String): String? =
        lock.withLock { values[fieldName] } ?: document.formField(fieldName)?.value

    /** True when this state has its own value for the field, so the file's is out of date. */
    public fun isChanged(fieldName: String): Boolean = lock.withLock { fieldName in values }

    /** Every field this state has a value for, in the order they were first set. */
    public val changedFields: Set<String> get() = lock.withLock { values.keys.toSet() }

    /**
     * Sets the value shown for [fieldName]. Does nothing when the document has no
     * such field, so a script that names a missing field cannot grow the state.
     */
    public fun setValue(fieldName: String, value: String) {
        val field = document.formField(fieldName) ?: return
        if (field.type == PdfFormField.FieldType.Choice) {
            val selection = field.choiceSelectionForValue(value)
            if (selection != null) setChoiceSelection(fieldName, selection)
            else io.github.yuroyami.kitepdf.core.kiteWarn { "form: refused unavailable choice value for $fieldName" }
            return
        }
        val changed = lock.withLock {
            if (values[fieldName] == value) false else {
                values[fieldName] = value
                formatted.remove(fieldName)
                changed(fieldName)
                true
            }
        }
        if (changed) publish(Change(fieldName, value))
    }

    /**
     * Sets the value of the text field [fieldName] only while its [fieldRevision] is still
     * [expectedRevision], so an answer worked out for an older value does not replace a value
     * the host or a script wrote meanwhile (#735). Returns false, and changes nothing, when the
     * field changed since, is not a text or button field of the document, or is a choice field,
     * which takes [setChoiceSelection].
     */
    public fun setValue(fieldName: String, value: String, expectedRevision: Int): Boolean {
        val field = document.formField(fieldName) ?: return false
        if (field.type == PdfFormField.FieldType.Choice) return false
        val changed = lock.withLock {
            if ((fieldChanges[fieldName] ?: 0) != expectedRevision) return false
            if (values[fieldName] == value) false else {
                values[fieldName] = value
                formatted.remove(fieldName)
                changed(fieldName)
                true
            }
        }
        if (changed) publish(Change(fieldName, value))
        return true
    }

    /** Drops this state's value for [fieldName], so the file's own value shows again. */
    public fun reset(fieldName: String) {
        if (document.formField(fieldName) == null) return
        val removed = lock.withLock {
            choices.remove(fieldName)
            val dropped = formatted.remove(fieldName) != null
            if (values.remove(fieldName) == null && !dropped) {
                invalidate(fieldName)
                false
            } else { changed(fieldName); true }
        }
        if (removed) publish(Change(fieldName, value(fieldName) ?: "").also { it.typedChoice = choiceSelection(fieldName) })
    }

    /** Drops every value, visibility and read-only change this state holds. */
    public fun resetAll() {
        val allNames = document.formFields.map { it.fullyQualifiedName }
        val touched = lock.withLock {
            for (name in allNames) invalidate(name)
            if (values.isEmpty() && hidden.isEmpty() && hiddenWidgets.isEmpty() && readOnly.isEmpty() && textColors.isEmpty() && formatted.isEmpty()) return
            val names = values.keys + hidden.keys + hiddenWidgets.keys + readOnly.keys + textColors.keys + formatted.keys
            values.clear()
            choices.clear()
            hidden.clear()
            hiddenWidgets.clear()
            readOnly.clear()
            textColors.clear()
            formatted.clear()
            changes++
            names
        }
        for (name in touched) publish(Change(name, value(name) ?: "").also { it.typedChoice = choiceSelection(name) })
    }

    /**
     * Whether the field is drawn: what this state says, or the Hidden flag of the
     * field's own widget (ISO 32000-1 §12.5.3, Table 165, bit 2). A script changes
     * it through `field.display` or `field.hidden`. A field whose widgets were hidden one at a
     * time counts as hidden when none of them shows.
     */
    public fun isHidden(fieldName: String): Boolean {
        val (single, whole) = lock.withLock { hiddenWidgets[fieldName] to hidden[fieldName] }
        val widgets = document.formField(fieldName)?.widgets.orEmpty()
        if (single != null) return widgets.indices.all { single[it] ?: whole ?: isHiddenInFile(widgets[it]) }
        return whole ?: isHiddenInFile(widgets.firstOrNull())
    }

    /**
     * Whether widget [widgetIndex] of the field is hidden, where the index is its place in
     * [PdfFormField.widgets]: what this state says of the widget, or of the whole field, or the
     * Hidden flag of that widget (ISO 32000-1 §12.5.3, Table 165, bit 2). A field drawn in several
     * places may show one and hide another. False when the field has no such widget (#1256).
     */
    public fun isHidden(fieldName: String, widgetIndex: Int): Boolean {
        val widget = document.formField(fieldName)?.widgets?.getOrNull(widgetIndex) ?: return false
        return hiddenOverride(fieldName, widgetIndex) ?: isHiddenInFile(widget)
    }

    private fun isHiddenInFile(widget: PdfFormField.Widget?): Boolean {
        if (widget == null) return false
        val flags = (widget.dict["F"]?.resolve(document) as? io.github.yuroyami.kitepdf.core.parser.PdfInt)
            ?.value?.toInt() ?: 0
        return (flags and HIDDEN_FLAG) != 0
    }

    /** What this state says about the visibility of one widget, or null when it leaves that to the file. */
    internal fun hiddenOverride(fieldName: String, widgetIndex: Int): Boolean? =
        lock.withLock { hiddenWidgets[fieldName]?.get(widgetIndex) ?: hidden[fieldName] }

    /** The same for the widget whose annotation dictionary is [widget], which a renderer holds. */
    internal fun hiddenOverride(fieldName: String, widget: PdfDictionary): Boolean? {
        val (single, whole) = lock.withLock { hiddenWidgets[fieldName] to hidden[fieldName] }
        if (single == null) return whole
        val widgets = document.formField(fieldName)?.widgets.orEmpty()
        val index = widgets.indexOfFirst { it.dict === widget }.takeIf { it >= 0 } ?: widgets.indexOfFirst { it.dict == widget }
        return single[index] ?: whole
    }

    /**
     * Gives each selected field its default value (`/DV`) back, or no value when it has none, as
     * a reset-form action and a script's `resetForm` do (ISO 32000-1, 12.7.5.3). A name selects
     * that field and every field below it, so `address` selects `address.street`. With
     * [exclude], every field that the names do not select is reset instead. With no names at
     * all, every field is reset. A push button and a signature keep theirs, and visibility and
     * read-only changes stay (#439).
     */
    public fun resetForm(fields: Collection<String>? = null, exclude: Boolean = false) {
        for (field in document.formFields) {
            val name = field.fullyQualifiedName
            if (fields != null) {
                val named = fields.any { name == it || name.startsWith("$it.") }
                if (named == exclude) continue
            }
            if (field.type == PdfFormField.FieldType.Signature) continue
            if (field.type == PdfFormField.FieldType.Button && (field.flags and PUSH_BUTTON_FLAG) != 0) continue
            if (field.type == PdfFormField.FieldType.Choice) {
                if (field.defaultChoiceSelection == field.choiceSelection) reset(name)
                else setChoice(name, field.defaultChoiceSelection, expectedRevision = null, sourceValue = true, invalidateOnNoChange = true)
                continue
            }
            val empty = if (field.type == PdfFormField.FieldType.Button) "Off" else ""
            val default = field.defaultValue ?: empty
            // When the file's own value is the default, the file's appearance shows it as it is.
            if ((field.value ?: empty) == default) reset(name) else setValue(name, default)
        }
    }

    /**
     * Performs a reset-form action: the fields it names, by name or by reference, or every field
     * but those when its Include/Exclude flag is set, or every field when it names none. See the
     * other [resetForm].
     */
    public fun resetForm(action: PdfAction.ResetForm) {
        val names = action.fields?.mapNotNull { entry ->
            // A reference that leads nowhere names no field.
            when (val item = if (entry is PdfReference) document.resolve(entry) else entry) {
                is PdfString -> item.asText()
                is PdfDictionary -> runCatching { PdfFormField.qualifiedNameOf(item, document) }.getOrNull()
                else -> null
            }
        }
        resetForm(names, exclude = names != null && (action.flags and INCLUDE_EXCLUDE_FLAG) != 0)
    }

    /** Hides or shows the whole field, whatever the file's own flags say. */
    public fun setHidden(fieldName: String, value: Boolean) {
        if (document.formField(fieldName) == null) return
        val changed = lock.withLock {
            val single = hiddenWidgets.remove(fieldName) != null
            if (hidden[fieldName] == value && !single) false else { hidden[fieldName] = value; changed(fieldName); true }
        }
        if (changed) publish(Change(fieldName, this.value(fieldName) ?: "", flagsOnly = true).also { it.typedChoice = choiceSelection(fieldName) })
    }

    /**
     * Hides or shows widget [widgetIndex] of the field and leaves its other widgets, as a script does
     * through `getField("name.1").hidden` (Acrobat JavaScript, Doc.getField; #1256). Does nothing when
     * the field has no such widget. A later [setHidden] of the whole field counts for every widget again.
     */
    public fun setHidden(fieldName: String, widgetIndex: Int, value: Boolean) {
        val widgets = document.formField(fieldName)?.widgets ?: return
        if (widgetIndex !in widgets.indices) return
        val changed = lock.withLock {
            val single = hiddenWidgets[fieldName].orEmpty()
            if (single[widgetIndex] == value) false else {
                hiddenWidgets[fieldName] = single + (widgetIndex to value)
                changed(fieldName)
                true
            }
        }
        if (changed) publish(Change(fieldName, this.value(fieldName) ?: "", flagsOnly = true).also { it.typedChoice = choiceSelection(fieldName) })
    }

    /** Whether the reader may change the field: the file's own flag, unless this state says otherwise. */
    public fun isReadOnly(fieldName: String): Boolean =
        lock.withLock { readOnly[fieldName] } ?: (document.formField(fieldName)?.isReadOnly == true)

    /** Makes the field read-only, or gives it back to the reader. */
    public fun setReadOnly(fieldName: String, value: Boolean) {
        if (document.formField(fieldName) == null) return
        val changed = lock.withLock {
            if (readOnly[fieldName] == value) false else { readOnly[fieldName] = value; changed(fieldName); true }
        }
        if (changed) publish(Change(fieldName, this.value(fieldName) ?: "", flagsOnly = true).also { it.typedChoice = choiceSelection(fieldName) })
    }

    /**
     * The colour a script gave the field's text, or null for the colour of the field's own `/DA`.
     * One component is grey, three are RGB and four are CMYK, each from 0 to 1, as a script's
     * `field.textColor` holds them (Acrobat JavaScript, Field.textColor; #766).
     */
    public fun textColor(fieldName: String): List<Double>? = lock.withLock { textColors[fieldName] }

    /**
     * Draws the field's text in [components] (one grey, three RGB or four CMYK values from 0 to 1),
     * or in the colour of its `/DA` again when [components] is null. Any other count is ignored.
     */
    public fun setTextColor(fieldName: String, components: List<Double>?) {
        if (document.formField(fieldName) == null) return
        if (components != null && components.size !in setOf(1, 3, 4)) return
        val color = components?.map { if (it.isNaN()) 0.0 else it.coerceIn(0.0, 1.0) }
        val changed = lock.withLock {
            if (textColors[fieldName] == color) false else {
                if (color == null) textColors.remove(fieldName) else textColors[fieldName] = color
                changed(fieldName)
                true
            }
        }
        if (changed) publish(Change(fieldName, this.value(fieldName) ?: "", flagsOnly = true).also { it.typedChoice = choiceSelection(fieldName) })
    }

    /**
     * The text the field's format script made of its value, which the page draws in place of the
     * value, or null when the value is drawn as it is. The value itself stays as the reader typed it,
     * so a calculation still reads a number (ISO 32000-1, 12.6.3, Table 196, the F action; #758).
     * A new value drops it until the format script runs again.
     */
    public fun formattedValue(fieldName: String): String? = lock.withLock { formatted[fieldName] }

    /** Draws [text] in place of the field's value, or the value itself again when [text] is null. */
    public fun setFormattedValue(fieldName: String, text: String?) {
        if (document.formField(fieldName) == null) return
        val changed = lock.withLock {
            if (formatted[fieldName] == text) false else {
                if (text == null) formatted.remove(fieldName) else formatted[fieldName] = text
                changed(fieldName)
                true
            }
        }
        if (changed) publish(Change(fieldName, this.value(fieldName) ?: "", flagsOnly = true).also { it.typedChoice = choiceSelection(fieldName) })
    }

    /**
     * Calls [listener] after every change, with the field that moved. Returns a
     * function that stops the listening.
     */
    public fun onChange(listener: (Change) -> Unit): () -> Unit {
        lock.withLock { listeners.add(listener) }
        return { lock.withLock { listeners.remove(listener) } }
    }

    private companion object {
        /** `/F` bit 2: the annotation is not displayed. */
        private const val HIDDEN_FLAG = 1 shl 1

        /** `/Ff` bit 17 of a button field: a push button, which holds no value. */
        private const val PUSH_BUTTON_FLAG = 1 shl 16

        /** Reset-form `/Flags` bit 1: reset every field except the named ones (ISO 32000-1, Table 239). */
        private const val INCLUDE_EXCLUDE_FLAG = 1
    }

    private fun publish(change: Change) {
        // A listener that throws must not stop the others, and must not stop a script.
        for (listener in lock.withLock { listeners.toList() }) {
            try {
                listener(change)
            } catch (e: RuntimeException) {
                io.github.yuroyami.kitepdf.core.kiteWarn { "form state listener failed: ${e.message}" }
            }
        }
    }
}
