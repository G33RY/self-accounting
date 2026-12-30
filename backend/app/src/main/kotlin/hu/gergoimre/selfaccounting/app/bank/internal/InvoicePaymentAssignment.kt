package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.bank.api.StoredBankTransaction
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.isChainMember
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BankClassification
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Which bank row pays which invoice, and which credit refunds a purchase storno (the supplier paying
 * back the storno's gross). A row pays at most one invoice. The app itself matches one row to an
 * invoice: a row of exactly the gross amount in the invoice's currency, in the payment's direction,
 * booked from a month before the issue date (a card charged before the invoice is made out) to
 * [DAYS_AFTER_DUE] days after the due date (or the issue date, when that is later). Among the
 * plausible pairs the one booked closest to the issue date comes first, so a monthly invoice takes its
 * own month's payment. The owner's own links always stand and add to that match: several rows may pay
 * one invoice together (a purchase paid by two card charges), so linking another row never moves one.
 */
object InvoicePaymentAssignment {
    const val DAYS_AFTER_DUE = 30L
    private const val MONTHS_BEFORE_ISSUE = 1L

    /** What a payment of [invoice] looks like on the statement; null when it cannot be paid by one row. */
    data class Payment(
        /** Signed as the bank books it: money out for a purchase, in for a sale. */
        val amount: BigDecimal,
        val currency: String,
        val earliest: LocalDate,
        val latest: LocalDate,
        val issued: LocalDate,
    )

    fun paymentOf(invoice: Invoice): Payment? {
        // A purchase storno is paid the other way: the supplier refunds its (negative) gross.
        val refund = invoice.direction == InvoiceDirection.INBOUND && invoice.isChainMember && invoice.nav.operation == NavOperation.STORNO
        val gross = invoice.grossAmount?.takeIf { it.signum() > 0 || (refund && it.signum() < 0) } ?: return null
        val currency = invoice.currency?.trim()?.uppercase() ?: return null
        val issued = invoice.issueDate ?: return null
        val due = maxOf(issued, invoice.paymentDueDate ?: issued)
        return Payment(
            amount = if (invoice.direction == InvoiceDirection.INBOUND) gross.negate() else gross,
            currency = currency,
            earliest = issued.minusMonths(MONTHS_BEFORE_ISSUE),
            latest = due.plusDays(DAYS_AFTER_DUE),
            issued = issued,
        )
    }

    /**
     * The row named as the payment of each invoice that has one: a row the owner linked to it, else the
     * row the app matched. [rows] are the bank rows that may pay an invoice; one the owner confirmed
     * with an invoice link pays that invoice and no other.
     */
    fun assign(
        invoices: Collection<Invoice>,
        rows: Collection<StoredBankTransaction>,
    ): Map<InvoiceId, StoredBankTransaction> {
        val payments = payments(invoices)
        val byInvoice = mutableMapOf<InvoiceId, StoredBankTransaction>()
        for (row in rows) {
            val invoiceId = row.ownerLink()
            if (invoiceId != null && invoiceId in payments && invoiceId !in byInvoice) byInvoice[invoiceId] = row
        }
        for ((invoiceId, row) in matched(payments, rows)) byInvoice.putIfAbsent(invoiceId, row)
        return byInvoice
    }

    /** The invoice each paying row pays: the owner's links, and the rows the app matched. */
    fun invoiceByRow(
        invoices: Collection<Invoice>,
        rows: Collection<StoredBankTransaction>,
    ): Map<BankTransactionId, Invoice> {
        val byId = invoices.associateBy { it.id }
        val payments = payments(invoices)
        val linked = rows.mapNotNull { row -> row.ownerLink()?.takeIf { it in payments }?.let { row.id to byId.getValue(it) } }
        val matched = matched(payments, rows).entries.map { (invoiceId, row) -> row.id to byId.getValue(invoiceId) }
        return (linked + matched).toMap()
    }

    private fun payments(invoices: Collection<Invoice>): Map<InvoiceId, Payment> =
        invoices.mapNotNull { invoice -> paymentOf(invoice)?.let { invoice.id to it } }.toMap()

    /** The app's own one-row match of each invoice, among the rows the owner has not linked. */
    private fun matched(
        payments: Map<InvoiceId, Payment>,
        rows: Collection<StoredBankTransaction>,
    ): Map<InvoiceId, StoredBankTransaction> {
        val free = rows.filter { it.ownerLink() == null }
        val pairs =
            payments
                .flatMap { (invoiceId, payment) -> free.filter { pays(it, payment) }.map { Candidate(invoiceId, payment, it) } }
                .sortedWith(
                    compareBy<Candidate>(
                        { it.distanceInDays() },
                        { it.row.bookedAt },
                        { it.payment.issued },
                        { it.invoiceId.value },
                        { it.row.id.value },
                    ),
                )
        val byInvoice = mutableMapOf<InvoiceId, StoredBankTransaction>()
        val taken = mutableSetOf<BankTransactionId>()
        for (pair in pairs) {
            if (pair.invoiceId in byInvoice || pair.row.id in taken) continue
            byInvoice[pair.invoiceId] = pair.row
            taken += pair.row.id
        }
        return byInvoice
    }

    /**
     * The classification of a debit that pays [invoice] (null: pays none): a business expense paying
     * it, with the invoice to link, unless the classifier knows it as something else (a fee, a tax,
     * the owner's other decision for the partner).
     */
    fun asPayment(
        classification: BankClassification,
        invoice: Invoice?,
    ): Pair<BankClassification, InvoiceId?> {
        if (invoice == null || classification.category !in PURCHASE_PAYMENT_CATEGORIES) return classification to null
        val basis =
            Catalog.text(
                "bank.basis.invoicePayment",
                "number" to (invoice.invoiceNumber ?: "–"),
                "partner" to (invoice.supplierName ?: "–"),
            )
        return classification.copy(
            category = BankCategory.BUSINESS_EXPENSE,
            taxType = null,
            basis = basis,
            needsReview = false,
            issues = emptyList(),
        ) to invoice.id
    }

    /** What the classifier may make of a purchase's payment: not known, or a business expense by the owner's decision. */
    private val PURCHASE_PAYMENT_CATEGORIES = setOf(BankCategory.UNKNOWN, BankCategory.BUSINESS_EXPENSE)

    private data class Candidate(
        val invoiceId: InvoiceId,
        val payment: Payment,
        val row: StoredBankTransaction,
    ) {
        fun distanceInDays(): Long = Math.abs(ChronoUnit.DAYS.between(payment.issued, row.bookedAt.toLocalDate()))
    }

    /** The invoice the owner linked the row to, when they confirmed it so. */
    private fun StoredBankTransaction.ownerLink(): InvoiceId? = invoiceId?.takeIf { classificationStatus == ClassificationStatus.CONFIRMED }

    private fun pays(
        row: StoredBankTransaction,
        payment: Payment,
    ): Boolean {
        val booked = row.bookedAt.toLocalDate()
        return row.amount.amount.compareTo(payment.amount) == 0 &&
            row.amount.currency.code == payment.currency &&
            !booked.isBefore(payment.earliest) &&
            !booked.isAfter(payment.latest)
    }
}
