package hu.gergoimre.selfaccounting.app.golden

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.golden.Golden
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.DeserializationFeature
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

/**
 * Golden app results (docs/spring-platform-adoption.md §10 step 0 (b), (c), (d), (g) and the stored
 * JSON columns): a fixture half-year (June–December 2026, the test profile) of domestic and EUR
 * invoices, classified by the owner, paid through a bank import, with every filing, its hashes,
 * the ÁNYK XML and the filing guides captured. Raw files change only with the stored ids (step 4);
 * the canonical ones must not change at all.
 */
class AppGoldenIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var filings: FilingService

    /** Keys whose values embed database ids: invoice references in filing inputs and revenue items, a guide's XML url. */
    private val idKeys = setOf("reference", "transactionKey", "inputInvoiceIds", "documentKey", "subject", "url")

    private val reader by lazy { json.mapper.readerFor(Any::class.java).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS) }

    private fun parse(text: String?): Any? = text?.let { reader.readValue<Any>(it) }

    /** The rows of [sql] as column → value maps, jsonb parsed (decimals kept exactly). */
    private fun rows(sql: String): List<Map<String, Any?>> =
        jdbc
            .sql(sql)
            .query { rs, _ ->
                val meta = rs.metaData
                (1..meta.columnCount).associate { i ->
                    val value = rs.getObject(i)
                    meta.getColumnLabel(i) to
                        when (value) {
                            // jsonb arrives as the driver's PGobject (runtime-only dependency), whose toString is the JSON text.
                            null -> {
                                null
                            }

                            else -> {
                                if (value.javaClass.name == "org.postgresql.util.PGobject") {
                                    parse(value.toString())
                                } else {
                                    value.let { if (it is java.sql.Date) it.toLocalDate() else it }
                                }
                            }
                        }
                }
            }.list()

    private fun eurRates() {
        var day = LocalDate.parse("2026-05-25")
        while (day <= LocalDate.parse("2026-12-31")) {
            if (day.dayOfWeek != DayOfWeek.SATURDAY && day.dayOfWeek != DayOfWeek.SUNDAY) {
                val rate = BigDecimal("385.00") + BigDecimal(day.dayOfYear % 97).movePointLeft(2) * bd(7)
                jdbc
                    .sql(
                        "insert into fx_rate (id, currency, rate_date, rate, unit, source, fetched_at, created_at, updated_at) " +
                            "values (gen_random_uuid(), 'EUR', :d, :r, 1, 'MNB', :now, :now, :now)",
                    ).param("now", IntegrationTest.TODAY.toOffsetDateTime())
                    .param("d", day)
                    .param("r", rate)
                    .update()
            }
            day = day.plusDays(1)
        }
    }

    private fun idOf(number: String): UUID =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(UUID::class.java)
            .single()

    private fun classify(
        number: String,
        net: String,
        vat: String,
        rate: String?,
        treatment: String,
        billingKind: String? = null,
    ) {
        val gross = bd(net) + bd(vat)
        val billing = billingKind?.let { "\"billingKind\":\"$it\"," } ?: ""
        mockMvc
            .patch("/api/v1/invoices/${idOf(number)}") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/${idOf(number)}"))
                contentType = MediaType.APPLICATION_JSON
                content = """{$billing"lines":[{"vatRate":${rate ?: "null"},"netAmount":$net,"vatAmount":$vat,""" +
                    """"grossAmount":${gross.toPlainString()},"vatTreatment":"$treatment"}]}"""
            }.andExpect { status { isOk() } }
    }

    /** June–November: a domestic sale and purchase each month, an EUR sale to Germany and an EUR AI service from Ireland. */
    private fun books(): List<Triple<String, Long, Long>> {
        val sales = mutableListOf<Triple<String, Long, Long>>()
        for (m in 6..11) {
            val day = { d: Int -> "2026-%02d-%02d".format(m, d) }
            val saleNet = 140_000L + m * 37_500
            val saleVat = saleNet * 27 / 100
            invoices.importFromSource(TestInvoices.sale("E-$m", day(3), saleNet, saleVat), "test")
            classify("E-$m", "$saleNet", "$saleVat", "0.27", "DOMESTIC_SALE")
            sales += Triple(day(8), saleNet, saleVat)

            val buyNet = 6_543L + m * 101
            val buyVat = buyNet * 27 / 100
            invoices.importFromSource(TestInvoices.purchase("P-$m", day(10), buyNet, buyVat), "test")
            classify("P-$m", "$buyNet", "$buyVat", "0.27", "DOMESTIC_PURCHASE")

            val euNet = "%d.%02d".format(900 + m * 17, (m * 7) % 100)
            invoices.importFromSource(
                TestInvoices
                    .source(
                        direction = InvoiceDirection.OUTBOUND,
                        number = "EU-$m",
                        issue = day(6),
                        supplier = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                        customer = Triple("Example GmbH", null, "DE"),
                        customerStatus = CustomerVatStatus.OTHER,
                        amounts = TestInvoices.Amounts(bd(euNet), bd(0), rate = null, currency = "EUR"),
                    ).copy(customerEuVatNumber = "DE123456789"),
                "test",
            )
            classify("EU-$m", euNet, "0", null, "EU_B2B_SERVICE_SALE")

            val aiNet = "%d.%02d".format(20 + m, (m * 13) % 100)
            invoices.importFromSource(
                TestInvoices
                    .source(
                        direction = InvoiceDirection.INBOUND,
                        number = "AI-$m",
                        issue = day(14),
                        supplier = Triple("Example AI Ltd", null, "IE"),
                        customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                        customerStatus = CustomerVatStatus.DOMESTIC,
                        amounts = TestInvoices.Amounts(bd(aiNet), bd(0), rate = null, currency = "EUR"),
                    ).copy(supplierEuVatNumber = "IE1234567X"),
                "test",
            )
            // A one-off service from an EU supplier with no printed supply date: supplied on its issue day (Áfa tv. 55. § (1)).
            classify("AI-$m", aiNet, "0", null, "EU_SERVICE_PURCHASE", billingKind = "ONE_OFF")
        }
        return sales
    }

    /**
     * One Revolut export: every domestic sale paid in full 5 days after issue,
     * VAT paid for June–October (September short, October late).
     */
    private fun bankImport(sales: List<Triple<String, Long, Long>>) {
        val vat =
            filings
                .list(FilingKind.VAT_RETURN, includeSuperseded = false)
                .filter { it.periodStart.monthValue in 6..10 }
                .sortedBy { it.periodStart }

        data class Row(
            val date: String,
            val description: String,
            val amount: BigDecimal,
        )
        val rows =
            sales.map { (date, net, tax) -> Row(date, "Payment from ÜGYFÉL KFT", bd(net + tax).setScale(2)) } +
                vat.map { f ->
                    val due = f.deadline!!
                    val month = f.periodStart.monthValue
                    val amount = f.payableHuf!!.amount.let { if (month == 9) it - bd(1_000) else it }
                    Row(
                        (if (month == 10) due.plusDays(3) else due.minusDays(2)).toString(),
                        "To NAV 10032000-01076868 8123456789",
                        amount.negate().setScale(2),
                    )
                }
        var balance = bd("1000000.00")
        val csv =
            buildString {
                appendLine("Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance")
                rows.sortedBy { it.date }.forEach { r ->
                    balance += r.amount
                    appendLine(
                        "TRANSFER,Current,${r.date} 09:00:00,${r.date} 09:00:05,${r.description}," +
                            "${r.amount.toPlainString()},0.00,HUF,COMPLETED,${balance.toPlainString()}",
                    )
                }
            }
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()

                file(MockMultipartFile("file", "2026.csv", "text/csv", csv.toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        awaitRun(mockMvc.post("/api/v1/filings/match-payments") { idempotencyKey() }.andExpect { status { isAccepted() } }) shouldBe
            RunOutcome.SUCCEEDED
    }

    private fun body(url: String): Pair<Int, Any?> =
        mockMvc
            .get(url)
            .andReturn()
            .response
            .let { it.status to parse(it.contentAsString.ifEmpty { null }) }

    /** API JSON without row timestamps: the golden files pin results, not when rows were written. */
    private fun stable(value: Any?): Any? =
        when (value) {
            is Map<*, *> -> value.filterKeys { it !in VOLATILE }.mapValues { stable(it.value) }
            is List<*> -> value.map(::stable)
            is Pair<*, *> -> stable(value.first) to stable(value.second)
            else -> value
        }

    @Test
    fun `the fixture half-year gives the same filings, hashes, ÁNYK XML, guides and stored values`() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
        eurRates()
        val sales = books()
        filings.refreshAll()
        // June–October and Q2–Q3 are approved, so the bank's tax debits are matched to them.
        filings
            .list(null, includeSuperseded = false)
            .filter { it.state == FilingState.AWAITING_APPROVAL && it.periodEnd < LocalDate.parse("2026-11-01") }
            .forEach {
                mockMvc
                    .post("/api/v1/filings/${it.id}/approve") {
                        idempotencyKey()
                        ifMatch(mockMvc.currentETag("/api/v1/filings/${it.id}"))
                    }.andExpect { status { isOk() } }
            }
        bankImport(sales)

        verifyFilings()
        verifyAnykAndGuides()
        verifyStoredRows()
    }

    /** (b) Every filing version: state, result, hashes, payments. */
    private fun verifyFilings() {
        Golden.verifyCanonical(
            "app/filings",
            rows(
                """
                select kind, period_start, period_end, version, state, required, deadline, payable_huf, inputs_hash, result_hash,
                       result, issues, provisional_inputs, payments, input_invoice_ids, paid_amount, revises_filing_id
                from filing order by kind, period_start, version
                """,
            ),
            idKeys,
        )
        Golden.verifyCanonical(
            "app/filing-payment-matches",
            rows("select * from filing_payment_match order by id").map { it - "matched_at" - "created_at" - "updated_at" },
            idKeys,
        )
    }

    /** (c) ÁNYK XML of the November return once approved, and the guide of every current filing. */
    private fun verifyAnykAndGuides() {
        val november =
            filings
                .list(FilingKind.VAT_RETURN, includeSuperseded = false)
                .single { it.periodStart == LocalDate.parse("2026-11-01") }
        mockMvc
            .post("/api/v1/filings/${november.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${november.id}"))
            }.andExpect { status { isOk() } }
        Golden.verifyText(
            "app/anyk-2026-11",
            "xml",
            mockMvc
                .get("/api/v1/filings/${november.id}/anyk-xml")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .contentAsString,
        )
        val guides =
            filings
                .list(null, includeSuperseded = false)
                .filter { it.state != FilingState.EXTERNAL }
                .sortedWith(compareBy({ it.kind }, { it.periodStart }))
                .associate { "${it.kind}/${it.periodStart}" to stable(body("/api/v1/filings/${it.id}/guide")) }
        Golden.verifyCanonical(
            "app/guides",
            guides + ("ANNUAL_INCOME_TAX/2026" to stable(body("/api/v1/filings/annual-income-tax/2026/guide"))),
            idKeys,
        )
    }

    /** (d) Stored bank rows and fingerprints; (g) every invoice and line as stored and as the API shows them; audit details. */
    private fun verifyStoredRows() {
        // booked_at is a zone-less bank wall time; converting it with `at time zone` made the text depend on the session zone.
        Golden.verifyCanonical(
            "app/bank-transactions",
            rows(
                """
                select dedupe_key, amount, fee, currency, balance,
                       to_char(booked_at, 'YYYY-MM-DD HH24:MI:SS') as booked_at,
                       category, tax_type, invoice_id, classification_status, classification_reasons, explained_net_huf
                from bank_transaction order by id
                """,
            ),
            idKeys,
        )
        Golden.verifyCanonical(
            "app/invoices",
            // Keyed by number: an id is random and would make the file differ on every run.
            rows("select id, invoice_number from invoice order by id").associate { row ->
                row["invoice_number"].toString() to stable(body("/api/v1/invoices/${row["id"]}"))
            },
            idKeys,
        )
        Golden.verifyCanonical(
            "app/invoice-stored-json",
            rows(
                """
                select invoice_number, nav_values, claude_values, extraction, extraction_meta, field_sources, source_issues,
                       classification_reasons
                from invoice order by id
                """,
            ),
            idKeys,
        )
        Golden.verifyCanonical("app/invoice-lines", rows("select * from invoice_vat_line order by id").map { stable(it) }, idKeys)
        Golden.verifyCanonical("app/audit-details", rows("select actor, action, subject_type, details from audit_log order by id"), idKeys)
    }

    companion object {
        private val VOLATILE = setOf("createdAt", "updatedAt", "created_at", "updated_at", "receivedAt", "importedAt", "matchedAt")
    }
}
