package hu.gergoimre.selfaccounting.core.signals

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.TextList
import hu.gergoimre.selfaccounting.core.calendar.Obligation
import hu.gergoimre.selfaccounting.core.calendar.adjective
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.reserve.TaxReserve
import hu.gergoimre.selfaccounting.core.rules.ProvisionalInputs
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.Sourced
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.yearchange.VatFrequencyRules
import hu.gergoimre.selfaccounting.core.yearchange.VatYearFigures
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.Year
import java.time.YearMonth
import java.time.temporal.ChronoUnit

enum class Severity { INFO, WARNING, CRITICAL }

/**
 * Something the owner should know. [dedupeKey] stays the same while the situation does, so the app
 * raises it once and raises it again only when it gets worse (a new level, a new period).
 *
 * [message] is the English text; the owner sees the catalog entry `signal.<key>` rendered with
 * [params] (see [hu.gergoimre.selfaccounting.core.MessageCatalog]). [key] differs from [code] only for
 * differently worded variants, e.g. `ATALANY_CAP_USAGE.exceeded`. [data] is for the app, not for display.
 * [details] are the lines under the message, one per item it counts.
 */
data class Signal(
    val code: String,
    val severity: Severity,
    val message: String,
    val data: Map<String, String>,
    val dedupeKey: String,
    val params: Map<String, String> = emptyMap(),
    val key: String = code,
    val details: List<Text> = emptyList(),
) {
    /**
     * About a state that lasts and changes (the reserve, the items waiting for a category), not an
     * event: the app keeps one open alert per [code] in step with it and closes that alert once the
     * signal is gone, instead of raising one per [dedupeKey].
     */
    val current: Boolean get() = code in Signals.CURRENT

    /**
     * For a [current] signal whose [dedupeKey] differs from the open alert's: whether it is news (a
     * new alert the owner is told about) rather than the open alert's new wording. [open] is that
     * alert's [params]. For a count of items waiting, more or as many is news, fewer is not; anything
     * else, such as a new quarter's reserve, is news.
     */
    fun isNewsAgainst(open: Map<String, String>): Boolean = code !in Signals.COUNTED || count(params) >= count(open)

    private fun count(params: Map<String, String>) = params["count"]?.toIntOrNull() ?: 0

    companion object {
        const val CATALOG_PREFIX = "signal."
    }
}

/** A [Signal] from a `signal.<key>` text; its code is the key up to the first dot. */
private fun signal(
    severity: Severity,
    text: Text,
    data: Map<String, String>,
    dedupeKey: String,
): Signal {
    require(text.key.startsWith(Signal.CATALOG_PREFIX)) { "Not a signal text: ${text.key}" }
    val key = text.key.removePrefix(Signal.CATALOG_PREFIX)
    return Signal(key.substringBefore('.'), severity, text.english, data, dedupeKey, text.params, key)
}

/** One domestic supply (Áfa tv. 2. § a)) for the alanyi adómentesség limit, without the 188. § (3) items. */
data class DomesticSupply(val date: LocalDate, val reference: String, val consideration: Money)

/**
 * Pure signal rules: each function takes year-to-date figures and returns zero or more signals.
 * None reads a clock or storage; [today] is always passed in.
 */
class Signals(private val ruleBook: RuleBook) {

    /**
     * Átalány revenue against the cap pro-rated by active days (Szja tv. 50. §), at 50/80/95/100%.
     * [proRatedCap] is `AtalanyYearResult.revenueCap`.
     */
    fun atalanyCapUsage(year: Int, revenueYearToDate: Money, proRatedCap: Money): List<Signal> {
        if (!proRatedCap.isPositive) return emptyList()
        val ratio = revenueYearToDate.ratioTo(proRatedCap, RATIO_SCALE, RoundingMode.DOWN)
        val exceeded = revenueYearToDate > proRatedCap
        val level = when {
            exceeded -> FULL_PERCENT
            else -> CAP_LEVELS.lastOrNull { ratio >= BigDecimal(it).movePointLeft(2) } ?: return emptyList()
        }
        val percent = ratio.movePointRight(2).setScale(0, RoundingMode.DOWN)
        val reached = Template(
            "signal.ATALANY_CAP_USAGE.reached",
            "You have reached {percent}% of the {year} flat-rate revenue cap ({revenue#huf} / {cap#huf})",
        )
        val params = listOf<Pair<String, Any>>("year" to year, "percent" to percent, "revenue" to revenueYearToDate, "cap" to proRatedCap)
        val (severity, message) = when {
            exceeded -> Severity.CRITICAL to Template(
                "signal.ATALANY_CAP_USAGE.exceeded",
                "You have exceeded the {year} flat-rate revenue cap ({cap#huf}): " +
                    "flat-rate taxation is lost for the whole year, an accountant is needed",
            ).text("year" to year, "cap" to proRatedCap)
            level >= CRITICAL_PERCENT -> Severity.CRITICAL to reached.text(params)
            level >= WARNING_PERCENT -> Severity.WARNING to reached.text(params)
            else -> Severity.INFO to Template(
                "signal.ATALANY_CAP_USAGE.info",
                "You are at {percent}% of the {year} flat-rate revenue cap ({revenue#huf} / {cap#huf})",
            ).text(params)
        }
        return listOf(
            signal(
                severity,
                message,
                mapOf(
                    "year" to "$year",
                    "revenue" to revenueYearToDate.amount.toPlainString(),
                    "cap" to proRatedCap.amount.toPlainString(),
                    "level" to "$level",
                ),
                "ATALANY_CAP_USAGE:$year:$level",
            ),
        )
    }

    /** The tax-free part (half the yearly minimum wage) is used up: from now on revenue carries SZJA and contributions. */
    fun taxFreePartUsedUp(year: Int, revenueLeftTaxFree: Money): List<Signal> {
        if (revenueLeftTaxFree.isPositive) return emptyList()
        val taxFree = ruleBook.forYear(year).taxFreeIncome
        return listOf(
            signal(
                Severity.INFO,
                Template(
                    "signal.TAX_FREE_PART_USED_UP",
                    "The {year} tax-free income part ({taxFree#huf}) is used up: " +
                        "from now on personal income tax (SZJA) advance, social security contribution (TB) and social contribution " +
                            "tax (szocho) are payable on all revenue",
                ).text("year" to year, "taxFree" to taxFree.value),
                mapOf("year" to "$year", "taxFreeIncome" to taxFree.value.amount.toPlainString()),
                "TAX_FREE_PART_USED_UP:$year",
            ),
        )
    }

    /**
     * Alanyi adómentesség limit (Áfa tv. 188. § (2)) at 80/95/100%. Above 100% the exemption ends
     * (191. § (1) c)) already for the supply that crosses the limit (191. § (2)), the exit is reported
     * within the change-notification deadline (192. § (2)), and the exemption cannot be chosen again
     * until the end of the second year after (191. § (3)).
     *
     * [registeredOn] is the registration day when the exemption was chosen at registration in [year]:
     * then the limit is pro-rated by days (189. §); the law says "időarányosan" without the unit.
     */
    fun vatExemptionLimit(year: Int, supplies: List<DomesticSupply>, registeredOn: LocalDate? = null): List<Signal> {
        val rules = ruleBook.forYear(year)
        val proRated = registeredOn != null && registeredOn.year == year && registeredOn.dayOfYear > 1
        val limit = exemptionLimit(rules.vatSmallBusinessExemptionThreshold.value, year, registeredOn.takeIf { proRated })
        val ordered = supplies.filter { it.date.year == year }.sortedWith(compareBy({ it.date }, { it.reference }))
        val cumulative = ordered.fold(Forint.ZERO) { total, supply -> total + supply.consideration }
        val data = mutableMapOf(
            "year" to "$year",
            "supplies" to cumulative.amount.toPlainString(),
            "limit" to limit.amount.toPlainString(),
            "proRated" to "$proRated",
        )
        val crossing = firstCrossing(ordered, limit)
        if (crossing != null) return listOf(exemptionLimitExceeded(rules.vatExemptionExitNoticeDays, year, limit, proRated, crossing, data))
        val ratio = if (limit.isPositive) cumulative.ratioTo(limit, RATIO_SCALE, RoundingMode.DOWN) else BigDecimal.ONE
        val level = AAM_LEVELS.lastOrNull { ratio >= BigDecimal(it).movePointLeft(2) } ?: return emptyList()
        data["level"] = "$level"
        val severity = if (level >= CRITICAL_PERCENT) Severity.CRITICAL else Severity.WARNING
        val template = if (proRated) {
            Template(
                "signal.VAT_EXEMPTION_LIMIT_USAGE.proRated",
                "You have reached {percent}% of the {year} small business VAT exemption limit ({supplies#huf} / {limit#huf}) " +
                    "(limit pro-rated for the year of registration, VAT Act § 189; " +
                    "pro-rating by days is an interpretation, check it); " +
                    "VAT must be charged from the invoice that crosses the limit",
            )
        } else {
            Template(
                "signal.VAT_EXEMPTION_LIMIT_USAGE",
                "You have reached {percent}% of the {year} small business VAT exemption limit ({supplies#huf} / {limit#huf}); " +
                    "VAT must be charged from the invoice that crosses the limit",
            )
        }
        val message = template.text(
            "percent" to ratio.movePointRight(2).setScale(0, RoundingMode.DOWN),
            "year" to year,
            "supplies" to cumulative,
            "limit" to limit,
        )
        return listOf(signal(severity, message, data, "VAT_EXEMPTION_LIMIT:$year:$level"))
    }

    /** The yearly limit, pro-rated by days from [registeredOn] when the exemption was chosen at registration (189. §). */
    private fun exemptionLimit(fullLimit: Money, year: Int, registeredOn: LocalDate?): Money {
        if (registeredOn == null) return fullLimit
        val days = Year.of(year).length() - registeredOn.dayOfYear + 1
        return (fullLimit * days).div(Year.of(year).length(), 0, RoundingMode.DOWN)
    }

    /** The supply that takes the running total above [limit]: the exemption ends with it (191. § (2)). */
    private fun firstCrossing(ordered: List<DomesticSupply>, limit: Money): DomesticSupply? {
        var cumulative = Forint.ZERO
        return ordered.firstOrNull { supply ->
            cumulative += supply.consideration
            cumulative > limit
        }
    }

    private fun exemptionLimitExceeded(
        noticeDays: Sourced<Int>,
        year: Int,
        limit: Money,
        proRated: Boolean,
        crossing: DomesticSupply,
        data: MutableMap<String, String>,
    ): Signal {
        val noticeDeadline = ruleBook.workingDays.deadline(crossing.date.plusDays(noticeDays.value.toLong()))
        data += mapOf(
            "crossingReference" to crossing.reference,
            "crossingDate" to "${crossing.date}",
            "noticeDeadline" to "$noticeDeadline",
        )
        val params = mutableListOf<Pair<String, Any>>(
            "limit" to limit,
            "invoice" to crossing.reference,
            "date" to crossing.date,
            "noticeDeadline" to noticeDeadline,
            "lockedUntil" to year + 2,
        )
        if (noticeDays.isProvisional) params += listOf("noticeDays" to noticeDays.value)
        val template = SignalWordings.exemptionLimitExceededTemplate(proRated, noticeDays.isProvisional)
        return signal(Severity.CRITICAL, template.text(params), data, "VAT_EXEMPTION_LIMIT:$year:$FULL_PERCENT")
    }

    /**
     * VAT frequency outlook. The year-to-date figures may force a switch now (Art. 2. melléklet
     * I. B) 3.1.4–3.1.6); [lastYear]'s figures fix the frequency of next year (3.1.2–3.1.3, read two
     * years back); this year's, projected to the full year, give the year after.
     */
    fun vatFrequencyOutlook(
        profile: TaxpayerProfile,
        today: LocalDate,
        currentFrequency: VatFilingFrequency,
        yearToDate: VatYearFigures,
        lastYear: VatYearFigures?,
    ): List<Signal> {
        val year = today.year
        require(yearToDate.year == year) { "yearToDate is for ${yearToDate.year}, today is in $year" }
        val rules = ruleBook.forYear(year)
        val signals = mutableListOf<Signal>()
        val hasEu = profile.hasEuVatNumberOn(today)
        VatFrequencyRules.inYearSwitch(currentFrequency, rules, yearToDate.netVat, yearToDate.sales, hasEu)?.let { switch ->
            signals += signal(
                Severity.CRITICAL,
                Template("signal.VAT_FREQUENCY_SWITCH_NOW", "{reason} ({legalBasis}). Record the new frequency in the profile.")
                    .text("reason" to switch.reason, "legalBasis" to switch.legalBasis),
                mapOf("year" to "$year", "from" to currentFrequency.name, "to" to "${switch.frequency}"),
                "VAT_FREQUENCY_SWITCH_NOW:$year:${switch.frequency}",
            )
        }
        val outlookRules = if (ruleBook.has(year + 1)) ruleBook.forYear(year + 1) else rules
        val nextYear = VatFrequencyRules.forYear(year + 1, outlookRules, profile.businessStart.year, lastYear, hasEu)
        val elapsed = ChronoUnit.DAYS.between(maxOf(LocalDate.of(year, 1, 1), profile.businessStart), today).toInt() + 1
        val projection = yearToDate.copy(registeredDays = elapsed.coerceIn(1, Year.of(year).length()))
        val yearAfter = VatFrequencyRules.forYear(year + 2, outlookRules, profile.businessStart.year, projection, hasEu)
        val nextFrequency = nextYear.frequency
        val afterFrequency = yearAfter.frequency
        val template = SignalWordings.frequencyOutlookTemplate(nextFrequency != null, afterFrequency != null)
        val params = mutableListOf<Pair<String, Any>>("year" to year + 1, "reason" to nextYear.reason)
        if (nextFrequency != null) params += listOf("frequency" to nextFrequency.adjective(), "legalBasis" to nextYear.legalBasis)
        if (afterFrequency != null) {
            params += listOf("afterFrequency" to afterFrequency.adjective(), "afterYear" to year + 2, "afterBasis" to yearAfter.legalBasis)
        }
        signals += signal(
            if (nextFrequency == null) Severity.WARNING else Severity.INFO,
            template.text(params),
            mapOf(
                "year" to "${year + 1}",
                "frequency" to "${nextFrequency ?: "UNKNOWN"}",
                "yearAfter" to "${yearAfter.frequency ?: "UNKNOWN"}",
            ),
            "VAT_FREQUENCY_OUTLOOK:${year + 1}:${nextFrequency ?: "UNKNOWN"}:${yearAfter.frequency ?: "UNKNOWN"}",
        )
        return signals
    }

    /**
     * How much to keep aside: the [TaxReserve] the dashboard shows, worded. [Signal.current]: the open
     * alert follows the figure; a new quarter is a new alert.
     */
    fun reserve(reserve: TaxReserve): List<Signal> {
        val params = mutableListOf<Pair<String, Any>>(
            "total" to reserve.total,
            "unpaid" to reserve.unpaidReturns,
            "vat" to reserve.vatSoFar,
            "szja" to reserve.personalIncomeTax,
            "tb" to reserve.socialSecurity,
            "szocho" to reserve.socialContributionTax,
            "hipa" to reserve.localBusinessTax,
            "quarter" to reserve.quarter,
        )
        if (reserve.blocked) params += "issues" to TextList(reserve.blockingIssues.map { it.asText() })
        return listOf(
            signal(
                if (reserve.blocked) Severity.WARNING else Severity.INFO,
                SignalWordings.reserveTemplate(reserve.blocked, reserve.provisional).text(params),
                mapOf(
                    "total" to reserve.total.amount.toPlainString(),
                    "unpaidReturns" to reserve.unpaidReturns.amount.toPlainString(),
                    "vat" to reserve.vatSoFar.amount.toPlainString(),
                    "personalIncomeTax" to reserve.personalIncomeTax.amount.toPlainString(),
                    "socialSecurity" to reserve.socialSecurity.amount.toPlainString(),
                    "socialContributionTax" to reserve.socialContributionTax.amount.toPlainString(),
                    "localBusinessTax" to reserve.localBusinessTax.amount.toPlainString(),
                    "quarter" to "${reserve.quarter}",
                ),
                "$RESERVE_RECOMMENDATION:${reserve.quarter}",
            ),
        )
    }

    /** Rule values of [year] that are not yet confirmed, which every result built on them inherits. */
    fun provisionalRulesInUse(year: Int): List<Signal> {
        if (!ruleBook.has(year)) {
            return listOf(
                signal(
                    Severity.CRITICAL,
                    Template("signal.RULES_MISSING", "No rule book for {year}: the calculations of {year} cannot run").text("year" to year),
                    mapOf("year" to "$year"),
                    "RULES_MISSING:$year",
                ),
            )
        }
        val rules = ruleBook.forYear(year)
        val calendar = rules.workCalendar
        val open = rules.provisionalInputs() + listOfNotNull(
            if (calendar.extraRestDays.isProvisional || calendar.workingSaturdays.isProvisional || calendar.fixedHolidays.isProvisional) {
                "workCalendar (${calendar.extraRestDays.source})"
            } else {
                null
            },
        )
        if (open.isEmpty()) return emptyList()
        return listOf(
            signal(
                Severity.WARNING,
                Template(
                    "signal.PROVISIONAL_RULES_IN_USE",
                    "In {year} we compute with provisional rules, so the returns need approval: {rules}",
                ).text("year" to year, "rules" to TextList(open.map(ProvisionalInputs::label))),
                mapOf("year" to "$year", "count" to "${open.size}"),
                "PROVISIONAL_RULES_IN_USE:$year:${open.sorted().joinToString("|").hashCode()}",
            ),
        )
    }

    /**
     * Reminders at 7, 3 and 1 days before, on the day and after the deadline (docs/app-terv.md). An
     * owner task is one level milder than a legal deadline.
     */
    fun deadlines(obligations: List<Obligation>, doneKeys: Set<String>, today: LocalDate): List<Signal> =
        obligations.filter { it.key !in doneKeys }.mapNotNull { obligation ->
            val daysLeft = ChronoUnit.DAYS.between(today, obligation.deadline)
            val (step, severity) = when {
                daysLeft < 0 -> "OVERDUE" to Severity.CRITICAL
                daysLeft == 0L -> "0" to Severity.CRITICAL
                daysLeft == 1L -> "1" to Severity.WARNING
                daysLeft <= REMINDER_DAYS_SHORT -> "$REMINDER_DAYS_SHORT" to Severity.WARNING
                daysLeft <= REMINDER_DAYS_LONG -> "$REMINDER_DAYS_LONG" to Severity.INFO
                else -> return@mapNotNull null
            }
            val adjusted = if (obligation.ownerTask) Severity.entries[maxOf(0, severity.ordinal - 1)] else severity
            val range = listOf<Pair<String, Any>>(
                "kind" to obligation.kind.label,
                "from" to obligation.period.start,
                "to" to obligation.period.end.toString(),
            )
            val what = obligation.formCode
                ?.let { Template("deadline.what", "{kind} (form {form}), {from}..{to}").text(range + ("form" to it)) }
                ?: Template("deadline.what.noForm", "{kind}, {from}..{to}").text(range)
            val condition = obligation.requirement.condition
            signal(
                adjusted,
                SignalWordings.deadlineTemplate(daysLeft, condition != null, obligation.provisional).text(
                    listOfNotNull(
                        "what" to what,
                        "deadline" to obligation.deadline,
                        condition?.let { "condition" to it.description },
                    ),
                ),
                mapOf("obligation" to obligation.key, "deadline" to "${obligation.deadline}", "daysLeft" to "$daysLeft"),
                "$DEADLINE_KEY_PREFIX${obligation.key}:$step",
            )
        }

    /**
     * A month whose statement is still missing after the 3rd of the next month ("hónap 1–3.",
     * docs/app-terv.md), for each month the business was active.
     */
    fun missingBankStatements(profile: TaxpayerProfile, account: String, uploadedMonths: Set<YearMonth>, today: LocalDate): List<Signal> {
        val first = YearMonth.from(profile.businessStart)
        val lastActive = profile.businessEnd?.let { YearMonth.from(it) }
        return generateSequence(first) { it.plusMonths(1) }
            .takeWhile { it.plusMonths(1).atDay(STATEMENT_GRACE_DAY).isBefore(today) && (lastActive == null || !it.isAfter(lastActive)) }
            .filter { it !in uploadedMonths }
            .map { month ->
                signal(
                    Severity.WARNING,
                    Template(
                        "signal.BANK_STATEMENT_MISSING",
                        "The {month} statement of {account} is missing: " +
                            "upload it, the monthly reconciliation is not complete without it",
                    ).text("account" to account, "month" to month),
                    mapOf("account" to account, "month" to "$month"),
                    "BANK_STATEMENT_MISSING:$account:$month",
                )
            }
            .toList()
    }

    /**
     * For an account with quarterly statements (BinX), a quarter whose export is still missing after the
     * 5th of the month after it, when its reminder has stopped asking, for each quarter the business was active.
     */
    fun missingQuarterlyStatements(
        profile: TaxpayerProfile,
        account: String,
        uploadedQuarters: Set<Quarter>,
        today: LocalDate,
    ): List<Signal> {
        val lastActive = profile.businessEnd?.let { Quarter.of(it) }
        val asked = { quarter: Quarter -> quarter.next().firstDay.plusDays(QUARTERLY_STATEMENT_GRACE_DAYS).isBefore(today) }
        return generateSequence(Quarter.of(profile.businessStart)) { it.next() }
            .takeWhile { asked(it) && (lastActive == null || it <= lastActive) }
            .filter { it !in uploadedQuarters }
            .map { quarter ->
                signal(
                    Severity.WARNING,
                    Template(
                        "signal.BANK_STATEMENT_MISSING_QUARTER",
                        "The {quarter} export of {account} is missing: " +
                            "upload it, the quarter's reconciliation is not complete without it",
                    ).text("account" to account, "quarter" to quarter),
                    mapOf("account" to account, "quarter" to "$quarter"),
                    "BANK_STATEMENT_MISSING:$account:$quarter",
                )
            }
            .toList()
    }

    /**
     * Items only the owner can categorise, which hold their returns back until then: invoices whose VAT
     * treatment is not decided and incoming money of unknown kind. [itemsKey] names the set of items.
     * [Signal.current]: the open alert follows the set, a new alert only when no fewer items wait.
     */
    fun uncategorisedItems(
        count: Int,
        oldest: LocalDate?,
        itemsKey: String,
    ): List<Signal> {
        if (count <= 0) return emptyList()
        return listOf(
            signal(
                Severity.WARNING,
                if (oldest == null) {
                    Template(
                        "signal.UNCATEGORISED_ITEMS",
                        "{count} {count|item waits|items wait} for a category: the returns they belong to wait for them",
                    ).text("count" to count)
                } else {
                    Template(
                        "signal.UNCATEGORISED_ITEMS.withOldest",
                        "{count} {count|item waits|items wait} for a category, the oldest from " +
                            "{oldest}: the returns they belong to wait for them",
                    ).text("count" to count, "oldest" to oldest)
                },
                mapOf("count" to "$count", "oldest" to "${oldest ?: ""}"),
                "$UNCATEGORISED_ITEMS:$count:$itemsKey",
            ),
        )
    }

    /**
     * Invoices whose supply date cannot be determined (core SupplyDates): each holds back every VAT
     * return it may belong to until the owner answers, on its page, what [missing] names. [missing]:
     * per invoice id, the issue saying what it waits for, in the order to show them; [itemsKey] names
     * the set of invoices.
     */
    fun supplyDatesMissing(
        missing: List<Pair<String, Text>>,
        itemsKey: String,
    ): List<Signal> {
        if (missing.isEmpty()) return emptyList()
        val text =
            Template(
                "signal.SUPPLY_DATE_MISSING",
                "Invoices without a supply date: {count}. The VAT returns they may belong to wait for them; on each " +
                    "invoice's page, answer the question under Supply date",
            ).text("count" to missing.size)
        val data = mapOf("count" to "${missing.size}", "invoiceIds" to missing.joinToString(",") { it.first })
        val alert = signal(Severity.WARNING, text, data, "$SUPPLY_DATE_MISSING:${missing.size}:$itemsKey")
        return listOf(alert.copy(details = missing.map { it.second }))
    }

    companion object {
        /** The code of [reserve]. */
        const val RESERVE_RECOMMENDATION = "RESERVE_RECOMMENDATION"

        /** The code of [uncategorisedItems]. */
        const val UNCATEGORISED_ITEMS = "UNCATEGORISED_ITEMS"

        /** The code of [supplyDatesMissing]. */
        const val SUPPLY_DATE_MISSING = "SUPPLY_DATE_MISSING"

        /** The codes of the [Signal.current] signals: states the open alert follows, not events. */
        val CURRENT = setOf(RESERVE_RECOMMENDATION, UNCATEGORISED_ITEMS, SUPPLY_DATE_MISSING)

        /** How the dedupe keys of [deadlines]' reminders start: `DEADLINE:<obligation key>:<step>`. */
        const val DEADLINE_KEY_PREFIX = "DEADLINE:"

        /** The obligation a [deadlines] reminder's dedupe key is about; null for another signal's key. */
        fun deadlineObligation(dedupeKey: String): String? =
            dedupeKey.takeIf { it.startsWith(DEADLINE_KEY_PREFIX) }?.removePrefix(DEADLINE_KEY_PREFIX)?.substringBeforeLast(':')

        /** The [CURRENT] codes that count items waiting: fewer of them is no news ([Signal.isNewsAgainst]). */
        val COUNTED = setOf(UNCATEGORISED_ITEMS, SUPPLY_DATE_MISSING)
        private val CAP_LEVELS = listOf(50, 80, 95)
        private val AAM_LEVELS = listOf(80, 95)
        private const val STATEMENT_GRACE_DAY = 3

        /** The quarterly reminder asks on the 1st–5th of the month after the quarter. */
        private const val QUARTERLY_STATEMENT_GRACE_DAYS = 4L

        /** Decimal places of a usage ratio before it is shown as a whole percent. */
        private const val RATIO_SCALE = 4
        private const val FULL_PERCENT = 100
        private const val WARNING_PERCENT = 80
        private const val CRITICAL_PERCENT = 95

        /** Reminder steps before a deadline besides the day before (docs/app-terv.md). */
        private const val REMINDER_DAYS_SHORT = 3
        private const val REMINDER_DAYS_LONG = 7
    }
}

/** The wording variants of the signals, picked by the facts that decide which one applies. */
private object SignalWordings {
    fun exemptionLimitExceededTemplate(proRated: Boolean, provisionalNotice: Boolean): Template = when {
        proRated && provisionalNotice -> Template(
            "signal.VAT_EXEMPTION_LIMIT_EXCEEDED.proRatedProvisionalNotice",
            "You have exceeded the small business VAT exemption limit ({limit#huf}) " +
                "(limit pro-rated for the year of registration, VAT Act § 189; " +
                "pro-rating by days is an interpretation, check it): " +
                "VAT must be charged from invoice {invoice} ({date}) on, " +
                "that one included (VAT Act § 191 (2)). Report the end of the exemption to NAV by {noticeDeadline} " +
                "(the {noticeDays}-day deadline is not final). " +
                "You cannot choose small business VAT exemption again until the end of {lockedUntil}.",
        )
        proRated -> Template(
            "signal.VAT_EXEMPTION_LIMIT_EXCEEDED.proRated",
            "You have exceeded the small business VAT exemption limit ({limit#huf}) " +
                "(limit pro-rated for the year of registration, VAT Act § 189; " +
                "pro-rating by days is an interpretation, check it): " +
                "VAT must be charged from invoice {invoice} ({date}) on, " +
                "that one included (VAT Act § 191 (2)). Report the end of the exemption to NAV by {noticeDeadline}. " +
                "You cannot choose small business VAT exemption again until the end of {lockedUntil}.",
        )
        provisionalNotice -> Template(
            "signal.VAT_EXEMPTION_LIMIT_EXCEEDED.provisionalNotice",
            "You have exceeded the small business VAT exemption limit ({limit#huf}): " +
                "VAT must be charged from invoice {invoice} ({date}) on, " +
                "that one included (VAT Act § 191 (2)). Report the end of the exemption to NAV by {noticeDeadline} " +
                "(the {noticeDays}-day deadline is not final). " +
                "You cannot choose small business VAT exemption again until the end of {lockedUntil}.",
        )
        else -> Template(
            "signal.VAT_EXEMPTION_LIMIT_EXCEEDED",
            "You have exceeded the small business VAT exemption limit ({limit#huf}): " +
                "VAT must be charged from invoice {invoice} ({date}) on, " +
                "that one included (VAT Act § 191 (2)). Report the end of the exemption to NAV by {noticeDeadline}. " +
                "You cannot choose small business VAT exemption again until the end of {lockedUntil}.",
        )
    }

    fun frequencyOutlookTemplate(nextKnown: Boolean, afterKnown: Boolean): Template = when {
        !nextKnown && !afterKnown -> Template(
            "signal.VAT_FREQUENCY_OUTLOOK.unknown",
            "The VAT filing frequency for {year} cannot be determined: {reason}.",
        )
        !nextKnown -> Template(
            "signal.VAT_FREQUENCY_OUTLOOK.unknownThenKnown",
            "The VAT filing frequency for {year} cannot be determined: {reason}. " +
                "At the current pace you will be a {afterFrequency} filer in {afterYear} ({afterBasis}).",
        )
        !afterKnown -> Template(
            "signal.VAT_FREQUENCY_OUTLOOK.known",
            "In {year} you will probably be a {frequency} VAT filer ({reason}; {legalBasis}).",
        )
        else -> Template(
            "signal.VAT_FREQUENCY_OUTLOOK.knownThenKnown",
            "In {year} you will probably be a {frequency} VAT filer ({reason}; {legalBasis}). " +
                "At the current pace you will be a {afterFrequency} filer in {afterYear} ({afterBasis}).",
        )
    }

    fun reserveTemplate(blocked: Boolean, provisional: Boolean): Template = when {
        blocked && provisional -> Template(
            "signal.RESERVE_RECOMMENDATION.owed.blockedProvisional",
            "Keep {total#huf} aside: returns not paid yet {unpaid#huf}, VAT so far {vat#huf}, " +
                "personal income tax (SZJA) advance {szja#huf}, social security (TB) {tb#huf}, social contribution tax (szocho) " +
                    "{szocho#huf} ({quarter}), local business tax (HIPA) {hipa#huf}. " +
                "The calculation is incomplete because the engine stopped: {issues}. Computed with provisional rules.",
        )
        blocked -> Template(
            "signal.RESERVE_RECOMMENDATION.owed.blocked",
            "Keep {total#huf} aside: returns not paid yet {unpaid#huf}, VAT so far {vat#huf}, " +
                "personal income tax (SZJA) advance {szja#huf}, social security (TB) {tb#huf}, social contribution tax (szocho) " +
                    "{szocho#huf} ({quarter}), local business tax (HIPA) {hipa#huf}. " +
                "The calculation is incomplete because the engine stopped: {issues}.",
        )
        provisional -> Template(
            "signal.RESERVE_RECOMMENDATION.owed.provisional",
            "Keep {total#huf} aside: returns not paid yet {unpaid#huf}, VAT so far {vat#huf}, " +
                "personal income tax (SZJA) advance {szja#huf}, social security (TB) {tb#huf}, social contribution tax (szocho) " +
                    "{szocho#huf} ({quarter}), local business tax (HIPA) {hipa#huf}. Computed with provisional rules.",
        )
        else -> Template(
            "signal.RESERVE_RECOMMENDATION.owed",
            "Keep {total#huf} aside: returns not paid yet {unpaid#huf}, VAT so far {vat#huf}, " +
                "personal income tax (SZJA) advance {szja#huf}, social security (TB) {tb#huf}, social contribution tax (szocho) " +
                    "{szocho#huf} ({quarter}), local business tax (HIPA) {hipa#huf}.",
        )
    }

    /**
     * The deadline reminder's wording: overdue, due today or upcoming, each with or without the
     * condition sentence ({condition}) and the "not final" sentence.
     */
    fun deadlineTemplate(daysLeft: Long, conditional: Boolean, provisional: Boolean): Template = when {
        daysLeft < 0 -> overdueTemplate(conditional, provisional)
        daysLeft == 0L -> dueTodayTemplate(conditional, provisional)
        else -> upcomingTemplate(conditional, provisional)
    }

    fun overdueTemplate(conditional: Boolean, provisional: Boolean): Template = when {
        conditional && provisional -> Template(
            "signal.DEADLINE_OVERDUE.conditionalProvisional",
            "Overdue, the deadline was {deadline}: {what}. {condition}. The deadline is not final.",
        )
        conditional -> Template(
            "signal.DEADLINE_OVERDUE.conditional",
            "Overdue, the deadline was {deadline}: {what}. {condition}.",
        )
        provisional -> Template(
            "signal.DEADLINE_OVERDUE.provisional",
            "Overdue, the deadline was {deadline}: {what}. The deadline is not final.",
        )
        else -> Template("signal.DEADLINE_OVERDUE", "Overdue, the deadline was {deadline}: {what}.")
    }

    fun dueTodayTemplate(conditional: Boolean, provisional: Boolean): Template = when {
        conditional && provisional -> Template(
            "signal.DEADLINE_APPROACHING.todayConditionalProvisional",
            "Due today: {what}. {condition}. The deadline is not final.",
        )
        conditional -> Template("signal.DEADLINE_APPROACHING.todayConditional", "Due today: {what}. {condition}.")
        provisional -> Template("signal.DEADLINE_APPROACHING.todayProvisional", "Due today: {what}. The deadline is not final.")
        else -> Template("signal.DEADLINE_APPROACHING.today", "Due today: {what}.")
    }

    fun upcomingTemplate(conditional: Boolean, provisional: Boolean): Template = when {
        conditional && provisional -> Template(
            "signal.DEADLINE_APPROACHING.upcomingConditionalProvisional",
            "Due on {deadline}: {what}. {condition}. The deadline is not final.",
        )
        conditional -> Template(
            "signal.DEADLINE_APPROACHING.upcomingConditional",
            "Due on {deadline}: {what}. {condition}.",
        )
        provisional -> Template(
            "signal.DEADLINE_APPROACHING.upcomingProvisional",
            "Due on {deadline}: {what}. The deadline is not final.",
        )
        else -> Template("signal.DEADLINE_APPROACHING.upcoming", "Due on {deadline}: {what}.")
    }
}
