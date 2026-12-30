package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.platform.core.paging.CursorCodec
import hu.gergoimre.platform.core.paging.InvalidCursorException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PagesTest {
    private val oldKey = ByteArray(32) { 1 }
    private val newKey = ByteArray(32) { 2 }
    private val pages = Pages(CursorCodec(oldKey))
    private val filters = mapOf("status" to "OPEN", "from" to null)

    private fun firstPage(of: Pages = pages) = of.page(listOf(1, 2, 3), size = 2, filters) { mapOf("n" to "$it") }

    @Test
    fun `a page holds the asked number of rows and a cursor to the row after them`() {
        val page = firstPage()
        page.items shouldBe listOf(1, 2)
        pages.after(page.nextCursor, filters) shouldBe mapOf("n" to "2")
    }

    @Test
    fun `the last page has no cursor`() {
        pages.page(listOf(1, 2), size = 2, filters) { mapOf("n" to "$it") }.nextCursor.shouldBeNull()
    }

    @Test
    fun `no cursor starts at the first row`() {
        pages.after(null, filters).shouldBeNull()
    }

    @Test
    fun `a cursor sent with other filters is refused`() {
        val cursor = firstPage().nextCursor
        shouldThrow<InvalidCursorException> { pages.after(cursor, mapOf("status" to "ACKED", "from" to null)) }
        shouldThrow<InvalidCursorException> { pages.after(cursor, mapOf("status" to "OPEN", "from" to "2026-01-01")) }
    }

    @Test
    fun `an altered cursor is refused`() {
        val cursor = checkNotNull(firstPage().nextCursor)
        val altered = (if (cursor.first() == 'A') "B" else "A") + cursor.drop(1)
        shouldThrow<InvalidCursorException> { pages.after(altered, filters) }
        shouldThrow<InvalidCursorException> { pages.after("not-a-cursor", filters) }
    }

    @Test
    fun `after a key rotation a cursor signed with the previous key still reads, and one from an unknown key does not`() {
        val cursor = firstPage().nextCursor
        val rotated = Pages(CursorCodec(newKey, listOf(oldKey)))
        rotated.after(cursor, filters).shouldNotBeNull()
        val forgotten = Pages(CursorCodec(newKey))
        shouldThrow<InvalidCursorException> { forgotten.after(cursor, filters) }
    }

    @Test
    fun `a page size is kept between one and the maximum`() {
        pages.size(0) shouldBe 1
        pages.size(Pages.MAX_SIZE + 1) shouldBe Pages.MAX_SIZE
        pages.size(20) shouldBe 20
    }
}
