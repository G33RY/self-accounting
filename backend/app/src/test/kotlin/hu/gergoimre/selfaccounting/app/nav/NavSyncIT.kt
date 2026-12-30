package hu.gergoimre.selfaccounting.app.nav

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestInvoices.modifying
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSource
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.nav.internal.NavSyncService
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.CopyOnWriteArrayList

/** The NAV sync against a fake register: windows, both directions, idempotency, raw XML and modifications. */
class NavSyncIT : IntegrationTest() {
    /** Answers from [invoices] by issue date, and records every query. */
    class FakeRegister : InvoiceSource {
        data class Query(
            val direction: InvoiceDirection,
            val from: LocalDate,
            val to: LocalDate,
        )

        val queries = CopyOnWriteArrayList<Query>()
        val invoices = CopyOnWriteArrayList<SourceInvoice>()
        override val enabled = true

        override fun fetch(
            direction: InvoiceDirection,
            from: LocalDate,
            to: LocalDate,
        ): List<SourceInvoice> {
            queries += Query(direction, from, to)
            return invoices.filter { it.direction == direction && !it.issueDate.isBefore(from) && !it.issueDate.isAfter(to) }
        }
    }

    @TestConfiguration
    class Register {
        @Bean
        @Primary
        fun fakeRegister(): InvoiceSource = register
    }

    @Autowired
    lateinit var sync: NavSyncService

    @Autowired
    lateinit var storage: DocumentStorage

    @BeforeEach
    fun profile() {
        register.queries.clear()
        register.invoices.clear()
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    @Test
    fun `both directions are read in windows of at most 35 days from the business start, and a re-run imports nothing new`() {
        register.invoices += TestInvoices.sale("E-2026-07", "2026-07-15", 100_000, 27_000)
        register.invoices += TestInvoices.purchase("HK-2026/12", "2026-12-20", 10_000, 2_700)

        val first = sync.sync()

        first.created shouldBe 2
        first.from shouldBe LocalDate.parse("2026-06-01")
        register.queries.all { ChronoUnit.DAYS.between(it.from, it.to) < NavSyncService.WINDOW_DAYS } shouldBe true
        register.queries.map { it.direction }.toSet() shouldBe InvoiceDirection.entries.toSet()
        register.queries.minOf { it.from } shouldBe LocalDate.parse("2026-06-01")
        register.queries.maxOf { it.to } shouldBe LocalDate.parse("2026-12-27")

        // The second run starts 10 days before the last synced day: the overlap re-reads the December purchase.
        register.queries.clear()
        val second = sync.sync()
        second.created shouldBe 0
        second.existing shouldBe 1
        register.queries.minOf { it.from } shouldBe LocalDate.parse("2026-12-17")
        count("invoice") shouldBe 2
    }

    @Test
    fun `the owner's details say NAV is connected when the NAV credentials are set`() {
        mockMvc.get("/api/v1/operations/health").andExpect {
            status { isOk() }
            jsonPath("$.navConnected") { value(true) }
        }
    }

    @Test
    fun `the NAV sync button starts a nav-sync run, which imports the new invoices`() {
        register.invoices += TestInvoices.sale("E-2026-09", "2026-09-15", 100_000, 27_000)

        awaitRun(mockMvc.post("/api/v1/sync/nav") { idempotencyKey() }.andExpect { status { isAccepted() } }) shouldBe RunOutcome.SUCCEEDED

        count("job_run", "job = 'nav-sync' and trigger = 'MANUAL' and outcome = 'SUCCEEDED'") shouldBe 1
        count("invoice") shouldBe 1
    }

    @Test
    fun `the raw XML and the NAV transaction are kept with the invoice under the documents bucket's nav-xml path`() {
        val sale = TestInvoices.sale("E-2026-08", "2026-08-10", 100_000, 27_000)
        register.invoices += sale

        sync.sync()

        val (tx, key) =
            jdbc
                .sql(
                    "select nav_transaction_id, nav_xml_key from invoice",
                ).query { rs, _ -> rs.getString(1) to rs.getString(2) }
                .single()
        tx shouldBe "TX-E-2026-08"
        key.startsWith("nav-xml/2026/08/") shouldBe true
        storage.get(key).decodeToString() shouldBe "<InvoiceData>E-2026-08</InvoiceData>"
    }

    @Test
    fun `a modification or storno is imported for review, chained to the original invoice`() {
        register.invoices += TestInvoices.sale("E-2026-09", "2026-09-10", 100_000, 27_000)
        register.invoices +=
            TestInvoices
                .source(
                    direction = InvoiceDirection.OUTBOUND,
                    number = "E-2026-09-S",
                    issue = "2026-09-20",
                    supplier = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customer = Triple("Ügyfél Kft", "87654323-2-42", "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = TestInvoices.Amounts(bd(-100_000), bd(-27_000), bd("0.27")),
                ).modifying(NavOperation.STORNO, originalNumber = "E-2026-09", modificationIndex = 1)

        sync.sync()

        jdbc
            .sql(
                "select invoice_number || '|' || coalesce(nav_operation, '') || '|' || " +
                    "coalesce(original_invoice_number, '') || '|' || status from invoice order by id",
            ).query(String::class.java)
            .list() shouldContainExactlyInAnyOrder
            listOf("E-2026-09|CREATE||CONFIRMED", "E-2026-09-S|STORNO|E-2026-09|NEEDS_REVIEW")
    }

    companion object {
        val register = FakeRegister()
    }
}
