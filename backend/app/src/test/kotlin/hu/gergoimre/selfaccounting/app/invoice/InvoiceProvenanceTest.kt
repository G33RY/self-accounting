package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Where the invoice page says each value came from (the "Manual" tag is the owner's source). */
class InvoiceProvenanceTest {
    /** An invented NAV invoice of two lines, as NAV reported it. */
    private val fromNav =
        storedPurchase().copy(
            source = InvoiceSourceKind.NAV,
            lines = listOf(storedLine("10000", "2700"), storedLine("4000", "1080").copy(lineNo = 2)),
            netAmount = bd(14_000),
            vatAmount = bd(3_780),
            grossAmount = bd(17_780),
        )
    private val navValues = InvoiceFields.values(fromNav)

    // The owner's words: the "Manual" tag "shows where it shouldn't".
    @Test
    fun `after the owner corrects one line, only that line is theirs and the others stay NAV's`() {
        val corrected =
            fromNav.copy(
                lines = listOf(fromNav.lines[0], fromNav.lines[1].copy(netAmount = bd(4_500), grossAmount = bd(5_580))),
                navValues = navValues,
                fieldSources = mapOf(InvoiceFields.LINES to FieldSource.OWNER),
            )

        val provenance = InvoiceFields.provenance(corrected)

        provenance.getValue("lines[0].netAmount").source shouldBe FieldSource.NAV
        provenance.getValue("lines[1].vatAmount").source shouldBe FieldSource.NAV
        provenance.getValue("lines[1].netAmount").source shouldBe FieldSource.OWNER
    }

    @Test
    fun `a value the owner set back to NAV's is NAV's again`() {
        val restored = fromNav.copy(navValues = navValues, fieldSources = mapOf("grossAmount" to FieldSource.OWNER))

        InvoiceFields.provenance(restored).getValue("grossAmount").source shouldBe FieldSource.NAV
    }

    @Test
    fun `a value the owner changed from NAV's stays theirs`() {
        val changed =
            fromNav.copy(
                grossAmount = bd(17_800),
                navValues = navValues,
                fieldSources = mapOf("grossAmount" to FieldSource.OWNER),
            )

        InvoiceFields.provenance(changed).getValue("grossAmount").source shouldBe FieldSource.OWNER
    }
}
