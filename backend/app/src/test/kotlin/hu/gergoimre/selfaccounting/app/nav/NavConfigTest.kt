package hu.gergoimre.selfaccounting.app.nav

import hu.gergoimre.selfaccounting.app.nav.internal.NavConfig
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.Clock

class NavConfigTest {
    private val credentials =
        AppProperties.Nav(
            baseUrl = "https://api-test.onlineszamla.nav.gov.hu/invoiceService/v3",
            login = "testlogin01",
            password = "test-password",
            signKey = "ab-cdef-0123456789abcdef0123TEST",
            exchangeKey = "0123456789ABCDEF",
            taxNumber = "12345676-1-42",
        )

    private fun connection(nav: AppProperties.Nav) = NavConfig().navConnection(AppProperties(nav = nav), Clock.systemUTC())

    private fun source(nav: AppProperties.Nav) = NavConfig().invoiceSource(connection(nav))

    @Test
    fun `without NAV credentials the NAV sync is off`() {
        source(AppProperties.Nav()).enabled shouldBe false
    }

    @Test
    fun `without NAV credentials no tax number is looked up at NAV`() {
        NavConfig().taxpayerRegister(connection(AppProperties.Nav())).enabled shouldBe false
    }

    @Test
    fun `NAV credentials turn the NAV taxpayer lookup on`() {
        val nav = credentials.copy(softwareId = "HU12345676-ABC0001", softwareDevTaxNumber = "12345676")
        NavConfig().taxpayerRegister(connection(nav)).enabled shouldBe true
    }

    @Test
    fun `NAV credentials without the software id stop the start-up instead of sending an unidentified software block`() {
        shouldThrow<IllegalStateException> { source(credentials) }.message shouldContain "NAV_SOFTWARE_ID"
    }

    @Test
    fun `NAV credentials with the software id turn the NAV sync on`() {
        source(credentials.copy(softwareId = "HU12345676-ABC0001", softwareDevTaxNumber = "12345676")).enabled shouldBe true
    }
}
