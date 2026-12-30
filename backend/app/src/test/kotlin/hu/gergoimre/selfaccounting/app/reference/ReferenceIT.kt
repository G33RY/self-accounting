package hu.gergoimre.selfaccounting.app.reference

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.util.Locale

/**
 * The fixed lists the forms choose from come from the server, which owns the rules behind them
 * (design "choice lists" §2.1, §7.4): the frontend only puts names on the codes.
 */
class ReferenceIT : IntegrationTest() {
    private fun reference() = mockMvc.get("/api/v1/reference")

    private fun strings(
        url: String,
        path: String,
    ): List<String> =
        JsonPath.read(
            mockMvc
                .get(url)
                .andReturn()
                .response.contentAsString,
            path,
        )

    private fun bools(path: String): List<Boolean> = JsonPath.read(reference().andReturn().response.contentAsString, path)

    private fun ints(path: String): List<Int> = JsonPath.read(reference().andReturn().response.contentAsString, path)

    @Test
    fun `currencies are every ISO 4217 code the currency check accepts, HUF EUR USD first, then the MNB-quoted ones`() {
        val codes = strings("/api/v1/reference", "$.currencies[*].code")
        val groups = strings("/api/v1/reference", "$.currencies[*].group")

        codes.take(3) shouldContainExactly listOf("HUF", "EUR", "USD")
        // app.mnb.currencies, in its order, without the ones already listed.
        codes.subList(3, 14) shouldContainExactly listOf("GBP", "CHF", "CZK", "PLN", "SEK", "DKK", "NOK", "RON", "JPY", "CAD", "AUD")
        val rest = codes.drop(14)
        rest shouldBe rest.sorted()
        codes.toSet() shouldBe
            java.util.Currency
                .getAvailableCurrencies()
                .map { it.currencyCode }
                .toSet()
        codes shouldHaveSize codes.toSet().size
        groups.take(3).toSet() shouldBe setOf("COMMON")
        groups.subList(3, 14).toSet() shouldBe setOf("MNB")
        groups.drop(14).toSet() shouldBe setOf("OTHER")

        reference().andExpect {
            status { isOk() }
            // ISO 4217 gives the forint two minor-unit digits, and so does the currency check.
            jsonPath("$.currencies[0].decimals") { value(2) }
            jsonPath("$.currencies[1].decimals") { value(2) }
            jsonPath("$.currencies[?(@.code == 'JPY')].decimals") { value(0) }
            jsonPath("$.currencies[?(@.code == 'BRL')].mnbQuoted") { value(false) }
        }
        bools("$.currencies[0:14].mnbQuoted").toSet() shouldBe setOf(true)
    }

    @Test
    fun `countries are Hungary, then the EU member states, then every other ISO 3166 country, Greece as GR`() {
        val codes = strings("/api/v1/reference", "$.countries[*].code")
        val groups = strings("/api/v1/reference", "$.countries[*].group")

        codes.first() shouldBe "HU"
        groups.first() shouldBe "HOME"
        val eu = codes.filterIndexed { i, _ -> groups[i] == "EU" }
        eu shouldHaveSize 26
        eu.contains("GR") shouldBe true
        codes shouldNotContain "EL"
        codes.toSet() shouldBe Locale.getISOCountries().toSet()
        groups shouldBe groups.sortedBy { listOf("HOME", "EU", "OTHER").indexOf(it) }
        bools("$.countries[?(@.group != 'OTHER')].eu").toSet() shouldBe setOf(true)
        bools("$.countries[?(@.group == 'OTHER')].eu").toSet() shouldBe setOf(false)
    }

    @Test
    fun `VAT rates are the Hungarian ones, no rate, and another rate for a foreign invoice, with their legal source`() {
        strings("/api/v1/reference", "$.vatRates.options[*].kind") shouldContainExactly listOf("RATE", "RATE", "RATE", "NO_RATE", "OTHER")
        reference().andExpect {
            jsonPath("$.vatRates.options[0].value") { value("0.27") }
            jsonPath("$.vatRates.options[1].value") { value("0.18") }
            jsonPath("$.vatRates.options[2].value") { value("0.05") }
            jsonPath("$.vatRates.source") { value(containsString("Áfa tv. 82. §")) }
            jsonPath("$.vatRates.certainty") { value("CONFIRMED") }
        }
    }

    @Test
    fun `cost ratios are listed for every year of the rule book, the general one first`() {
        ints("$.costRatios[*].year") shouldContainExactly listOf(2026, 2027)
        strings("/api/v1/reference", "$.costRatios[0].values") shouldContainExactly listOf("0.45", "0.80", "0.90")
        reference().andExpect {
            jsonPath("$.costRatios[0].source") { value(containsString("Szja tv. 53. §")) }
        }
    }

    @Test
    fun `VAT treatments are offered by direction, undecided last, and the exchange-rate sources are MNB and the invoice`() {
        strings("/api/v1/reference", "$.vatTreatments.INBOUND") shouldContainExactly
            listOf(
                "DOMESTIC_PURCHASE",
                "EU_SERVICE_PURCHASE",
                "NON_EU_SERVICE_PURCHASE",
                "NO_VAT_PURCHASE",
                "EU_GOODS_PURCHASE",
                "IMPORT_VAT",
                "UNSUPPORTED",
            )
        strings("/api/v1/reference", "$.vatTreatments.OUTBOUND") shouldContainExactly
            listOf("DOMESTIC_SALE", "EU_B2B_SERVICE_SALE", "NON_EU_SERVICE_SALE", "UNSUPPORTED")
        strings("/api/v1/reference", "$.fxRateSources") shouldContainExactly listOf("MNB", "INVOICE")
        reference().andExpect {
            jsonPath("$.activityCodes.url") { value("/api/v1/reference/activity-codes") }
            jsonPath("$.settlements.url") { value("/api/v1/reference/settlements") }
            jsonPath("$.settlements.asOf") { value("2026-01-01") }
        }
    }

    @Test
    fun `the activity codes are the TEÁOR'25 classes with their Hungarian and English names`() {
        mockMvc.get("/api/v1/reference/activity-codes").andExpect {
            status { isOk() }
            jsonPath("$.edition") { value("TEÁOR'25") }
            jsonPath("$.source") { value(containsString("ksh.hu")) }
            jsonPath("$.items.length()") { value(651) }
            jsonPath("$.items[?(@.code == '6210')].nameHu") { value("Számítógépes programozás") }
            jsonPath("$.items[?(@.code == '6210')].nameEn") { value("Computer programming activities") }
        }
        val codes = strings("/api/v1/reference/activity-codes", "$.items[*].code")
        codes shouldBe codes.sorted()
        codes.all { it.matches(Regex("\\d{4}")) } shouldBe true
    }

    @Test
    fun `the settlements are the KSH gazetteer's, with Budapest as one municipality and no districts`() {
        mockMvc.get("/api/v1/reference/settlements").andExpect {
            status { isOk() }
            jsonPath("$.asOf") { value("2026-01-01") }
            jsonPath("$.items.length()") { value(3155) }
            jsonPath("$.items[?(@.kshCode == '13578')].name") { value("Budapest") }
            jsonPath("$.items[?(@.name == 'Szentendre')].county") { value("Pest") }
        }
        val names = strings("/api/v1/reference/settlements", "$.items[*].name")
        names.none { it.startsWith("Budapest ") } shouldBe true
        strings("/api/v1/reference/settlements", "$.items[*].kshCode").all { it.matches(Regex("\\d{5}")) } shouldBe true
    }

    @Test
    fun `the lists carry an ETag, and a client holding the same lists gets 304 without a body`() {
        for (url in listOf("/api/v1/reference", "/api/v1/reference/activity-codes", "/api/v1/reference/settlements")) {
            val first = mockMvc.get(url).andReturn().response
            val etag = checkNotNull(first.getHeader("ETag")) { "$url sent no ETag" }
            first.getHeader("Cache-Control")!! shouldContain "no-cache"

            mockMvc
                .get(url) { header("If-None-Match", etag) }
                .andExpect {
                    status { isNotModified() }
                    content { string("") }
                }
        }
    }

    @Test
    fun `the lists need the reference permission`() {
        anonymous.get("/api/v1/reference").andExpect { status { isUnauthorized() } }
    }
}
