package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.invoice.api.CoreInvoices
import hu.gergoimre.selfaccounting.app.invoice.api.OwnerNumbers
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import hu.gergoimre.selfaccounting.core.classify.SupplyDate
import hu.gergoimre.selfaccounting.core.classify.SupplyDateRule
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** An invoice enters the engines only with a currency the app knows; anything else blocks instead of being guessed. */
class CoreInvoicesTest {
    private val core = CoreInvoices(OwnerNumbers({ null }, null), RuleBook.DEFAULT) { false }

    @Test
    fun `an invoice in a known currency reaches the engine`() {
        core
            .facts(storedPurchase())
            .facts
            .shouldNotBeNull()
            .currency.code shouldBe "HUF"
    }

    @Test
    fun `an invoice without a currency blocks`() {
        val result = core.facts(storedPurchase().copy(currency = " "))

        result.facts.shouldBeNull()
        result.issues.single().let {
            it.code shouldBe "CURRENCY_MISSING"
            it.blocking shouldBe true
        }
    }

    @Test
    fun `an invoice with a currency code the app does not know blocks and names the code`() {
        val result = core.facts(storedPurchase().copy(currency = "XYZ"))

        result.facts.shouldBeNull()
        result.issues.single().let {
            it.code shouldBe "CURRENCY_UNKNOWN"
            it.blocking shouldBe true
            it.message shouldBe "Invoice H-1: XYZ is not a currency code this app knows."
        }
    }

    @Test
    fun `an invoice without an issue date blocks and names its number and partner`() {
        val result = core.facts(foreignUsage().copy(issueDate = null))

        result.facts.shouldBeNull()
        result.issues.single().let {
            it.code shouldBe "INVOICE_DATE_MISSING"
            it.blocking shouldBe true
            it.params["number"] shouldBe "INV-0042"
            it.params["partner"] shouldBe "Example Cloud Ltd"
            it.message shouldBe "Invoice INV-0042 from Example Cloud Ltd: no issue date."
        }
    }

    /** An invented Irish cloud provider's usage invoice for March, issued 2 April and due 16 April. */
    private fun foreignUsage() =
        storedPurchase().copy(
            invoiceNumber = "INV-0042",
            supplierName = "Example Cloud Ltd",
            supplierTaxNumber = null,
            supplierEuVatNumber = "IE1234567X",
            supplierCountry = "IE",
            issueDate = LocalDate.parse("2026-04-02"),
            deliveryDate = null,
            paymentDueDate = LocalDate.parse("2026-04-16"),
            currency = "EUR",
            billingKind = BillingKind.PERIODIC,
            billingPeriodStart = LocalDate.parse("2026-03-01"),
            billingPeriodEnd = LocalDate.parse("2026-03-31"),
        )

    @Test
    fun `a foreign supplier's usage billed in arrears is supplied on its due date and converted at the issue day's rate`() {
        val facts = core.facts(foreignUsage()).facts.shouldNotBeNull()

        facts.taxPointDate shouldBe LocalDate.parse("2026-04-16")
        facts.periodicSettlement shouldBe true
        core.supplyDate(foreignUsage()).shouldBeInstanceOf<SupplyDate.Determined>().rule shouldBe SupplyDateRule.PERIOD_DUE_DATE
    }

    @Test
    fun `a foreign supplier's prepayment is an advance taxed on the day it was paid`() {
        val prepaid =
            foreignUsage().copy(
                billingKind = BillingKind.PREPAYMENT,
                billingPeriodStart = null,
                billingPeriodEnd = null,
                paidDate = LocalDate.parse("2026-04-05"),
            )

        val facts = core.facts(prepaid).facts.shouldNotBeNull()

        facts.taxPointDate shouldBe LocalDate.parse("2026-04-05")
        facts.items.all { it.advance } shouldBe true
    }

    @Test
    fun `a foreign supplier's invoice whose billing kind is unknown blocks instead of taking a date`() {
        val result = core.facts(foreignUsage().copy(billingKind = null, billingPeriodStart = null, billingPeriodEnd = null))

        result.facts.shouldBeNull()
        result.issues.single { it.key == "SUPPLY_DATE_UNKNOWN.kind" }.blocking shouldBe true
    }

    @Test
    fun `the supply date the owner set on the lines wins for a foreign supplier's invoice`() {
        val owned = foreignUsage().let { it.copy(lines = it.lines.map { l -> l.copy(taxPoint = LocalDate.parse("2026-04-10")) }) }

        core
            .facts(owned)
            .facts
            .shouldNotBeNull()
            .taxPointDate shouldBe LocalDate.parse("2026-04-10")
        core.supplyDate(owned).shouldBeInstanceOf<SupplyDate.Determined>().rule shouldBe SupplyDateRule.OWNER
    }

    @Test
    fun `a Hungarian supplier's invoice keeps its printed supply date, whatever it bills`() {
        val domestic = storedPurchase().copy(deliveryDate = LocalDate.parse("2026-11-30"))

        core
            .facts(domestic)
            .facts
            .shouldNotBeNull()
            .taxPointDate shouldBe LocalDate.parse("2026-11-30")
        core.supplyDate(domestic).shouldBeInstanceOf<SupplyDate.Determined>().rule shouldBe SupplyDateRule.ISSUER_PRINTED
    }

    @Test
    fun `a lower-case currency code is not taken as the upper-case one`() {
        core
            .facts(storedPurchase().copy(currency = "huf"))
            .issues
            .single()
            .code shouldBe "CURRENCY_UNKNOWN"
    }
}
