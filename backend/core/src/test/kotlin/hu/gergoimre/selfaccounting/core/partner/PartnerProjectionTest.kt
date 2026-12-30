package hu.gergoimre.selfaccounting.core.partner

import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.PartnerKeys
import hu.gergoimre.selfaccounting.core.classify.SupplierDecision
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PartnerProjectionTest {
    private fun ident(
        kind: IdentifierKind,
        normalised: String,
    ) = PartnerIdentifier(kind, normalised, normalised)

    private fun decided(value: String) = Decided(value, "owner@example.test", d("2026-11-20"))

    private val hosting =
        KnownPartner(
            id = "p-hosting",
            displayName = "Example Hosting Kft.",
            identifiers =
                listOf(
                    ident(IdentifierKind.HU_TAX, "12345678"),
                    ident(IdentifierKind.NAME, "EXAMPLE HOSTING"),
                    ident(IdentifierKind.NAME, "EXHOST"),
                ),
            decisions =
                mapOf(
                    DecisionField.VAT_TREATMENT_INBOUND to decided("DOMESTIC_PURCHASE"),
                    DecisionField.VAT_TREATMENT_OUTBOUND to decided("DOMESTIC_SALE"),
                    DecisionField.BANK_CATEGORY to decided("BUSINESS_EXPENSE"),
                ),
        )

    @Test
    fun `a partner's decision is found by its id, its tax number in both shapes and each of its names`() {
        val memory = PartnerProjection.memory(listOf(hosting))

        listOf("PARTNER:p-hosting", "HUTAX:12345678", "EUVAT:HU12345678", "NAME:EXAMPLE HOSTING", "NAME:EXHOST").forEach { key ->
            memory.find(listOf(key))?.bankCategory shouldBe BankCategory.BUSINESS_EXPENSE
        }
    }

    @Test
    fun `the treatment is chosen by the invoice's direction`() {
        val decision = PartnerProjection.memory(listOf(hosting)).find(listOf("PARTNER:p-hosting"))!!

        decision.treatmentFor(InvoiceDirection.INBOUND) shouldBe VatTreatment.DOMESTIC_PURCHASE
        decision.treatmentFor(InvoiceDirection.OUTBOUND) shouldBe VatTreatment.DOMESTIC_SALE
    }

    @Test
    fun `a name two partners share decides nothing and stays as written`() {
        val other =
            KnownPartner(
                "p-other",
                "Exhost GmbH",
                listOf(ident(IdentifierKind.EU_VAT, "DE123456789"), ident(IdentifierKind.NAME, "EXHOST")),
                mapOf(DecisionField.BANK_CATEGORY to decided("PRIVATE")),
            )

        val memory = PartnerProjection.memory(listOf(hosting, other))

        memory.find(listOf("NAME:EXHOST")) shouldBe null
        memory.canonicalName("EXHOST") shouldBe "EXHOST"
        memory.find(listOf("EUVAT:DE123456789"))?.bankCategory shouldBe BankCategory.PRIVATE
    }

    @Test
    fun `every name of a partner is one name for payment matching, decisions or not`() {
        val customer =
            KnownPartner(
                "p-client",
                "Example Client Kft.",
                listOf(ident(IdentifierKind.NAME, "EXAMPLE CLIENT"), ident(IdentifierKind.NAME, "EXCL")),
                emptyMap(),
            )

        val memory = PartnerProjection.memory(listOf(customer))

        memory.canonicalName("EXCL") shouldBe memory.canonicalName("EXAMPLE CLIENT")
        memory.find(listOf("NAME:EXCL")) shouldBe null
    }

    @Test
    fun `an invoice linked to a partner is decided by that partner alone, whatever it prints`() {
        PartnerKeys.forParty(
            partnerId = "p-chosen",
            huTaxNumber = "12345678",
            communityVatNumber = null,
            name = "Example",
        ) shouldBe listOf("PARTNER:p-chosen")
        PartnerKeys.forParty(partnerId = null, huTaxNumber = "12345678-1-42", communityVatNumber = "HU12345678", name = "Example") shouldBe
            listOf("HUTAX:12345678", "EUVAT:HU12345678", "NAME:EXAMPLE")
    }

    @Test
    fun `two decisions under one key are still a data error`() {
        shouldThrow<IllegalArgumentException> {
            SupplierMemory(
                listOf(
                    SupplierDecision("HUTAX:1", decidedBy = "a", decidedOn = d("2026-01-01")),
                    SupplierDecision("HUTAX:1", decidedBy = "b", decidedOn = d("2026-01-01")),
                ),
            )
        }
    }

    @Test
    fun `the basis names the partner, not a key`() {
        val decision = PartnerProjection.memory(listOf(hosting)).find(listOf("PARTNER:p-hosting"))!!

        // The owner's words: "classified by hand (owner@localhost)"; who decided is always the owner, so only the day.
        decision.describe().english shouldBe "your decision for Example Hosting Kft. (2026-11-20)"
    }
}
