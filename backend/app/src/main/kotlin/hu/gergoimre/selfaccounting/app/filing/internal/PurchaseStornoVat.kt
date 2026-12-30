package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.InvoiceVat
import hu.gergoimre.selfaccounting.app.invoice.api.ChainRole
import hu.gergoimre.selfaccounting.app.invoice.api.CoreInvoices
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChain
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.PurchaseStornoCorrection
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.Sourced
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatLineKind
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate

/** Where a purchase storno's VAT goes in the VAT period it is corrected in. */
sealed interface StornoVat {
    /** The original's own period: the storno's lines, which net the original's rows 64–66. */
    data object OwnLines : StornoVat

    /**
     * A later period: the VAT the original deducted, added back on row 31 ([lines]); no lines when the
     * original never counted in a return. [issues] say why it cannot be placed.
     */
    data class Reversal(
        val lines: List<VatLine>,
        val issues: List<Issue>,
    ) : StornoVat
}

/** The day whose VAT period carries a storno's correction, by [rule] (null when the rule book lacks the year, with [issues] saying so). */
data class CorrectionDay(
    val date: LocalDate,
    val rule: Sourced<PurchaseStornoCorrection>?,
    val issues: List<Issue>,
)

/**
 * The one owner of where a purchase storno's VAT goes (Áfa tv. 153/C. § (1) a);
 * research_notes/storno-modositas.md). The storno is at the owner's disposal on its issue date (the
 * owner's decision, 2026-12-29), so it is corrected in the period of the earlier of that day and the
 * rule's latest day. In its original's period its own lines net rows 64–66; in a later one the VAT the
 * original deducted, as computed for the original's period, is a payable-increasing item on row 31.
 * Whether the original counted is decided anew each time, never stored.
 */
@Component
class PurchaseStornoVat(
    private val ruleBook: RuleBook,
    private val core: CoreInvoices,
    private val managedFrom: ManagedFrom,
    private val profiles: ProfileService,
) {
    /** [storno]'s correction day; null unless it is a purchase storno in [chain]. */
    fun correctionDay(
        storno: Invoice,
        chain: InvoiceChain?,
    ): CorrectionDay? {
        if (chain == null || chain.roleOf(storno) != ChainRole.STORNO || storno.direction != InvoiceDirection.INBOUND) return null
        // Without an issue date the storno has no facts, and core's issue blocks it.
        val issued = storno.issueDate ?: return null
        if (!ruleBook.has(issued.year)) {
            return CorrectionDay(issued, null, listOf(issue("RULES_MISSING", blocking = true, "year" to issued.year)))
        }
        val rule = ruleBook.forYear(issued.year).purchaseStornoCorrection
        return CorrectionDay(rule.value.correctionDay(issued, availableOn = issued), rule, emptyList())
    }

    /**
     * [storno]'s VAT in the period [from]..[to] that holds its correction [day]; [vatOf] is what an
     * invoice puts in its own period's return, for the original.
     */
    fun place(
        storno: Invoice,
        chain: InvoiceChain,
        day: LocalDate,
        from: LocalDate,
        to: LocalDate,
        vatOf: (Invoice) -> InvoiceVat,
    ): StornoVat {
        // A missing original blocks through the chain's own issue (MODIFICATION_BASE_MISSING).
        val base = chain.base ?: return StornoVat.Reversal(emptyList(), emptyList())
        // An original without a supply date is in no return yet, and blocks with core's issue.
        val baseDay = core.facts(base).facts?.taxPointDate ?: return StornoVat.Reversal(emptyList(), emptyList())
        val ref =
            listOf(
                "invoiceId" to storno.id,
                "invoiceIds" to storno.id,
                "number" to (storno.invoiceNumber ?: "–"),
                "baseNumber" to chain.baseNumber,
                "baseDate" to baseDay,
                "date" to day,
            )
        val managed = managedFrom.get()
        return when {
            !baseDay.isBefore(from) && !baseDay.isAfter(to) -> {
                StornoVat.OwnLines
            }

            baseDay.isAfter(to) -> {
                StornoVat.Reversal(emptyList(), listOf(issue("STORNO_PERIOD_ORDER", blocking = true, ref)))
            }

            managed != null && baseDay.isBefore(managed) && !from.isBefore(managed) -> {
                StornoVat.Reversal(emptyList(), listOf(issue("STORNO_BASE_ACCOUNTANT_PERIOD", blocking = true, ref)))
            }

            profiles.current()?.profile?.vatStatusOn(baseDay) == VatStatus.SMALL_BUSINESS_EXEMPT -> {
                // Nothing was deducted under alanyi adómentesség; what such a storno means is not sourced.
                StornoVat.Reversal(emptyList(), listOf(issue("STORNO_TREATMENT_UNSOURCED", blocking = true, ref)))
            }

            else -> {
                reversal(storno, base, day, vatOf(base))
            }
        }
    }

    private fun reversal(
        storno: Invoice,
        base: Invoice,
        day: LocalDate,
        original: InvoiceVat,
    ): StornoVat.Reversal {
        // An original never counted in a return deducted nothing, so nothing is added back (Afapraxis).
        if (!original.counts) return StornoVat.Reversal(emptyList(), emptyList())
        val note =
            Catalog.text(
                "vat.note.stornoReversal",
                "number" to (storno.invoiceNumber ?: "–"),
                "baseNumber" to (base.invoiceNumber ?: "–"),
            )
        val lines =
            original.lines
                .filter { it.treatment == VatTreatment.DOMESTIC_PURCHASE && it.kind == VatLineKind.SUPPLY }
                .map { line ->
                    VatLine(
                        id = "storno:${storno.id}/${line.id}",
                        taxPoint = day,
                        treatment = line.treatment,
                        netHuf = line.netHuf,
                        rate = line.rate,
                        vatHuf = line.vatHuf * line.deductibleShare,
                        deductibleShare = BigDecimal.ONE,
                        note = note,
                        kind = VatLineKind.DEDUCTION_REVERSAL,
                    )
                }
        return StornoVat.Reversal(lines, emptyList())
    }
}
