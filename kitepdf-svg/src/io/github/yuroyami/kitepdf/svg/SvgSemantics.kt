package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * What an element of an SVG says to assistive technology: its role, its name and its description, as
 * SVG Accessibility API Mappings 1.0 computes them (7.1), over Accessible Name and Description 1.1.
 *
 * @property role the first token of `role` that ARIA or Graphics ARIA has, such as `img` or `graphics-symbol`.
 * @property roleDescription the author's own word for the role, from `aria-roledescription`.
 * @property label the name that `aria-labelledby` or `aria-label` gives. It stands for the words of the element too.
 * @property name [label], else the text of the child `<title>`, else the `xlink:title` of a link.
 * @property description `aria-describedby`, else the child `<desc>`, else a title that is not the name.
 * @property language the language of [name], or the one of the element when it has no name.
 * @property isHidden whether `aria-hidden` takes the element out, with all inside it.
 */
@KiteRawApi
public class SvgSemantics internal constructor(
    public val role: String?,
    public val roleDescription: String?,
    public val label: String?,
    public val name: String?,
    public val description: String?,
    public val language: String?,
    public val isHidden: Boolean,
) {
    /** `role="presentation"` or `role="none"`: the element itself means nothing, and what is inside still does. */
    public val isPresentational: Boolean get() = role == "presentation" || role == "none"

    /** Whether the role makes the content presentational, so that only the name and the description are heard. */
    public val hidesContent: Boolean get() = role == "img" || role == "image" || role == "graphics-symbol"

    public companion object {
        /**
         * What [el] says.
         *
         * @param find the element with an id, for `aria-labelledby` and `aria-describedby`.
         */
        public fun of(el: KiteXmlNode.Element, find: (String) -> KiteXmlNode.Element?): SvgSemantics {
            val role = el.attrs["role"]?.lowercase()?.split(WHITE)?.firstOrNull { it in ROLES }
            val language = languageOf(el)
            val label = referenced(el, "aria-labelledby", find) ?: el.attrs["aria-label"]?.let(::squeezed)
            val title = child(el, "title", language)
            val titleText = title?.let(::textOf)
            // KiteXml drops prefixes, so xlink:title reads as title. SVG has no title attribute of its own.
            val tip = if (el.tag.equals("a", ignoreCase = true)) el.attrs["title"]?.let(::squeezed) else null
            val name = label ?: titleText ?: tip
            val description = referenced(el, "aria-describedby", find) ?: child(el, "desc", language)?.let(::textOf)
                ?: titleText.takeIf { label != null } ?: tip.takeIf { label != null || titleText != null }
            return SvgSemantics(
                role = role,
                roleDescription = el.attrs["aria-roledescription"]?.let(::squeezed),
                label = label,
                name = name,
                description = description.takeIf { it != name },
                language = if (label == null && titleText != null && title != null) languageOf(title) else language,
                isHidden = el.attrs["aria-hidden"]?.trim().equals("true", ignoreCase = true),
            )
        }

        /** The language of [el]: its own `xml:lang` or `lang`, else the one of the nearest parent. `und` is none. */
        internal fun languageOf(el: KiteXmlNode.Element): String? =
            generateSequence(el) { it.parent }.firstNotNullOfOrNull { it.attrs["lang"]?.trim() }
                ?.takeUnless { it.isEmpty() || it.equals("und", ignoreCase = true) }

        /** The texts of the elements that [attribute] lists, in its order, or null when they say nothing (accname 1.1, 4.3.2, 2B). */
        private fun referenced(el: KiteXmlNode.Element, attribute: String, find: (String) -> KiteXmlNode.Element?): String? {
            val ids = el.attrs[attribute]?.split(WHITE)?.filter { it.isNotEmpty() }?.take(MAX_REFERENCES) ?: return null
            // A name that is made for another one does not follow references again, so a circle ends here.
            return ids.mapNotNull { id -> find(id)?.let(::alternativeOf) }.joinToString(" ").takeIf { it.isNotEmpty() }
        }

        /** The text that stands for [el] in the name of another element. It may be hidden there. */
        private fun alternativeOf(el: KiteXmlNode.Element): String? =
            el.attrs["aria-label"]?.let(::squeezed) ?: child(el, "title", languageOf(el))?.let(::textOf) ?: textOf(el)

        /** The text in [el], with the names of what has one, or null when it is blank. */
        private fun textOf(el: KiteXmlNode.Element): String? {
            val out = StringBuilder()
            var left = MAX_NODES
            fun add(node: KiteXmlNode.Element, depth: Int) {
                for (part in node.children) {
                    if (--left < 0 || depth > MAX_DEPTH) return
                    when (part) {
                        is KiteXmlNode.Text -> out.append(part.text)
                        is KiteXmlNode.Element -> {
                            val tag = part.tag.lowercase()
                            if (tag in SILENT || part.attrs["aria-hidden"].equals("true", ignoreCase = true)) continue
                            // The words of two shapes do not run together, and those of a tspan do.
                            if (tag !in INLINE) out.append(' ')
                            val said = part.attrs["aria-label"]?.let(::squeezed) ?: child(part, "title", null)?.takeIf { tag !in INLINE }?.let(::textOf)
                            if (said != null) out.append(said) else add(part, depth + 1)
                            if (tag !in INLINE) out.append(' ')
                        }
                        is KiteXmlNode.Comment -> {}
                    }
                }
            }
            add(el, 0)
            return squeezed(out.toString())
        }

        /**
         * The child [tag] of [el] to read, when there are several in different languages (SVG 2, 5.7.2): the one in
         * the [language] of the image, else in English, as `<switch>` chooses with no user to ask, else the first.
         */
        private fun child(el: KiteXmlNode.Element, tag: String, language: String?): KiteXmlNode.Element? {
            val all = el.children.filterIsInstance<KiteXmlNode.Element>().filter { it.tag.equals(tag, ignoreCase = true) }
            if (all.size < 2) return all.firstOrNull()
            fun primary(of: String?) = of?.substringBefore('-')?.lowercase()
            return listOfNotNull(primary(language), "en").firstNotNullOfOrNull { want -> all.firstOrNull { primary(languageOf(it)) == want } } ?: all.first()
        }

        /** [text] with each run of white space as one space, or null when nothing is left. */
        private fun squeezed(text: String): String? = text.trim().replace(WHITE, " ").takeIf { it.isNotEmpty() }

        private val WHITE = Regex("\\s+")
        private const val MAX_REFERENCES = 64
        private const val MAX_NODES = 2_000
        private const val MAX_DEPTH = 64

        private val INLINE = setOf("tspan", "textpath", "a", "b", "i", "em", "strong", "span", "code", "sub", "sup", "small")

        /** What the text of another element does not have: the metadata, and what is never drawn. */
        private val SILENT = setOf("title", "desc", "metadata", "style", "script", "defs")

        /** The roles of ARIA 1.2 and of Graphics ARIA. An unknown token is passed over (ARIA 1.2, 5.4). */
        private val ROLES: Set<String> = (
            "alert alertdialog application article banner blockquote button caption cell checkbox code columnheader combobox " +
                "complementary contentinfo definition deletion dialog directory document emphasis feed figcaption figure form generic grid " +
                "gridcell group heading image img insertion link list listbox listitem log main marquee math menu menubar menuitem " +
                "menuitemcheckbox menuitemradio meter navigation none note option paragraph presentation progressbar radio " +
                "radiogroup region row rowgroup rowheader scrollbar search searchbox separator slider spinbutton status strong " +
                "subscript superscript switch tab table tablist tabpanel term textbox time timer toolbar tooltip tree treegrid " +
                "treeitem graphics-document graphics-object graphics-symbol"
            ).split(' ').toSet()
    }
}
