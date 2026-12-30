package hu.gergoimre.selfaccounting.core.fx

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.classify.InvoiceItemFacts
import hu.gergoimre.selfaccounting.core.classify.VatLines
import hu.gergoimre.selfaccounting.core.money.Forint
import java.time.LocalDate

/**
 * Which published rate the taxpayer converts VAT bases with (Áfa tv. 80. § (2)–(4), 80/A. §). The
 * default in law is a Hungarian bank's selling rate; MNB or ECB only after notifying NAV in advance,
 * binding until the end of the year after the choice. The owner reports the MNB election.
 */
enum class VatFxElection { MNB, ECB, BANK_SELLING_RATE }

/** Why a day was chosen for the VAT conversion rate (Áfa tv. 80. § (1)). */
enum class VatRateDateBasis {
    /** 80. § (1) c): the rate valid at teljesítés. */
    TAX_POINT,

    /** 80. § (1) b): 58. § periodic settlement, the rate valid when the invoice is issued. */
    PERIODIC_SETTLEMENT_ISSUE_DATE,

    /** 80. § (1) a): advance, the rate valid when the tax is determined, i.e. when the advance is paid (59. § (1)). */
    ADVANCE_PAYMENT,

    /** 80. § (1) a): intra-Community acquisition of goods, the rate valid when the tax is determined (63. § (1)). */
    GOODS_ACQUISITION,
}

data class RateDate(
    val date: LocalDate,
    val basis: VatRateDateBasis,
    val source: String,
)

/** The informational gap between the VAT (tax-point) rate and the credit-date rate for one revenue item. */
data class FxRateDifference(
    val reference: String,
    val currency: CurrencyCode,
    val foreignAmount: Money,
    val vatRate: FxRate,
    val creditDateRate: FxRate,
) {
    val hufAtVatRate: Money get() = vatRate.toHuf(foreignAmount)
    val hufAtCreditDateRate: Money get() = creditDateRate.toHuf(foreignAmount)
    val difference: Money get() = hufAtCreditDateRate - hufAtVatRate
}

/** An invoice item in forints ([FxConverter.vatForints]), or why it cannot be converted. */
sealed interface ItemForints {
    data class Converted(
        val net: Money,
        val vat: Money,
        /** The net at [rate]; differs from [net] when the invoice printed its own forints. */
        val ownNet: Money,
        val rate: FxRate,
    ) : ItemForints

    data class Missing(
        val issue: Issue,
    ) : ItemForints
}

/** Date rules for exchange rates, each tied to its legal source. */
object FxRules {
    const val AFA_80 = "Áfa tv. 80. § (1), https://net.jogtar.hu/jogszabaly?docid=a0700127.tv"

    /**
     * The day whose rate converts an invoice item's VAT base. For an advance the [InvoiceFacts.taxPointDate]
     * is the day the advance was paid (Áfa tv. 59. § (1)), which is when the tax is determined.
     */
    fun vatRateDate(
        invoice: InvoiceFacts,
        item: InvoiceItemFacts,
        /** The item is an intra-Community acquisition of goods (its treatment is EU_GOODS_PURCHASE). */
        goodsAcquisition: Boolean = false,
    ): RateDate =
        when {
            goodsAcquisition -> RateDate(VatLines.goodsAcquisitionTaxPoint(invoice), VatRateDateBasis.GOODS_ACQUISITION, "$AFA_80 a)")
            item.advance -> RateDate(invoice.taxPointDate, VatRateDateBasis.ADVANCE_PAYMENT, "$AFA_80 a)")
            invoice.periodicSettlement -> RateDate(invoice.issueDate, VatRateDateBasis.PERIODIC_SETTLEMENT_ISSUE_DATE, "$AFA_80 b)")
            else -> RateDate(invoice.taxPointDate, VatRateDateBasis.TAX_POINT, "$AFA_80 c)")
        }
}

/**
 * Converts foreign-currency amounts with the MNB series under the taxpayer's [election]. Only the MNB
 * election is supported: under any other election the legally required rate is not in the series, so
 * every conversion blocks instead of using a wrong rate.
 */
class FxConverter(
    private val series: MnbRateSeries,
    private val election: VatFxElection,
) {
    /** The rate for an item's VAT base: Áfa tv. 80. § (1) date, 80. § (2) b) MNB source. */
    fun vatRate(
        invoice: InvoiceFacts,
        item: InvoiceItemFacts,
        goodsAcquisition: Boolean = false,
    ): RateLookup {
        if (invoice.currency == Forint.HUF) {
            return series.rateInForce(Forint.HUF, invoice.taxPointDate)
        }
        if (election != VatFxElection.MNB) {
            return RateLookup.Missing(
                Template(
                    "issue.FX_SOURCE_UNSUPPORTED",
                    "Invoice {invoice}: VAT conversion must use the {election} rate (VAT Act § 80 (2), § 80/A), " +
                        "which this app does not have",
                ).issue(blocking = true, "invoice" to invoice.number, "election" to election.name),
            )
        }
        val day = FxRules.vatRateDate(invoice, item, goodsAcquisition)
        val basis =
            Template("fx.basis.vatRate", "{dateBasis}: {source}; MNB rate (§ 80 (2) b), notified election)")
                .text("dateBasis" to day.basis, "source" to day.source)
        return series.rateInForce(invoice.currency, day.date, basis)
    }

    /**
     * An item's forint net and VAT as its VAT return counts them: forints printed on the invoice win
     * (Áfa tv. 172. §; deductible VAT cannot exceed the invoice's, 127. § (4)), else the amounts at
     * [vatRate]. Everything that shows an invoice in forints converts through here, so the stored
     * amounts and the returns cannot disagree.
     */
    fun vatForints(
        invoice: InvoiceFacts,
        item: InvoiceItemFacts,
        goodsAcquisition: Boolean = false,
    ): ItemForints =
        when (val lookup = vatRate(invoice, item, goodsAcquisition)) {
            is RateLookup.Missing -> {
                ItemForints.Missing(lookup.issue)
            }

            is RateLookup.Found -> {
                val ownNet = lookup.rate.toHuf(item.netAmount)
                ItemForints.Converted(
                    net = item.netAmountHuf ?: ownNet,
                    vat = item.vatAmountHuf ?: lookup.rate.toHuf(item.vatAmount),
                    ownNet = ownNet,
                    rate = lookup.rate,
                )
            }
        }

    /** The MNB rate on the day revenue is credited, the general Szja tv. rule. */
    fun creditDateRate(
        currency: CurrencyCode,
        creditDate: LocalDate,
    ): RateLookup {
        val basis =
            Template(
                "fx.basis.creditDate",
                "Personal Income Tax Act § 5 (7), § 6 (1) a): MNB rate on the day the revenue is obtained " +
                    "(credited, § 9 (2) a)); credited on {date}",
            ).text("date" to creditDate)
        return series.rateInForce(currency, creditDate, basis)
    }
}
