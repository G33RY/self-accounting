package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.LocalDate
import java.util.UUID

/**
 * The invoice list comes in pages (docs/spring-platform-adoption.md §4.5, D5): newest issue date
 * first, invoices on the same day by id, and drafts without an issue date at the end.
 */
class InvoiceListIT : IntegrationTest() {
    @Autowired lateinit var stored: Invoices

    private fun invoice(
        number: String,
        issued: String?,
        idSuffix: Int,
        status: InvoiceStatus = InvoiceStatus.NEEDS_REVIEW,
    ) {
        stored.insert(
            InvoiceId(UUID.fromString("0190a4b2-7c00-7000-8000-%012d".format(idSuffix))),
            InvoiceData(
                direction = InvoiceDirection.INBOUND,
                source = InvoiceSourceKind.MANUAL,
                invoiceNumber = number,
                issueDate = issued?.let(LocalDate::parse),
                verification = Verification.MANUAL,
            ),
            dedupeKey = null,
            status = status,
        )
    }

    /** Two invoices of the same day, two older ones and three undated drafts, inserted out of order. */
    @BeforeEach
    fun invoices() {
        invoice("E", null, 5)
        invoice("A", "2026-11-10", 1, InvoiceStatus.CONFIRMED)
        invoice("D", "2026-11-01", 4)
        invoice("G", null, 7)
        invoice("B", "2026-11-10", 2)
        invoice("F", null, 6, InvoiceStatus.CONFIRMED)
        invoice("C", "2026-11-05", 3)
    }

    private fun page(
        cursor: String?,
        vararg params: Pair<String, String>,
    ) = mockMvc.get("/api/v1/invoices") {
        param("size", "2")
        params.forEach { (name, value) -> param(name, value) }
        cursor?.let { param("cursor", it) }
    }

    /** Every page from the first, by invoice number, following nextCursor until it is null. */
    private fun allPages(vararg params: Pair<String, String>): List<List<String>> {
        val pages = mutableListOf<List<String>>()
        var cursor: String? = null
        do {
            val body =
                page(cursor, *params)
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response.contentAsString
                    .let(json.mapper::readTree)
            val items = body["items"]
            pages.add((0 until items.size()).map { items[it]["invoiceNumber"].asString() })
            cursor = body["nextCursor"].takeUnless { it.isNull }?.asString()
        } while (cursor != null && pages.size < MAX_PAGES)
        return pages
    }

    private fun firstCursor(): String =
        page(null)
            .andReturn()
            .response.contentAsString
            .let { json.mapper.readTree(it)["nextCursor"].asString() }

    @Test
    fun `pages of two cover every invoice once, newest first, and the page after the last dated one goes on with the undated drafts`() {
        allPages() shouldBe listOf(listOf("B", "A"), listOf("C", "D"), listOf("G", "F"), listOf("E"))
    }

    @Test
    fun `a filtered list pages through the matching invoices only`() {
        allPages("status" to "NEEDS_REVIEW") shouldBe listOf(listOf("B", "C"), listOf("D", "G"), listOf("E"))
    }

    @Test
    fun `a cursor sent with other filters is refused`() {
        page(firstCursor(), "status" to "CONFIRMED").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("paging.invalid_cursor") }
        }
    }

    @Test
    fun `an altered cursor is refused`() {
        val cursor = firstCursor()
        val middle = cursor.length / 2
        val altered = cursor.replaceRange(middle, middle + 1, if (cursor[middle] == 'A') "B" else "A")

        page(altered).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("paging.invalid_cursor") }
        }
    }

    private companion object {
        const val MAX_PAGES = 10
    }
}
