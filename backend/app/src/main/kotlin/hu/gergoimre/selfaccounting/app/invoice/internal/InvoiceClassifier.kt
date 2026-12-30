package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.CoreInvoices
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.PartnerChoice
import hu.gergoimre.selfaccounting.app.invoice.api.VatTreatmentsByDirection
import hu.gergoimre.selfaccounting.app.invoice.events.InvoiceClassificationChanged
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisions
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.classify.ClassifiedInvoice
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.classify.PartnerKeys
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/** The VAT treatment of each invoice line: core's classifier with the owner's decisions per partner. */
@Component
class InvoiceClassifier(
    private val repo: Invoices,
    private val decisions: PartnerDecisions,
    private val core: CoreInvoices,
    private val questions: QuestionService,
    private val partnerLinks: InvoicePartnerLinks,
    private val audit: AuditLog,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
) {
    /**
     * Links the invoice to the partner its printed party is (unless the owner chose one), then
     * classifies it: the partner's decisions are part of the classification.
     */
    fun linkAndClassify(id: InvoiceId) {
        partnerLinks.resolve(id)
        classify(id)
    }

    /** The owner's choice of partner ([choice] null: none made), in the caller's transaction; true when the partner changed. */
    fun choosePartner(
        invoice: Invoice,
        choice: PartnerChoice?,
        actor: String,
    ): Boolean = choice != null && partnerLinks.choose(invoice, choice, actor)

    /** Links the invoice again after its printed party may have changed; an owner's choice stays. */
    fun relink(id: InvoiceId) = partnerLinks.resolve(id)

    /**
     * Runs core's classifier with the owner's supplier decisions, unless the owner set the lines by
     * hand. A case the rules cannot decide is asked once per partner, the suggestion first.
     */
    fun classify(id: InvoiceId) {
        // Read, locked, in the save's transaction: a forint conversion running alongside is not saved over.
        val sorted = tx.execute { sort(repo.lockedExisting(id)) } ?: return
        askSupplierDecision(sorted.invoice, sorted.facts, sorted.classified)
    }

    /** What [sort] classified, for the question it may lead to. */
    private class Sorted(
        val invoice: Invoice,
        val facts: InvoiceFacts,
        val classified: ClassifiedInvoice,
    )

    /** Classifies and saves [invoice], in the caller's transaction; null when there is nothing to ask about. */
    private fun sort(invoice: Invoice): Sorted? {
        if (invoice.classificationStatus == ClassificationStatus.CONFIRMED) return null
        val (facts, factIssues) = core.facts(invoice)
        if (facts == null) {
            save(
                invoice,
                invoice.copy(
                    classificationStatus = ClassificationStatus.NEEDS_REVIEW,
                    classificationReasons = factIssues.map { it.asText() },
                ),
                withLines = false,
            )
            return null
        }
        val memory = decisions.memory()
        val classified = core.classify(invoice, facts, memory)
        val share = memory.find(PartnerKeys.forInvoice(facts))?.deductibleShare
        val byItem = classified.items.associateBy { it.itemId }
        val issues = factIssues + classified.issues
        val complete = invoice.lines.isNotEmpty() && invoice.lines.all { "${it.lineNo}" in byItem } && issues.none { it.blocking }
        save(
            invoice,
            invoice.copy(
                lines =
                    invoice.lines.map { l ->
                        val item = byItem["${l.lineNo}"] ?: return@map l
                        l.copy(vatTreatment = item.treatment, treatmentBasis = item.basis, deductibleShare = share ?: l.deductibleShare)
                    },
                classificationStatus = if (complete) ClassificationStatus.CLASSIFIED else ClassificationStatus.NEEDS_REVIEW,
                classificationReasons = issues.map { it.asText() },
            ),
            withLines = true,
        )
        return Sorted(invoice, facts, classified)
    }

    /** Saves [sorted], telling the other modules when its classification or what it waits for changed from [before]'s. */
    private fun save(
        before: Invoice,
        sorted: Invoice,
        withLines: Boolean,
    ) {
        repo.save(sorted, withLines)
        if (before.classificationStatus != sorted.classificationStatus || before.classificationReasons != sorted.classificationReasons) {
            events.publish { stamp ->
                InvoiceClassificationChanged(
                    sorted.id,
                    sorted.classificationStatus != ClassificationStatus.CLASSIFIED,
                    stamp.eventId,
                    stamp.occurredAt,
                )
            }
        }
    }

    /** Reclassifies every invoice not confirmed by hand, e.g. after a supplier decision. */
    fun reclassifyOpen(): Int = repo.unconfirmedClassification().onEach(::classify).size

    /** The answer is stored for the invoice's partner, for the invoice's direction, then every open invoice is reclassified. */
    fun onAnswer(event: QuestionAnswered) {
        if (event.kind != QuestionKind.SUPPLIER_VAT_TREATMENT || event.subjectId == null) return
        val invoice = repo.existing(InvoiceId(event.subjectId))
        val partner = invoice.partnerLink?.partnerId ?: return
        val treatment = VatTreatment.valueOf(event.answer)
        decisions.remember(partner, mapOf(treatmentField(invoice) to treatment.name), null, event.actor)
        audit.record(
            event.actor,
            AuditAction.SUPPLIER_DECISION,
            "invoice",
            invoice.id,
            mapOf(
                "key" to PartnerKeys.partner(partner.toString()),
                "vatTreatment" to treatment.name,
            ),
        )
        reclassifyOpen()
    }

    /** One treatment for every line of a partner's invoice is remembered for the partner. */
    fun rememberTreatment(
        invoice: Invoice,
        actor: String,
    ) {
        val partner = invoice.partnerLink?.partnerId ?: return
        val treatment =
            invoice.lines
                .mapNotNull { it.vatTreatment }
                .distinct()
                .singleOrNull()
                ?.takeIf { it != VatTreatment.UNSUPPORTED } ?: return
        decisions.remember(partner, mapOf(treatmentField(invoice) to treatment.name), null, actor)
    }

    private fun treatmentField(invoice: Invoice) =
        if (invoice.partnerIsSupplier) DecisionField.VAT_TREATMENT_INBOUND else DecisionField.VAT_TREATMENT_OUTBOUND

    private fun askSupplierDecision(
        invoice: Invoice,
        facts: InvoiceFacts,
        classified: ClassifiedInvoice,
    ) {
        val pending = classified.items.firstOrNull { it.needsDecision } ?: return
        // The answer is stored on the partner: an invoice nobody is linked to has nowhere to keep it, so it waits for review.
        val partner: PartnerId = invoice.partnerLink?.partnerId ?: return
        val allowed = VatTreatmentsByDirection.decided(invoice.direction)
        val ordered = listOfNotNull(pending.suggestion) + allowed.filter { it != pending.suggestion }
        questions.ask(
            kind = QuestionKind.SUPPLIER_VAT_TREATMENT,
            text = Catalog.text("question.SUPPLIER_VAT_TREATMENT", "partner" to facts.partnerName, "number" to facts.number),
            details = listOf(pending.basis),
            options = (ordered + VatTreatment.UNSUPPORTED).map { QuestionOption(it.name, "vatTreatment.${it.name}") },
            dedupeKey = "partner-vat:$partner:${facts.direction}",
            subjectType = "invoice",
            subjectId = invoice.id,
        )
    }
}
