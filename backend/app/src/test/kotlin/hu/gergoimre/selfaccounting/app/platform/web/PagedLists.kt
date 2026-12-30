package hu.gergoimre.selfaccounting.app.platform.web

import com.jayway.jsonpath.JsonPath
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get

/** Follows the paged list [url] from its first page to the one without `nextCursor`; the item ids of each page. */
fun MockMvc.pageIds(
    url: String,
    size: Int,
    params: Map<String, String> = emptyMap(),
): List<List<String>> {
    val pages = mutableListOf<List<String>>()
    var cursor: String? = null
    do {
        val body = page(url, params + listOfNotNull("size" to size.toString(), cursor?.let { "cursor" to it }))
        pages += JsonPath.read<List<String>>(body, "$.items[*].id")
        cursor = JsonPath.read<String?>(body, "$.nextCursor")
    } while (cursor != null)
    return pages
}

/** The `nextCursor` of the first page of [url] with [size] per page. */
fun MockMvc.firstCursor(
    url: String,
    size: Int,
    params: Map<String, String> = emptyMap(),
): String = JsonPath.read(page(url, params + ("size" to size.toString())), "$.nextCursor")

/** [cursor] with its first character changed, as a client tampering with it would send it. */
fun altered(cursor: String): String = (if (cursor.first() == 'A') "B" else "A") + cursor.drop(1)

/** Expects `400 paging.invalid_cursor`. */
fun ResultActionsDsl.andExpectInvalidCursor() =
    andExpect {
        status { isBadRequest() }
        jsonPath("$.code") { value("paging.invalid_cursor") }
    }

private fun MockMvc.page(
    url: String,
    params: Map<String, String>,
): String =
    get(url) { params.forEach { (name, value) -> param(name, value) } }
        .andExpect { status { isOk() } }
        .andReturn()
        .response
        .getContentAsString(Charsets.UTF_8)
