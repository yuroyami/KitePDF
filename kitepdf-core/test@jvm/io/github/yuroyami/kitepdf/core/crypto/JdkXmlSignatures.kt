package io.github.yuroyami.kitepdf.core.crypto

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.PrivateKey
import java.security.PublicKey as JdkPublicKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.xml.crypto.Data
import javax.xml.crypto.OctetStreamData
import javax.xml.crypto.URIDereferencer
import javax.xml.crypto.dsig.CanonicalizationMethod
import javax.xml.crypto.dsig.DigestMethod
import javax.xml.crypto.dsig.Reference
import javax.xml.crypto.dsig.SignatureMethod
import javax.xml.crypto.dsig.Transform
import javax.xml.crypto.dsig.XMLObject
import javax.xml.crypto.dsig.XMLSignature
import javax.xml.crypto.dsig.XMLSignatureFactory
import javax.xml.crypto.dsig.dom.DOMSignContext
import javax.xml.crypto.dsig.dom.DOMValidateContext
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec
import javax.xml.crypto.dsig.spec.SignatureMethodParameterSpec
import javax.xml.crypto.dsig.spec.TransformParameterSpec
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** XML signatures by the JDK's own `javax.xml.crypto.dsig`, over files that are in a map. */
internal object JdkXmlSignatures {
    const val SHA1 = DigestMethod.SHA1
    const val SHA256 = DigestMethod.SHA256
    const val C14N = CanonicalizationMethod.INCLUSIVE
    const val EXCLUSIVE = CanonicalizationMethod.EXCLUSIVE
    const val C14N11 = "http://www.w3.org/2006/12/xml-c14n11"

    val factory: XMLSignatureFactory = XMLSignatureFactory.getInstance("DOM")

    fun reference(uri: String, digest: String = SHA256, transforms: List<Transform> = emptyList(), type: String? = null): Reference =
        factory.newReference(uri, factory.newDigestMethod(digest, null), transforms, type, null)

    fun transform(uri: String, parameters: TransformParameterSpec? = null): Transform = factory.newTransform(uri, parameters)

    private fun dereferencer(files: Map<String, ByteArray>) = URIDereferencer { reference, context ->
        val uri = reference.uri
        if (uri == null || uri.isEmpty() || uri.startsWith("#")) factory.uriDereferencer.dereference(reference, context)
        else OctetStreamData(ByteArrayInputStream(files[uri] ?: error("no $uri"))) as Data
    }

    fun parse(xml: ByteArray): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(ByteArrayInputStream(xml))

    fun bytes(document: Document): ByteArray = ByteArrayOutputStream().also {
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(document), StreamResult(it))
    }.toByteArray()

    /** [inside], or a new document, with a signature at the end of its root element. */
    fun sign(
        references: List<Reference>, algorithm: String, key: PrivateKey, certificates: List<ByteArray>,
        files: Map<String, ByteArray> = emptyMap(), objects: List<XMLObject> = emptyList(), inside: ByteArray? = null,
        form: String = C14N, parameters: SignatureMethodParameterSpec? = null,
    ): ByteArray {
        val signedInfo = factory.newSignedInfo(
            factory.newCanonicalizationMethod(form, null as C14NMethodParameterSpec?), factory.newSignatureMethod(algorithm, parameters), references,
        )
        val keyInfo = factory.keyInfoFactory.run { newKeyInfo(listOf(newX509Data(certificates.map(::certificate)))) }
        val document = inside?.let(::parse) ?: DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().newDocument()
        val context = DOMSignContext(key, document.documentElement ?: document)
        context.uriDereferencer = dereferencer(files)
        factory.newXMLSignature(signedInfo, keyInfo, objects, "sig", null).sign(context)
        return bytes(document)
    }

    fun certificate(der: ByteArray): X509Certificate = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

    /** Whether the JDK finds the first signature of [document] valid, its manifests too. */
    fun verifies(document: ByteArray, key: JdkPublicKey, files: Map<String, ByteArray> = emptyMap()): Boolean {
        val dom = parse(document)
        val context = DOMValidateContext(key, dom.getElementsByTagNameNS(XMLSignature.XMLNS, "Signature").item(0) as Element)
        context.uriDereferencer = dereferencer(files)
        context.setProperty("org.jcp.xml.dsig.secureValidation", false)
        context.setProperty("org.jcp.xml.dsig.validateManifests", true)
        val signature = factory.unmarshalXMLSignature(context)
        return signature.validate(context) && signature.objects.all { o ->
            (o as XMLObject).content.filterIsInstance<javax.xml.crypto.dsig.Manifest>().all { m -> m.references.all { (it as Reference).validate(context) } }
        }
    }
}
