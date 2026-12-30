package hu.gergoimre.selfaccounting.app.settings

import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.concurrently
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.LocalDate

/** Saving the Settings page is a conditional write (D6, §4.4) on the one settings row. */
class SettingsETagIT : IntegrationTest() {
    @Autowired lateinit var managedFrom: ManagedFrom

    private fun put(
        body: String,
        etag: String?,
    ) = mockMvc.put("/api/v1/settings") {
        etag?.let { ifMatch(it) }
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    private fun stored() =
        jdbc
            .sql("select coalesce(owner_language, '-') || '/' || managed_from || '/' || version from settings")
            .query(String::class.java)
            .single()

    private fun version() = jdbc.sql("select version from settings").query(Int::class.java).single()

    @Test
    fun `a save with the current ETag is stored and answers the next version`() {
        val before = version()
        mockMvc.get("/api/v1/settings").andExpect {
            header { string("ETag", ETagSupport.toETag(before)) }
            jsonPath("$.version") { value(before) }
        }

        put("""{"language":"hu","managedFrom":"2026-10-01"}""", mockMvc.currentETag("/api/v1/settings")).andExpect {
            status { isOk() }
            header { string("ETag", ETagSupport.toETag(before + 1)) }
            jsonPath("$.version") { value(before + 1) }
            jsonPath("$.language") { value("hu") }
        }
        stored() shouldBe "hu/2026-10-01/${before + 1}"
    }

    @Test
    fun `a save based on an older version is refused and changes nothing`() {
        val etag = mockMvc.currentETag("/api/v1/settings")
        put("""{"language":"hu"}""", etag).andExpect { status { isOk() } }
        val before = stored()

        put("""{"language":"en","managedFrom":"2026-10-01"}""", etag).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }
        stored() shouldBe before
    }

    @Test
    fun `a save without If-Match is refused and changes nothing`() {
        val before = stored()

        put("""{"language":"hu","managedFrom":"2026-10-01"}""", null).andExpect {
            status { isEqualTo(428) }
            jsonPath("$.code") { value("web.etag.if_match_required") }
        }
        stored() shouldBe before
    }

    @Test
    fun `a save refused half way changes nothing, not even the language`() {
        val before = stored()

        put("""{"language":"hu","managedFrom":"2026-10-15"}""", mockMvc.currentETag("/api/v1/settings")).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.settings.managedFromNotMonthStart") }
        }
        stored() shouldBe before
    }

    @Test
    fun `of two saves based on the same version, one is stored and the other is refused`() {
        val before = version()
        val etag = mockMvc.currentETag("/api/v1/settings")
        val statuses =
            concurrently(
                { put("""{"language":"hu"}""", etag).andReturn().response },
                { put("""{"language":"en"}""", etag).andReturn().response },
            ).map { it.status }

        statuses shouldContainExactly listOf(200, 409)
        version() shouldBe before + 1
    }

    @Test
    fun `MANAGED_FROM applied at start-up changes the ETag, so a save based on the old one is refused`() {
        val etag = mockMvc.currentETag("/api/v1/settings")

        managedFrom.applyEnvironment(LocalDate.parse("2026-11-01"))

        mockMvc.currentETag("/api/v1/settings") shouldNotBe etag
        put("""{"language":"hu"}""", etag).andExpect { status { isConflict() } }
    }

    @Test
    fun `a missing settings row is version 0 and the write that creates it makes version 1`() {
        jdbc.sql("delete from settings").update()
        mockMvc.get("/api/v1/settings").andExpect { header { string("ETag", ETagSupport.toETag(0)) } }

        settings.setOwnerLanguage("hu")

        mockMvc.get("/api/v1/settings").andExpect { header { string("ETag", ETagSupport.toETag(1)) } }
    }

    @Test
    fun `a first save while the settings row is missing is based on version 0`() {
        jdbc.sql("delete from settings").update()

        put("""{"language":"hu"}""", ETagSupport.toETag(0)).andExpect {
            status { isOk() }
            header { string("ETag", ETagSupport.toETag(1)) }
        }
    }
}
