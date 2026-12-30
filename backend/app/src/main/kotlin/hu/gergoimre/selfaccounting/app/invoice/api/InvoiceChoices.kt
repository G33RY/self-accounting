package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.util.Currency

/**
 * The fixed lists an invoice's fields are checked against. The reference lists the forms offer
 * (`GET /api/v1/reference`) are read from here, so a form never offers what a check refuses.
 */
object InvoiceCurrencies {
    /** Every ISO 4217 code the JDK knows; an invoice in any other currency fails `CURRENCY_NOT_ISO`. */
    val all: Map<String, Currency> = Currency.getAvailableCurrencies().associateBy { it.currencyCode }

    fun find(code: String): Currency? = all[code]
}

/**
 * Where an invoice's exchange rate came from: MNB's rate (the owner notified NAV that it uses MNB's,
 * Áfa tv. 80. § (2)), or the rate printed on the invoice (NAV reports one as `exchangeRate`).
 */
enum class FxRateSource { MNB, INVOICE }

/** The VAT treatments that fit an invoice's direction; `UNSUPPORTED` (decide later) fits both. */
object VatTreatmentsByDirection {
    private val inbound =
        listOf(
            VatTreatment.DOMESTIC_PURCHASE,
            VatTreatment.EU_SERVICE_PURCHASE,
            VatTreatment.NON_EU_SERVICE_PURCHASE,
            VatTreatment.NO_VAT_PURCHASE,
            VatTreatment.EU_GOODS_PURCHASE,
            VatTreatment.IMPORT_VAT,
        )
    private val outbound = listOf(VatTreatment.DOMESTIC_SALE, VatTreatment.EU_B2B_SERVICE_SALE, VatTreatment.NON_EU_SERVICE_SALE)

    /** The decided treatments for [direction], without `UNSUPPORTED`. */
    fun decided(direction: InvoiceDirection): List<VatTreatment> = if (direction == InvoiceDirection.INBOUND) inbound else outbound

    /** What the owner may choose for a line of a [direction] invoice: the decided ones, then `UNSUPPORTED`. */
    fun choices(direction: InvoiceDirection): List<VatTreatment> = decided(direction) + VatTreatment.UNSUPPORTED
}
