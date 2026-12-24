package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
import java.io.ByteArrayInputStream
import java.io.File
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.transform.Source
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.SchemaFactory
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException

/**
 * Checks the markup of a package against the W3C schemas of ECMA-388, which the environment variable
 * `KITEPDF_XPS_SCHEMAS` names the folder of. They come with the standard and are not in this repository:
 * https://ecma-international.org/publications-and-standards/standards/ecma-388/ has them as a zip, "W3C Schemas".
 */
internal object XpsSchemas {
    private val folder: File? = Oracles.folder("KITEPDF_XPS_SCHEMAS", "OpenXPSDocument.xsd")
    val isThere: Boolean get() = folder != null

    fun require() { folder.orOracle("The folder of the ECMA-388 schemas (KITEPDF_XPS_SCHEMAS)") }

    /** The namespace `xml`, for which the schemas import attributes that a validator has to be told. */
    private const val XML = """<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="http://www.w3.org/XML/1998/namespace">
        <xs:attribute name="lang" type="xs:language"/><xs:attribute name="space" type="xs:NCName"/><xs:attribute name="base" type="xs:anyURI"/><xs:attribute name="id" type="xs:ID"/></xs:schema>"""

    private val schema by lazy {
        val factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
        val files = listOf("OpenXPSResourceDictionaryKey.xsd", "OpenXPSDocument.xsd", "OpenXPSDocumentStructure.xsd", "OpenXPSSignatureDefinitions.xsd").map { StreamSource(File(folder, it)) }
        factory.newSchema((listOf<Source>(StreamSource(StringReader(XML))) + files).toTypedArray())
    }

    /** What the schemas find wrong, by part. */
    fun findings(xps: ByteArray): List<String> {
        val out = ArrayList<String>()
        val zip = ZipInputStream(ByteArrayInputStream(xps))
        while (true) {
            val entry = zip.nextEntry ?: break
            val bytes = zip.readBytes()
            if (entry.name.substringAfterLast('.') !in setOf("fdseq", "fdoc", "fpage", "struct", "frag") && !entry.name.endsWith("SignatureDefinitions.xml")) continue
            // The other flavour has the same markup in namespaces of its own.
            val markup = bytes.decodeToString().replace("http://schemas.microsoft.com/xps/2005/06", "http://schemas.openxps.org/oxps/v1.0")
            val validator = schema.newValidator()
            validator.errorHandler = object : ErrorHandler {
                override fun warning(e: SAXParseException) { out += "${entry.name}: ${e.message}" }
                override fun error(e: SAXParseException) { out += "${entry.name}: ${e.message}" }
                override fun fatalError(e: SAXParseException) { out += "${entry.name}: ${e.message}" }
            }
            runCatching { validator.validate(StreamSource(StringReader(markup))) }.exceptionOrNull()?.let { out += "${entry.name}: $it" }
        }
        return out.distinct()
    }
}
