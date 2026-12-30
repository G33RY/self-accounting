package hu.gergoimre.selfaccounting.app.signals

import hu.gergoimre.selfaccounting.app.ModuleTest
import hu.gergoimre.selfaccounting.app.bank.api.BankImportId
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionCategorised
import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionsImported
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.api.NavXmlMapping
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRegister
import hu.gergoimre.selfaccounting.app.platform.jobs.JobDispatcher
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.modulith.test.ApplicationModuleTest
import org.springframework.modulith.test.Scenario
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.util.UUID

/** Changes to what waits for a category request a signals run, so its alert follows them. */
@ApplicationModuleTest(ApplicationModuleTest.BootstrapMode.ALL_DEPENDENCIES)
@MockitoBean(types = [TaxpayerRegister::class, NavXmlMapping::class])
class SignalsModuleTest : ModuleTest() {
    @Autowired
    lateinit var jdbc: JdbcClient

    @Autowired
    lateinit var dispatcher: JobDispatcher

    @BeforeEach
    fun jobs() {
        // Every job's row, as at the app's start, so a request has a row to land on.
        dispatcher.expireClaims()
    }

    private fun causes(): String =
        jdbc
            .sql("select request_causes::text from scheduled_job where name = 'signals'")
            .query(String::class.java)
            .single()

    private fun answered(kind: String) =
        QuestionAnswered(QuestionId(UUID.randomUUID()), kind, UUID.randomUUID(), "PRIVATE", "owner", UUID.randomUUID(), clock.instant())

    @Test
    fun `an answer about a bank row's category requests a signals run`(scenario: Scenario) {
        scenario
            .publish(answered(QuestionKind.BANK_CATEGORY))
            .andWaitForStateChange({ causes() }) { it != "[]" }
            .andVerify { causes -> causes shouldContain "signals.cause.categoryAnswered" }
    }

    @Test
    fun `incoming money categorised by hand requests a signals run`(scenario: Scenario) {
        scenario
            .publish(BankTransactionCategorised(BankTransactionId(UUID.randomUUID()), true, UUID.randomUUID(), clock.instant()))
            .andWaitForStateChange({ causes() }) { it != "[]" }
            .andVerify { causes -> causes shouldContain "signals.cause.bankCategorised" }
    }

    @Test
    fun `imported bank transactions request a signals run`(scenario: Scenario) {
        scenario
            .publish(BankTransactionsImported(BankImportId(UUID.randomUUID()), 3, UUID.randomUUID(), clock.instant()))
            .andWaitForStateChange({ causes() }) { it != "[]" }
            .andVerify { causes -> causes shouldContain "signals.cause.bankImport" }
    }

    @Test
    fun `an answer that categorises nothing requests no run`(scenario: Scenario) {
        scenario
            .publish(answered(QuestionKind.BINX_ACTIVITY))
            .andWaitForStateChange({
                jdbc.sql("select count(*) from event_publication where completion_date is null").query(Int::class.java).single()
            }) {
                it == 0
            }.andVerify { causes() shouldBe "[]" }
    }
}
