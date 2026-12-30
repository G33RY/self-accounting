package hu.gergoimre.selfaccounting.core.reconcile

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.AtalanyYearResult
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BankClassification
import hu.gergoimre.selfaccounting.core.classify.ClassifiedInvoice
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.matching.InvoiceMatchResult
import hu.gergoimre.selfaccounting.core.matching.NavPaymentResult
import hu.gergoimre.selfaccounting.core.matching.OwnerExplanation
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeThousandForint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.vat.A60Sheet
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import hu.gergoimre.selfaccounting.core.vat.VatReturnRow
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * The outcome of one reconciliation check; [details] says what failed, or what was not verifiable.
 * [title] is English; its catalog key is `check.<id>.title`, and every detail's key starts with `check.<id>.`.
 */
data class CheckResult(val id: String, val title: String, val passed: Boolean, val details: List<Text>)

/** The bank rows of one imported statement and the period it covers, as the owner chose it when exporting. */
data class StatementPeriod(
    val account: String,
    val currency: String,
    val from: LocalDate,
    val to: LocalDate,
    /** In statement order. */
    val transactions: List<BankTransaction>,
) {
    /** Balance before the first row: balance after it, minus its amount, plus its fee (the bank's chaining rule). */
    val openingBalance: Money?
        get() = transactions.firstOrNull()?.let { first -> first.balance?.let { it - first.amount + first.fee } }
    val closingBalance: Money? get() = transactions.lastOrNull()?.balance
}

/**
 * The reconciliation checks of the research report ("Egyeztetési ellenőrzések") that can be computed
 * from the app's own data. Checks against data the app does not hold (the accountant's PDFs, the NAV
 * tételes adószámla) take that data as input in the same shape.
 */
object Reconciliation {
    /** Report check 4: one thousand forints per row is rounding. */
    private val ROUNDING_GAP = Forint.of(1_000)

    /** Check 3 (one way): every outbound invoice is paid in the bank, or still an open receivable not yet overdue. */
    fun outboundInvoicesPaidOrOpen(outbound: List<InvoiceFacts>, credits: InvoiceMatchResult, asOf: LocalDate): CheckResult {
        val open = credits.openInvoices.associateBy { it.invoice.id }
        val details = mutableListOf<Text>()
        var passed = true
        for (invoice in outbound.filter { it.direction == InvoiceDirection.OUTBOUND }) {
            val remaining = open[invoice.id]?.remaining ?: continue
            val due = invoice.paymentDueDate
            val params = listOf<Pair<String, Any>>(
                "invoice" to invoice.number,
                "partner" to invoice.partnerName,
                "remaining" to remaining,
                "currency" to invoice.currency,
            )
            when {
                due == null -> {
                    passed = false
                    details += Template(
                        "check.OUTBOUND_INVOICES_PAID.noDueDate",
                        "{invoice} ({partner}): {remaining#money:currency} unpaid and no due date to judge it by",
                    ).text(params)
                }
                due.isBefore(asOf) -> {
                    passed = false
                    details += Template(
                        "check.OUTBOUND_INVOICES_PAID.overdue",
                        "{invoice} ({partner}): {remaining#money:currency} overdue since {due}: unpaid, or a bank statement is missing",
                    ).text(params + ("due" to due))
                }
                else -> details += Template(
                    "check.OUTBOUND_INVOICES_PAID.open",
                    "{invoice} ({partner}): open receivable {remaining#money:currency}, due {due}",
                ).text(params + ("due" to due))
            }
        }
        return CheckResult(
            "OUTBOUND_INVOICES_PAID",
            Template("check.OUTBOUND_INVOICES_PAID.title", "Every outbound invoice is paid or an open receivable").english,
            passed,
            details,
        )
    }

    /** Check 3 (other way): every incoming credit that is or may be revenue has an invoice or the owner's explanation. */
    fun creditsHaveInvoices(
        classifications: List<BankClassification>,
        credits: InvoiceMatchResult,
        explanations: List<OwnerExplanation>,
    ): CheckResult {
        val matched = credits.matches.map { it.transaction.dedupeKey }.toSet()
        val explained = explanations.map { it.transactionKey }.toSet()
        val details = classifications
            .filter { it.isCredit && (it.category == BankCategory.REVENUE || it.category == BankCategory.UNKNOWN) }
            .filter { it.transaction.dedupeKey !in matched && it.transaction.dedupeKey !in explained }
            .map {
                val tx = it.transaction
                Template(
                    "check.CREDITS_HAVE_INVOICES.missing",
                    "{date} {amount#money:currency} '{description}' ({category}) has no invoice and no explanation",
                ).text(
                    "date" to tx.bookedAt.toLocalDate(),
                    "amount" to tx.amount,
                    "currency" to tx.currency,
                    "description" to tx.description,
                    "category" to it.category,
                )
            }
        return result(
            "CREDITS_HAVE_INVOICES",
            Template("check.CREDITS_HAVE_INVOICES.title", "Every revenue credit has an invoice"),
            details,
        )
    }

    /**
     * Check 4: the filed '65 rows against the rows rebuilt from NAV Online Számla lines alone, for the rows
     * NAV data covers (our sales; domestic purchases). ±1 thousand per row is rounding (report check 4).
     * Rows 64–66 may legitimately be lower when a deduction is deferred (Áfa tv. 153/A. §), which is
     * reported but still fails, because it must be a decision, not an accident.
     */
    fun vatReturnMatchesNavInvoices(
        engine: VatEngine,
        profile: TaxpayerProfile,
        period: DateRange,
        filedRows: Map<String, VatReturnRow>,
        navLines: List<VatLine>,
    ): CheckResult {
        val rebuilt = engine.computePeriod(profile, period, navLines)
        val details = mutableListOf<Text>()
        for (code in NAV_COVERED_ROWS) {
            val ours = rebuilt.row(code)
            val filed = filedRows[code] ?: VatReturnRow(code, Forint.ZERO, Forint.ZERO)
            val baseGap = (filed.base - ours.base).abs()
            val taxGap = (filed.tax - ours.tax).abs()
            if (baseGap > ROUNDING_GAP || taxGap > ROUNDING_GAP) {
                val template = if (code in DEDUCTION_ROWS && filed.tax < ours.tax) {
                    Template(
                        "check.VAT_RETURN_VS_NAV.rowDeferred",
                        "Row {row}: filed {filedBase#thousandHuf}/{filedTax#thousandHuf}, " +
                            "NAV invoices give {navBase#thousandHuf}/{navTax#thousandHuf} " +
                            "(a deferred deduction, VAT Act § 153/A?)",
                    )
                } else {
                    Template(
                        "check.VAT_RETURN_VS_NAV.row",
                        "Row {row}: filed {filedBase#thousandHuf}/{filedTax#thousandHuf}, " +
                            "NAV invoices give {navBase#thousandHuf}/{navTax#thousandHuf}",
                    )
                }
                details += template.text(
                    "row" to code,
                    "filedBase" to filed.base.amountInUnitsOf(Forint.THOUSAND),
                    "filedTax" to filed.tax.amountInUnitsOf(Forint.THOUSAND),
                    "navBase" to ours.base.amountInUnitsOf(Forint.THOUSAND),
                    "navTax" to ours.tax.amountInUnitsOf(Forint.THOUSAND),
                )
            }
        }
        return result(
            "VAT_RETURN_VS_NAV",
            Template("check.VAT_RETURN_VS_NAV.title", "VAT return rows = NAV Online Számla data"),
            details,
        )
    }

    /**
     * Check 5: rows 12–14 = A60 sheet 02, row 18 = sheet 04, row 92 = sheet 03, in thousand forints (2665
     * útmutató rows 18, 92; 26A60 útmutató for the acquisition rows).
     */
    fun a60MatchesRows(result: VatPeriodResult): CheckResult {
        val details = mutableListOf<Text>()
        for ((sheet, rows) in VatEngine.A60_ROWS) {
            val total = result.a60.filter { it.sheet == sheet }.map { it.netHuf }.sum(Forint.HUF).toWholeThousandForint()
            val base = rows.map { result.row(it).base }.sum(Forint.HUF)
            val row = rows.joinToString("+")
            if (base.compareTo(total) != 0) {
                details += Template(
                    "check.A60_VS_ROWS.row",
                    "Row {row} = {rowBase#thousandHuf}, A60 sheet {sheet} = {sheetTotal#thousandHuf}",
                )
                    .text(
                        "row" to row,
                        "rowBase" to base.amountInUnitsOf(Forint.THOUSAND),
                        "sheet" to sheet.code,
                        "sheetTotal" to total.amountInUnitsOf(Forint.THOUSAND),
                    )
            }
        }
        return result(
            "A60_VS_ROWS",
            Template("check.A60_VS_ROWS.title", "Rows 12–14 = A60 sheet 02, row 18 = A60 sheet 04, row 92 = A60 sheet 03"),
            details,
        )
    }

    /** Check 7: every payable due by [asOf] is paid in the bank, and every tax payment pays a filing. */
    fun navPaymentsMatchPayables(result: NavPaymentResult, asOf: LocalDate): CheckResult {
        val details = mutableListOf<Text>()
        result.unpaidObligations.filter { !it.dueDate.isAfter(asOf) }.forEach {
            details += Template("check.NAV_PAYMENTS_VS_PAYABLES.unpaid", "{filing}: {amount#huf} due {due} not found in the bank")
                .text("filing" to it.description, "amount" to it.amount, "due" to it.dueDate)
        }
        result.unmatchedPayments.forEach {
            val tx = it.transaction
            details += Template(
                "check.NAV_PAYMENTS_VS_PAYABLES.unmatched",
                "{taxType} payment {amount#money:currency} on {date} pays no known filing",
            ).text(
                "taxType" to checkNotNull(it.taxType) { "The matcher keeps only payments with a tax type" }.label,
                "amount" to -tx.amount,
                "currency" to tx.currency,
                "date" to tx.bookedAt.toLocalDate(),
            )
        }
        result.matches.filter { !it.difference.isZero }.forEach {
            details += Template("check.NAV_PAYMENTS_VS_PAYABLES.difference", "{filing}: paid {paid#huf}, payable {payable#huf}")
                .text(
                    "filing" to it.obligation.description,
                    "paid" to -it.payment.transaction.amount,
                    "payable" to it.obligation.amount,
                )
        }
        return result(
            "NAV_PAYMENTS_VS_PAYABLES",
            Template("check.NAV_PAYMENTS_VS_PAYABLES.title", "NAV payments = payable amounts of the returns"),
            details,
        )
    }

    /** The átalány revenue of each quarter equals the revenue recognised from matched credits up to its end. */
    fun atalanyRevenueMatchesCredits(year: AtalanyYearResult, recognised: List<RevenueItem>): CheckResult {
        val details = year.quarters.mapNotNull { quarter ->
            val expected =
                recognised
                    .filter { it.creditDate.year == year.year && !it.creditDate.isAfter(quarter.quarter.lastDay) }
                    .map { it.netAmountHuf }
                    .sum(Forint.HUF)
            if (expected.compareTo(quarter.revenueCumulative) == 0) {
                null
            } else {
                Template("check.ATALANY_REVENUE_VS_CREDITS.quarter", "{quarter}: cumulative revenue " +
                    "{revenue#huf}, credits give {credits#huf}")
                    .text("quarter" to quarter.quarter, "revenue" to quarter.revenueCumulative, "credits" to expected)
            }
        }
        return result(
            "ATALANY_REVENUE_VS_CREDITS",
            Template("check.ATALANY_REVENUE_VS_CREDITS.title", "Flat-rate revenue = matched credits"),
            details,
        )
    }

    /**
     * Statements chain without gaps: every day from the first month to the last is covered by an
     * import, and the opening balance of each import equals the closing balance of the last import
     * before it that had rows (a statement with no rows means no movement).
     */
    fun statementContinuity(statements: List<StatementPeriod>, firstMonth: YearMonth, lastMonth: YearMonth): CheckResult {
        val details = mutableListOf<Text>()
        val byAccount = statements.groupBy { it.account to it.currency.uppercase() }.entries.sortedBy { "${it.key.first}|${it.key.second}" }
        byAccount.forEach { (key, list) ->
            val label = listOf<Pair<String, Any>>("account" to key.first, "currency" to key.second)
            val sorted = list.sortedBy { it.from }
            details += StatementChain.coverageGaps(label, sorted, firstMonth, lastMonth)
            details += StatementChain.balanceBreaks(label, sorted.filter { it.transactions.isNotEmpty() })
        }
        if (statements.isEmpty()) {
            details += Template("check.BANK_STATEMENT_CONTINUITY.none", "No bank statements at all for {firstMonth}..{lastMonth}")
                .text("firstMonth" to firstMonth, "lastMonth" to lastMonth)
        }
        return result(
            "BANK_STATEMENT_CONTINUITY",
            Template("check.BANK_STATEMENT_CONTINUITY.title", "Bank statements are complete and fit together"),
            details,
        )
    }

    /** Check 9: no foreign supplier invoice carries foreign VAT (usually a missing közösségi adószám). */
    fun noForeignVatCharged(invoices: List<ClassifiedInvoice>): CheckResult {
        val details = invoices.filter { it.facts.direction == InvoiceDirection.INBOUND && it.facts.foreignVatCharged }
            .map {
                Template("check.FOREIGN_VAT_CHARGED.invoice", "{invoice} ({partner}): {vat#money:currency} foreign VAT")
                    .text(
                        "invoice" to it.facts.number,
                        "partner" to it.facts.partnerName,
                        "vat" to it.facts.vatTotal,
                        "currency" to it.facts.currency,
                    )
            }
        return result("FOREIGN_VAT_CHARGED", Template("check.FOREIGN_VAT_CHARGED.title", "No EU supplier charged foreign VAT"), details)
    }

    /** Check 10: no alanyi adómentes supplier's invoice is used for deduction. */
    fun exemptSuppliersNotDeducted(invoices: List<ClassifiedInvoice>): CheckResult {
        val details = invoices.flatMap { invoice ->
            invoice.facts.items.filter { it.vatExemptionCase.equals("AAM", ignoreCase = true) }
                .filter { item -> invoice.items.any { it.itemId == item.id && it.treatment == VatTreatment.DOMESTIC_PURCHASE } }
                .map {
                    Template("check.AAM_NOT_DEDUCTED.item", "{invoice} ({partner}) item {item} is AAM but treated as a deductible purchase")
                        .text("invoice" to invoice.facts.number, "partner" to invoice.facts.partnerName, "item" to it.id)
                }
        }
        return result(
            "AAM_NOT_DEDUCTED",
            Template("check.AAM_NOT_DEDUCTED.title", "No invoice of a supplier with the small business VAT exemption is deducted"),
            details,
        )
    }

    /** A check that passes when it found nothing; [title] is its `check.<id>.title` template. */
    private fun result(id: String, title: Template, details: List<Text>): CheckResult {
        require(title.key == "check.$id.title") { "Title template ${title.key} does not belong to check $id" }
        return CheckResult(id, title.english, details.isEmpty(), details)
    }

    private val NAV_COVERED_ROWS = listOf("05", "06", "07", "64", "65", "66", "91", "92")
    private val DEDUCTION_ROWS = setOf("64", "65", "66")
}

/** How the statements of one account chain together, for [Reconciliation.statementContinuity]. */
private object StatementChain {
    /** The days from [firstMonth] to [lastMonth] no statement of one account covers; [sorted] is by start day. */
    fun coverageGaps(
        label: List<Pair<String, Any>>,
        sorted: List<StatementPeriod>,
        firstMonth: YearMonth,
        lastMonth: YearMonth,
    ): List<Text> = buildList {
        val gap = Template("check.BANK_STATEMENT_CONTINUITY.gap", "{account} {currency}: no statement for {from}..{to}")
        var coveredUntil = firstMonth.atDay(1).minusDays(1)
        for (statement in sorted) {
            if (statement.from.isAfter(coveredUntil.plusDays(1))) {
                add(gap.text(label + listOf("from" to coveredUntil.plusDays(1), "to" to statement.from.minusDays(1))))
            }
            if (statement.to.isAfter(coveredUntil)) coveredUntil = statement.to
        }
        if (coveredUntil.isBefore(lastMonth.atEndOfMonth())) {
            add(gap.text(label + listOf("from" to coveredUntil.plusDays(1), "to" to lastMonth.atEndOfMonth())))
        }
    }

    /** Statements with rows whose opening balance is not the closing balance of the one before. */
    fun balanceBreaks(
        label: List<Pair<String, Any>>,
        withRows: List<StatementPeriod>,
    ): List<Text> = buildList {
        val noBalance = Template(
            "check.BANK_STATEMENT_CONTINUITY.noBalance",
            "{account} {currency} {from}..{to}: rows without balance, continuity not verifiable",
        )
        var previous: StatementPeriod? = null
        for (statement in withRows) {
            val before = previous
            val opening = statement.openingBalance
            val closing = before?.closingBalance
            when {
                opening == null -> add(noBalance.text(label + listOf("from" to statement.from, "to" to statement.to)))
                before == null -> {
                    // The first statement with rows has no earlier balance to chain to.
                }
                !before.to.isBefore(statement.from) -> add(
                    Template(
                        "check.BANK_STATEMENT_CONTINUITY.overlap",
                        "{account} {currency}: statements {previousFrom}..{previousTo} and {from}..{to} overlap; " +
                            "balances not compared",
                    ).text(
                        label +
                            listOf(
                                "previousFrom" to before.from,
                                "previousTo" to before.to,
                                "from" to statement.from,
                                "to" to statement.to,
                            ),
                    ),
                )
                closing == null -> add(noBalance.text(label + listOf("from" to before.from, "to" to before.to)))
                closing.compareTo(opening) != 0 -> add(
                    Template(
                        "check.BANK_STATEMENT_CONTINUITY.balanceJump",
                        "{account} {currency}: {previousFrom}..{previousTo} closes at {closing#money:currency} " +
                            "but {from}..{to} opens at {opening#money:currency}: rows are missing between them",
                    ).text(
                        label +
                            listOf(
                                "previousFrom" to before.from,
                                "previousTo" to before.to,
                                "closing" to closing,
                                "from" to statement.from,
                                "to" to statement.to,
                                "opening" to opening,
                            ),
                    ),
                )
            }
            previous = statement
        }
    }
}
