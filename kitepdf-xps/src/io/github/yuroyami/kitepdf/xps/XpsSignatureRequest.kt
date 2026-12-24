package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlEscape

/**
 * A request in a document that somebody signs it: a `SignatureDefinition` of ECMA-388, 17.2.2.
 *
 * [XpsDocument.signatureRequests] reads them, [XpsBuilder.signatureRequest] and
 * [XpsEditor.signatureRequest] add one, and an [XpsSigner] answers one. A request is part of what a
 * signature covers, so all of them go into a document before the first signature.
 */
public class XpsSignatureRequest(
    /** The `SpotID`, which no other request of the document has. A signature that answers the request has it as its `Id`. */
    public val id: String,
    /** Who is to sign, or null. */
    public val signerName: String? = null,
    /** What the signature is to mean, such as "I have read and agree", or null. */
    public val intent: String? = null,
    /** Until when, in seconds since 1970 in UTC, or null. */
    public val signBy: Long? = null,
    /** Where the signer is to sign, such as a city, or null. */
    public val location: String? = null,
    /** The page that shows the signature, or null when the request names none. */
    public val pageIndex: Int? = null,
    /** Where on that page, in points from the left. */
    public val x: Double = 0.0,
    /** Where on that page, in points from the top. */
    public val y: Double = 0.0,
) {
    override fun toString(): String = "XpsSignatureRequest($id, $signerName)"

    /** Refuses what the schema of the part does not take. */
    internal fun check() {
        require(XmlEscape.isName(id) && ':' !in id) { "The id of a signature request starts with a letter or an underscore and has no spaces or colons, unlike $id" }
        require(id != OpcNames.PACKAGE_OBJECT && id != OpcNames.SIGNATURE_TIME) { "The id $id belongs to the markup of every signature" }
        require(x.isFinite() && y.isFinite()) { "The place of a signature is not a number" }
        require(signBy == null || signBy in 0..LAST_SECOND) { "The time $signBy is not in the years 1970 to 9999" }
    }

    /** The `SignatureDefinition` with its place on the part [page], or without one when that is null. [declaration] goes into its tag. */
    internal fun markup(page: String?, declaration: String = ""): String = buildString {
        append("<SignatureDefinition").append(declaration).append(" SpotID=\"").append(XmlEscape.attribute(id)).append('"')
        signerName?.let { append(" SignerName=\"").append(XmlEscape.attribute(it)).append('"') }
        append('>')
        if (page != null) {
            append("<SpotLocation PageURI=\"").append(XmlEscape.attribute(partUri(page))).append("\" StartX=\"").append((x * UNITS_PER_POINT).toPlainDecimal(3))
                .append("\" StartY=\"").append((y * UNITS_PER_POINT).toPlainDecimal(3)).append("\"/>")
        }
        intent?.let { append("<Intent>").append(XmlEscape.text(it)).append("</Intent>") }
        signBy?.let { append("<SignBy>").append(CivilTime.of(it)).append("</SignBy>") }
        location?.let { append("<SigningLocation>").append(XmlEscape.text(it)).append("</SigningLocation>") }
        append("</SignatureDefinition>")
    }

    internal companion object {
        /** The last second of the year 9999. */
        const val LAST_SECOND = 253_402_300_799L

        val PART_TYPE: String = XpsNames.typeOf("signaturedefinitions")

        /** A whole `SignatureDefinitions` part around [definitions]. */
        fun part(flavor: XpsFlavor, definitions: List<String>): String = buildString {
            append(XML_HEAD).append("<SignatureDefinitions xmlns=\"").append(flavor.relationship(XpsSignaturePolicy.SIGNATURE_DEFINITIONS)).append("\">")
            definitions.forEach(::append)
            append("</SignatureDefinitions>")
        }

        /** The requests in [xml], the part [part]. [pageOf] gives the index of a page by its part. */
        fun read(xml: XmlDocument, part: String, pageOf: (String) -> Int?): List<XpsSignatureRequest> =
            xml.root.childrenNamed("SignatureDefinition").mapNotNull { e ->
                fun text(name: String): String? = e.child(name)?.text?.trim()?.ifEmpty { null }
                val spot = e.child("SpotLocation")
                XpsSignatureRequest(
                    id = e["SpotID"]?.trim()?.ifEmpty { null } ?: return@mapNotNull null,
                    signerName = e["SignerName"],
                    intent = text("Intent"),
                    signBy = text("SignBy")?.let(XpsMetadata::seconds),
                    location = text("SigningLocation"),
                    pageIndex = spot?.get("PageURI")?.let { resolvePart(part, it) }?.let(pageOf),
                    x = spot.points("StartX"),
                    y = spot.points("StartY"),
                )
            }

        private fun XmlElement?.points(name: String): Double = (this?.get(name)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0) / UNITS_PER_POINT
    }
}
