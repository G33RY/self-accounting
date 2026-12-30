package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.ModuleTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.document.api.FilingsOfDocuments
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceImpactAssessor
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePayments
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.MatchingPayments
import hu.gergoimre.selfaccounting.app.invoice.api.NavXmlMapping
import hu.gergoimre.selfaccounting.app.invoice.api.PaidInvoices
import hu.gergoimre.selfaccounting.app.invoice.api.StornoCorrections
import hu.gergoimre.selfaccounting.app.partner.api.PartnerPaymentFigures
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRegister
import hu.gergoimre.selfaccounting.app.platform.i18n.OwnerLanguageStore
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.modulith.test.ApplicationModuleTest
import org.springframework.modulith.test.Scenario
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.util.UUID

@ApplicationModuleTest(ApplicationModuleTest.BootstrapMode.ALL_DEPENDENCIES)
@MockitoBean(
    types = [
        OwnerLanguageStore::class,
        FilingsOfDocuments::class,
        InvoiceImpactAssessor::class,
        InvoicePayments::class,
        StornoCorrections::class,
        NavXmlMapping::class,
        MatchingPayments::class,
        PaidInvoices::class,
        PartnerPaymentFigures::class,
        TaxpayerRegister::class,
    ],
)
class InvoiceModuleTest : ModuleTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var jdbc: JdbcClient

    @Test
    fun `the owner's VAT treatment for a supplier is remembered for that supplier's purchases`(scenario: Scenario) {
        invoices.importFromSource(TestInvoices.purchase("HK-2026/11", "2026-11-05", 10_000, 2_700), "test")
        val invoiceId = jdbc.sql("select id from invoice").query(UUID::class.java).single()

        scenario
            .publish(
                QuestionAnswered(
                    QuestionId(UUID.randomUUID()),
                    QuestionKind.SUPPLIER_VAT_TREATMENT,
                    invoiceId,
                    "DOMESTIC_PURCHASE",
                    "owner",
                    UUID.randomUUID(),
                    clock.instant(),
                ),
            ).andWaitForStateChange {
                jdbc
                    .sql("select value from partner_decision where field = 'VAT_TREATMENT_INBOUND'")
                    .query(String::class.java)
                    .optional()
            }.andVerify { treatment -> treatment.get() shouldBe "DOMESTIC_PURCHASE" }
    }
}
