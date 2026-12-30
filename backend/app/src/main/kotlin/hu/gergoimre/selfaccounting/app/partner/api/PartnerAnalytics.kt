package hu.gergoimre.selfaccounting.app.partner.api

import com.fasterxml.jackson.annotation.JsonFormat
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerMergeRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerRepository
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.UUID

enum class Granularity { MONTH, QUARTER, YEAR }

data class CurrencyFigure(
    val currency: String,
    val invoiceCount: Int,
    @field:Schema(description = "Gross, in the invoices' own currency") val gross: Money,
)

data class TreatmentFigure(
    @field:Schema(description = "Null for lines not classified yet") val vatTreatment: VatTreatment?,
    val invoiceCount: Int,
    val net: Money,
    val vat: Money,
)

/** How a partner pays (sales) or is paid (purchases); days are signed: negative is early. */
data class PaymentFigures(
    val paid: Int,
    val open: Int,
    val openAmount: Money?,
    val overdue: Int,
    val overdueAmount: Money?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val averageDaysLate: BigDecimal?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val medianDaysLate: BigDecimal?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val onTimeShare: BigDecimal?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val averageDaysToPay: BigDecimal?,
    @field:Schema(description = "Invoices without a due date, left out of the lateness figures") val withoutDueDate: Int,
)

/** One direction's figures in HUF; null where the partner has no such invoice with a HUF amount. */
data class DirectionFigures(
    val invoiceCount: Int,
    val net: Money?,
    val vat: Money?,
    val gross: Money?,
    @field:Schema(description = "Purchases: the input VAT times each line's deductible share") val deductibleVat: Money?,
    @field:Schema(description = "Purchases: the reverse-charged services' share of the net")
    @field:JsonFormat(shape = JsonFormat.Shape.STRING)
    val reverseChargeShare: BigDecimal?,
    @field:Schema(description = "The partner's share of all the owner's sales or purchases (net) in the period")
    @field:JsonFormat(shape = JsonFormat.Shape.STRING)
    val shareOfAll: BigDecimal?,
    val byCurrency: List<CurrencyFigure>,
    val byTreatment: List<TreatmentFigure>,
    val payments: PaymentFigures,
)

data class BankFigures(
    @field:Schema(description = "Money received from the partner, per currency") val moneyIn: List<Money>,
    @field:Schema(description = "Money paid to the partner, per currency") val moneyOut: List<Money>,
    @field:Schema(description = "Bank rows with the partner that pay no invoice (an advance, card payments)") val rowsWithoutInvoice: Int,
)

data class SeriesPoint(
    @field:Schema(description = "2026-01, 2026-Q1 or 2026") val period: String,
    val salesNet: Money,
    val purchasesNet: Money,
    val vat: Money,
    val invoiceCount: Int,
)

data class Excluded(
    @field:Schema(description = "Invoices with no HUF amount yet (no exchange rate): left out of the HUF figures, never counted as zero")
    val unconverted: Int,
    val unconvertedInvoiceIds: List<UUID>,
)

data class Quality(
    @field:Schema(description = "Invoices only Claude has read") val unverified: Int,
    val needsReview: Int,
)

data class PartnerAnalytics(
    val partnerId: PartnerId,
    val from: LocalDate,
    val to: LocalDate,
    val granularity: Granularity,
    @field:Schema(description = "Invoices count by their issue date; lateness from the due date") val dateBasis: String,
    val sales: DirectionFigures,
    val purchases: DirectionFigures,
    val bank: BankFigures,
    val quality: Quality,
    val series: List<SeriesPoint>,
    val excluded: Excluded,
    val firstInvoiceDate: LocalDate?,
    val lastInvoiceDate: LocalDate?,
    val lastPaymentDate: LocalDate?,
)

/**
 * A partner's figures over a period, computed on read from the invoice and bank modules' rows (the
 * owner's answer: by issue date; payment delay from the due date). A merged partner's rows count
 * once, under the partner it became part of. Cancelled invoices are left out by the invoice module.
 */
@Service
class PartnerAnalyticsService(
    private val mergeRepo: PartnerMergeRepository,
    private val invoices: PartnerInvoiceFigures,
    private val payments: PartnerPaymentFigures,
    private val cash: PartnerCashSettlements,
    private val clock: Clock,
) {
    fun analytics(
        partner: PartnerId,
        from: LocalDate,
        to: LocalDate,
        granularity: Granularity,
    ): PartnerAnalytics {
        requireRange(from, to)
        val id = mergeRepo.canonical(partner) ?: throw PartnerError.NOT_FOUND.exception("id" to partner)
        val ids = mergeRepo.absorbedInto(id) + id
        val facts = invoices.invoices(ids, from, to)
        val paidOn = paidOn(facts)
        val flows = payments.flows(ids, from, to)
        val today = LocalDate.now(clock)
        val unconverted = facts.filter { it.netHuf == null || it.vatHuf == null || it.grossHuf == null }
        return PartnerAnalytics(
            partnerId = id,
            from = from,
            to = to,
            granularity = granularity,
            dateBasis = "ISSUE_DATE",
            sales = direction(facts, TradeDirection.SALE, paidOn, today, from, to),
            purchases = direction(facts, TradeDirection.PURCHASE, paidOn, today, from, to),
            bank =
                BankFigures(
                    moneyIn = perCurrency(flows.map { it.amount }.filter { it.isPositive }),
                    moneyOut = perCurrency(flows.map { it.amount }.filter { it.isNegative }.map { -it }),
                    rowsWithoutInvoice = flows.count { it.invoiceId == null },
                ),
            quality = Quality(facts.count { it.unverified }, facts.count { it.needsReview }),
            series = series(facts, from, to, granularity),
            excluded = Excluded(unconverted.size, unconverted.map { it.id }),
            firstInvoiceDate = facts.minOfOrNull { it.issueDate },
            lastInvoiceDate = facts.maxOfOrNull { it.issueDate },
            lastPaymentDate = (paidOn.values + flows.map { it.bookedOn }).maxOrNull(),
        )
    }

    /** The day each invoice was paid: its last linked bank row, or its last cash payment when bank and cash pay it together. */
    private fun paidOn(facts: List<PartnerInvoiceFacts>): Map<UUID, LocalDate> {
        val byBank = payments.paidOn(facts.map { it.id }.toSet())
        val inCash = cash.settledInCashOn(facts.map { it.id }.toSet())
        return (byBank.keys + inCash.keys).associateWith { id -> listOfNotNull(byBank[id], inCash[id]).max() }
    }

    /** At most [MAX_YEARS] years, the end not before the start: the figures are computed on read. */
    private fun requireRange(
        from: LocalDate,
        to: LocalDate,
    ) {
        if (to < from) throw PartnerError.RANGE_INVALID.exception("from" to from, "to" to to)
        if (from.plusYears(MAX_YEARS) < to) throw PartnerError.RANGE_TOO_LONG.exception("years" to MAX_YEARS)
    }

    private fun direction(
        all: List<PartnerInvoiceFacts>,
        direction: TradeDirection,
        paidOn: Map<UUID, LocalDate>,
        today: LocalDate,
        from: LocalDate,
        to: LocalDate,
    ): DirectionFigures {
        val facts = all.filter { it.direction == direction }
        val converted = facts.filter { it.netHuf != null && it.vatHuf != null && it.grossHuf != null }
        val net = sum(converted.mapNotNull { it.netHuf })
        val lines = converted.flatMap { it.lines }
        val purchase = direction == TradeDirection.PURCHASE
        val lineNet = sum(lines.mapNotNull { it.netHuf })
        val reverseCharged = sum(lines.filter { it.vatTreatment in REVERSE_CHARGED }.mapNotNull { it.netHuf })
        val allNet = invoices.totalNet(direction, from, to)
        return DirectionFigures(
            invoiceCount = facts.size,
            net = net,
            vat = sum(converted.mapNotNull { it.vatHuf }),
            gross = sum(converted.mapNotNull { it.grossHuf }),
            deductibleVat =
                if (purchase) {
                    sum(
                        lines.filter { it.vatTreatment == VatTreatment.DOMESTIC_PURCHASE }.mapNotNull { l ->
                            l.vatHuf?.times(l.deductibleShare)
                        },
                    )
                } else {
                    null
                },
            reverseChargeShare = if (purchase) ratio(reverseCharged ?: lineNet?.let { Forint.ZERO }, lineNet) else null,
            shareOfAll = ratio(net, allNet),
            byCurrency =
                facts
                    .filter { it.gross != null }
                    .groupBy { checkNotNull(it.gross).currency.code }
                    .map { (code, list) -> CurrencyFigure(code, list.size, list.mapNotNull { it.gross }.reduce(Money::plus)) }
                    .sortedBy { it.currency },
            byTreatment =
                converted
                    .flatMap { f -> f.lines.map { f.id to it } }
                    .groupBy { it.second.vatTreatment }
                    .map { (treatment, pairs) ->
                        TreatmentFigure(
                            treatment,
                            pairs.map { it.first }.distinct().size,
                            sum(pairs.mapNotNull { it.second.netHuf }) ?: Forint.ZERO,
                            sum(pairs.mapNotNull { it.second.vatHuf }) ?: Forint.ZERO,
                        )
                    }.sortedBy { it.vatTreatment?.name.orEmpty() },
            payments = payments(facts, paidOn, today),
        )
    }

    private fun payments(
        facts: List<PartnerInvoiceFacts>,
        paidOn: Map<UUID, LocalDate>,
        today: LocalDate,
    ): PaymentFigures {
        val paid = facts.filter { it.id in paidOn }
        val open = facts.filter { it.id !in paidOn }
        val overdue = open.filter { it.dueDate != null && it.dueDate < today }
        val late = paid.mapNotNull { f -> f.dueDate?.let { ChronoUnit.DAYS.between(it, checkNotNull(paidOn[f.id])) } }
        val toPay = paid.map { f -> ChronoUnit.DAYS.between(f.issueDate, checkNotNull(paidOn[f.id])) }
        return PaymentFigures(
            paid = paid.size,
            open = open.size,
            openAmount = sum(open.mapNotNull { it.grossHuf }),
            overdue = overdue.size,
            overdueAmount = sum(overdue.mapNotNull { it.grossHuf }),
            averageDaysLate = average(late),
            medianDaysLate = median(late),
            onTimeShare = if (late.isEmpty()) null else ratio(late.count { it <= 0 }.toBigDecimal(), late.size.toBigDecimal()),
            averageDaysToPay = average(toPay),
            withoutDueDate = facts.count { it.dueDate == null },
        )
    }

    private fun series(
        facts: List<PartnerInvoiceFacts>,
        from: LocalDate,
        to: LocalDate,
        granularity: Granularity,
    ): List<SeriesPoint> {
        val byPeriod = facts.groupBy { period(it.issueDate, granularity) }
        val periods = generateSequence(YearMonth.from(from)) { it.plusMonths(1) }.takeWhile { !it.isAfter(YearMonth.from(to)) }
        return periods
            .map { period(it.atDay(1), granularity) }
            .distinct()
            .map { label ->
                val list = byPeriod[label].orEmpty()
                val converted = list.filter { it.netHuf != null && it.vatHuf != null }
                SeriesPoint(
                    period = label,
                    salesNet = sum(converted.filter { it.direction == TradeDirection.SALE }.mapNotNull { it.netHuf }) ?: Forint.ZERO,
                    purchasesNet =
                        sum(
                            converted.filter { it.direction == TradeDirection.PURCHASE }.mapNotNull { it.netHuf },
                        ) ?: Forint.ZERO,
                    vat = sum(converted.mapNotNull { it.vatHuf }) ?: Forint.ZERO,
                    invoiceCount = list.size,
                )
            }.toList()
    }

    private fun period(
        date: LocalDate,
        granularity: Granularity,
    ): String =
        when (granularity) {
            Granularity.MONTH -> YearMonth.from(date).toString()
            Granularity.QUARTER -> "${date.year}-Q${(date.monthValue - 1) / MONTHS_PER_QUARTER + 1}"
            Granularity.YEAR -> date.year.toString()
        }

    private fun sum(amounts: List<Money>): Money? = amounts.takeIf { it.isNotEmpty() }?.reduce(Money::plus)

    private fun perCurrency(amounts: List<Money>): List<Money> =
        amounts
            .groupBy { it.currency.code }
            .toSortedMap()
            .map { (_, list) -> list.reduce(Money::plus) }

    private fun ratio(
        part: Money?,
        whole: Money?,
    ): BigDecimal? = if (part == null || whole == null) null else ratio(part.amount, whole.amount)

    private fun ratio(
        part: BigDecimal,
        whole: BigDecimal,
    ): BigDecimal? = if (whole.signum() == 0) null else part.divide(whole, RATIO_SCALE, RoundingMode.HALF_UP)

    private fun average(days: List<Long>): BigDecimal? =
        if (days.isEmpty()) null else days.sum().toBigDecimal().divide(days.size.toBigDecimal(), DAYS_SCALE, RoundingMode.HALF_UP)

    private fun median(days: List<Long>): BigDecimal? {
        if (days.isEmpty()) return null
        val sorted = days.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle].toBigDecimal()
        } else {
            (sorted[middle - 1] + sorted[middle]).toBigDecimal().divide(BigDecimal.TWO, DAYS_SCALE, RoundingMode.HALF_UP)
        }
    }

    private companion object {
        const val MAX_YEARS = 5L
        const val RATIO_SCALE = 4
        const val DAYS_SCALE = 1
        const val MONTHS_PER_QUARTER = 3
        val REVERSE_CHARGED = setOf(VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.NON_EU_SERVICE_PURCHASE)
    }
}
