package hu.gergoimre.selfaccounting.app.reconcile

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.reconcile.internal.ReconciliationService
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.put

/** The monthly reconciliation (today 2026-12-27, so up to 2026-11-30): failed checks become warnings, once per finding. */
class ReconciliationIT : IntegrationTest() {
    @Autowired
    lateinit var reconciliation: ReconciliationService

    @Autowired
    lateinit var invoices: InvoiceService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    @Test
    fun `an overdue unpaid sale fails the outbound check and is raised once as a warning`() {
        invoices.importFromSource(TestInvoices.sale("E-2026-09", "2026-09-10", 100_000, 27_000), "test")

        val checks = reconciliation.run()

        checks.single { it.id == "OUTBOUND_INVOICES_PAID" }.passed shouldBe false
        val alert =
            jdbc
                .sql(
                    "select severity || '|' || message || '|' || details::text from alert " +
                        "where code = 'RECONCILIATION_OUTBOUND_INVOICES_PAID'",
                ).query(String::class.java)
                .single()
        alert shouldContain "WARNING|Reconciliation (2026-11-30): Every outbound invoice is paid or an open receivable does not hold."
        alert shouldContain "E-2026-09"
        count("notification", "dedupe_key like 'alert:%' and text like '%Reconciliation%' and text like '%E-2026-09%'") shouldBe 1

        reconciliation.run()
        count("alert", "code like 'RECONCILIATION_%'") shouldBe 1
    }

    @Test
    fun `with nothing to reconcile every check passes and nothing is raised`() {
        val checks = reconciliation.run()

        checks.filter { !it.passed } shouldBe emptyList()
        checks
            .map {
                it.id
            }.toSet()
            .containsAll(
                setOf("OUTBOUND_INVOICES_PAID", "CREDITS_HAVE_INVOICES", "NAV_PAYMENTS_VS_PAYABLES", "ATALANY_REVENUE_VS_CREDITS"),
            ) shouldBe
            true
        count("alert", "code like 'RECONCILIATION_%'") shouldBe 0
    }
}
