package hu.gergoimre.selfaccounting.app.bank.api

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.bank.events.BankCategoryAnswered
import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionCategorised
import hu.gergoimre.selfaccounting.app.bank.internal.BankClassifiers
import hu.gergoimre.selfaccounting.app.bank.internal.BankPartnerLinks
import hu.gergoimre.selfaccounting.app.bank.internal.BankTransactionRepository
import hu.gergoimre.selfaccounting.app.bank.internal.InvoicePaymentAssignment
import hu.gergoimre.selfaccounting.app.bank.internal.PaymentDayFollower
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.requireHuf
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BankClassification
import hu.gergoimre.selfaccounting.core.classify.BankTransactionClassifier
import hu.gergoimre.selfaccounting.core.classify.PartnerKeys
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.money.Forint
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID
import hu.gergoimre.selfaccounting.core.bank.BankTransaction as CoreBankTransaction

data class StoredBankTransaction(
    val id: BankTransactionId,
    val bankAccountId: BankAccountId,
    val bankImportId: BankImportId,
    val bank: String,
    val product: String,
    val type: String,
    val startedAt: LocalDateTime,
    val bookedAt: LocalDateTime,
    val description: String,
    val counterparty: String?,
    /** The other party's account as the bank printed it (BinX); null for Revolut. */
    val counterpartyAccount: String?,
    /** The bank's own id of the movement (BinX); null for Revolut. */
    val bankReference: String?,
    val amount: Money,
    val fee: Money,
    val balance: Money?,
    val category: BankCategory?,
    /** Which tax a TAX_PAYMENT row pays. */
    val taxType: TaxType?,
    val invoiceId: InvoiceId?,
    val classificationStatus: ClassificationStatus,
    /** Why the row is classified as it is: the classifier's rule and issues, or the owner's decision. */
    val classificationReasons: List<Text>,
    val note: String?,
    /** The owner's net HUF revenue for a credit no invoice matches (e.g. an advance before the invoice). */
    val explainedNetHuf: Money?,
    val explanation: String?,
    val dedupeKey: String,
    @field:Schema(description = "The row's ETag value: send it back as `If-Match` to change the row")
    val version: Int,
    @field:Schema(description = "The partner the row is with and how the link was made; null while nobody is linked")
    val partnerLink: BankPartnerLink? = null,
) {
    val isCredit: Boolean get() = amount.isPositive

    /** A question about the row (such as "Is it revenue?") waits for the owner's answer: nothing about it is decided yet. */
    val awaitsOwner: Boolean get() = classificationStatus in REVIEW_PENDING

    /** The row as core sees it; its dedupeKey equals the stored one (both are core's). */
    fun toCore(): CoreBankTransaction =
        CoreBankTransaction(
            bank,
            product,
            type,
            startedAt,
            bookedAt,
            description,
            counterparty,
            amount,
            fee,
            amount.currency,
            balance,
            counterpartyAccount,
            bankReference,
        )

    /** The stored decision as a core classification; an unreviewed row is UNKNOWN and needs review. */
    fun toClassification() =
        BankClassification(
            transaction = toCore(),
            category = category ?: BankCategory.UNKNOWN,
            taxType = taxType,
            basis = classificationReasons.firstOrNull() ?: Catalog.text("bank.basis.notClassified"),
            needsReview = classificationStatus in REVIEW_PENDING || category == null,
            issues = emptyList(),
        )

    companion object {
        val REVIEW_PENDING = setOf(ClassificationStatus.UNCLASSIFIED, ClassificationStatus.NEEDS_REVIEW)
    }
}

/** How a bank row's partner link was made: from the invoice it pays, by the one partner with its name, or by the owner. */
enum class BankPartnerBasis { INVOICE, NAME, OWNER }

data class BankPartnerLink(
    val partnerId: PartnerId,
    val basis: BankPartnerBasis,
    val linkedBy: String?,
    val linkedAt: OffsetDateTime?,
)

/**
 * [invoiceId] links a revenue credit to the invoice it pays when the automatic match cannot;
 * [explainedNetHuf] with [explanation] accounts for revenue no invoice matches. [taxType] is required
 * for TAX_PAYMENT.
 */
data class BankTransactionPatch(
    val category: BankCategory,
    val taxType: TaxType? = null,
    val invoiceId: InvoiceId? = null,
    val note: String? = null,
    val remember: Boolean = true,
    @field:Schema(description = "In HUF") val explainedNetHuf: Money? = null,
    val explanation: String? = null,
    @field:Schema(description = "The partner the row is with; null links it automatically (its invoice's partner, else its name's)")
    val partnerId: UUID? = null,
)

/**
 * Bank rows and their categories. Core's [BankTransactionClassifier] decides with deterministic
 * rules, then the owner's supplier memory, then the customers of outbound invoices; incoming money
 * nobody recognised is asked once per counterparty, and the answer is remembered.
 */
@Service
class BankTransactionService(
    private val transactions: BankTransactionRepository,
    private val classifiers: BankClassifiers,
    private val partnerLinks: BankPartnerLinks,
    private val invoices: Invoices,
    private val paymentDays: PaymentDayFollower,
    private val questions: QuestionService,
    private val audit: AuditLog,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
) {
    /** One page of the rows matching the filters, newest booking first. */
    fun page(
        accountId: BankAccountId?,
        from: LocalDate?,
        to: LocalDate?,
        status: ClassificationStatus?,
        partnerId: PartnerId?,
        cursor: String?,
        size: Int,
    ): PageResponse<StoredBankTransaction> = transactions.page(accountId, from, to, status, partnerId, cursor, size)

    fun get(id: BankTransactionId): StoredBankTransaction =
        transactions.find(id) ?: throw BankError.BANK_TRANSACTION_NOT_FOUND.exception("id" to id)

    /** Every row booked up to [to] (inclusive), in booking order. */
    fun bookedUntil(to: LocalDate): List<StoredBankTransaction> = transactions.bookedUntil(to)

    fun countNeedingReview(): Int = transactions.countNeedingReview()

    /**
     * Incoming money waiting for a category, in booking order: until it has one, whether it is revenue
     * is unknown and its quarter's returns wait. (An outgoing row without one affects no return.)
     */
    fun uncategorisedCredits(): List<StoredBankTransaction> = transactions.uncategorisedCredits()

    /**
     * The owner's decision, written only over the version [ifMatch] names: stored as CONFIRMED and,
     * unless [BankTransactionPatch.remember] is false, remembered for the counterparty.
     */
    fun patch(
        id: BankTransactionId,
        patch: BankTransactionPatch,
        actor: String,
        ifMatch: IfMatch,
    ): StoredBankTransaction {
        val current = checkNotNull(tx.execute { confirm(id, patch, actor, ifMatch) }) { "the confirmation returned nothing" }
        questions.cancelOpen("bank_transaction", id, QuestionKind.BANK_CATEGORY)
        paymentDays.follow(setOfNotNull(current.invoiceId, patch.invoiceId))
        if (patch.remember) {
            partnerLinks.remember(get(id), patch.category, patch.partnerId?.let(::PartnerId), actor)
            reclassifyOpen()
        }
        return get(id)
    }

    /** Validates and stores the decision over the version [ifMatch] names; the row as it was before. */
    private fun confirm(
        id: BankTransactionId,
        patch: BankTransactionPatch,
        actor: String,
        ifMatch: IfMatch,
    ): StoredBankTransaction {
        val current = get(id)
        ifMatch.check(current.version)
        requireCategoryFits(current, patch)
        requireInvoiceFits(patch)
        patch.explainedNetHuf?.requireHuf("explainedNetHuf")
        if ((patch.explainedNetHuf == null) != (patch.explanation.isNullOrBlank())) {
            throw BankError.BANK_TRANSACTION_EXPLANATION_PAIR.exception()
        }
        if (!transactions.confirm(id, patch, current.version)) {
            IfMatch.lostRace(current.version)
        }
        partnerLinks.choose(current, patch.invoiceId, patch.partnerId?.let(::PartnerId), actor)
        audit.record(
            actor,
            AuditAction.BANK_TRANSACTION_PATCH,
            "bank_transaction",
            id,
            mapOf(
                "category" to patch.category.name,
                "taxType" to patch.taxType?.name,
                "invoiceId" to patch.invoiceId,
                "explainedNetHuf" to patch.explainedNetHuf?.amount,
                "partnerId" to patch.partnerId,
            ),
        )
        events.publish { stamp -> BankTransactionCategorised(id, current.isCredit, stamp.eventId, stamp.occurredAt) }
        return current
    }

    /** Revenue is a credit; a tax payment names its tax. */
    private fun requireCategoryFits(
        current: StoredBankTransaction,
        patch: BankTransactionPatch,
    ) {
        if (patch.category == BankCategory.REVENUE && !current.isCredit) {
            throw BankError.BANK_TRANSACTION_REVENUE_MUST_BE_CREDIT.exception()
        }
        if (patch.category == BankCategory.TAX_PAYMENT && patch.taxType == null) {
            throw BankError.BANK_TRANSACTION_TAX_TYPE_REQUIRED.exception()
        }
    }

    /** The linked invoice exists, and revenue is paid for a sale. */
    private fun requireInvoiceFits(patch: BankTransactionPatch) {
        if (patch.invoiceId == null) return
        val invoice = invoices.find(patch.invoiceId) ?: throw BankError.INVOICE_NOT_FOUND.exception("id" to patch.invoiceId)
        if (patch.category == BankCategory.REVENUE && invoice.direction != InvoiceDirection.OUTBOUND) {
            throw BankError.BANK_TRANSACTION_REVENUE_NEEDS_OUTBOUND_INVOICE.exception()
        }
    }

    /** Classifies every row of the account that has not been classified yet. */
    fun classifyUnclassified(accountId: BankAccountId) {
        classifyRows(transactions.unclassified(accountId))
    }

    /** Reclassifies every row not confirmed by hand, e.g. after a decision was remembered. */
    fun reclassifyOpen() {
        classifyRows(transactions.open())
    }

    /**
     * Records on every row not confirmed by hand the purchase invoice it pays
     * ([InvoicePaymentAssignment]), so the payment of a purchase is a business expense that needs no
     * decision; a row that no longer pays one (a closer payment arrived, the invoice changed) is
     * classified again. Every classification does this too; call it when the invoices may have changed.
     */
    fun linkInvoicePayments() {
        classifyRows(emptyList())
        paymentDays.followAll()
    }

    /** Classifies [rows], and every other open row that started or stopped paying a purchase. */
    private fun classifyRows(rows: List<StoredBankTransaction>) {
        val purchases = invoices.active(InvoiceDirection.INBOUND)
        // Debits pay purchases; a credit may be a supplier's refund of a purchase storno.
        val candidates = transactions.paymentCandidates(credit = false) + transactions.paymentCandidates(credit = true)
        val paid = InvoicePaymentAssignment.invoiceByRow(purchases, candidates)
        val purchaseIds = purchases.map { it.id }.toSet()
        val asked = rows.map { it.id }.toSet()
        val relinked =
            transactions.open().filter {
                // A credit linked to a sale is the owner's revenue link: only purchase links move here.
                val ours = !it.isCredit || paid[it.id] != null || it.invoiceId in purchaseIds
                it.id !in asked && ours && paid[it.id]?.id != it.invoiceId
            }
        if (rows.isEmpty() && relinked.isEmpty()) return
        val relinkedInvoices = mutableSetOf<InvoiceId>()
        val memory = partnerLinks.memory()
        val classifier = classifiers.classifier()
        val customers = invoices.active(InvoiceDirection.OUTBOUND).mapNotNull { it.customerName }.toSet()
        for (t in rows + relinked) {
            val chosen = partnerLinks.decidingPartner(t)
            val (result, invoiceId) =
                InvoicePaymentAssignment.asPayment(classifier.classify(t.toCore(), memory, customers, chosen), paid[t.id])
            val status = if (result.needsReview) ClassificationStatus.NEEDS_REVIEW else ClassificationStatus.CLASSIFIED
            val reasons = (listOf(result.basis) + result.issues.map { it.asText() }).filter { it.english.isNotBlank() }
            tx.executeWithoutResult {
                transactions.classify(
                    t.id,
                    result.category.takeIf { it != BankCategory.UNKNOWN },
                    result.taxType,
                    status,
                    reasons,
                    invoiceId,
                )
                partnerLinks.relink(t.copy(invoiceId = invoiceId))
            }
            if (invoiceId != t.invoiceId) relinkedInvoices += setOfNotNull(t.invoiceId, invoiceId)
            if (result.category == BankCategory.REVENUE) explainInFull(t, memory)
            if (result.needsReview && t.isCredit) askCategory(get(t.id), result)
        }
        paymentDays.follow(relinkedInvoices)
    }

    /** Links every row paying [invoice] again, after the invoice moved to another partner. */
    fun relinkPayments(invoice: InvoiceId) {
        tx.executeWithoutResult { partnerLinks.relinkPaying(invoice) }
    }

    /**
     * A forint credit of a partner whose credits the owner said are revenue in full (cashback) is
     * explained by itself: its whole amount is the revenue. Another currency waits for the owner,
     * since which rate converts it is the owner's (or the law's) call, not the app's.
     */
    private fun explainInFull(
        t: StoredBankTransaction,
        memory: SupplierMemory,
    ) {
        if (!t.isCredit || t.amount.currency != Forint.HUF || t.explainedNetHuf != null) return
        val decision =
            PartnerKeys.forBank(t.toCore(), partnerLinks.decidingPartner(t)).firstNotNullOfOrNull { key ->
                memory.find(listOf(key))?.takeIf { it.revenueInFull }
            } ?: return
        transactions.explainOnce(t.id, t.amount, decision.note ?: decision.partnerName ?: decision.key)
    }

    /** Incoming money is asked about once per counterparty: it may be revenue, so it is never assumed. */
    private fun askCategory(
        t: StoredBankTransaction,
        result: BankClassification,
    ) {
        val options =
            if (result.category == BankCategory.CASHBACK || result.transaction.type.equals("CASHBACK", ignoreCase = true)) {
                listOf(
                    QuestionOption(BankCategory.CASHBACK.name, "option.BANK_CATEGORY.CASHBACK"),
                    QuestionOption(BankCategory.REVENUE.name, "option.BANK_CATEGORY.REVENUE"),
                )
            } else {
                listOf(
                    QuestionOption(BankCategory.REVENUE.name, "option.BANK_CATEGORY.REVENUE_LINK"),
                    QuestionOption(BankCategory.OWN_TRANSFER.name, "option.BANK_CATEGORY.OWN_TRANSFER"),
                    QuestionOption(BankCategory.PRIVATE.name, "option.BANK_CATEGORY.NOT_REVENUE"),
                )
            }
        questions.ask(
            kind = QuestionKind.BANK_CATEGORY,
            text =
                Catalog.text(
                    "question.BANK_CATEGORY",
                    "amount" to t.amount,
                    "currency" to t.amount.currency.code,
                    "date" to t.bookedAt.toLocalDate(),
                    "partner" to (t.counterparty ?: t.description),
                ),
            options = options,
            dedupeKey = "bank-category:${t.partnerLink?.partnerId ?: memoryKey(t)}",
            subjectType = "bank_transaction",
            subjectId = t.id,
        )
    }

    @ApplicationModuleListener
    fun onAnswer(event: QuestionAnswered) {
        if (event.kind != QuestionKind.BANK_CATEGORY || event.subjectId == null) return
        val t = get(BankTransactionId(event.subjectId))
        val category = BankCategory.valueOf(event.answer)
        partnerLinks.remember(t, category, t.partnerLink?.takeIf { it.basis == BankPartnerBasis.OWNER }?.partnerId, event.actor)
        audit.record(
            event.actor,
            AuditAction.BANK_DECISION,
            "bank_transaction",
            t.id,
            mapOf(
                "key" to memoryKey(t),
                "category" to category.name,
            ),
        )
        reclassifyOpen()
        tx.executeWithoutResult { events.publish { stamp -> BankCategoryAnswered(t.id, category, stamp.eventId, stamp.occurredAt) } }
    }

    /** The counterparty name when the bank gives one, else the description (card payments carry the merchant there). */
    private fun memoryKey(t: StoredBankTransaction): String = PartnerKeys.forBank(t.toCore()).first()
}
