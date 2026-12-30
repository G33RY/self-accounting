package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.util.UUID

class BankImportIT : IntegrationTest() {
    private val header = "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance"
    private val november =
        """
        $header
        TOPUP,Current,2026-11-02 10:00:00,2026-11-02 10:00:05,Payment from Ugyfel Kft,127000.00,0.00,HUF,COMPLETED,127000.00
        CARD_PAYMENT,Current,2026-11-03 09:00:00,2026-11-04 09:00:00,To Example Software,-9000.00,0.00,HUF,COMPLETED,118000.00
        """.trimIndent()

    private fun upload(
        csv: String,
        name: String = "nov.csv",
    ) = mockMvc.multipart("/api/v1/bank-imports") {
        idempotencyKey()

        file(MockMultipartFile("file", name, "text/csv", csv.toByteArray()))
        param("accountId", firstBankAccount())
    }

    @Test
    fun `the configured Revolut account is available after start`() {
        mockMvc.get("/api/v1/bank-accounts").andExpect {
            jsonPath("$[0].code") { value("revolut-pro-huf") }
            jsonPath("$[0].bank") { value("Revolut") }
        }
    }

    @Test
    fun `without BANK_ACCOUNTS_FILE the app has the built-in Revolut account, with monthly statements`() {
        mockMvc.get("/api/v1/bank-accounts").andExpect {
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].code") { value("revolut-pro-huf") }
            jsonPath("$[0].statements") { value("MONTHLY") }
        }
    }

    @Test
    fun `importing an overlapping export twice books each transaction once`() {
        upload(november).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("IMPORTED") }
            jsonPath("$.rowsNew") { value(2) }
        }
        upload(november, "again.csv").andExpect {
            jsonPath("$.rowsNew") { value(0) }
            jsonPath("$.rowsDuplicate") { value(2) }
        }

        count("bank_transaction") shouldBe 2
        count("bank_transaction", "classification_status = 'NEEDS_REVIEW'") shouldBe 2
    }

    @Test
    fun `a statement that adds transactions starts tax payment matching, and one that adds none does not`() {
        upload(november)
        awaitListeners()
        jdbc
            .sql("select request_causes ->> 0 from scheduled_job where name = 'tax-payment-matching'")
            .query(String::class.java)
            .single()
            .let { cause ->
                cause shouldContain "filing.cause.bankImport"
                cause shouldContain "2"
            }
        settle()["tax-payment-matching"] shouldBe RunOutcome.SUCCEEDED

        upload(november, "again.csv")
        settle()["tax-payment-matching"] shouldBe null
    }

    @Test
    fun `a statement with a balance gap is recorded as blocked, books nothing and alerts the owner`() {
        val gap =
            """
            $header
            TOPUP,Current,2026-11-02 10:00:00,2026-11-02 10:00:05,Payment from Ugyfel Kft,127000.00,0.00,HUF,COMPLETED,127000.00
            CARD_PAYMENT,Current,2026-11-03 09:00:00,2026-11-04 09:00:00,To Example Software,-9000.00,0.00,HUF,COMPLETED,100000.00
            """.trimIndent()

        upload(gap).andExpect {
            jsonPath("$.status") { value("BLOCKED") }
            jsonPath("$.issues[0].code") { value("BALANCE_GAP") }
        }

        count("bank_transaction") shouldBe 0
        count("alert", "code = 'BANK_IMPORT_BLOCKED' and severity = 'CRITICAL'") shouldBe 1
    }

    @Test
    fun `a categorised counterparty is remembered and the next transfer from it is classified`() {
        upload(november)
        val software = jdbc.sql("select id from bank_transaction where counterparty = 'Example Software'").query(UUID::class.java).single()

        mockMvc
            .patch("/api/v1/bank-transactions/$software") {
                ifMatch(mockMvc.bankTransactionETag(software))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"BUSINESS_EXPENSE","note":"IDE licenc"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.classificationStatus") { value("CONFIRMED") }
            }
        upload(
            """
            $header
            CARD_PAYMENT,Current,2026-12-03 09:00:00,2026-12-04 09:00:00,To Example Software,-9000.00,0.00,HUF,COMPLETED,109000.00
            """.trimIndent(),
            "dec.csv",
        )

        jdbc
            .sql(
                "select category || '/' || classification_status from bank_transaction where booked_at > '2026-12-01'",
            ).query(String::class.java)
            .single() shouldBe
            "BUSINESS_EXPENSE/CLASSIFIED"
    }

    @Test
    fun `unknown incoming money is asked about once per payer, and the answer classifies the payer's later transfers`() {
        upload(november)

        val question = jdbc.sql("select id from question where kind = 'BANK_CATEGORY' and status = 'OPEN'").query(UUID::class.java).single()
        mockMvc.get("/api/v1/questions").andExpect { jsonPath("$[?(@.id == '$question')].options[0].value") { value("REVENUE") } }
        upload(
            """
            $header
            TOPUP,Current,2026-12-02 10:00:00,2026-12-02 10:00:05,Payment from Ugyfel Kft,5000.00,0.00,HUF,COMPLETED,123000.00
            """.trimIndent(),
            "dec.csv",
        )
        count("question", "kind = 'BANK_CATEGORY'") shouldBe 1

        mockMvc
            .post("/api/v1/questions/$question/answer") {
                idempotencyKey()

                contentType = MediaType.APPLICATION_JSON
                content = """{"answer":"PRIVATE"}"""
            }.andExpect { status { isOk() } }
        settle()

        count("partner_decision", "field = 'BANK_CATEGORY' and value = 'PRIVATE'") shouldBe 1
        jdbc
            .sql(
                "select category || '/' || classification_status from bank_transaction where amount > 0 order by booked_at",
            ).query(String::class.java)
            .list() shouldBe
            listOf("PRIVATE/CLASSIFIED", "PRIVATE/CLASSIFIED")
    }

    @Test
    fun `a debit cannot be marked as revenue`() {
        upload(november)
        val software = jdbc.sql("select id from bank_transaction where counterparty = 'Example Software'").query(UUID::class.java).single()

        mockMvc
            .patch("/api/v1/bank-transactions/$software") {
                ifMatch(mockMvc.bankTransactionETag(software))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"REVENUE"}"""
            }.andExpect { status { isBadRequest() } }
    }
}
