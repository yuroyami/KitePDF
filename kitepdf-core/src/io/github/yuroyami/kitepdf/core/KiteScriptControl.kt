package io.github.yuroyami.kitepdf.core

/**
 * The form control of a scripted document that has the focus and that the reader can change, as
 * [KiteScriptHandler.focusedControl] gives it (#1280). It says what the control held at the call.
 */
public class KiteScriptControl(
    /** Which control this is. Two answers for one control of an open chapter have the same key. */
    public val key: String,
    public val kind: Kind,
    /** The text in a text field. For a list, the label of its first chosen option, or an empty text. */
    public val value: String,
    /** The page that shows the control. */
    public val location: KiteLocation,
    /** Where the control is on its page, in display space. */
    public val rect: KiteRectangle,
    /** The `type` of an `input`, such as `text`, `password` or `number`, and an empty text for the other kinds. */
    public val inputType: String = "",
    /** The most UTF-16 code units the reader may type, or null for no limit. */
    public val maxLength: Int? = null,
    /** The options of a list, in order. */
    public val options: List<Option> = emptyList(),
    /** Whether the reader may choose more than one option. */
    public val isMultiple: Boolean = false,
    /** The name of the control for a screen reader: its `aria-label`, its label's text or its `title`; else null. */
    public val label: String? = null,
) {
    /** What the reader does with a control. */
    public enum class Kind {
        /** Types one line of text. */
        TextField,

        /** Types text of several lines. */
        TextArea,

        /** Chooses from [options]. */
        Choice,
    }

    /** One option of a list. A reader cannot choose one that is not [isEnabled]. */
    public class Option(public val label: String, public val isSelected: Boolean, public val isEnabled: Boolean = true)
}
