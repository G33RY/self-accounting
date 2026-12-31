package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.api.StoredBankTransaction
import hu.gergoimre.selfaccounting.app.filing.internal.AssetStornoLines
import hu.gergoimre.selfaccounting.app.filing.internal.PurchaseStornoVat
import hu.gergoimre.selfaccounting.app.filing.internal.StornoVat
import hu.gergoimre.selfaccounting.app.fx.api.FxRateService
import hu.gergoimre.selfaccounting.app.invoice.api.CashPayments
import hu.gergoimre.selfaccounting.app.invoice.api.CoreInvoices
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChains
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.invoice.api.forInvoice
import hu.gergoimre.selfaccounting.app.invoice.api.isChainMember
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisions
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.ClassifiedInvoice
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.classify.VatLines
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.matching.CashPayment
import hu.gergoimre.selfaccounting.core.matching.InvoiceMatchResult
import hu.gergoimre.selfaccounting.core.matching.OwnerExplanation
import hu.gergoimre.selfaccounting.core.matching.PaymentAllocation
import hu.gergoimre.selfaccounting.core.matching.PaymentMatch
import hu.gergoimre.selfaccounting.core.matching.PaymentMatcher
import hu.gergoimre.selfaccounting.core.matching.RevenueRecognizer
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import org.springframework.stereotype.Component
import java.time.LocalDate

/** [invoiceIds]: the invoices whose tax point (a purchase storno's: its correction day) falls in the period. */
data class VatInputs(
    val lines: List<VatLine>,
    val issues: List<Issue>,
    val invoiceIds: List<InvoiceId> = emptyList(),
)

/** What an invoice puts in a VAT return: its lines, and what blocks them. */
data class InvoiceVat(
    val lines: List<VatLine>,
    val issues: List<Issue>,
) {
    /** Nothing blocks it: a return holding the invoice counts it as it is. */
    val counts: Boolean get() = issues.none { it.blocking }
}

/** [invoiceIds]: the outbound invoices the credits in the range pay. */
data class RevenueInputs(
    val items: List<RevenueItem>,
    val issues: List<Issue>,
    val invoiceIds: List<InvoiceId> = emptyList(),
    /** The credits in the range that wait for the owner's answer, each as booked: none of them is in [items] yet. */
    val awaitingAnswer: List<Money> = emptyList(),
)

/** Stored invoices classified by core, keyed by the core facts id (`invoice:<id>`). */
data class ClassifiedInvoices(
    val byFactsId: Map<String, Pair<Invoice, ClassifiedInvoice>>,
    val issues: List<Issue>,
) {
    val classified: List<ClassifiedInvoice> get() = byFactsId.values.map { it.second }
}

/**
 * Reads stored data and runs core's classification, FX conversion, payment matching and revenue
 * recognition on it, so the engines get exactly what core decides. Every gap is a blocking issue.
 */
@Component
class FilingInputs(
    private val invoices: Invoices,
    private val bank: BankTransactionService,
    private val core: CoreInvoices,
    private val partnerDecisions: PartnerDecisions,
    private val fx: FxRateService,
    private val props: AppProperties,
    private val chains: InvoiceChains,
    private val stornoVat: PurchaseStornoVat,
    private val cashPayments: CashPayments,
) {
    /** [FxRateService.vatConverter], after fetching the rates a stored item needs but the table lacks. */
    fun fxConverter(): FxConverter {
        fx.fillMissing()
        return fx.vatConverter()
    }

    fun vatLines(
        from: LocalDate,
        to: LocalDate,
    ): VatInputs {
        val decisions = partnerDecisions.memory()
        val issues = mutableListOf<Issue>()
        val candidates = invoices.forVatPeriod(from, to)
        val chainOf = chains.ofAll(candidates.filter { it.isChainMember })
        val classified = classify(candidates, decisions)
        issues += classified.issues
        val converter = fxConverter()
        val lines = mutableListOf<VatLine>()
        val used = mutableListOf<InvoiceId>()
        for ((invoice, ci) in classified.byFactsId.values) {
            val chain = chainOf[invoice.id]
            // A purchase storno counts in its correction period, not at its tax point (Áfa tv. 153/C. § (1) a)).
            val correction = stornoVat.correctionDay(invoice, chain)
            val days = correction?.date?.let(::setOf) ?: vatDays(ci)
            if (days.none { !it.isBefore(from) && !it.isAfter(to) }) continue
            val day = days.first { !it.isBefore(from) && !it.isAfter(to) }
            used += invoice.id
            val own = invoiceVat(invoice, ci, converter, decisions)
            issues += own.issues
            val placed =
                if (correction == null || chain == null) {
                    StornoVat.OwnLines
                } else {
                    issues += correction.issues
                    stornoVat.place(invoice, chain, day, from, to) { original(it, converter, decisions) }
                }
            if (chain != null) issues += chains.issues(invoice, chain)
            when (placed) {
                StornoVat.OwnLines -> {
                    val reversed =
                        if (correction ==
                            null
                        ) {
                            null
                        } else {
                            AssetStornoLines.of(invoice, chain?.base, own.lines) { vatLineId(invoice.id, it) }
                        }
                    lines += reversed?.lines ?: own.lines
                    issues += reversed?.issues.orEmpty()
                }

                is StornoVat.Reversal -> {
                    lines += placed.lines
                    issues += placed.issues
                }
            }
        }
        return VatInputs(lines.sortedBy { it.id }, issues.distinct(), used.sortedBy { it.value })
    }

    /** What [invoice] puts in the return of its own tax-point period, as [vatLines] computes it there. */
    fun original(invoice: Invoice): InvoiceVat {
        val decisions = partnerDecisions.memory()
        return original(invoice, fxConverter(), decisions)
    }

    /** [original] of each of [list], with one rate table and one partner memory for all. */
    fun original(list: List<Invoice>): Map<InvoiceId, InvoiceVat> {
        if (list.isEmpty()) return emptyMap()
        val decisions = partnerDecisions.memory()
        val converter = fxConverter()
        return list.associate { it.id to original(it, converter, decisions) }
    }

    private fun original(
        invoice: Invoice,
        converter: FxConverter,
        decisions: SupplierMemory,
    ): InvoiceVat {
        val classified = classify(listOf(invoice), decisions)
        val (_, ci) = classified.byFactsId.values.singleOrNull() ?: return InvoiceVat(emptyList(), classified.issues)
        return invoiceVat(invoice, ci, converter, decisions)
    }

    private fun invoiceVat(
        invoice: Invoice,
        ci: ClassifiedInvoice,
        converter: FxConverter,
        decisions: SupplierMemory,
    ): InvoiceVat {
        val ref =
            listOf<Pair<String, Any?>>(
                "invoiceId" to invoice.id,
                "invoiceIds" to invoice.id,
                "number" to (invoice.invoiceNumber ?: "–"),
            )
        if (invoice.lines.isEmpty()) return InvoiceVat(emptyList(), listOf(issue("INVOICE_NO_LINES", blocking = true, ref)))
        val issues = mutableListOf<Issue>()
        // Data only Claude has read counts once the owner confirmed it (or NAV covers it).
        if (invoice.status == InvoiceStatus.NEEDS_REVIEW || invoice.verification == Verification.AI_UNVERIFIED) {
            issues += issue("INVOICE_NOT_REVIEWED", blocking = true, ref)
        }
        issues += ci.issues.map { it.forInvoice(invoice.id) }
        ci.items.filter { it.needsDecision }.forEach {
            issues += issue("INVOICE_UNCLASSIFIED", blocking = true, ref + ("line" to it.itemId))
        }
        val decided = ci.copy(items = ci.items.filter { !it.needsDecision })
        val build = core.vatLines(decided, converter, decisions)
        issues += build.issues.map { it.forInvoice(invoice.id) }
        // A share the owner set on a line wins over the partner-wide one; a line in the asset register shows on row 77.
        val byLine = invoice.lines.associateBy { "${ci.facts.id}/${it.lineNo}" }
        val lines =
            build.lines.map { line ->
                byLine[line.id]?.let { line.copy(deductibleShare = it.deductibleShare, capitalAsset = it.assetId != null) } ?: line
            }
        return InvoiceVat(lines, issues)
    }

    /**
     * The days an invoice's VAT lines fall on: its tax point, and for EU goods the day the acquisition's
     * tax is determined (Áfa tv. 63. § (1)), which can be in a later period.
     */
    private fun vatDays(ci: ClassifiedInvoice): Set<LocalDate> =
        ci.items
            .map {
                if (it.treatment ==
                    VatTreatment.EU_GOODS_PURCHASE
                ) {
                    VatLines.goodsAcquisitionTaxPoint(ci.facts)
                } else {
                    ci.facts.taxPointDate
                }
            }.toSet()
            .ifEmpty { setOf(ci.facts.taxPointDate) }

    /**
     * Átalány revenue received in [from]..[to], recognised by core: credits matched to outbound
     * invoices (core [PaymentMatcher], with payments before [from] counted as already paid), credits
     * the owner linked to an invoice, cash the owner recorded, and credits the owner explained.
     */
    fun revenue(
        profile: TaxpayerProfile,
        from: LocalDate,
        to: LocalDate,
    ): RevenueInputs {
        val issues = mutableListOf<Issue>()
        val rows = bank.bookedUntil(to).filter { it.isCredit }
        val (before, inRange) = rows.partition { it.bookedAt.toLocalDate().isBefore(from) }
        val awaiting = inRange.filter { it.awaitsOwner }
        for (credit in awaiting) {
            issues +=
                issue(
                    "CREDIT_UNREVIEWED",
                    blocking = true,
                    "transactionId" to credit.id,
                    "date" to credit.bookedAt.toLocalDate(),
                    "amount" to credit.amount,
                    "currency" to credit.amount.currency.code,
                )
        }
        val decisions = partnerDecisions.memory()
        // Issues of outbound invoices count only for those a payment in the range pays: an incomplete
        // invoice cannot be matched, and its payment then blocks as revenue without an invoice.
        val outbound = classify(invoices.active(InvoiceDirection.OUTBOUND), decisions)
        val cash = cash(outbound, to)
        issues += cash.issues.filter { it.date in from..to }.map { it.issue }
        val (cashBefore, cashInRange) = cash.payments.partition { it.date.isBefore(from) }
        val alreadyPaid = paidBy(match(before, outbound, decisions, emptyMap(), cashBefore))
        val current = match(inRange, outbound, decisions, alreadyPaid, cashInRange)
        issues += current.issues
        val revenueRows = inRange.filter(::countsAsRevenue)
        val recognition =
            RevenueRecognizer(fxConverter(), props.revenue.outOfScopeRate).recognise(
                profile = profile,
                classifications = revenueRows.map { it.toClassification() },
                matches = current.matches,
                invoices = outbound.classified,
                explanations =
                    revenueRows.mapNotNull { t ->
                        t.explainedNetHuf?.let { OwnerExplanation(t.dedupeKey, it, t.explanation.orEmpty()) }
                    },
                cash = current.cash,
            )
        issues += recognition.issues
        val paid = outbound.byFactsId.filterKeys { it in paidBy(current).keys }.values
        issues += paid.flatMap { (invoice, ci) -> ci.issues.map { it.forInvoice(invoice.id) } }
        val paidInvoiceIds = paid.map { it.first.id }.sortedBy { it.value }
        return RevenueInputs(
            recognition.items.filter {
                !it.creditDate.isBefore(from) && !it.creditDate.isAfter(to)
            },
            issues.distinct(),
            paidInvoiceIds,
            awaiting.map { it.amount },
        )
    }

    /**
     * The one rule of which bank row may be revenue and pay a sale: a credit whose category is revenue
     * or not recognised, and about which no question (such as "Is it revenue?") waits for the owner.
     * Until answered it counts nowhere; [RevenueInputs.awaitingAnswer] shows it apart.
     */
    fun countsAsRevenue(row: StoredBankTransaction): Boolean =
        row.isCredit && !row.awaitsOwner && (row.category == BankCategory.REVENUE || row.category == null)

    /** What [result]'s credits and cash pay on each invoice, by core facts id. */
    private fun paidBy(result: InvoiceMatchResult): Map<String, Money> =
        (result.matches.flatMap { it.allocations } + result.cash.map { it.allocation })
            .groupBy { it.invoice.id }
            .mapValues { (_, a) -> a.map { it.amount }.sum(a.first().invoice.currency) }

    /** A cash payment whose invoice cannot be counted (incomplete, cancelled), as the issue that blocks its day. */
    data class UnusableCash(
        val date: LocalDate,
        val issue: Issue,
    )

    /** The owner's cash payments up to [until] as core takes them, and those whose invoice is not among [outbound]. */
    data class StoredCash(
        val payments: List<CashPayment>,
        val issues: List<UnusableCash>,
    )

    fun cash(
        outbound: ClassifiedInvoices,
        until: LocalDate,
    ): StoredCash {
        val stored = cashPayments.all().filter { !it.date.isAfter(until) }
        val (usable, unusable) = stored.partition { factsId(it.invoiceId) in outbound.byFactsId }
        return StoredCash(
            usable.map { CashPayment(factsId(it.invoiceId), it.date, it.amount, it.id.toString()) },
            unusable.map {
                UnusableCash(
                    it.date,
                    issue(
                        "CASH_INVOICE_UNUSABLE",
                        blocking = true,
                        "invoiceId" to it.invoiceId,
                        "date" to it.date,
                        "amount" to it.amount,
                        "currency" to it.amount.currency.code,
                    ),
                )
            },
        )
    }

    fun factsId(id: InvoiceId) = "invoice:$id"

    /** The id of the VAT line of line [lineNo] of invoice [id], as core builds it from [factsId]. */
    fun vatLineId(
        id: InvoiceId,
        lineNo: Int,
    ) = "${factsId(id)}/$lineNo"

    /**
     * Core's matcher on the revenue credits not linked by hand, with the credits the owner linked to
     * an invoice (the whole credit pays that invoice) and the owner's [cash] payments in its timeline.
     */
    fun match(
        rows: List<StoredBankTransaction>,
        outbound: ClassifiedInvoices,
        decisions: SupplierMemory,
        alreadyPaid: Map<String, Money>,
        cash: List<CashPayment> = emptyList(),
    ): InvoiceMatchResult {
        val credits = rows.filter(::countsAsRevenue)
        val (linked, automatic) = credits.partition { it.invoiceId != null }
        val facts = outbound.classified.map { it.facts }
        val manual =
            linked.mapNotNull { t ->
                val invoice = outbound.byFactsId["invoice:${t.invoiceId}"]?.second?.facts ?: return@mapNotNull null
                // The owner's link: the whole credit pays the invoice, its amount taken in the invoice's currency.
                val allocation = PaymentAllocation(invoice, Money(t.amount.amount, invoice.currency))
                PaymentMatch(t.toCore(), listOf(allocation), Catalog.text("payment.linkedByOwner"))
            }
        val result = PaymentMatcher(decisions).matchCredits(automatic.map { it.toCore() }, facts, alreadyPaid, cash, manual)
        val missing =
            linked.filter { "invoice:${it.invoiceId}" !in outbound.byFactsId }.map {
                issue(
                    "LINKED_INVOICE_UNUSABLE",
                    blocking = true,
                    "transactionId" to it.id,
                    "invoiceId" to it.invoiceId,
                    "date" to it.bookedAt.toLocalDate(),
                    "amount" to it.amount,
                    "currency" to it.amount.currency.code,
                )
            }
        return result.copy(issues = result.issues + missing)
    }

    /** Core classification of stored invoices; an invoice whose facts are incomplete is left out with its issues. */
    fun classify(
        list: List<Invoice>,
        decisions: SupplierMemory,
    ): ClassifiedInvoices {
        val issues = mutableListOf<Issue>()
        val out = linkedMapOf<String, Pair<Invoice, ClassifiedInvoice>>()
        for (invoice in list) {
            val (facts, factIssues) = core.facts(invoice)
            issues += factIssues
            if (facts == null) continue
            out[facts.id] = invoice to core.classify(invoice, facts, decisions)
        }
        return ClassifiedInvoices(out, issues)
    }
}
