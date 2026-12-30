package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSource
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.invoice.api.SourceReport
import hu.gergoimre.selfaccounting.app.invoice.api.SourceVatLine
import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.app.platform.common.HuTaxNumberFormat
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.nav.onlineszamla.Address
import hu.gergoimre.selfaccounting.nav.onlineszamla.HuTaxNumber
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceOperation
import hu.gergoimre.selfaccounting.nav.onlineszamla.LineAmounts
import hu.gergoimre.selfaccounting.nav.onlineszamla.LineNature
import hu.gergoimre.selfaccounting.nav.onlineszamla.NavInvoice
import hu.gergoimre.selfaccounting.nav.onlineszamla.OnlineSzamlaClient
import hu.gergoimre.selfaccounting.nav.onlineszamla.QueriedInvoiceData
import hu.gergoimre.selfaccounting.nav.onlineszamla.VatRate
import java.math.BigDecimal
import java.time.LocalDate
import hu.gergoimre.selfaccounting.nav.onlineszamla.CustomerVatStatus as NavCustomerVatStatus
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDirection as NavDirection
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceLine as NavInvoiceLine

/**
 * [InvoiceSource] over NAV Online Számla: the digests issued in the window, then each invoice's full
 * data with its raw XML and NAV transaction id. For a modifying or storno invoice the whole
 * modification chain is fetched too, so the base invoice is known even when it was issued outside
 * the window. Every NAV error propagates: a partial window must not look complete.
 */
class NavInvoiceSource(
    private val client: OnlineSzamlaClient,
) : InvoiceSource {
    override val enabled = true

    override fun fetch(
        direction: InvoiceDirection,
        from: LocalDate,
        to: LocalDate,
    ): List<SourceInvoice> {
        val navDirection = NavDirection.valueOf(direction.name)
        val digests = client.queryAllInvoiceDigests(navDirection, from, to)
        val fetched = linkedMapOf<String, SourceInvoice>()
        for (digest in digests) {
            val data =
                client.queryInvoiceData(digest, navDirection)
                    ?: error("NAV listed invoice ${digest.invoiceNumber} but returned no data for it")
            fetched += toSource(data, digest.operation, direction).associateBy(::identity)
        }
        val chains =
            fetched.values
                .filter { it.isModification }
                .mapNotNull { it.report.originalInvoiceNumber }
                .distinct()
        for (original in chains) {
            val partnerTaxNumber =
                fetched.values
                    .firstOrNull { it.report.originalInvoiceNumber == original }
                    ?.let {
                        if (direction == InvoiceDirection.INBOUND) it.supplierTaxNumber else it.customerTaxNumber
                    }?.filter(Char::isDigit)
                    ?.take(HuTaxNumberFormat.TORZSSZAM_DIGITS)
            for (element in client.queryAllInvoiceChainDigests(original, navDirection, partnerTaxNumber)) {
                val alreadyFetched =
                    fetched.values.any {
                        it.invoiceNumber == element.invoiceNumber &&
                            it.report.modificationIndex == element.modificationIndex
                    }
                if (alreadyFetched) continue
                val data =
                    client.queryInvoiceData(
                        invoiceNumber = element.invoiceNumber,
                        direction = navDirection,
                        supplierTaxNumber = if (direction == InvoiceDirection.INBOUND) element.supplierTaxNumber else null,
                        batchIndex = element.batchIndex,
                        operation = element.operation,
                    )
                        ?: error("NAV listed ${element.invoiceNumber} in the chain of $original but returned no data for it")
                fetched += toSource(data, element.operation, direction).associateBy(::identity)
            }
        }
        return fetched.values.toList()
    }

    private fun identity(invoice: SourceInvoice) = "${invoice.invoiceNumber}#${invoice.report.modificationIndex ?: 0}"

    companion object {
        fun toSource(
            data: QueriedInvoiceData,
            operation: InvoiceOperation,
            direction: InvoiceDirection,
        ): List<SourceInvoice> = data.invoices.map { toSource(it, operation, direction, data.invoiceDataXml, data.audit?.transactionId) }

        fun toSource(
            nav: NavInvoice,
            digestOperation: InvoiceOperation,
            direction: InvoiceDirection,
            xml: ByteArray,
            transactionId: String?,
        ): SourceInvoice {
            val split = SummaryVatSplit.of(nav)
            val issues = split.issues.toMutableList()
            val lines = nav.lines.mapNotNull { line -> sourceLine(nav, line, split.byLine[line.lineNumber], issues) }
            val summary = nav.summary
            val net = summary.netAmount ?: lines.sumOf { it.netAmount }
            val vat = summary.vatAmount ?: lines.sumOf { it.vatAmount }
            val operation = nav.operation ?: digestOperation
            return SourceInvoice(
                direction = direction,
                invoiceNumber = nav.invoiceNumber,
                supplierName = nav.supplier.name,
                supplierTaxNumber = taxNumber(nav.supplier.taxNumber),
                supplierEuVatNumber = nav.supplier.communityVatNumber,
                supplierCountry = nav.supplier.address.countryCode,
                customerName = nav.customer?.name,
                customerTaxNumber = nav.customer?.taxNumber?.let(::taxNumber),
                customerEuVatNumber = nav.customer?.communityVatNumber,
                customerCountry = nav.customer?.address?.countryCode,
                customerVatStatus = nav.customer?.vatStatus?.let(::customerVatStatus),
                issueDate = nav.issueDate,
                deliveryDate = nav.deliveryDate,
                paymentDueDate = nav.paymentDate,
                currency = nav.currency,
                exchangeRate = nav.exchangeRate,
                netAmount = net,
                vatAmount = vat,
                grossAmount = summary.grossAmount ?: (net + vat),
                periodicSettlement = nav.periodicalSettlement == true,
                lines = lines,
                report =
                    SourceReport(
                        transactionId = transactionId ?: nav.audit?.transactionId,
                        operation = NavOperation.valueOf(operation.name),
                        originalInvoiceNumber = nav.modification?.originalInvoiceNumber,
                        modificationIndex = nav.modification?.modificationIndex,
                        rawXml = xml,
                    ),
                issues = issues,
                supplierAddress = postal(nav.supplier.address),
                customerAddress = nav.customer?.address?.let(::postal),
                supplierBankAccount =
                    nav.supplier.bankAccountNumber
                        ?.trim()
                        ?.ifEmpty { null },
                supplierGroupMemberTaxNumber = nav.supplier.groupMemberTaxNumber?.let(::taxNumber),
                customerGroupMemberTaxNumber = nav.customer?.groupMemberTaxNumber?.let(::taxNumber),
            )
        }

        private fun postal(a: Address) = PostalAddress(a.countryCode, a.postalCode, a.city, a.street)

        /**
         * A line with its amounts, or null (with the reason added to [issues] when it blocks) when it has
         * none core can use. [derived] is the line's share of its rate's summary VAT when it reports none.
         */
        private fun sourceLine(
            nav: NavInvoice,
            line: NavInvoiceLine,
            derived: SummaryVatSplit.Vat?,
            issues: MutableList<Issue>,
        ): SourceVatLine? {
            val lineRef = listOf<Pair<String, Any?>>("number" to nav.invoiceNumber, "line" to line.lineNumber)
            return when (val amounts = line.amounts) {
                null -> {
                    null
                }

                is LineAmounts.Simplified -> {
                    issues += issue("NAV_SIMPLIFIED_INVOICE", blocking = true, lineRef)
                    null
                }

                is LineAmounts.Normal -> {
                    val marker = marker(amounts.vatRate)
                    marker.issue?.let { (code, params) -> issues += issue(code, blocking = true, lineRef + params) }
                    SourceVatLine(
                        lineNumber = line.lineNumber,
                        description = line.description,
                        vatRate = marker.rate,
                        netAmount = amounts.netAmount,
                        // A line with no VAT data and no share of a summary is exempt, out of scope or reverse
                        // charged, which NAV requires to carry 0 VAT (spec EN p.216, errors 71 and 72), or one
                        // already blocking with its reason (a split that failed, or a marker core does not take).
                        vatAmount = amounts.vatAmount ?: derived?.amount ?: BigDecimal.ZERO,
                        netHuf = amounts.netAmountHuf,
                        vatHuf = amounts.vatAmountHuf ?: derived?.huf ?: if (amounts.vatAmount == null) BigDecimal.ZERO else null,
                        vatExemptionCase = marker.exemption,
                        vatOutOfScopeCase = marker.outOfScope,
                        domesticReverseCharge = marker.reverseCharge,
                        supplyKind = supplyKind(line.nature),
                        advance = line.advance,
                    )
                }
            }
        }

        private fun supplyKind(nature: LineNature?): SupplyKind =
            when (nature) {
                LineNature.SERVICE -> SupplyKind.SERVICE
                LineNature.PRODUCT -> SupplyKind.GOODS
                LineNature.OTHER, null -> SupplyKind.UNKNOWN
            }

        private fun customerVatStatus(status: NavCustomerVatStatus): CustomerVatStatus =
            when (status) {
                NavCustomerVatStatus.DOMESTIC -> CustomerVatStatus.DOMESTIC
                NavCustomerVatStatus.OTHER -> CustomerVatStatus.OTHER
                NavCustomerVatStatus.PRIVATE_PERSON -> CustomerVatStatus.PRIVATE_PERSON
            }

        private class Marker(
            val rate: BigDecimal? = null,
            val exemption: String? = null,
            val outOfScope: String? = null,
            val reverseCharge: Boolean = false,
            /** A code the line blocks with, and the parameters of its message. */
            val issue: Pair<String, List<Pair<String, Any?>>>? = null,
        )

        /** NAV's VAT marker in the fields core InvoiceFacts takes; the rest block with the reason. */
        private fun marker(rate: VatRate): Marker =
            when (rate) {
                is VatRate.Percentage -> Marker(rate = rate.rate)
                is VatRate.Exemption -> Marker(exemption = rate.case)
                is VatRate.OutOfScope -> Marker(outOfScope = rate.case)
                VatRate.DomesticReverseCharge -> Marker(reverseCharge = true)
                is VatRate.Content -> Marker(issue = "NAV_VAT_CONTENT" to listOf("rate" to rate.rate))
                is VatRate.MarginScheme -> Marker(issue = "NAV_MARGIN_SCHEME" to listOf("indicator" to rate.indicator))
                is VatRate.AmountMismatch -> Marker(issue = "NAV_AMOUNT_MISMATCH" to listOf("case" to rate.case, "rate" to rate.rate))
                VatRate.NoVatCharge -> Marker(issue = "NAV_NO_VAT_CHARGE" to emptyList())
            }

        /** 12345678-1-42 from NAV's parts; only the törzsszám when the rest is absent. */
        fun taxNumber(tax: HuTaxNumber): String = listOfNotNull(tax.taxpayerId, tax.vatCode, tax.countyCode).joinToString("-")
    }
}
