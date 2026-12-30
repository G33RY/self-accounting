package hu.gergoimre.selfaccounting.app.platform.i18n

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.forInvoice
import hu.gergoimre.selfaccounting.core.Issue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import java.util.UUID

class IssueAggregationTest {
    /** Invoice ids in creation order, the way UUIDv7 ids sort. */
    private fun invoice(n: Long) = InvoiceId(UUID(0, n))

    private fun notReviewed(n: Long) =
        issue("INVOICE_NOT_REVIEWED", true, "invoiceId" to invoice(n), "invoiceIds" to invoice(n), "number" to "A-$n")

    private fun rateMissing(date: String) =
        Issue(
            "FX_RATE_MISSING",
            "No MNB EUR rate on $date",
            true,
            mapOf(
                "currency" to "EUR",
                "date" to date,
                "days" to "7",
            ),
        )

    @Test
    fun `issues repeated per invoice become one, with the count and every invoice`() {
        val merged = IssueAggregation.aggregate(listOf(notReviewed(3), notReviewed(1), notReviewed(2), notReviewed(1)))

        val one = merged.single()
        one.code shouldBe "INVOICE_NOT_REVIEWED"
        one.key shouldBe "INVOICE_NOT_REVIEWED.many"
        one.blocking shouldBe true
        one.params["count"] shouldBe "3"
        one.params["invoiceIds"] shouldBe listOf(invoice(1), invoice(2), invoice(3)).joinToString(",")
        one.message shouldBe "3 invoices: their data has not been confirmed yet."
    }

    @Test
    fun `a missing rate per item is one issue naming the first, linked to the invoices`() {
        val merged =
            IssueAggregation
                .aggregate(
                    listOf(
                        rateMissing("2026-12-12").forInvoice(invoice(7)),
                        rateMissing("2026-12-13").forInvoice(invoice(8)),
                        rateMissing("2026-12-13").forInvoice(invoice(8)),
                    ),
                ).single()

        merged.params["count"] shouldBe "2"
        merged.params["invoiceIds"] shouldBe "${invoice(7)},${invoice(8)}"
        merged.message shouldStartWith "2 items have no MNB rate, e.g. No MNB EUR rate on 2026-12-12"
    }

    @Test
    fun `a code without its own plural wording names the first and how many more`() {
        val a = Issue("SOMETHING", "First problem", false)
        val b = Issue("SOMETHING", "Second problem", true)

        val merged = IssueAggregation.aggregate(listOf(a, b)).single()

        merged.key shouldBe "REPEATED"
        merged.blocking shouldBe true
        merged.message shouldBe "First problem (and 1 more like it)"
    }

    @Test
    fun `single issues are left as they are, in order`() {
        val a = Issue("A", "a", false)
        val b = notReviewed(5)

        IssueAggregation.aggregate(listOf(a, b)) shouldBe listOf(a, b)
    }
}
