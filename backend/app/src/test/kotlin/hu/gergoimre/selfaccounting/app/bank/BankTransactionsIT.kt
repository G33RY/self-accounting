package hu.gergoimre.selfaccounting.app.bank

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.concurrently
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import java.util.UUID

/**
 * The bank transaction list in pages (D5, §4.5: newest booking first, ties by id) and the owner's
 * decision on one row as a conditional write (D6, §4.4).
 */
class BankTransactionsIT : IntegrationTest() {
    @Autowired lateinit var transactions: BankTransactionService

    // Three card payments booked at the same second: the id breaks the tie.
    private val statement =
        """
        Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
        TOPUP,Current,2026-11-02 10:00:00,2026-11-02 10:00:05,Payment from Ugyfel Kft,100000.00,0.00,HUF,COMPLETED,100000.00
        CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,To Shop A,-1000.00,0.00,HUF,COMPLETED,99000.00
        CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,To Shop B,-2000.00,0.00,HUF,COMPLETED,97000.00
        CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,To Shop C,-3000.00,0.00,HUF,COMPLETED,94000.00
        CARD_PAYMENT,Current,2026-11-07 08:00:00,2026-11-07 09:00:00,To Shop D,-4000.00,0.00,HUF,COMPLETED,90000.00
        CARD_PAYMENT,Current,2026-11-08 08:00:00,2026-11-08 09:00:00,To Shop E,-5000.00,0.00,HUF,COMPLETED,85000.00
        """.trimIndent()

    private lateinit var shopA: UUID

    @BeforeEach
    fun importStatement() {
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "nov.csv", "text/csv", statement.toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { jsonPath("$.rowsNew") { value(6) } }
        shopA = idOf("To Shop A")
    }

    private fun idOf(description: String) =
        jdbc
            .sql("select id from bank_transaction where description = :d")
            .param("d", description)
            .query(UUID::class.java)
            .single()

    private fun stored(id: UUID) =
        jdbc
            .sql("select classification_status || '/' || version from bank_transaction where id = :id")
            .param("id", id)
            .query(String::class.java)
            .single()

    private fun version(id: UUID) =
        jdbc
            .sql("select version from bank_transaction where id = :id")
            .param("id", id)
            .query(Int::class.java)
            .single()

    private fun page(vararg params: Pair<String, String>): String =
        mockMvc
            .get("/api/v1/bank-transactions") { params.forEach { (name, value) -> param(name, value) } }
            .andExpect { status { isOk() } }
            .andReturn()
            .response
            .getContentAsString(Charsets.UTF_8)

    private fun confirm(
        id: UUID,
        etag: String?,
    ) = mockMvc.patch("/api/v1/bank-transactions/$id") {
        etag?.let { ifMatch(it) }
        contentType = MediaType.APPLICATION_JSON
        content = """{"category":"BUSINESS_EXPENSE","remember":false}"""
    }

    @Test
    fun `pages of two cover every transaction once, newest booking first with ties by id, and the last has no next cursor`() {
        val expected =
            jdbc
                .sql("select id from bank_transaction order by booked_at desc, id desc")
                .query(UUID::class.java)
                .list()
                .map { it.toString() }
        val pages = mutableListOf<List<String>>()
        var cursor: String? = null
        do {
            val body = page(*listOfNotNull("size" to "2", cursor?.let { "cursor" to it }).toTypedArray())
            pages += JsonPath.read<List<String>>(body, "$.items[*].id")
            cursor = JsonPath.read<String?>(body, "$.nextCursor")
        } while (cursor != null)

        pages.map { it.size } shouldBe listOf(2, 2, 2)
        pages.flatten() shouldContainExactly expected
    }

    @Test
    fun `filters still apply to the pages`() {
        val body = page("size" to "2", "from" to "2026-11-05", "to" to "2026-11-05")
        val next = JsonPath.read<String>(body, "$.nextCursor")
        val rest = page("size" to "2", "from" to "2026-11-05", "to" to "2026-11-05", "cursor" to next)

        (JsonPath.read<List<String>>(body, "$.items[*].description") + JsonPath.read<List<String>>(rest, "$.items[*].description"))
            .shouldContainExactlyInAnyOrder("To Shop A", "To Shop B", "To Shop C")
        JsonPath.read<String?>(rest, "$.nextCursor") shouldBe null
    }

    @Test
    fun `a cursor sent with other filters is refused`() {
        val next = JsonPath.read<String>(page("size" to "2"), "$.nextCursor")

        mockMvc
            .get("/api/v1/bank-transactions") {
                param("size", "2")
                param("status", "NEEDS_REVIEW")
                param("cursor", next)
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("paging.invalid_cursor") }
            }
    }

    @Test
    fun `an altered cursor is refused`() {
        val next = JsonPath.read<String>(page("size" to "2"), "$.nextCursor")
        val altered = (if (next.first() == 'A') "B" else "A") + next.drop(1)

        mockMvc
            .get("/api/v1/bank-transactions") {
                param("size", "2")
                param("cursor", altered)
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("paging.invalid_cursor") }
            }
    }

    @Test
    fun `a decision with the current ETag is stored and answers the next version`() {
        val before = version(shopA)

        confirm(shopA, mockMvc.bankTransactionETag(shopA)).andExpect {
            status { isOk() }
            header { string("ETag", ETagSupport.toETag(before + 1)) }
            jsonPath("$.version") { value(before + 1) }
            jsonPath("$.classificationStatus") { value("CONFIRMED") }
        }
        stored(shopA) shouldBe "CONFIRMED/${before + 1}"
    }

    @Test
    fun `a decision based on an older version is refused and changes nothing`() {
        val before = stored(shopA)

        confirm(shopA, ETagSupport.toETag(version(shopA) - 1)).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }
        stored(shopA) shouldBe before
    }

    @Test
    fun `a decision without If-Match is refused and changes nothing`() {
        val before = stored(shopA)

        confirm(shopA, null).andExpect {
            status { isEqualTo(428) }
            jsonPath("$.code") { value("web.etag.if_match_required") }
        }
        stored(shopA) shouldBe before
    }

    @Test
    fun `of two decisions based on the same version, one is stored and the other is refused`() {
        val before = version(shopA)
        val etag = mockMvc.bankTransactionETag(shopA)
        val decide = { confirm(shopA, etag).andReturn().response }
        val statuses = concurrently(decide, decide).map { it.status }

        statuses shouldContainExactly listOf(200, 409)
        version(shopA) shouldBe before + 1
    }

    @Test
    fun `a reclassification in the background that changes the row changes the ETag, so a decision based on the old one is refused`() {
        val credit = idOf("Payment from Ugyfel Kft")
        val etag = mockMvc.bankTransactionETag(credit)
        // The row as an older classifier left it: the next run decides it differently.
        jdbc.sql("update bank_transaction set classification_reasons = '[]' where id = :id").param("id", credit).update()

        transactions.reclassifyOpen()

        mockMvc.bankTransactionETag(credit) shouldNotBe etag
        confirm(credit, etag).andExpect { status { isConflict() } }
    }

    @Test
    fun `a reclassification in the background that decides the same keeps the ETag, so the owner's decision is stored`() {
        val credit = idOf("Payment from Ugyfel Kft")
        val etag = mockMvc.bankTransactionETag(credit)

        transactions.reclassifyOpen()

        mockMvc.bankTransactionETag(credit) shouldBe etag
        confirm(credit, etag).andExpect { status { isOk() } }
    }

    @Test
    fun `after the owner decides one row and it is remembered, the next row opened from the same list is stored too`() {
        val shopB = idOf("To Shop B")
        val listEtagOfShopB = mockMvc.bankTransactionETag(shopB)

        mockMvc
            .patch("/api/v1/bank-transactions/$shopA") {
                ifMatch(mockMvc.bankTransactionETag(shopA))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"BUSINESS_EXPENSE","remember":true}"""
            }.andExpect { status { isOk() } }
        settle()

        confirm(shopB, listEtagOfShopB).andExpect { status { isOk() } }
    }
}
