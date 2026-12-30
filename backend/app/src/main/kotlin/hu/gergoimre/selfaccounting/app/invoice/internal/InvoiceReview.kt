package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.inbox.api.Button
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationService
import hu.gergoimre.selfaccounting.app.invoice.api.CheckContext
import hu.gergoimre.selfaccounting.app.invoice.api.CheckLevel
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceButtons
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChains
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceCheck
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChecks
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.MatchingPayments
import hu.gergoimre.selfaccounting.app.invoice.api.OwnerNumbers
import hu.gergoimre.selfaccounting.app.invoice.api.ReadingIssues
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.platform.common.contentKey
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate

/**
 * The checks of an invoice in their context (today, the owner's identity, the bank), and the
 * one-tap review sent to the owner after an invoice was read from a document.
 */
@Component
class InvoiceReview(
    private val payments: MatchingPayments,
    private val props: AppProperties,
    private val ownerNumbers: OwnerNumbers,
    private val clock: Clock,
    private val notifications: NotificationService,
    private val messages: Messages,
    private val chains: InvoiceChains,
) {
    /** The invoice's own checks, and what its storno or modification chain says of it ([InvoiceChains.reviewIssues]). */
    fun checks(invoice: Invoice): List<InvoiceCheck> =
        InvoiceChecks.run(invoice, context(invoice)) + readingChecks(invoice) + chainChecks(invoice)

    /** What the reading found wrong with its lines stops a confirm until the owner corrects the lines or says why they are right. */
    private fun readingChecks(invoice: Invoice): List<InvoiceCheck> =
        ReadingIssues.of(invoice.sourceIssues).map { InvoiceCheck(InvoiceFields.LINES, it.code, CheckLevel.BLOCKING, it.asText()) }

    private fun chainChecks(invoice: Invoice): List<InvoiceCheck> {
        val chain = chains.of(invoice) ?: return emptyList()
        return chains.reviewIssues(invoice, chain).map { issue ->
            InvoiceCheck(null, issue.code, if (issue.blocking) CheckLevel.BLOCKING else CheckLevel.WARNING, issue.asText())
        }
    }

    fun context(invoice: Invoice) =
        CheckContext(
            today = LocalDate.now(clock),
            own = ownerNumbers.current(),
            matchingPayment = payments.find(invoice),
        )

    /**
     * Tells the owner on Telegram that an invoice was read and needs a look. With no failed check
     * the message carries the data and a one-tap "correct" button next to the edit link; with
     * failed checks it lists the problems and only links to the edit page. Nothing is sent for an
     * invoice NAV covers or the owner has already confirmed. Sent once per set of values.
     */
    fun announce(invoice: Invoice) {
        if (invoice.status != InvoiceStatus.NEEDS_REVIEW || invoice.verification != Verification.AI_UNVERIFIED) return
        val failed = checks(invoice).filter { it.failed }
        val values = InvoiceFields.values(invoice)
        val key = "invoice-review:${invoice.id}:${contentKey(values.toString().toByteArray())}"
        val edit = Button("✏️ ${messages.forOwner("telegram.invoice.fixIt")}", url = link(invoice.id))
        if (failed.isEmpty()) {
            notifications.notify(
                key,
                summary(invoice),
                listOf(listOf(Button("✅ ${messages.forOwner("telegram.invoice.correct")}", InvoiceButtons.confirm(invoice.id)), edit)),
            )
        } else {
            val text =
                buildString {
                    append(
                        "⚠️ ${messages.forOwner(
                            "telegram.invoice.problems",
                            "number" to (invoice.invoiceNumber ?: "–"),
                            "supplier" to (invoice.supplierName ?: "–"),
                        )}\n",
                    )
                    failed.take(MAX_LISTED).forEach { append("• ${messages.forOwner(it.message)}\n") }
                    if (failed.size > MAX_LISTED) append("${messages.forOwner("alert.more", "count" to failed.size - MAX_LISTED)}\n")
                    append(link(invoice.id))
                }
            notifications.notify(key, text, listOf(listOf(edit)))
        }
    }

    private fun summary(i: Invoice): String =
        buildString {
            val currency = i.currency.orEmpty()
            append(
                "🧾 ${messages.forOwner(
                    "telegram.invoice.read",
                    "supplier" to (i.supplierName ?: "–"),
                    "number" to (i.invoiceNumber ?: "–"),
                )}\n",
            )
            append(
                "${messages.forOwner(
                    "telegram.invoice.dates",
                    "issue" to (i.issueDate ?: "–"),
                    "delivery" to (i.deliveryDate ?: "–"),
                    "due" to (i.paymentDueDate ?: "–"),
                )}\n",
            )
            append(
                "${messages.forOwner(
                    "telegram.invoice.amounts",
                    "net" to i.netAmount,
                    "vat" to i.vatAmount,
                    "gross" to i.grossAmount,
                    "currency" to currency,
                )}\n",
            )
            val treatments = i.lines.mapNotNull { it.vatTreatment }.distinct()
            if (treatments.isNotEmpty()) {
                append(
                    "${messages.forOwner(
                        "telegram.invoice.treatment",
                        "treatment" to treatments.joinToString { messages.forOwner("vatTreatment.${it.name}") },
                    )}\n",
                )
            }
            i.documentId?.let { append("${messages.forOwner("telegram.invoice.pdf", "url" to "${base()}/api/v1/documents/$it/file")}\n") }
            append(link(i.id))
        }

    private fun base() = props.publicUrl.trimEnd('/')

    fun link(invoiceId: InvoiceId) = "${base()}/documents/invoice/$invoiceId"

    companion object {
        private const val MAX_LISTED = 8
    }
}
