package hu.gergoimre.selfaccounting.core

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.classify.InvoiceItemFacts
import hu.gergoimre.selfaccounting.core.classify.OwnIdentity
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.fx.FxRate
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.money.money
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Bank rows and invoices shaped like the real Revolut Pro export and NAV Online Számla data, with made-up partner names. */
object Books {
    val OWN = OwnIdentity(huTaxNumber = "12345678-1-42", communityVatNumber = "HU12345678")
    val OWN_NUMBERS = setOf("12345678-1-42", "HU12345678")

    private val INCOMING = Regex("^Payment from (.+)$")
    private val OUTGOING = Regex("^To (.+)$")

    fun tx(
        description: String,
        amount: String,
        date: String = "2026-11-03",
        type: String = "Transfer",
        currency: String = "HUF",
        balance: String? = null,
        time: String = "12:00:00",
    ): BankTransaction {
        val at = LocalDateTime.of(LocalDate.parse(date), LocalTime.parse(time))
        return BankTransaction(
            bank = "Revolut",
            account = "Pro",
            type = type,
            startedAt = at,
            bookedAt = at,
            description = description,
            counterparty = (INCOMING.find(description) ?: OUTGOING.find(description))?.groupValues?.get(1),
            amount = money(amount, currency),
            fee = money("0", currency),
            currency = CurrencyCode.of(currency),
            balance = balance?.let { money(it, currency) },
        )
    }

    /** The built-in rule book with [year]'s VAT rates replaced by [rates] (the rows stay the real ones of each rate). */
    fun ruleBookWithRates(
        year: Int,
        vararg rates: String,
    ): RuleBook {
        val real = RuleBook.DEFAULT.forYear(year)
        val kept =
            real.vatRates.value.rates
                .filter { rate -> rates.any { bd(it).compareTo(rate.rate) == 0 } }
        val vatRates = real.vatRates.copy(value = real.vatRates.value.copy(rates = kept))
        return RuleBook(
            RuleBook.DEFAULT.taxYears.associateWith {
                if (it ==
                    year
                ) {
                    real.copy(vatRates = vatRates)
                } else {
                    RuleBook.DEFAULT.forYear(it)
                }
            },
        )
    }

    fun item(
        net: String,
        vat: String = "0",
        rate: String? = null,
        id: String = "1",
        exemption: String? = null,
        kind: SupplyKind = SupplyKind.SERVICE,
    ) = InvoiceItemFacts(
        id = id,
        netAmount = huf(net),
        vatAmount = huf(vat),
        vatPercentage = rate?.let(::bd),
        vatExemptionCase = exemption,
        vatOutOfScopeCase = null,
        supplyKind = kind,
        advance = false,
        netAmountHuf = null,
        vatAmountHuf = null,
    )

    /** [item] builds its amounts in HUF; [invoice] moves them into the invoice's currency. */
    private fun InvoiceItemFacts.inCurrency(currency: CurrencyCode) =
        copy(netAmount = Money(netAmount.amount, currency), vatAmount = Money(vatAmount.amount, currency))

    /** An invoice in our name; set the rarer facts (partner tax numbers, NAV status, tax point...) with `copy`. */
    fun invoice(
        number: String,
        direction: InvoiceDirection,
        partner: String,
        country: String?,
        items: List<InvoiceItemFacts>,
        issue: String = "2026-11-02",
        currency: String = "HUF",
    ) = InvoiceFacts(
        id = "inv-$number",
        number = number,
        direction = direction,
        partnerName = partner,
        partnerCountry = country,
        partnerHuTaxNumber = null,
        partnerCommunityVatNumber = null,
        customerVatStatus = null,
        issueDate = LocalDate.parse(issue),
        taxPointDate = LocalDate.parse(issue),
        paymentDueDate = null,
        currency = CurrencyCode.of(currency),
        periodicSettlement = false,
        foreignVatCharged = false,
        ownTaxNumbersOnInvoice = OWN_NUMBERS,
        items = items.map { it.inCurrency(CurrencyCode.of(currency)) },
    )

    /** A Hungarian customer's 27% invoice: 120 000 + 32 400 = 152 400 Ft. */
    fun domesticSale(
        number: String = "EV-2026-001",
        partner: String = "Example Client Kft.",
        issue: String = "2026-11-02",
        due: String? = "2026-11-10",
    ) = invoice(
        number,
        InvoiceDirection.OUTBOUND,
        partner,
        "HU",
        listOf(item("120000", "32400", "0.27")),
        issue = issue,
    ).copy(
        partnerHuTaxNumber = "87654321-2-13",
        customerVatStatus = CustomerVatStatus.DOMESTIC,
        paymentDueDate = due?.let(LocalDate::parse),
    )

    fun eur(
        date: String,
        rate: String,
    ) = FxRate(CurrencyCode.EUR, LocalDate.parse(date), bd(rate))
}
