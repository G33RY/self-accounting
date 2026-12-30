package hu.gergoimre.selfaccounting.nav.common

import jakarta.xml.bind.JAXBContext
import jakarta.xml.bind.JAXBElement
import jakarta.xml.bind.Marshaller
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.xml.datatype.DatatypeConstants
import javax.xml.datatype.DatatypeFactory
import javax.xml.datatype.XMLGregorianCalendar
import javax.xml.stream.XMLInputFactory

/**
 * JAXB (un)marshalling for one family of NAV schemas. Parsing refuses DTDs and external entities, since
 * the bytes come from the network or from base64 payloads.
 */
class NavXml(
    vararg objectFactories: Class<*>,
) {
    private val context: JAXBContext = JAXBContext.newInstance(*objectFactories)
    private val inputFactory: XMLInputFactory =
        XMLInputFactory.newFactory().apply {
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        }

    /** Single-line UTF-8 XML: eÁFA requires it and Online Számla accepts it. */
    fun marshal(root: Any): ByteArray {
        val out = ByteArrayOutputStream()
        context
            .createMarshaller()
            .apply {
                setProperty(Marshaller.JAXB_ENCODING, "UTF-8")
                setProperty(Marshaller.JAXB_FORMATTED_OUTPUT, false)
            }.marshal(root, out)
        return out.toByteArray()
    }

    fun unmarshal(bytes: ByteArray): Any {
        val reader = inputFactory.createXMLStreamReader(ByteArrayInputStream(bytes))
        try {
            val result = context.createUnmarshaller().unmarshal(reader)
            return if (result is JAXBElement<*>) result.value else result
        } finally {
            reader.close()
        }
    }

    inline fun <reified T> unmarshalAs(bytes: ByteArray): T {
        val result = unmarshal(bytes)
        return result as? T ?: throw IllegalArgumentException("expected ${T::class.simpleName}, got ${result::class.simpleName}")
    }
}

/** Conversions between java.time and the XMLGregorianCalendar the generated classes use. */
object NavTime {
    private val DATATYPES: DatatypeFactory = DatatypeFactory.newInstance()
    private val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** NAV's header timestamp: UTC with exactly three fraction digits, e.g. `2026-12-27T14:05:09.120Z`. */
    fun timestamp(instant: Instant): XMLGregorianCalendar = DATATYPES.newXMLGregorianCalendar(TIMESTAMP.format(instant))

    fun date(date: LocalDate): XMLGregorianCalendar =
        DATATYPES.newXMLGregorianCalendarDate(date.year, date.monthValue, date.dayOfMonth, DatatypeConstants.FIELD_UNDEFINED)

    fun toLocalDate(value: XMLGregorianCalendar): LocalDate = LocalDate.of(value.year, value.month, value.day)

    fun toInstant(value: XMLGregorianCalendar): Instant = value.toGregorianCalendar().toInstant()
}
