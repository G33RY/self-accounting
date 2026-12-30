package hu.gergoimre.selfaccounting.app.nav

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.nav.internal.NavInvoiceSource
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataCodec
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataMapper
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceOperation
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDirection as NavDirection

/**
 * NAV InvoiceData XML for tests: a cut-down copy of NAV's sample `Modositas es ervenytelenites 1.xml`
 * (nav/src/test/resources/nav-samples) with invented parties and numbers, and lines that may leave out
 * `lineVatData` and `lineGrossAmountData`, as NAV's schema allows (XSD lineVatData minOccurs="0").
 */
object NavXml {
    /** One line; [vat] null leaves out lineVatData. [rate] is a vatPercentage, or an element such as `<vatExemption>…`. */
    data class Line(
        val net: String,
        val rate: String = "0.27",
        val vat: String? = null,
        val netHuf: String = net,
        val vatHuf: String? = vat,
    )

    /** One summaryByVatRate row. */
    data class Summary(
        val net: String,
        val vat: String,
        val rate: String = "0.27",
        val netHuf: String = net,
        val vatHuf: String = vat,
    )

    /** A purchase by the owner (12345676-1-42) from an invented Hungarian supplier. */
    fun purchase(
        number: String,
        issue: String,
        lines: List<Line>,
        summaries: List<Summary>,
        currency: String = "HUF",
        simplified: Boolean = false,
    ): String {
        val netTotal = summaries.sumOf { it.net.toBigDecimal() }
        val vatTotal = summaries.sumOf { it.vat.toBigDecimal() }
        val netHufTotal = summaries.sumOf { it.netHuf.toBigDecimal() }
        val vatHufTotal = summaries.sumOf { it.vatHuf.toBigDecimal() }
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <InvoiceData xmlns="http://schemas.nav.gov.hu/OSA/3.0/data" xmlns:common="http://schemas.nav.gov.hu/NTCA/1.0/common" xmlns:base="http://schemas.nav.gov.hu/OSA/3.0/base">
              <invoiceNumber>$number</invoiceNumber>
              <invoiceIssueDate>$issue</invoiceIssueDate>
              <completenessIndicator>false</completenessIndicator>
              <invoiceMain>
                <invoice>
                  <invoiceHead>
                    <supplierInfo>
                      <supplierTaxNumber><base:taxpayerId>11111111</base:taxpayerId><base:vatCode>2</base:vatCode><base:countyCode>42</base:countyCode></supplierTaxNumber>
                      <supplierName>Example Supplier Kft</supplierName>
                      <supplierAddress><base:simpleAddress><base:countryCode>HU</base:countryCode><base:postalCode>1111</base:postalCode><base:city>Budapest</base:city><base:additionalAddressDetail>Példa utca 1.</base:additionalAddressDetail></base:simpleAddress></supplierAddress>
                    </supplierInfo>
                    <customerInfo>
                      <customerVatStatus>DOMESTIC</customerVatStatus>
                      <customerVatData><customerTaxNumber><base:taxpayerId>12345676</base:taxpayerId><base:vatCode>1</base:vatCode><base:countyCode>42</base:countyCode></customerTaxNumber></customerVatData>
                      <customerName>Saját EV</customerName>
                      <customerAddress><base:simpleAddress><base:countryCode>HU</base:countryCode><base:postalCode>1111</base:postalCode><base:city>Budapest</base:city><base:additionalAddressDetail>Minta utca 2.</base:additionalAddressDetail></base:simpleAddress></customerAddress>
                    </customerInfo>
                    <invoiceDetail>
                      <invoiceCategory>${if (simplified) "SIMPLIFIED" else "NORMAL"}</invoiceCategory>
                      <invoiceDeliveryDate>$issue</invoiceDeliveryDate>
                      <currencyCode>$currency</currencyCode>
                      <exchangeRate>1</exchangeRate>
                      <paymentMethod>TRANSFER</paymentMethod>
                      <invoiceAppearance>ELECTRONIC</invoiceAppearance>
                    </invoiceDetail>
                  </invoiceHead>
                  <invoiceLines>
                    <mergedItemIndicator>false</mergedItemIndicator>
                    ${lines.mapIndexed { i, l -> line(i + 1, l, simplified) }.joinToString("\n")}
                  </invoiceLines>
                  <invoiceSummary>
                    ${if (simplified) {
            simplifiedSummary(
                summaries,
            )
        } else {
            normalSummary(summaries, netTotal, netHufTotal, vatTotal, vatHufTotal)
        }}
                  </invoiceSummary>
                </invoice>
              </invoiceMain>
            </InvoiceData>
            """.trimStart()
    }

    /** [xml] mapped as the NAV sync maps it. */
    fun source(
        xml: String,
        operation: InvoiceOperation = InvoiceOperation.CREATE,
        direction: InvoiceDirection = InvoiceDirection.INBOUND,
    ): SourceInvoice {
        val bytes = xml.toByteArray()
        val data = InvoiceDataCodec.decode(bytes, compressed = false)
        return InvoiceDataMapper
            .toNavInvoices(data, NavDirection.valueOf(direction.name))
            .map { NavInvoiceSource.toSource(it, operation, direction, bytes, "TX-${it.invoiceNumber}") }
            .single()
    }

    private fun rate(rate: String) = if (rate.startsWith("<")) rate else "<vatPercentage>$rate</vatPercentage>"

    private fun line(
        number: Int,
        l: Line,
        simplified: Boolean,
    ): String {
        val amounts =
            if (simplified) {
                "<lineAmountsSimplified><lineVatRate><vatContent>0.2126</vatContent></lineVatRate>" +
                    "<lineGrossAmountSimplified>${l.net}</lineGrossAmountSimplified>" +
                    "<lineGrossAmountSimplifiedHUF>${l.netHuf}</lineGrossAmountSimplifiedHUF></lineAmountsSimplified>"
            } else {
                "<lineAmountsNormal>" +
                    "<lineNetAmountData><lineNetAmount>${l.net}</lineNetAmount>" +
                    "<lineNetAmountHUF>${l.netHuf}</lineNetAmountHUF></lineNetAmountData>" +
                    "<lineVatRate>${rate(l.rate)}</lineVatRate>" +
                    l.vat
                        ?.let {
                            "<lineVatData><lineVatAmount>$it</lineVatAmount><lineVatAmountHUF>${l.vatHuf}</lineVatAmountHUF></lineVatData>"
                        }.orEmpty() +
                    "</lineAmountsNormal>"
            }
        return "<line><lineNumber>$number</lineNumber><lineExpressionIndicator>false</lineExpressionIndicator>" +
            "<lineNatureIndicator>SERVICE</lineNatureIndicator><lineDescription>Szolgáltatás $number</lineDescription>$amounts</line>"
    }

    private fun normalSummary(
        summaries: List<Summary>,
        net: java.math.BigDecimal,
        netHuf: java.math.BigDecimal,
        vat: java.math.BigDecimal,
        vatHuf: java.math.BigDecimal,
    ): String =
        "<summaryNormal>" +
            summaries.joinToString("") {
                "<summaryByVatRate><vatRate>${rate(it.rate)}</vatRate>" +
                    "<vatRateNetData><vatRateNetAmount>${it.net}</vatRateNetAmount>" +
                    "<vatRateNetAmountHUF>${it.netHuf}</vatRateNetAmountHUF></vatRateNetData>" +
                    "<vatRateVatData><vatRateVatAmount>${it.vat}</vatRateVatAmount>" +
                    "<vatRateVatAmountHUF>${it.vatHuf}</vatRateVatAmountHUF></vatRateVatData>" +
                    "</summaryByVatRate>"
            } +
            "<invoiceNetAmount>$net</invoiceNetAmount><invoiceNetAmountHUF>$netHuf</invoiceNetAmountHUF>" +
            "<invoiceVatAmount>$vat</invoiceVatAmount><invoiceVatAmountHUF>$vatHuf</invoiceVatAmountHUF></summaryNormal>"

    private fun simplifiedSummary(summaries: List<Summary>): String =
        summaries.joinToString("") {
            "<summarySimplified><vatRate><vatContent>0.2126</vatContent></vatRate>" +
                "<vatContentGrossAmount>${it.net}</vatContentGrossAmount>" +
                "<vatContentGrossAmountHUF>${it.netHuf}</vatContentGrossAmountHUF></summarySimplified>"
        }
}
