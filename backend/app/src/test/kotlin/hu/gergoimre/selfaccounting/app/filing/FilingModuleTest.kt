package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.ModuleTest
import hu.gergoimre.selfaccounting.app.bank.api.BankImportId
import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionsImported
import hu.gergoimre.selfaccounting.app.filing.internal.FilingJobs
import hu.gergoimre.selfaccounting.app.invoice.api.NavXmlMapping
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRegister
import hu.gergoimre.selfaccounting.app.platform.jobs.JobDispatcher
import hu.gergoimre.selfaccounting.app.profile.events.ProfileChanged
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChange
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChanged
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.modulith.test.ApplicationModuleTest
import org.springframework.modulith.test.Scenario
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.time.LocalDate
import java.util.UUID

/** What other modules' changes mean for the returns: each requests the job that recomputes them, with the change as cause. */
@ApplicationModuleTest(ApplicationModuleTest.BootstrapMode.ALL_DEPENDENCIES)
@MockitoBean(types = [TaxpayerRegister::class, NavXmlMapping::class])
class FilingModuleTest : ModuleTest() {
    @Autowired
    lateinit var jdbc: JdbcClient

    @Autowired
    lateinit var dispatcher: JobDispatcher

    @BeforeEach
    fun jobs() {
        // Every job's row, as at the app's start, so a request has a row to land on.
        dispatcher.expireClaims()
    }

    private fun causes(job: String): String =
        jdbc
            .sql("select request_causes::text from scheduled_job where name = :job")
            .param("job", job)
            .query(String::class.java)
            .single()

    @Test
    fun `a new profile version requests a filings refresh`(scenario: Scenario) {
        scenario
            .publish(ProfileChanged(3, UUID.randomUUID(), clock.instant()))
            .andWaitForStateChange({ causes(FilingJobs.FILINGS_REFRESH) }) { it != "[]" }
            .andVerify { causes -> causes shouldContain "filing.cause.profile" }
    }

    @Test
    fun `a moved switchover date from the server requests a filings refresh naming the date`(scenario: Scenario) {
        scenario
            .publish(
                SettingsChanged(SettingsChange.MANAGED_FROM_ENVIRONMENT, LocalDate.parse("2026-11-01"), UUID.randomUUID(), clock.instant()),
            ).andWaitForStateChange({ causes(FilingJobs.FILINGS_REFRESH) }) { it != "[]" }
            .andVerify { causes ->
                causes shouldContain "filing.cause.managedFromEnv"
                causes shouldContain "2026-11-01"
            }
    }

    @Test
    fun `imported bank transactions request tax payment matching`(scenario: Scenario) {
        scenario
            .publish(BankTransactionsImported(BankImportId(UUID.randomUUID()), 4, UUID.randomUUID(), clock.instant()))
            .andWaitForStateChange({ causes(FilingJobs.TAX_PAYMENT_MATCHING) }) { it != "[]" }
            .andVerify { causes -> causes shouldContain "filing.cause.bankImport" }
    }
}
