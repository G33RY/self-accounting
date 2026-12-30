package hu.gergoimre.selfaccounting.app.profile

import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

/** The ETag of the latest profile version, or null while there is none (the first save needs no `If-Match`). */
fun MockMvc.profileETag(): String? = get("/api/v1/profile").andReturn().response.getHeader("ETag")
