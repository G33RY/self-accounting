package hu.gergoimre.selfaccounting.app.extraction

import hu.gergoimre.selfaccounting.app.ModuleTest
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.FilingsOfDocuments
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceImpactAssessor
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePayments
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
class ExtractionModuleTest : ModuleTest() {
    @Autowired
    lateinit var documents: DocumentService

    @Test
    fun `a document the owner says is not an invoice is set aside`(scenario: Scenario) {
        val pdf = IncomingFile("%PDF-1.4\n% a newsletter\n".toByteArray(), "newsletter.pdf", "application/pdf")
        val document = documents.store(pdf, DocumentSource.UPLOAD, null, "owner", initialStatus = DocumentStatus.NEEDS_REVIEW).document

        scenario
            .publish(
                QuestionAnswered(
                    QuestionId(UUID.randomUUID()),
                    QuestionKind.DOCUMENT_NOT_INVOICE,
                    document.id.value,
                    ExtractionService.IGNORE,
                    "owner",
                    UUID.randomUUID(),
                    clock.instant(),
                ),
            ).andWaitForStateChange({ documents.get(document.id) }) { it.status == DocumentStatus.IGNORED }
            .andVerify { stored -> stored.status shouldBe DocumentStatus.IGNORED }
    }
}
