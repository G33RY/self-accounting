package hu.gergoimre.selfaccounting.app.bank

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.platform.web.etag.ETagSupport
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.util.UUID

/**
 * The ETag of bank transaction [id] as the frontend knows it: there is no single-row GET, so it is
 * the `version` of the row in the list.
 */
fun MockMvc.bankTransactionETag(id: UUID): String {
    val body =
        get("/api/v1/bank-transactions") { param("size", "200") }
            .andReturn()
            .response
            .getContentAsString(Charsets.UTF_8)
    val version = JsonPath.read<List<Int>>(body, "$.items[?(@.id == '$id')].version").single()
    return ETagSupport.toETag(version)
}
