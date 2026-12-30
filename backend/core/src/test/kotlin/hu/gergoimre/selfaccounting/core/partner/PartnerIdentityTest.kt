package hu.gergoimre.selfaccounting.core.partner

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class PartnerIdentityTest {
    private fun id(
        kind: IdentifierKind,
        normalised: String,
    ) = PartnerIdentifier(kind, normalised, normalised)

    private fun keys(party: PrintedParty) = PartnerIdentity.identifiersOf(party).map { it.kind to it.normalised }

    @ParameterizedTest(name = "{0} is the törzsszám {1}")
    @CsvSource(
        "12345678-1-42, 12345678",
        "12345678142, 12345678",
        "12345678, 12345678",
        "HU12345678, 12345678",
        "hu 1234 5678, 12345678",
    )
    fun `every shape of a Hungarian adószám names one taxpayer by its törzsszám (PrintedTaxIds shapes)`(
        printed: String,
        torzsszam: String,
    ) {
        PartnerIdentity.huTax(printed) shouldBe torzsszam
    }

    @Test
    fun `a HU EU VAT number and the adószám of the same taxpayer give one identifier`() {
        keys(PrintedParty("Example Kft.", taxNumber = "12345678-2-41", euVatNumber = "HU12345678", country = "HU")) shouldBe
            listOf(IdentifierKind.HU_TAX to "12345678", IdentifierKind.NAME to "EXAMPLE")
    }

    @Test
    fun `another member state's VAT number is upper-case alphanumeric, and Greece keeps EL`() {
        PartnerIdentity.euVat("de 123 456 789") shouldBe "DE123456789"
        PartnerIdentity.euVat("EL-123456789") shouldBe "EL123456789"
        PartnerIdentity.countryOf(id(IdentifierKind.EU_VAT, "EL123456789")) shouldBe "GR"
    }

    @Test
    fun `a foreign tax id is an identifier only with its country`() {
        keys(PrintedParty("Example Inc.", taxNumber = "12-3456789", country = "US")) shouldBe
            listOf(IdentifierKind.FOREIGN_TAX to "US:123456789", IdentifierKind.NAME to "EXAMPLE")
        keys(PrintedParty("Example Inc.", taxNumber = "12-3456789", country = null)) shouldBe
            listOf(IdentifierKind.NAME to "EXAMPLE")
    }

    @Test
    fun `eight digits from a foreign party are its own country's id, not a Hungarian törzsszám`() {
        keys(PrintedParty("Example AG", taxNumber = "12345678", country = "CH")) shouldBe
            listOf(IdentifierKind.FOREIGN_TAX to "CH:12345678", IdentifierKind.NAME to "EXAMPLE")
    }

    @Test
    fun `a VAT group member is known by its own törzsszám, the group number is shared`() {
        keys(
            PrintedParty("Example Member Zrt.", taxNumber = "17654321-5-44", groupMemberTaxNumber = "12345678-1-42", country = "HU"),
        ) shouldBe
            listOf(
                IdentifierKind.HU_TAX to "12345678",
                IdentifierKind.HU_VAT_GROUP to "17654321",
                IdentifierKind.NAME to "EXAMPLE MEMBER",
            )
        IdentifierKind.HU_VAT_GROUP.strong shouldBe false
    }

    @Test
    fun `names fold accents and drop the legal form, and a blank name is no identifier`() {
        PartnerIdentity.name("Árvíztűrő Példa Kft.") shouldBe "ARVIZTURO PELDA"
        PartnerIdentity.name("  ") shouldBe null
    }

    // §4.2 step 1: all strong hits on one partner.
    @Test
    fun `a printed tax number already known links to its partner and adds a new name to it`() {
        val known = PartnerCandidate("p1", setOf(id(IdentifierKind.HU_TAX, "12345678"), id(IdentifierKind.NAME, "OLD NAME")))

        val resolution = PartnerIdentity.resolve(PrintedParty("New Name Kft.", taxNumber = "12345678-1-42"), listOf(known))

        resolution.shouldBeInstanceOf<Resolution.Link>()
        resolution.partnerId shouldBe "p1"
        resolution.basis shouldBe LinkBasis.IDENTIFIER
        resolution.added.map { it.normalised } shouldBe listOf("NEW NAME")
        resolution.mergeSuggestions.shouldBeEmpty()
    }

    // §4.2 step 1: hits on two partners.
    @Test
    fun `identifiers held by two partners link the Hungarian tax number's holder and suggest a merge`() {
        val byTax = PartnerCandidate("tax", setOf(id(IdentifierKind.HU_TAX, "12345678")))
        val byVat = PartnerCandidate("vat", setOf(id(IdentifierKind.EU_VAT, "DE123456789")))

        val resolution =
            PartnerIdentity.resolve(PrintedParty("Example", taxNumber = "12345678", euVatNumber = "DE123456789"), listOf(byVat, byTax))

        resolution.shouldBeInstanceOf<Resolution.Link>()
        resolution.partnerId shouldBe "tax"
        // The EU VAT number stays with its holder: a strong identifier names one partner.
        resolution.added.map { it.kind } shouldBe listOf(IdentifierKind.NAME)
        resolution.mergeSuggestions shouldBe listOf("vat")
    }

    // §4.2 step 2: enrichment of a name-only partner.
    @Test
    fun `a name-only partner gains the tax number of the first invoice that prints it`() {
        val nameOnly = PartnerCandidate("bank", setOf(id(IdentifierKind.NAME, "EXAMPLE HOSTING")))

        val resolution = PartnerIdentity.resolve(PrintedParty("Example Hosting Kft.", taxNumber = "12345678-2-13"), listOf(nameOnly))

        resolution.shouldBeInstanceOf<Resolution.Link>()
        resolution.partnerId shouldBe "bank"
        resolution.basis shouldBe LinkBasis.IDENTIFIER
        resolution.added shouldBe listOf(PartnerIdentifier(IdentifierKind.HU_TAX, "12345678", "12345678-2-13"))
    }

    @Test
    fun `the same name with another tax number is another legal entity, created with a merge suggestion`() {
        val other = PartnerCandidate("old", setOf(id(IdentifierKind.HU_TAX, "11111111"), id(IdentifierKind.NAME, "EXAMPLE")))

        val resolution = PartnerIdentity.resolve(PrintedParty("Example Kft.", taxNumber = "22222222"), listOf(other))

        resolution.shouldBeInstanceOf<Resolution.Create>()
        resolution.identifiers.map { it.kind to it.normalised } shouldBe
            listOf(IdentifierKind.HU_TAX to "22222222", IdentifierKind.NAME to "EXAMPLE")
        resolution.mergeSuggestions shouldBe listOf("old")
    }

    @Test
    fun `a name several partners have is never guessed for a party with a tax number`() {
        val a = PartnerCandidate("a", setOf(id(IdentifierKind.NAME, "EXAMPLE")))
        val b = PartnerCandidate("b", setOf(id(IdentifierKind.NAME, "EXAMPLE")))

        val resolution = PartnerIdentity.resolve(PrintedParty("Example", euVatNumber = "IE1234567X"), listOf(a, b))

        resolution.shouldBeInstanceOf<Resolution.Create>()
        resolution.mergeSuggestions.shouldBeEmpty()
    }

    // §4.2 step 3.
    @Test
    fun `a party without a tax number links by a name exactly one partner has`() {
        val one = PartnerCandidate("p", setOf(id(IdentifierKind.NAME, "EXAMPLE SHOP"), id(IdentifierKind.HU_TAX, "12345678")))

        val resolution = PartnerIdentity.resolve(PrintedParty("EXAMPLE SHOP KFT"), listOf(one))

        resolution.shouldBeInstanceOf<Resolution.Link>()
        resolution.basis shouldBe LinkBasis.NAME
        resolution.added.shouldBeEmpty()
    }

    @Test
    fun `an unknown name becomes a new name-only partner`() {
        val resolution = PartnerIdentity.resolve(PrintedParty("Example Bakery"), emptyList())

        resolution.shouldBeInstanceOf<Resolution.Create>()
        resolution.identifiers.map { it.kind } shouldBe listOf(IdentifierKind.NAME)
    }

    @Test
    fun `a name several partners have links nothing and names the candidates`() {
        val a = PartnerCandidate("a", setOf(id(IdentifierKind.NAME, "EXAMPLE")))
        val b = PartnerCandidate("b", setOf(id(IdentifierKind.NAME, "EXAMPLE")))

        val resolution = PartnerIdentity.resolve(PrintedParty("Example Bt."), listOf(a, b))

        resolution.shouldBeInstanceOf<Resolution.Ambiguous>()
        resolution.candidates shouldContainExactlyInAnyOrder listOf("a", "b")
    }

    @Test
    fun `a party with neither a name nor a number is nobody`() {
        PartnerIdentity.resolve(PrintedParty(null), emptyList()) shouldBe Resolution.Nobody
    }

    @Test
    fun `a stronger or newer reading replaces the partner's name, the owner's own never`() {
        val claude = Observed(DataSource.CLAUDE, java.time.LocalDate.parse("2026-03-01"))
        val nav = Observed(DataSource.NAV, java.time.LocalDate.parse("2026-01-01"))
        val owner = Observed(DataSource.OWNER, java.time.LocalDate.parse("2025-01-01"))

        MasterData.replaces(nav, claude) shouldBe true
        MasterData.replaces(claude, nav) shouldBe false
        MasterData.replaces(Observed(DataSource.NAV, java.time.LocalDate.parse("2026-02-01")), nav) shouldBe true
        MasterData.replaces(Observed(DataSource.NAV, java.time.LocalDate.parse("2025-12-01")), nav) shouldBe false
        MasterData.replaces(nav, owner) shouldBe false
        MasterData.replaces(Observed(DataSource.OWNER, null), owner) shouldBe true
        MasterData.replaces(claude, null) shouldBe true
    }
}
