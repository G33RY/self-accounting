package hu.gergoimre.selfaccounting.app.extraction

import hu.gergoimre.selfaccounting.app.extraction.internal.ClaudeInvoiceExtractor
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

/** The reading Claude is asked for: what an invoice bills is one of core's billing kinds, or unknown. */
class ClaudeInvoiceExtractorTest {
    private val properties =
        ClaudeInvoiceExtractor.TOOL
            .inputSchema()
            .properties()
            .get()
            ._additionalProperties()

    @Test
    fun `the reading asks what the invoice bills, offering exactly core's billing kinds or none`() {
        val kind = properties.getValue("billingKind").convert(Map::class.java)!!

        kind["enum"] shouldBe BillingKind.entries.map { it.name } + listOf(null)
    }

    @Test
    fun `the reading asks for the billed period and the payment day`() {
        properties.keys shouldContainAll listOf("billingPeriodStart", "billingPeriodEnd", "paidDate")
    }

    // An invented invoice the prompt has to cover: "Example Hosting GmbH, Rechnung 2026-0042, issued 2026-12-01.
    // Line 1: Cloud server CX-1, 01.11.2026 – 30.11.2026, 4.90 EUR. Line 2: Backup, 01.11.2026 – 30.11.2026, 0.98 EUR."
    // It prints no period in its header: the period is only on the lines, and both lines bill the same one.
    @Test
    fun `a period printed only on the lines is read when every line bills the same one`() {
        val prompt = ClaudeInvoiceExtractor.SYSTEM_PROMPT

        prompt shouldContain "printed only on the line items"
        prompt shouldContain "every line bills the same period"
        description("billingPeriodStart") shouldContain "line"
    }

    @Test
    fun `lines billing different periods leave the invoice's period unread`() {
        ClaudeInvoiceExtractor.SYSTEM_PROMPT shouldContain
            "When the lines bill different periods, leave billingPeriodStart and billingPeriodEnd null."
    }

    // An invented upgrade invoice: "Example Pro plan, 29.12.2026 – 29.01.2027, 30.00 EUR" and
    // "Unused time on Example Basic plan, 29.12.2026 – 12.01.2027, -6.00 EUR". Each line's period decides its supply date.
    @Test
    fun `every line's period is recorded as printed, with enough of the line to tell which one it is`() {
        ClaudeInvoiceExtractor.SYSTEM_PROMPT shouldContain
            "Record every line item in linePeriods: its description and amount as printed, and the first and last day of the " +
            "period that line bills. A line that prints no period of its own gets null for both days; never take another line's."
        val line = (properties.getValue("linePeriods").convert(Map::class.java)!!["items"] as Map<*, *>)["properties"] as Map<*, *>

        line.keys shouldBe setOf("description", "amount", "periodStart", "periodEnd")
        description("linePeriods") shouldBe
            "Every line item with the period it bills, as printed on the line; a line without a printed period has null days."
    }

    // "Abonnement Example Mail Pro, Leistungszeitraum: November 2026" prints a month, not two days.
    @Test
    fun `a month billed is read as its first and last day, which is no guess`() {
        ClaudeInvoiceExtractor.SYSTEM_PROMPT shouldContain
            "A period printed as a calendar month (e.g. 'November 2026', '11/2026') is that month's first and last day"
    }

    // "also fix the ai scanner to add each line seperatly": an invented invoice with "Webtárhely 13 500 Ft + 27%" and
    // "Domain 8 500 Ft + 27%" is two lines, as NAV lists them, not one 27% line of 22 000.
    @Test
    fun `every item is a line of its own, as NAV lists them, and the VAT summary is read apart to check them`() {
        description("vatLines") shouldBe
            "Every line item as printed, one entry per item, also when several items have the same VAT rate. Never merge items " +
            "and never take the lines from the VAT summary."
        val item = (properties.getValue("vatLines").convert(Map::class.java)!!["items"] as Map<*, *>)["properties"] as Map<*, *>
        item.keys shouldBe setOf("description", "ratePercent", "net", "vat", "gross", "label")
        description("vatSummary") shouldBe "The VAT summary as printed: one entry per VAT rate, with its net, VAT and gross."
        ClaudeInvoiceExtractor.SYSTEM_PROMPT shouldContain
            "Record every line item in vatLines as its own entry, in the order printed, with its description, VAT rate, net, VAT and " +
            "gross as printed on the line; an amount the line does not print stays null. Copy the VAT summary into vatSummary."
    }

    private fun description(field: String): String = properties.getValue(field).convert(Map::class.java)!!["description"] as String
}
