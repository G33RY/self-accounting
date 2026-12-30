package hu.gergoimre.selfaccounting.app.partner

import hu.gergoimre.selfaccounting.app.partner.internal.SupplierMemoryConversion
import hu.gergoimre.selfaccounting.app.partner.internal.SupplierMemoryRow
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime

/**
 * The old supplier memory becomes partners (design §5) so every invoice and bank row finds the same
 * decision as before: rows of one tax number and its printed name are one partner when they agree,
 * separate partners when a decision differs, and an alias is another name of its target's partner.
 * Invented names and numbers.
 */
class SupplierMemoryConversionTest {
    private val decidedAt = OffsetDateTime.parse("2026-11-01T10:00:00Z")

    private fun row(
        key: String,
        name: String? = null,
        bankCategory: String? = null,
        vatTreatment: String? = null,
        aliasOf: String? = null,
    ) = SupplierMemoryRow(key, name, bankCategory, vatTreatment, null, null, aliasOf, null, false, "owner@example.test", decidedAt)

    private fun convert(vararg rows: SupplierMemoryRow) = SupplierMemoryConversion.convert(rows.toList()) { false }

    @Test
    fun `a tax number row and the row of its printed name that agree become one partner with both decisions`() {
        val partners =
            convert(
                row("HUTAX:11111111", name = "Felhő Kft", vatTreatment = "DOMESTIC_PURCHASE"),
                row("NAME:FELHO", name = "Felhő Kft", bankCategory = "BUSINESS_EXPENSE"),
            )

        partners.size shouldBe 1
        partners.single().identifiers.map { it.first.kind } shouldContainExactlyInAnyOrder
            listOf(IdentifierKind.HU_TAX, IdentifierKind.NAME)
        partners.single().decisions.keys shouldContainExactlyInAnyOrder
            listOf(DecisionField.VAT_TREATMENT_INBOUND, DecisionField.BANK_CATEGORY)
    }

    @Test
    fun `a name row whose decision differs stays its own partner, so neither row is answered differently`() {
        val partners =
            convert(
                row("HUTAX:11111111", name = "Felhő Kft", bankCategory = "BUSINESS_EXPENSE"),
                row("NAME:FELHO", name = "Felhő Kft", bankCategory = "PRIVATE"),
            )

        partners.size shouldBe 2
        partners.map { it.decisions.getValue(DecisionField.BANK_CATEGORY).value } shouldContainExactlyInAnyOrder
            listOf("BUSINESS_EXPENSE", "PRIVATE")
    }

    @Test
    fun `an alias becomes another name of the partner holding its target name`() {
        val partners =
            convert(
                row("NAME:KAVEZO", name = "Kávézó", bankCategory = "BUSINESS_EXPENSE"),
                row("NAME:KAVEZO BUDA", name = "Kávézó Buda", aliasOf = "KAVEZO"),
            )

        partners.size shouldBe 1
        partners.single().identifiers.count { it.first.kind == IdentifierKind.NAME } shouldBe 2
    }

    @Test
    fun `converting the same rows twice gives the same partners`() {
        val rows =
            arrayOf(row("HUTAX:11111111", name = "Felhő Kft", vatTreatment = "DOMESTIC_PURCHASE"), row("NAME:NYOMDA", name = "Nyomda"))

        convert(*rows) shouldBe convert(*rows)
    }
}
