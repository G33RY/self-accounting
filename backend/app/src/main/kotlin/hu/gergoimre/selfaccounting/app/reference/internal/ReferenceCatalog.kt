package hu.gergoimre.selfaccounting.app.reference.internal

import hu.gergoimre.selfaccounting.app.invoice.api.FxRateSource
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceCurrencies
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.VatTreatmentsByDirection
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.core.classify.EuMemberStates
import hu.gergoimre.selfaccounting.core.rules.Certainty
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale

/** A list with an ETag made from its content, so a client holding the same list gets 304. */
data class Versioned<T>(
    val content: T,
) {
    val etag: String =
        "\"" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.toString().toByteArray())).take(ETAG_HEX) + "\""

    private companion object {
        const val ETAG_HEX = 32
    }
}

/**
 * Builds the reference lists once: they change only with a release (core's rules, the bundled
 * files) or a restart (`app.mnb.currencies`).
 */
@Component
class ReferenceCatalog(
    props: AppProperties,
    rules: RuleBook,
) {
    val lists: Versioned<ReferenceLists> =
        Versioned(
            ReferenceLists(
                currencies = currencies(props.mnb.currencies),
                countries = countries(),
                vatRates = vatRates(rules),
                costRatios =
                    rules.taxYears.map { year ->
                        rules.forYear(year).costRatios.let {
                            CostRatios(
                                year,
                                it.value.map { r ->
                                    r.toPlainString()
                                },
                                it.source,
                                it.certainty,
                            )
                        }
                    },
                vatTreatments =
                    InvoiceDirection.entries.sortedBy { it != InvoiceDirection.INBOUND }.associateWith(
                        VatTreatmentsByDirection::choices,
                    ),
                fxRateSources = FxRateSource.entries,
                activityCodes = BundledLists.ACTIVITY_CODES_LINK,
                settlements = BundledLists.SETTLEMENTS_LINK,
            ),
        )

    val activityCodes: Versioned<ActivityCodes> = Versioned(BundledLists.activityCodes())

    val settlements: Versioned<Settlements> = Versioned(BundledLists.settlements())

    private fun currencies(mnbQuoted: List<String>): List<CurrencyChoice> {
        val all = InvoiceCurrencies.all
        val mnb = mnbQuoted.filter { it in all && it !in COMMON_CURRENCIES }.distinct()
        val rest = all.keys.filter { it !in COMMON_CURRENCIES && it !in mnb }.sorted()

        fun choice(
            code: String,
            group: CurrencyGroup,
        ) = CurrencyChoice(
            code = code,
            decimals = all.getValue(code).defaultFractionDigits.takeIf { it >= 0 },
            mnbQuoted = code == HUF || code in mnbQuoted,
            group = group,
        )
        return COMMON_CURRENCIES.filter { it in all }.map { choice(it, CurrencyGroup.COMMON) } +
            mnb.map { choice(it, CurrencyGroup.MNB) } +
            rest.map { choice(it, CurrencyGroup.OTHER) }
    }

    private fun countries(): List<CountryChoice> {
        val all = Locale.getISOCountries().sorted()
        val eu = EuMemberStates.codes.value
        return listOf(CountryChoice(HU, eu = true, CountryGroup.HOME)) +
            all.filter { it in eu && it != HU }.map { CountryChoice(it, eu = true, CountryGroup.EU) } +
            all.filter { it !in eu }.map { CountryChoice(it, eu = false, CountryGroup.OTHER) }
    }

    /** Every rate of every rule-book year, so an invoice of any of those years can be entered. */
    private fun vatRates(rules: RuleBook): VatRates {
        val years = rules.taxYears.map { rules.forYear(it).vatRates }
        val rates = years.flatMap { year -> year.value.rates.map { it.rate } }.distinctBy { it.stripTrailingZeros() }
        return VatRates(
            options =
                rates.sortedDescending().map { VatRateChoice(VatRateKind.RATE, it.toPlainString()) } +
                    VatRateChoice(VatRateKind.NO_RATE) +
                    VatRateChoice(VatRateKind.OTHER),
            source = years.map { it.source }.distinct().joinToString("; "),
            certainty = if (years.any { it.isProvisional }) Certainty.PROVISIONAL else Certainty.CONFIRMED,
        )
    }

    private companion object {
        const val HUF = "HUF"
        const val HU = "HU"

        /** Offered first: the home currency and the two the owner's invoices use most. */
        val COMMON_CURRENCIES = listOf(HUF, "EUR", "USD")
    }
}
