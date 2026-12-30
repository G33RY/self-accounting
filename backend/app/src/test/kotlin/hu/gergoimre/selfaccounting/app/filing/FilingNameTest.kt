package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.Language
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * A return names its form once, with NAV's full code for its own year (2665 for a 2026 VAT return,
 * 2765 for a 2027 one), the code its result was computed with; a kind name alone has no number.
 */
class FilingNameTest {
    private fun filing(
        kind: FilingKind,
        start: String,
        end: String,
        result: Map<String, Any?>,
    ): Filing {
        val at = OffsetDateTime.of(2026, 12, 29, 10, 0, 0, 0, ZoneOffset.UTC)
        return Filing(
            id = FilingId(UUID.fromString("0190a4b2-7c00-7000-8000-000000000f01")),
            kind = kind,
            periodStart = LocalDate.parse(start),
            periodEnd = LocalDate.parse(end),
            version = 1,
            state = FilingState.REJECTED,
            required = true,
            result = result,
            inputsHash = "h1",
            resultHash = "h2",
            issues = emptyList(),
            provisionalInputs = emptyList(),
            deadline = null,
            payableHuf = null,
            payments = emptyList(),
            revisesFilingId = null,
            approvedAt = null,
            approvedVia = null,
            approvedBy = null,
            submittedAt = null,
            submissionRef = null,
            receiptDocumentId = null,
            paidAt = null,
            paidHuf = null,
            inputInvoiceIds = emptyList(),
            createdAt = at,
            updatedAt = at,
            rowVersion = 1,
        )
    }

    private fun rejected(filing: Filing) = Catalog.text("alert.FILING_REJECTED", filing.labelParams())

    @Test
    fun `a VAT return's texts name its form with the full code of its year, in both languages`() {
        val text = rejected(filing(FilingKind.VAT_RETURN, "2026-11-01", "2026-11-30", mapOf("form" to "2665")))

        assertThat(text.english).isEqualTo("VAT return (form 2665) 2026-11-01 – 2026-11-30: NAV rejected the return.")
        assertThat(Catalog.render(text.key, text.params, Language.HU))
            .isEqualTo("ÁFA-bevallás (nyomtatvány: 2665), 2026-11-01 – 2026-11-30: a NAV elutasította a bevallást.")
    }

    @Test
    fun `a HIPA return's texts name its form the same way, with the rule book's code of its year`() {
        val text = rejected(filing(FilingKind.HIPA, "2026-01-01", "2026-12-31", mapOf("form" to "26HIPAK")))

        assertThat(
            text.english,
        ).isEqualTo("Local business tax (HIPA) return (form 26HIPAK) 2026-01-01 – 2026-12-31: NAV rejected the return.")
        assertThat(Catalog.render(text.key, text.params, Language.HU))
            .isEqualTo("HIPA-bevallás (nyomtatvány: 26HIPAK), 2026-01-01 – 2026-12-31: a NAV elutasította a bevallást.")
    }

    @Test
    fun `a 2027 VAT return names its own year's form`() {
        val text = rejected(filing(FilingKind.VAT_RETURN, "2027-01-01", "2027-01-31", mapOf("form" to "2765")))

        assertThat(text.english).isEqualTo("VAT return (form 2765) 2027-01-01 – 2027-01-31: NAV rejected the return.")
    }

    @Test
    fun `a contributions return names its form the same way`() {
        val text = rejected(filing(FilingKind.CONTRIBUTIONS_2658, "2026-10-01", "2026-12-31", mapOf("form" to "2658")))

        assertThat(text.english).isEqualTo("Contributions return (form 2658) 2026-10-01 – 2026-12-31: NAV rejected the return.")
        assertThat(Catalog.render(text.key, text.params, Language.HU))
            .isEqualTo("Járulékbevallás (nyomtatvány: 2658), 2026-10-01 – 2026-12-31: a NAV elutasította a bevallást.")
    }

    @Test
    fun `a return whose result names no form shows no number rather than a short one`() {
        val text = rejected(filing(FilingKind.VAT_RETURN, "2026-11-01", "2026-11-30", mapOf("form" to null)))

        assertThat(text.english).isEqualTo("VAT return 2026-11-01 – 2026-11-30: NAV rejected the return.")
        assertThat(Catalog.render(text.key, text.params, Language.HU))
            .isEqualTo("ÁFA-bevallás, 2026-11-01 – 2026-11-30: a NAV elutasította a bevallást.")
    }
}
