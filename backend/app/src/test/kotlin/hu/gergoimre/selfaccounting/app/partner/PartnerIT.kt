package hu.gergoimre.selfaccounting.app.partner

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.bank.bankTransactionETag
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSource
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.nav.internal.NavSyncService
import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRecord
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRegister
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Partners from the owner's point of view (design §4, owner answers 2026-12-28): one partner per legal
 * entity, found from what the invoices print; a name links only when exactly one partner holds it; a
 * partner's name never rewrites what an invoice printed; merges are the owner's; a new Hungarian tax
 * number is looked up at NAV. All names and numbers are invented.
 */
class PartnerIT : IntegrationTest() {
    class FakeNav : InvoiceSource {
        val invoices = CopyOnWriteArrayList<SourceInvoice>()
        override val enabled = true

        override fun fetch(
            direction: InvoiceDirection,
            from: LocalDate,
            to: LocalDate,
        ) = invoices.filter { it.direction == direction && !it.issueDate.isBefore(from) && !it.issueDate.isAfter(to) }
    }

    /** Answers every törzsszám with [record] and remembers what was asked. */
    class FakeTaxpayers : TaxpayerRegister {
        val asked = CopyOnWriteArrayList<String>()
        var record =
            TaxpayerRecord(valid = true, name = "Felhő Szolgáltató Kft", address = PostalAddress("HU", "1111", "Budapest", "Minta utca 1."))
        override val enabled = true

        override fun lookup(torzsszam: String): TaxpayerRecord {
            asked += torzsszam
            return record
        }
    }

    @TestConfiguration
    class Fakes {
        @Bean
        @Primary
        fun fakeNav(): InvoiceSource = nav

        @Bean
        @Primary
        fun fakeTaxpayers(): TaxpayerRegister = taxpayers
    }

    @Autowired lateinit var sync: NavSyncService

    @BeforeEach
    fun profile() {
        nav.invoices.clear()
        taxpayers.asked.clear()
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun read(url: String) =
        json.mapper.readTree(
            mockMvc
                .get(url)
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    private fun invoiceIdOf(number: String): String =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(String::class.java)
            .single()

    private fun partnerOf(number: String): String = read("/api/v1/invoices/${invoiceIdOf(number)}")["partner"]["id"].asString()

    private fun importFromNav(vararg invoices: SourceInvoice) {
        nav.invoices += invoices
        sync.sync()
        settle()
    }

    @Test
    fun `two invoices printing the same tax number are one partner, linked by that identifier`() {
        importFromNav(
            TestInvoices.purchase("HK-1", "2026-10-05", 10_000, 2_700, supplier = "Felhő Kft", supplierTaxNumber = "11111111-2-42"),
            TestInvoices.purchase(
                "HK-2",
                "2026-11-05",
                20_000,
                5_400,
                supplier = "FELHŐ Szolgáltató Kft.",
                supplierTaxNumber = "11111111-2-42",
            ),
        )

        partnerOf("HK-1") shouldBe partnerOf("HK-2")
        read("/api/v1/invoices/${invoiceIdOf("HK-2")}")["partner"]["link"].asString() shouldBe "IDENTIFIER"
        count("partner", "kind = 'BUSINESS'") shouldBe 1
    }

    @Test
    fun `renaming a partner leaves what each invoice printed unchanged`() {
        importFromNav(
            TestInvoices.purchase("HK-3", "2026-10-05", 10_000, 2_700, supplier = "Felhő Kft", supplierTaxNumber = "11111111-2-42"),
        )
        val partner = partnerOf("HK-3")

        mockMvc
            .patch("/api/v1/partners/$partner") {
                ifMatch(mockMvc.currentETag("/api/v1/partners/$partner"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"displayName":"Felhő Csoport Zrt"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.displayName") { value("Felhő Csoport Zrt") }
            }

        val invoice = read("/api/v1/invoices/${invoiceIdOf("HK-3")}")
        invoice["supplierName"].asString() shouldBe "Felhő Kft"
        invoice["partner"]["displayName"].asString() shouldBe "Felhő Csoport Zrt"
    }

    @Test
    fun `an invoice printing only a name links to the one partner with that name, and to nobody when two hold it`() {
        importFromNav(
            TestInvoices.purchase("HK-4", "2026-10-05", 10_000, 2_700, supplier = "Kávé Bt", supplierTaxNumber = "22222222-2-42"),
            TestInvoices.sale("E-1", "2026-10-06", 50_000, 13_500, customerTaxNumber = null, customerCountry = "HU").let {
                it.copy(customerName = "Kávé Bt")
            },
        )

        partnerOf("E-1") shouldBe partnerOf("HK-4")
        read("/api/v1/invoices/${invoiceIdOf("E-1")}")["partner"]["link"].asString() shouldBe "NAME"
    }

    @Test
    fun `the invoice linking job tells how many invoices it checked apart from how many got a partner`() {
        importFromNav(
            TestInvoices.purchase("HK-5", "2026-10-05", 10_000, 2_700, supplier = "Kávé Bt", supplierTaxNumber = "22222222-2-42"),
            TestInvoices.purchase("HK-6", "2026-10-06", 10_000, 2_700, supplier = "Kávé Bt", supplierTaxNumber = "33333333-2-42"),
            TestInvoices.sale("E-2", "2026-10-07", 50_000, 13_500, customerTaxNumber = null, customerCountry = "HU").let {
                it.copy(customerName = "Kávé Bt")
            },
        )
        // As invoices stored before partners existed: never checked.
        jdbc.sql("update invoice set partner_id = null, partner_link = null, partner_resolved_at = null").update()

        awaitRun(mockMvc.post("/api/v1/jobs/partner-link-backfill/run") { idempotencyKey() })

        val runs = read("/api/v1/job-runs")["items"]
        val summary = (0 until runs.size()).map { runs[it] }.first { it["job"].asString() == "partner-link-backfill" }["summary"]
        summary["message"].asString() shouldBe "Invoices checked: 3, linked to a partner: 2."
    }

    @Test
    fun `choosing a partner that does not hold the printed tax number needs a reason, and then the link is the owner's`() {
        importFromNav(
            TestInvoices.purchase("HK-5", "2026-10-05", 10_000, 2_700, supplier = "Felhő Kft", supplierTaxNumber = "11111111-2-42"),
            TestInvoices.purchase("NY-1", "2026-10-07", 5_000, 1_350, supplier = "Nyomda Kft", supplierTaxNumber = "33333333-2-42"),
        )
        val invoice = invoiceIdOf("HK-5")
        val other = partnerOf("NY-1")
        val url = "/api/v1/invoices/$invoice"

        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = """{"partner":{"partnerId":"$other"}}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("error.invoice.partnerNeedsReason") }
            }

        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = """{"partner":{"partnerId":"$other","reason":"Billed on behalf of the print shop"}}"""
            }.andExpect { status { isOk() } }

        val partner = read(url)["partner"]
        partner["id"].asString() shouldBe other
        partner["link"].asString() shouldBe "OWNER"
    }

    @Test
    fun `merging two partners lists both partners' invoices under the survivor, and the absorbed one points to it`() {
        importFromNav(
            TestInvoices.purchase("HK-6", "2026-10-05", 10_000, 2_700, supplier = "Felhő Kft", supplierTaxNumber = "11111111-2-42"),
            TestInvoices.purchase("HK-7", "2026-10-09", 10_000, 2_700, supplier = "Felhő Kft", supplierTaxNumber = "44444444-2-42"),
        )
        val survivor = partnerOf("HK-6")
        val absorbed = partnerOf("HK-7")
        survivor shouldNotBe absorbed
        val absorbedVersion = read("/api/v1/partners/$absorbed")["version"].asInt()

        mockMvc
            .post("/api/v1/partners/$survivor/merge") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/partners/$survivor"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"absorbedId":"$absorbed","absorbedVersion":$absorbedVersion}"""
            }.andExpect { status { isOk() } }
        settle()

        val listed = read("/api/v1/invoices?partnerId=$survivor")["items"]
        (0 until listed.size()).map { listed[it]["invoiceNumber"].asString() } shouldContainExactlyInAnyOrder listOf("HK-6", "HK-7")
        read("/api/v1/partners/$absorbed")["mergedInto"].asString() shouldBe survivor
    }

    @Test
    fun `the partner's figures count invoices by issue date`() {
        importFromNav(
            TestInvoices.sale("E-2", "2026-09-30", 100_000, 27_000),
            TestInvoices.sale("E-3", "2026-10-01", 200_000, 54_000),
        )
        val partner = partnerOf("E-3")

        val october = read("/api/v1/partners/$partner/analytics?from=2026-10-01&to=2026-10-31")

        october["sales"]["invoiceCount"].asInt() shouldBe 1
        BigDecimal(october["sales"]["net"]["amount"].asString()).compareTo(BigDecimal("200000")) shouldBe 0
    }

    @Test
    fun `a new Hungarian tax number is looked up at NAV once, and the register's name and address are kept`() {
        importFromNav(
            TestInvoices.purchase("HK-8", "2026-10-05", 10_000, 2_700, supplier = "Felho Kft", supplierTaxNumber = "11111111-2-42"),
        )
        val partner = partnerOf("HK-8")

        // The minute sweep already ran while the profile was saved; its next turn is a minute later.
        clock.advance(Duration.ofMinutes(1))
        tick()
        clock.advance(Duration.ofMinutes(1))
        tick()

        taxpayers.asked shouldBe listOf("11111111")
        val detail = read("/api/v1/partners/$partner")
        detail["taxpayerLookup"].asString() shouldBe "FOUND"
        detail["address"]["city"].asString() shouldBe "Budapest"
        read("/api/v1/invoices/${invoiceIdOf("HK-8")}")["supplierName"].asString() shouldBe "Felho Kft"
    }

    @Test
    fun `splitting an invoice off makes a new partner that the invoice is linked to by the owner`() {
        importFromNav(
            TestInvoices.purchase("HK-9", "2026-10-05", 10_000, 2_700, supplier = "Felhő Kft", supplierTaxNumber = "11111111-2-42"),
            TestInvoices.purchase("HK-10", "2026-10-06", 10_000, 2_700, supplier = "Felhő Kft", supplierTaxNumber = "11111111-2-42"),
        )
        val original = partnerOf("HK-9")

        val created =
            mockMvc
                .post("/api/v1/partners/$original/split") {
                    idempotencyKey()
                    ifMatch(mockMvc.currentETag("/api/v1/partners/$original"))
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"displayName":"Felhő Nyomda Kft","invoiceIds":["${invoiceIdOf("HK-10")}"]}"""
                }.andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString
                .let { json.mapper.readTree(it)["id"].asString() }
        settle()

        partnerOf("HK-10") shouldBe created
        read("/api/v1/invoices/${invoiceIdOf("HK-10")}")["partner"]["link"].asString() shouldBe "OWNER"
        partnerOf("HK-9") shouldBe original
    }

    @Test
    fun `the invoice list filters by direction and by a partner's printed name`() {
        importFromNav(
            TestInvoices.purchase("HK-11", "2026-10-05", 10_000, 2_700, supplier = "Felhő Kft", supplierTaxNumber = "11111111-2-42"),
            TestInvoices.purchase("NY-2", "2026-10-06", 5_000, 1_350, supplier = "Nyomda Kft", supplierTaxNumber = "33333333-2-42"),
            TestInvoices.sale("E-4", "2026-10-07", 50_000, 13_500),
        )

        numbers("/api/v1/invoices?direction=INBOUND") shouldContainExactlyInAnyOrder listOf("HK-11", "NY-2")
        numbers("/api/v1/invoices?q=nyomda") shouldContainExactlyInAnyOrder listOf("NY-2")
        numbers("/api/v1/invoices?unpaid=true&direction=OUTBOUND") shouldContainExactlyInAnyOrder listOf("E-4")
    }

    @Test
    fun `a bank row the owner links to a partner is listed under that partner`() {
        val partner =
            mockMvc
                .post("/api/v1/partners") {
                    idempotencyKey()
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"displayName":"Kávézó Bt","kind":"BUSINESS","country":"HU"}"""
                }.andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString
                .let { json.mapper.readTree(it)["id"].asString() }
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "oct.csv", "text/csv", STATEMENT.toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
        val row = jdbc.sql("select id from bank_transaction where description = 'To Kavezo'").query(UUID::class.java).single()

        mockMvc
            .patch("/api/v1/bank-transactions/$row") {
                ifMatch(mockMvc.bankTransactionETag(row))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"BUSINESS_EXPENSE","remember":false,"partnerId":"$partner"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.partnerLink.partnerId") { value(partner) }
                jsonPath("$.partnerLink.basis") { value("OWNER") }
            }

        val listed = read("/api/v1/bank-transactions?partnerId=$partner")["items"]
        (0 until listed.size()).map { listed[it]["id"].asString() } shouldBe listOf(row.toString())
    }

    @Test
    fun `an identifier that is not valid is named in words, and one another partner holds names that partner in quotes`() {
        mockMvc
            .post("/api/v1/partners") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"displayName":"Teszt Kft.","identifiers":[{"kind":"HU_TAX","value":"123"}]}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.detail") { value("123 is not a valid Hungarian tax number. Check the number and try again.") }
            }
        mockMvc
            .post("/api/v1/partners") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"displayName":"Teszt Kft.","identifiers":[{"kind":"HU_TAX","value":"99999999-2-42"}]}"""
            }.andExpect { status { isCreated() } }

        mockMvc
            .post("/api/v1/partners") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"displayName":"Másik Kft","identifiers":[{"kind":"HU_TAX","value":"99999999-2-42"}]}"""
            }.andExpect {
                status { isConflict() }
                jsonPath(
                    "$.detail",
                ) { value("The partner “Teszt Kft.” already has 99999999-2-42. Merge the two partners if they are the same.") }
            }
    }

    private fun numbers(url: String): List<String> {
        val items = read(url)["items"]
        return (0 until items.size()).map { items[it]["invoiceNumber"].asString() }
    }

    private companion object {
        val STATEMENT =
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            CARD_PAYMENT,Current,2026-10-05 11:00:00,2026-10-05 12:00:00,To Kavezo,-1500.00,0.00,HUF,COMPLETED,98500.00
            """.trimIndent()
        val nav = FakeNav()
        val taxpayers = FakeTaxpayers()
    }
}
