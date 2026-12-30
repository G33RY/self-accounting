package hu.gergoimre.selfaccounting.app.settings

import hu.gergoimre.selfaccounting.app.ModuleTest
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChange
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChanged
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.modulith.test.ApplicationModuleTest
import org.springframework.modulith.test.Scenario
import java.math.BigDecimal
import java.time.LocalDate

@ApplicationModuleTest(ApplicationModuleTest.BootstrapMode.ALL_DEPENDENCIES)
class SettingsModuleTest : ModuleTest() {
    @Autowired
    lateinit var managedFrom: ManagedFrom

    @Test
    fun `moving the switchover date is announced with the new date`(scenario: Scenario) {
        val november = LocalDate.parse("2026-11-01")

        scenario
            .stimulate(Runnable { managedFrom.set(november, "owner") })
            .andWaitForEventOfType(SettingsChanged::class.java)
            .toArriveAndVerify { event ->
                event.change shouldBe SettingsChange.MANAGED_FROM
                event.managedFrom shouldBe november
            }
    }

    @Test
    fun `the accountant's last carry-forward is announced`(scenario: Scenario) {
        managedFrom.set(LocalDate.parse("2026-11-01"), "owner")

        scenario
            .stimulate(Runnable { managedFrom.setOpeningVatCarryForward(BigDecimal("12"), "owner") })
            .andWaitForEventOfType(SettingsChanged::class.java)
            .matching { it.change == SettingsChange.OPENING_VAT_CARRY_FORWARD }
            .toArriveAndVerify { event -> event.managedFrom shouldBe LocalDate.parse("2026-11-01") }
    }
}
