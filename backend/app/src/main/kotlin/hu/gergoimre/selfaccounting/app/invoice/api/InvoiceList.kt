package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.UUID

/** The invoice list's filters; each one given narrows it. */
data class InvoiceFilter(
    val status: InvoiceStatus? = null,
    val verification: Verification? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val partnerId: PartnerId? = null,
    val direction: InvoiceDirection? = null,
    /** Only invoices not cancelled that are not paid in full ([InvoicePayment]). */
    val unpaid: Boolean = false,
    /** Part of the invoice number or of a printed name, ignoring case. */
    val query: String? = null,
    /** Only the invoices the Overview counts as to check (AI-read and unconfirmed, or needing review). */
    val toCheck: Boolean = false,
) {
    /** The filters a page cursor carries, so a later page cannot be read under other filters. */
    fun asCursorFilters(): Map<String, Any?> =
        mapOf(
            "status" to status,
            "verification" to verification,
            "from" to from,
            "to" to to,
            "partnerId" to partnerId,
            "direction" to direction,
            "unpaid" to unpaid.takeIf { it },
            "q" to query,
        )
}

/** A bank row paying an invoice: its amount in the row's currency, and the day it was booked. */
data class LinkedBankPayment(
    val amount: Money,
    val bookedOn: LocalDate,
)

/** The bank rows linked to invoices; the bank module implements it. */
interface PaidInvoices {
    fun payments(invoices: Set<InvoiceId>): Map<InvoiceId, List<LinkedBankPayment>>
}

/** The owner's invoice list, page by page (docs/spring-platform-adoption.md §4.5, D5). */
@Component
class InvoiceList(
    private val repo: Invoices,
    private val pages: Pages,
    private val payments: InvoicePayments,
    private val chains: InvoiceChains,
) {
    /** A page of the invoices, newest issue date first; drafts without one come last (§4.5). */
    fun page(
        filter: InvoiceFilter,
        cursor: String?,
        size: Int,
    ): PageResponse<Invoice> {
        val filters = filter.asCursorFilters()
        val pageSize = pages.size(size)
        val after =
            pages.after(cursor, filters)?.let {
                InvoiceListPosition(
                    issueDate = it.getValue(ISSUE_DATE).takeIf { date -> date != UNDATED }?.let(LocalDate::parse),
                    id = InvoiceId(UUID.fromString(it.getValue(ID))),
                )
            }
        val excluded = if (filter.unpaid) unpaidExcluded() else emptySet()
        val rows = withPayments(withCancellations(repo.page(filter, excluded, after, pages.fetchSize(pageSize))))
        return pages.page(rows, pageSize, filters) { mapOf(ISSUE_DATE to (it.issueDate?.toString() ?: UNDATED), ID to it.id.toString()) }
    }

    /** [rows], each original naming the storno that cancels it (one chain query per direction for the page). */
    private fun withCancellations(rows: List<Invoice>): List<Invoice> {
        val chainOf = chains.ofAll(rows)
        return rows.map { invoice ->
            val chain = chainOf[invoice.id]?.takeIf { it.roleOf(invoice) == ChainRole.ORIGINAL }
            chain?.stornos?.lastOrNull()?.let { invoice.copy(cancelledBy = ChainInvoiceRef.of(it)) } ?: invoice
        }
    }

    /** [rows], each with what pays it (one matching for the page). */
    private fun withPayments(rows: List<Invoice>): List<Invoice> {
        val paid = payments.of(rows)
        return rows.map { it.copy(payment = paid[it.id]) }
    }

    /** Invoices paid in full, and the chains a storno cancelled outright with nothing paid on them: nobody owes anything there. */
    private fun unpaidExcluded(): Set<InvoiceId> {
        val paidInFull =
            payments
                .of(InvoiceDirection.entries.flatMap { repo.active(it) })
                .filterValues { it.status == InvoicePaymentStatus.PAID }
                .keys
        val cancelledOut = chains.cancelledOut()
        val partPaid = payments.of(repo.findAll(cancelledOut.flatten())).filterValues { it.status != InvoicePaymentStatus.UNPAID }.keys
        return paidInFull + cancelledOut.filter { chain -> chain.none(partPaid::contains) }.flatten()
    }

    private companion object {
        // The sort key in a page cursor; UNDATED marks the tail of invoices without an issue date.
        const val ISSUE_DATE = "issueDate"
        const val ID = "id"
        const val UNDATED = "none"
    }
}
