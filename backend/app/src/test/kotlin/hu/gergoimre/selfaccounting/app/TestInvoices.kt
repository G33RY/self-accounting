package hu.gergoimre.selfaccounting.app

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.invoice.api.SourceReport
import hu.gergoimre.selfaccounting.app.invoice.api.SourceVatLine
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.money.bd
import java.math.BigDecimal
import java.time.LocalDate

/**
 * NAV invoices as [hu.gergoimre.selfaccounting.app.nav.internal.NavInvoiceSource] maps them, for tests.
 * The owner's tax number is 12345676-1-42.
 */
object TestInvoices {
    const val OWN_TAX_NUMBER = "12345676-1-42"

    /** A HUF sale by the owner to a Hungarian company, one 27% service line. */
    fun sale(
        number: String,
        delivery: String,
        net: Long,
        vat: Long,
        customerCountry: String? = "HU",
        customerTaxNumber: String? = "87654323-2-42",
        customerStatus: CustomerVatStatus? = CustomerVatStatus.DOMESTIC,
    ) = source(
        direction = InvoiceDirection.OUTBOUND,
        number = number,
        issue = delivery,
        supplier = Triple("Saját EV", OWN_TAX_NUMBER, "HU"),
        customer = Triple("Ügyfél Kft", customerTaxNumber, customerCountry),
        customerStatus = customerStatus,
        amounts = Amounts(bd(net), bd(vat), bd("0.27")),
    )

    /** A HUF purchase from a Hungarian supplier, one 27% service line. */
    fun purchase(
        number: String,
        delivery: String,
        net: Long,
        vat: Long,
        supplier: String = "Hosting Kft",
        supplierTaxNumber: String = "11111111-2-42",
    ) = source(
        direction = InvoiceDirection.INBOUND,
        number = number,
        issue = delivery,
        supplier = Triple(supplier, supplierTaxNumber, "HU"),
        customer = Triple("Saját EV", OWN_TAX_NUMBER, "HU"),
        customerStatus = CustomerVatStatus.DOMESTIC,
        amounts = Amounts(bd(net), bd(vat), bd("0.27")),
    )

    /** The invoice's amounts in [currency]: one line at [rate]. */
    data class Amounts(
        val net: BigDecimal,
        val vat: BigDecimal,
        val rate: BigDecimal?,
        val currency: String = "HUF",
    )

    fun source(
        direction: InvoiceDirection,
        number: String,
        issue: String,
        supplier: Triple<String, String?, String?>,
        customer: Triple<String, String?, String?>,
        customerStatus: CustomerVatStatus?,
        amounts: Amounts,
    ): SourceInvoice {
        val net = amounts.net
        val vat = amounts.vat
        val rate = amounts.rate
        val currency = amounts.currency
        return SourceInvoice(
            direction = direction,
            invoiceNumber = number,
            supplierName = supplier.first,
            supplierTaxNumber = supplier.second,
            supplierEuVatNumber = null,
            supplierCountry = supplier.third,
            customerName = customer.first,
            customerTaxNumber = customer.second,
            customerEuVatNumber = null,
            customerCountry = customer.third,
            customerVatStatus = customerStatus,
            issueDate = LocalDate.parse(issue),
            deliveryDate = LocalDate.parse(issue),
            paymentDueDate = LocalDate.parse(issue).plusDays(8),
            currency = currency,
            exchangeRate = null,
            netAmount = net,
            vatAmount = vat,
            grossAmount = net + vat,
            periodicSettlement = false,
            lines =
                listOf(
                    SourceVatLine(
                        lineNumber = 1,
                        description = "Szolgáltatás",
                        vatRate = rate,
                        netAmount = net,
                        vatAmount = vat,
                        netHuf = net.takeIf { currency == "HUF" },
                        vatHuf = vat.takeIf { currency == "HUF" },
                        supplyKind = SupplyKind.SERVICE,
                    ),
                ),
            report =
                SourceReport(
                    "TX-$number",
                    NavOperation.CREATE,
                    null,
                    null,
                    "<InvoiceData>$number</InvoiceData>".toByteArray(),
                ),
            issues = emptyList(),
        )
    }

    /** The invoice as a modifying or storno one ([operation]) of invoice [originalNumber]. */
    fun SourceInvoice.modifying(
        operation: NavOperation,
        originalNumber: String,
        modificationIndex: Int,
    ) = copy(report = report.copy(operation = operation, originalInvoiceNumber = originalNumber, modificationIndex = modificationIndex))
}
