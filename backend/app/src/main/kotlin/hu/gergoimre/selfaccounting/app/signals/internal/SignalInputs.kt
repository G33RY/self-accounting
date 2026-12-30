package hu.gergoimre.selfaccounting.app.signals.internal

import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.bank.api.BankAccounts
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.api.ImportedStatement
import hu.gergoimre.selfaccounting.app.bank.api.StatementCadence
import hu.gergoimre.selfaccounting.app.calendar.api.ObligationService
import hu.gergoimre.selfaccounting.app.calendar.api.TrackedCalendar
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.SupplyDateWait
import hu.gergoimre.selfaccounting.app.platform.common.contentKey
import hu.gergoimre.selfaccounting.app.platform.common.firstDayOf
import hu.gergoimre.selfaccounting.app.signals.api.SignalService.YearVat
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.signals.DomesticSupply
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import hu.gergoimre.selfaccounting.core.yearchange.VatYearFigures
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.YearMonth

/** What core's signals are fed with, read from the database. */
@Component
class SignalInputs(
    private val inputs: FilingInputs,
    private val obligations: ObligationService,
    private val invoices: Invoices,
    private val invoiceService: InvoiceService,
    private val bank: BankTransactionService,
    private val vatEngine: VatEngine,
    private val bankAccounts: BankAccounts,
) {
    /** The year's revenue items from 1 January to [today]. */
    fun revenueSoFar(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): List<RevenueItem> = inputs.revenue(profile, firstDayOf(today.year), today).items

    /**
     * The year's VAT figures for the frequency rules from core's engine on the year's lines up to
     * [until]: elszámolandó adó is row 36 minus row 76, sales the net of the sale lines.
     */
    fun vatFigures(
        profile: TaxpayerProfile,
        year: Int,
        until: LocalDate,
    ): YearVat {
        val start = maxOf(firstDayOf(year), profile.businessStart)
        if (until.isBefore(start)) return YearVat(null, emptyList())
        val lines = inputs.vatLines(start, until).lines
        val engine = vatEngine.computePeriod(profile, DateRange(start, until), lines, Forint.ZERO)
        val netVat = engine.row("36").tax - engine.row("76").tax
        val sales = lines.filter { it.treatment in SALES }.map { it.netHuf }.sum(Forint.HUF)
        val days =
            start
                .datesUntil(until.plusDays(1))
                .filter(profile::isActiveOn)
                .count()
                .toInt()
        val supplies = lines.filter { it.treatment == VatTreatment.DOMESTIC_SALE }.map { DomesticSupply(it.taxPoint, it.id, it.netHuf) }
        return YearVat(if (days == 0) null else VatYearFigures(year, netVat, sales, days), supplies)
    }

    /** The obligations from a while before [today] to a week after, with their done state. */
    fun deadlines(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): TrackedCalendar = obligations.between(profile, today.minusDays(OVERDUE_LOOKBACK_DAYS), today.plusDays(DEADLINE_LOOKAHEAD_DAYS))

    /**
     * The keys of every obligation done so far since the business started, also those past the
     * reminders' window: a reminder raised then stays open until its obligation is done.
     */
    fun doneObligations(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): Set<String> = obligations.between(profile, profile.businessStart, today.plusDays(DEADLINE_LOOKAHEAD_DAYS)).doneKeys

    /**
     * What only the owner can categorise and holds its returns back until then: incoming money of
     * unknown kind and invoices whose VAT treatment is undecided. An unconfirmed invoice that is
     * classified, an outgoing row without a category, or an invoice that waits for its supply date
     * rather than a category ([supplyDateWaits], an alert of its own) is not among them.
     */
    fun uncategorised(waitingForSupplyDate: List<SupplyDateWait>): Uncategorised {
        val notCategories = waitingForSupplyDate.map { it.invoiceId }.toSet()
        val items =
            bank.uncategorisedCredits().map { "bank:${it.id}" to it.bookedAt.toLocalDate() } +
                invoices.undecidedTreatment().filter { (id, _) -> id !in notCategories }.map { (id, issued) -> "invoice:$id" to issued }
        return Uncategorised(
            count = items.size,
            oldest = items.mapNotNull { it.second }.minOrNull(),
            itemsKey = keyOf(items.map { it.first }),
        )
    }

    /** Invoices whose supply date cannot be determined, oldest first, each with what it waits for. */
    fun supplyDateWaits(): List<SupplyDateWait> = invoiceService.supplyDateWaits()

    /** Names a set of items, so a changed set is told apart from the same one. */
    fun keyOf(items: List<String>): String = contentKey(items.sorted().joinToString(",").toByteArray())

    data class Uncategorised(
        val count: Int,
        val oldest: LocalDate?,
        /** Names the set of items, so a changed set is told apart from the same one. */
        val itemsKey: String,
    )

    /** Months each account with monthly statements has statements covering, by account name. */
    fun uploadedMonths(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): Map<String, Set<YearMonth>> {
        val coverage = bankAccounts.coverage()
        val months =
            generateSequence(YearMonth.from(profile.businessStart)) {
                it.plusMonths(1)
            }.takeWhile { !it.isAfter(YearMonth.from(today)) }.toList()
        return bankAccounts.list().filter { it.statements == StatementCadence.MONTHLY }.associate { account ->
            val covered = coverage[account.id].orEmpty()
            account.name to months.filter { ImportedStatement.coverEvery(covered, DateRange(it.atDay(1), it.atEndOfMonth())) }.toSet()
        }
    }

    /** Quarters each account with quarterly statements has statements covering, by account name. */
    fun uploadedQuarters(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): Map<String, Set<Quarter>> {
        val coverage = bankAccounts.coverage()
        val quarters = generateSequence(Quarter.of(profile.businessStart)) { it.next() }.takeWhile { !it.firstDay.isAfter(today) }.toList()
        return bankAccounts.list().filter { it.statements == StatementCadence.QUARTERLY }.associate { account ->
            val covered = coverage[account.id].orEmpty()
            account.name to quarters.filter { ImportedStatement.coverEvery(covered, DateRange(it.firstDay, it.lastDay)) }.toSet()
        }
    }

    private companion object {
        val SALES = setOf(VatTreatment.DOMESTIC_SALE, VatTreatment.EU_B2B_SERVICE_SALE, VatTreatment.NON_EU_SERVICE_SALE)
        const val OVERDUE_LOOKBACK_DAYS = 30L
        const val DEADLINE_LOOKAHEAD_DAYS = 7L
    }
}
