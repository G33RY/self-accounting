package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceForints
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoicePartnerSync
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * The jobs that write an invoice run side by side within a tick: what one of them writes is not
 * undone by another that read the invoice before it. Every supplier, number and rate is invented.
 */
class InvoiceJobsTogetherIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var requests: JobRequests

    private val numbers = (1..5).map { "EC-2026-11$it" }

    /** Invented Irish cloud invoices in euro, one-off supplies on 2 November (as the owner said), before any rate is stored. */
    private fun euroInvoices(): List<InvoiceId> =
        numbers.map { number ->
            invoices.importFromSource(
                TestInvoices
                    .source(
                        direction = InvoiceDirection.INBOUND,
                        number = number,
                        issue = "2026-11-02",
                        supplier = Triple("Example Cloud Ltd", null, "IE"),
                        customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                        customerStatus = CustomerVatStatus.DOMESTIC,
                        amounts = TestInvoices.Amounts(bd("40"), bd(0), rate = null, currency = "EUR"),
                    ).copy(supplierEuVatNumber = "IE1234567X"),
                "test",
            )
            InvoiceId(
                jdbc
                    .sql("update invoice set billing_kind = 'ONE_OFF', delivery_date = '2026-11-02' where invoice_number = :n returning id")
                    .param("n", number)
                    .query(UUID::class.java)
                    .single(),
            )
        }

    /** MNB's euro rate, 400 forints, stored without telling anyone (as a backfill run before the change would). */
    private fun euroRate() {
        jdbc
            .sql(
                "insert into fx_rate (id, currency, rate_date, rate, unit, source, fetched_at, created_at, updated_at) " +
                    "values (gen_random_uuid(), 'EUR', :d, 400, 1, 'MNB', :now, :now, :now)",
            ).param("now", TODAY.toOffsetDateTime())
            .param("d", LocalDate.parse("2026-11-02"))
            .update()
    }

    @Test
    fun `invoices sorted again while they are converted to forints keep their forint amounts`() {
        val ids = euroInvoices()
        settle()
        ids.forEach { invoices.get(it).netHuf shouldBe null }
        euroRate()

        requests.request(InvoiceForints.JOB)
        requests.request(InvoicePartnerSync.RECLASSIFY_JOB)
        val runs = settle()

        runs.keys shouldContainAll listOf(InvoiceForints.JOB, InvoicePartnerSync.RECLASSIFY_JOB)
        ids.map {
            invoices
                .get(it)
                .netHuf
                ?.amount
                ?.compareTo(BigDecimal("16000"))
        } shouldBe ids.map { 0 }
    }
}
