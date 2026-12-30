package hu.gergoimre.selfaccounting.nav.onlineszamla

import hu.gergoimre.selfaccounting.nav.common.NavXml
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceData
import org.xml.sax.SAXException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import javax.xml.XMLConstants
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.Schema
import javax.xml.validation.SchemaFactory

/** Reads and writes the `InvoiceData` document that manageInvoice sends and queryInvoiceData returns (base64 in the API XML). */
object InvoiceDataCodec {
    // Well above any real invoice; stops a hostile gzip payload from exhausting memory.
    private const val MAX_DECOMPRESSED_BYTES = 64L * 1024 * 1024
    private const val GUNZIP_BUFFER_BYTES = 8192

    private val xml =
        NavXml(
            hu.gergoimre.selfaccounting.nav.xml.osa.data.ObjectFactory::class.java,
            hu.gergoimre.selfaccounting.nav.xml.osa.base.ObjectFactory::class.java,
            hu.gergoimre.selfaccounting.nav.xml.ntca.ObjectFactory::class.java,
        )

    private val schema: Schema by lazy {
        val factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        val sources =
            listOf("xsd/ntca/common.xsd", "xsd/osa/invoiceBase.xsd", "xsd/osa/invoiceData.xsd").map { path ->
                val url = InvoiceDataCodec::class.java.classLoader.getResource(path) ?: error("missing schema resource $path")
                StreamSource(url.openStream(), url.toExternalForm())
            }
        factory.newSchema(sources.toTypedArray())
    }

    /** Parses invoice data bytes; [compressed] is NAV's `compressedContentIndicator` (gzip). */
    fun decode(
        bytes: ByteArray,
        compressed: Boolean,
    ): InvoiceData = xml.unmarshalAs<InvoiceData>(plainBytes(bytes, compressed))

    /** The InvoiceData XML itself, gunzipped when NAV sent it compressed. */
    fun plainBytes(
        bytes: ByteArray,
        compressed: Boolean,
    ): ByteArray = if (compressed) gunzip(bytes) else bytes

    fun encode(data: InvoiceData): ByteArray = xml.marshal(data)

    /**
     * Checks the bytes against invoiceData.xsd and returns the violations (empty when valid). NAV runs
     * the same check asynchronously and reports it as `SCHEMA_VIOLATION`; checking first gives a clear
     * message before anything is submitted.
     */
    fun schemaViolations(bytes: ByteArray): List<String> {
        val violations = mutableListOf<String>()
        val validator = schema.newValidator()
        validator.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        validator.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        validator.errorHandler =
            object : org.xml.sax.ErrorHandler {
                override fun warning(e: org.xml.sax.SAXParseException) = Unit

                override fun error(e: org.xml.sax.SAXParseException) {
                    violations += "line ${e.lineNumber}: ${e.message}"
                }

                override fun fatalError(e: org.xml.sax.SAXParseException) = throw e
            }
        try {
            validator.validate(StreamSource(ByteArrayInputStream(bytes)))
        } catch (e: SAXException) {
            violations += "not well-formed: ${e.message}"
        }
        return violations
    }

    private fun gunzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
            val buffer = ByteArray(GUNZIP_BUFFER_BYTES)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total >
                    MAX_DECOMPRESSED_BYTES
                ) {
                    throw InvoiceDataException("compressed invoice data expands beyond $MAX_DECOMPRESSED_BYTES bytes")
                }
                out.write(buffer, 0, n)
            }
        }
        return out.toByteArray()
    }
}
