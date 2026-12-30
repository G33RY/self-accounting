package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.ModuleTest
import hu.gergoimre.selfaccounting.app.bank.api.BankAccounts
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionPatch
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.api.CreditInvoices
import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionCategorised
import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionsImported
import hu.gergoimre.selfaccounting.app.bank.internal.BankImportService
import hu.gergoimre.selfaccounting.app.document.api.FilingsOfDocuments
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceImpactAssessor
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePayments
import hu.gergoimre.selfaccounting.app.invoice.api.NavXmlMapping
import hu.gergoimre.selfaccounting.app.invoice.api.StornoCorrections
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRegister
import hu.gergoimre.selfaccounting.app.platform.i18n.OwnerLanguageStore
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.modulith.test.ApplicationModuleTest
import org.springframework.modulith.test.Scenario
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.util.UUID

@ApplicationModuleTest(ApplicationModuleTest.BootstrapMode.ALL_DEPENDENCIES)
@MockitoBean(
    types = [
        OwnerLanguageStore::class,
        CreditInvoices::class,
        FilingsOfDocuments::class,
        InvoiceImpactAssessor::class,
        InvoicePayments::class,
        StornoCorrections::class,
        NavXmlMapping::class,
        TaxpayerRegister::class,
    ],
)
class BankModuleTest : ModuleTest() {
    @Autowired
    lateinit var accounts: BankAccounts

    @Autowired
    lateinit var imports: BankImportService

    @Autowired
    lateinit var transactions: BankTransactionService

    @Autowired
    lateinit var jdbc: JdbcClient

    private val statement =
        """
        Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
        TOPUP,Current,2026-11-02 10:00:00,2026-11-02 10:00:05,Payment from Ugyfel Kft,127000.00,0.00,HUF,COMPLETED,127000.00
        CARD_PAYMENT,Current,2026-11-03 09:00:00,2026-11-04 09:00:00,To Example Software,-9000.00,0.00,HUF,COMPLETED,118000.00
        """.trimIndent()

    @BeforeEach
    fun account() {
        accounts.seed()
    }

    /** The `If-Match` of a write from the bank page that read the row at [version]. */
    private fun ifMatch(version: Int) =
        IfMatch(MockHttpServletRequest().apply { addHeader(HttpHeaders.IF_MATCH, ETagSupport.toETag(version)) })

    private fun import() = imports.import(accounts.list().first().id, "nov.csv", statement.toByteArray(), "owner")

    @Test
    fun `a statement that adds transactions is announced with how many it added`(scenario: Scenario) {
        scenario
            .stimulate(Runnable { import() })
            .andWaitForEventOfType(BankTransactionsImported::class.java)
            .toArriveAndVerify { event -> event.added shouldBe 2 }
    }

    @Test
    fun `a category the owner gives incoming money by hand is announced as incoming`(scenario: Scenario) {
        import()
        val topUp =
            BankTransactionId(
                jdbc.sql("select id from bank_transaction where description = 'Payment from Ugyfel Kft'").query(UUID::class.java).single(),
            )
        val version =
            jdbc
                .sql(
                    "select version from bank_transaction where id = :id",
                ).param("id", topUp.value)
                .query(Int::class.java)
                .single()

        scenario
            .stimulate(
                Runnable {
                    transactions.patch(topUp, BankTransactionPatch(BankCategory.PRIVATE, remember = false), "owner", ifMatch(version))
                },
            ).andWaitForEventOfType(BankTransactionCategorised::class.java)
            .toArriveAndVerify { event ->
                event.transactionId shouldBe topUp
                event.incoming shouldBe true
            }
    }

    @Test
    fun `the owner's answer about unknown incoming money classifies that transaction`(scenario: Scenario) {
        import()
        val topUp =
            BankTransactionId(
                jdbc.sql("select id from bank_transaction where description = 'Payment from Ugyfel Kft'").query(UUID::class.java).single(),
            )

        scenario
            .publish(
                QuestionAnswered(
                    QuestionId(UUID.randomUUID()),
                    QuestionKind.BANK_CATEGORY,
                    topUp.value,
                    "PRIVATE",
                    "owner",
                    UUID.randomUUID(),
                    clock.instant(),
                ),
            ).andWaitForStateChange({ transactions.get(topUp) }) { it.category == BankCategory.PRIVATE }
            .andVerify { transaction -> transaction.category shouldBe BankCategory.PRIVATE }
    }
}
