package hu.gergoimre.selfaccounting.nav.common

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test

class NavSoftwareTest {
    @Test
    fun `a configured prefix starts every requestId, which stays 30 characters NAV accepts`() {
        val id = NavRequestAuth.randomRequestId("ABC")

        id shouldStartWith "ABC"
        id.length shouldBe 30
        id shouldMatch "[+a-zA-Z0-9_]{30}"
    }

    @Test
    fun `without a prefix the requestId is 30 random characters`() {
        val ids = (1..20).map { NavRequestAuth.randomRequestId() }

        ids.all { it.length == 30 && it.matches(Regex("[a-zA-Z0-9]{30}")) } shouldBe true
        ids.toSet().size shouldBe 20
    }

    @Test
    fun `the software id must be 18 characters of digits, capitals and dashes`() {
        NavSoftware(softwareId = "HU12345676-ABC0001", softwareDevTaxNumber = "12345676").softwareId shouldBe "HU12345676-ABC0001"

        shouldThrow<IllegalArgumentException> { NavSoftware(softwareId = "HU12345676-abc0001", softwareDevTaxNumber = "12345676") }
            .message shouldContain "18 characters"
        shouldThrow<IllegalArgumentException> { NavSoftware(softwareId = "HU12345676", softwareDevTaxNumber = "12345676") }
            .message shouldContain "18 characters"
    }

    @Test
    fun `a request id prefix longer than 10 characters is refused, so the random part keeps ids unique`() {
        shouldThrow<IllegalArgumentException> {
            NavSoftware(softwareId = "HU12345676-ABC0001", softwareDevTaxNumber = "12345676", requestIdPrefix = "ABCDEFGHIJK")
        }.message shouldContain "at most 10"
        shouldThrow<IllegalArgumentException> {
            NavSoftware(softwareId = "HU12345676-ABC0001", softwareDevTaxNumber = "12345676", requestIdPrefix = "A-B")
        }.message shouldContain "at most 10"
    }
}
