package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisionView
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDetail
import hu.gergoimre.selfaccounting.app.partner.api.PartnerError
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerIdentifierView
import hu.gergoimre.selfaccounting.app.partner.api.PartnerInvoiceFacts
import hu.gergoimre.selfaccounting.app.partner.api.PartnerInvoiceFigures
import hu.gergoimre.selfaccounting.app.partner.api.PartnerKind
import hu.gergoimre.selfaccounting.app.partner.api.PartnerSummary
import hu.gergoimre.selfaccounting.app.partner.api.TopPartners
import hu.gergoimre.selfaccounting.app.partner.api.TradeDirection
import hu.gergoimre.selfaccounting.app.partner.api.YearToDate
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.firstDayOf
import hu.gergoimre.selfaccounting.app.platform.common.lastDayOf
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.core.classify.NameKey
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** The partner list and a partner's page, as the owner reads them. */
@Component
class PartnerDirectory(
    private val repo: PartnerRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val decisionRepo: PartnerDecisionRepository,
    private val addressRepo: PartnerAddressRepository,
    private val suggestions: PartnerMergeSuggestions,
    private val invoiceFigures: PartnerInvoiceFigures,
    private val taxpayerLookups: TaxpayerLookups,
    private val pages: Pages,
    private val clock: Clock,
) {
    fun get(id: PartnerId): PartnerDetail {
        val row = repo.find(id) ?: throw PartnerError.NOT_FOUND.exception("id" to id)
        return detail(row)
    }

    /** One page of the live partners in name order, matching [query] (a name, or any identifier) and [role]. */
    fun page(
        query: String?,
        role: TradeDirection?,
        kind: PartnerKind?,
        cursor: String?,
        size: Int,
    ): PageResponse<PartnerSummary> {
        val filters = mapOf("q" to query?.trim()?.ifEmpty { null }, "role" to role, "kind" to kind)
        val pageSize = pages.size(size)
        val after = pages.after(cursor, filters)
        val only = role?.let(invoiceFigures::partnersTrading)
        val rows =
            repo.page(
                query?.let(::queryKeys),
                kind,
                only,
                after?.get(NAME_KEY),
                after?.get(ID)?.let(UUID::fromString),
                pages.fetchSize(pageSize),
            )
        val page = pages.page(rows, pageSize, filters) { mapOf(NAME_KEY to it.nameKey, ID to it.id.toString()) }
        return PageResponse(summaries(page.items), page.nextCursor)
    }

    /**
     * The year's partners with the most purchases (gross) or sales (net), in HUF. Only forint amounts
     * that are known count: a partner with none is not ranked, and the invoices left out are counted.
     */
    fun top(
        year: Int,
        direction: TradeDirection,
        limit: Int,
    ): TopPartners {
        val live = repo.live().filter { it.kind != PartnerKind.OWN_ACCOUNT }
        val invoices =
            invoiceFigures
                .invoices(live.map { it.id }.toSet(), firstDayOf(year), lastDayOf(year))
                .filter { it.direction == direction }
        val amount = { i: PartnerInvoiceFacts -> if (direction == TradeDirection.SALE) i.netHuf else i.grossHuf }
        val totals =
            invoices
                .groupBy { it.partnerId }
                .mapNotNull { (partner, list) -> list.mapNotNull(amount).takeIf { it.isNotEmpty() }?.let { partner to it.sum() } }
        val chosen =
            totals
                .sortedByDescending { it.second.amount }
                .take(limit.coerceIn(1, MAX_TOP))
                .map { it.first }
        val byId = live.associateBy { it.id }
        return TopPartners(summaries(chosen.mapNotNull(byId::get)), unconverted = invoices.count { amount(it) == null })
    }

    private fun detail(row: PartnerRow): PartnerDetail {
        val (mergedInto, mergeSuggestions) = suggestions.shownFor(row)
        return PartnerDetail(
            id = row.id,
            displayName = row.displayName,
            nameSource = row.nameSource,
            kind = row.kind,
            country = row.country,
            address = row.address,
            addressSource = row.addressSource,
            addressAsOf = row.addressAsOf,
            addressHistory = addressRepo.addresses(row.id),
            note = row.note,
            provisional = row.provisional,
            mergedInto = mergedInto,
            taxpayerLookup = taxpayerLookups.shown(row.taxpayerLookup),
            taxpayerCheckedAt = row.taxpayerCheckedAt,
            identifiers = identifierRepo.identifiers(listOf(row.id)).map(::identifierView),
            decisions =
                decisionRepo.decisions(listOf(row.id)).map {
                    PartnerDecisionView(it.field, it.value, it.note, it.decidedBy, it.decidedAt)
                },
            mergeSuggestions = mergeSuggestions,
            version = row.version,
        )
    }

    private fun summaries(rows: List<PartnerRow>): List<PartnerSummary> {
        if (rows.isEmpty()) return emptyList()
        val ids = rows.map { it.id }.toSet()
        val identifiers = identifierRepo.identifiers(ids).groupBy { it.partnerId }
        val overview = invoiceFigures.overview(ids)
        val today = LocalDate.now(clock)
        val yearToDate = invoiceFigures.invoices(ids, firstDayOf(today.year), today).groupBy { it.partnerId }
        val open = suggestions.openCounts()
        return rows.map { row ->
            val held = identifiers[row.id].orEmpty()
            val invoices = yearToDate[row.id].orEmpty()
            PartnerSummary(
                id = row.id,
                displayName = row.displayName,
                kind = row.kind,
                country = row.country,
                taxNumber = held.firstOrNull { it.identifier.kind == IdentifierKind.HU_TAX }?.identifier?.normalised,
                euVatNumber = held.firstOrNull { it.identifier.kind == IdentifierKind.EU_VAT }?.identifier?.normalised,
                roles = overview[row.id]?.roles.orEmpty(),
                invoiceCount = overview[row.id]?.invoiceCount ?: 0,
                lastInvoiceDate = overview[row.id]?.lastInvoiceDate,
                yearToDate = yearToDate(invoices),
                provisional = row.provisional,
                mergeSuggestions = open[row.id] ?: 0,
            )
        }
    }

    /** Sales net and purchases gross: the known forint amounts summed, the unknown ones counted, never taken as zero. */
    private fun yearToDate(invoices: List<PartnerInvoiceFacts>): YearToDate {
        val sales = invoices.filter { it.direction == TradeDirection.SALE }.map { it.netHuf }
        val purchases = invoices.filter { it.direction == TradeDirection.PURCHASE }.map { it.grossHuf }
        return YearToDate(
            salesNet = sales.filterNotNull().takeIf { it.isNotEmpty() }?.sum(),
            salesUnconverted = sales.count { it == null },
            purchasesGross = purchases.filterNotNull().takeIf { it.isNotEmpty() }?.sum(),
            purchasesUnconverted = purchases.count { it == null },
        )
    }

    private fun List<Money>.sum(): Money = fold(Forint.ZERO, Money::plus)

    private fun identifierView(r: IdentifierRow) =
        PartnerIdentifierView(r.id, r.identifier.kind, r.identifier.value, r.identifier.normalised, r.origin, r.firstSeen, r.lastSeen)

    private fun queryKeys(raw: String): QueryKeys? {
        val text = raw.trim().ifEmpty { return null }
        return QueryKeys(
            name = NameKey.of(text).ifEmpty { NameKey.fold(text).trim() }.ifEmpty { null },
            compact = text.uppercase().filter(Char::isLetterOrDigit).ifEmpty { null },
        )
    }

    private companion object {
        const val NAME_KEY = "nameKey"
        const val ID = "id"
        const val MAX_TOP = 20
    }
}
