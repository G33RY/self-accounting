package hu.gergoimre.selfaccounting.app.filing.manual

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode

/** The yearly SZJA guide of a year the rule book does not have (it starts with 2026). */
class AnnualIncomeTaxGuideIT : IntegrationTest() {
    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json(start = "2025-06-01")
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun guide(language: String): JsonNode =
        json.mapper.readTree(
            mockMvc
                .get("/api/v1/filings/annual-income-tax/2025/guide") { header("Accept-Language", language) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    @Test
    fun `a business year without a rule book gets the blocking rules-missing issue instead of figures`() {
        val guide = guide("en")

        val issue = guide["issues"].single()
        issue["code"].asString() shouldBe "RULES_MISSING"
        issue["blocking"].asBoolean() shouldBe true
        issue["message"].asString() shouldBe "There is no rule book for 2025."
        // Without the year's rules there is no form code and no figure to type.
        guide["form"].isNull shouldBe true
        guide["sections"].size() shouldBe 0
        // What happens next, without opening the issue.
        guide["steps"].single()["message"].asString() shouldBe
            "The 2025 figures appear here once the app has the 2025 rule book; until then there is nothing to check."
    }

    @Test
    fun `the rules-missing issue and the next step are in Hungarian when asked`() {
        val guide = guide("hu")

        guide["issues"].single()["message"].asString() shouldBe "Nincs 2025. évi szabálykönyv."
        guide["steps"].single()["message"].asString() shouldBe
            "A 2025. évi számok itt jelennek meg, amint az alkalmazásba bekerül a 2025. évi szabálykönyv; addig nincs mit ellenőrizni."
    }
}
