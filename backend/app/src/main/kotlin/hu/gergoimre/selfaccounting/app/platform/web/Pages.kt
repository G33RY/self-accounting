package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.platform.core.paging.Cursor
import hu.gergoimre.platform.core.paging.CursorCodec
import hu.gergoimre.platform.core.paging.InvalidCursorException
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Component

/** One page of a list (D5); the next page is asked for with [nextCursor], which is null on the last page. */
data class PageResponse<T>(
    val items: List<T>,
    @field:Schema(description = "Opaque; pass as `cursor` with the same filters for the next page. Null on the last page.")
    val nextCursor: String?,
)

/**
 * Keyset paging over signed cursors (D5). A cursor holds the last row's sort key and the list's
 * filters, so a cursor sent with other filters, or altered, is 400 `paging.invalid_cursor`.
 *
 * A repository asks [after] for where the page starts, fetches [fetchSize] rows from there in the
 * list's order, and gives them to [page].
 */
@Component
class Pages(
    private val codec: CursorCodec,
) {
    /** The requested page size, within 1..[MAX_SIZE]. */
    fun size(requested: Int): Int = requested.coerceIn(1, MAX_SIZE)

    /** One row more than a page, to tell whether another page follows. */
    fun fetchSize(size: Int): Int = size + 1

    /** The sort key of the row the page starts after, or null for the first page. */
    fun after(
        cursor: String?,
        filters: Map<String, Any?>,
    ): Map<String, String>? {
        if (cursor == null) return null
        val values = codec.decode(Cursor(cursor))
        val (filterPart, position) = values.entries.partition { it.key.startsWith(FILTER) }
        if (filterPart.associate { it.key to it.value } !=
            encode(filters)
        ) {
            throw InvalidCursorException("The cursor belongs to other filters")
        }
        return position.associate { it.key to it.value }
    }

    /** The first [size] of [rows], with a cursor holding the last one's [position] when more follow. */
    fun <T> page(
        rows: List<T>,
        size: Int,
        filters: Map<String, Any?>,
        position: (T) -> Map<String, String>,
    ): PageResponse<T> {
        val items = rows.take(size)
        if (rows.size <= size) return PageResponse(items, null)
        return PageResponse(items, codec.encode(position(items.last()) + encode(filters)).token)
    }

    private fun encode(filters: Map<String, Any?>): Map<String, String> =
        filters.mapNotNull { (name, value) -> value?.let { "$FILTER$name" to it.toString() } }.toMap()

    companion object {
        const val DEFAULT_SIZE = 50
        const val MAX_SIZE = 200
        private const val FILTER = "f."
    }
}
