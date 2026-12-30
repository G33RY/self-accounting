package hu.gergoimre.selfaccounting.app.filing.internal.manual

import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import java.io.StringWriter
import java.time.LocalDate
import javax.xml.stream.XMLOutputFactory
import javax.xml.stream.XMLStreamWriter

/**
 * Writes a return in NAV's ÁNYK form XML ("NAV nyomtatványok xml szerkezete" v6.7): one
 * `nyomtatvany` with the taxpayer, the period and a `mezo` per filled field, keyed by its field id.
 * The spec lets a program build this file for the form filler to load and check; the `abev` block
 * (error count, hash) is ÁNYK's own and is left out. Every filled field is written, the computed
 * ones (rows 36, 76, 83, 84, 86) included, as the spec requires.
 */
object AnykXmlWriter {
    const val NAMESPACE = "http://www.apeh.hu/abev/nyomtatvanyok/2005/01"

    /**
     * The 2665A for [periodStart]–[periodEnd]: [frequency] H/N/E, [taxNumber] the 11-digit adószám, [taxId] the
     * 10-digit adóazonosító jel or blank. Amounts are thousand forints, as the engine computed them.
     */
    fun vat(
        periodStart: LocalDate,
        periodEnd: LocalDate,
        vat: VatPeriodResult,
        frequency: String,
        taxNumber: String,
        taxId: String,
    ): String {
        val fields =
            buildList {
                add(Form2665.TAX_NUMBER to taxNumber)
                if (taxId.isNotBlank()) add(Form2665.TAX_ID to taxId)
                add(Form2665.PERIOD_START to periodStart.format(FilingGuides.COMPACT_DATE))
                add(Form2665.PERIOD_END to periodEnd.format(FilingGuides.COMPACT_DATE))
                add(Form2665.FREQUENCY to frequency)
                if (vat.exemptStatusBox) add(Form2665.EXEMPT_STATUS to "X")
                for (layout in Form2665.ROWS) {
                    val row = vat.rows[layout.code] ?: continue
                    // The main sheet is filled in whole thousand forints (2665 kitöltési útmutató).
                    layout.base?.let { add(it.eazon to row.base.amountInUnitsOf(Forint.THOUSAND).toPlainString()) }
                    layout.tax?.let { add(it.eazon to row.tax.amountInUnitsOf(Forint.THOUSAND).toPlainString()) }
                    layout.taxAlso?.let { add(it.eazon to row.tax.amountInUnitsOf(Forint.THOUSAND).toPlainString()) }
                }
            }
        val out = StringWriter()
        val xml = XMLOutputFactory.newInstance().createXMLStreamWriter(out)
        xml.writeStartDocument("UTF-8", "1.0")
        xml.line()
        xml.writeStartElement("nyomtatvanyok")
        xml.writeDefaultNamespace(NAMESPACE)
        xml.line()
        xml.writeStartElement("nyomtatvany")
        xml.line()
        xml.writeStartElement("nyomtatvanyinformacio")
        xml.line()
        xml.element("nyomtatvanyazonosito", Form2665.FORM_PART)
        xml.writeStartElement("adozo")
        xml.element("adoszam", taxNumber, newline = false)
        if (taxId.isNotBlank()) xml.element("adoazonosito", taxId, newline = false)
        xml.writeEndElement()
        xml.line()
        xml.writeStartElement("idoszak")
        xml.element("tol", periodStart.format(FilingGuides.COMPACT_DATE), newline = false)
        xml.element("ig", periodEnd.format(FilingGuides.COMPACT_DATE), newline = false)
        xml.writeEndElement()
        xml.line()
        xml.writeEndElement()
        xml.line()
        xml.writeStartElement("mezok")
        xml.line()
        for ((eazon, value) in fields) {
            xml.writeStartElement("mezo")
            xml.writeAttribute("eazon", eazon)
            xml.writeCharacters(value)
            xml.writeEndElement()
            xml.line()
        }
        xml.writeEndElement()
        xml.line()
        xml.writeEndElement()
        xml.line()
        xml.writeEndElement()
        xml.line()
        xml.writeEndDocument()
        xml.close()
        return out.toString()
    }

    private fun XMLStreamWriter.element(
        name: String,
        value: String,
        newline: Boolean = true,
    ) {
        writeStartElement(name)
        writeCharacters(value)
        writeEndElement()
        if (newline) line()
    }

    private fun XMLStreamWriter.line() = writeCharacters("\n")
}
