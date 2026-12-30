package hu.gergoimre.selfaccounting.app.invoice.api

import com.fasterxml.jackson.annotation.JsonFormat
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate

enum class ChainRole { ORIGINAL, STORNO, MODIFICATION }

/** A figure of one VAT rate that a storno is compared on; forint figures only for a foreign-currency invoice. */
enum class MirrorField { NET, VAT, NET_HUF, VAT_HUF }

@Schema(description = "A figure of one VAT rate that a storno does not reverse exactly")
data class MirrorDifference(
    @field:Schema(description = "The VAT rate in percent, e.g. 27; \"–\" for lines without a rate") val rate: String,
    val field: MirrorField,
    @field:Schema(description = "The original's figure (with earlier modifications) negated")
    @field:JsonFormat(shape = JsonFormat.Shape.STRING)
    val expected: BigDecimal,
    @field:Schema(description = "The storno's figure") @field:JsonFormat(shape = JsonFormat.Shape.STRING) val actual: BigDecimal,
)

/** True for a storno or modifying invoice that names the invoice it changes (NAV invoiceReference). */
val Invoice.isChainMember: Boolean
    get() = (nav.operation == NavOperation.STORNO || nav.operation == NavOperation.MODIFY) && !nav.originalInvoiceNumber.isNullOrBlank()

/**
 * An original invoice and the stornos and modifications that name it, in modification-index order.
 * NAV links every one to the base invoice (spec EN p.163). [base] is null while the original is not
 * in the app; [baseNumber] is the number the members print for it.
 */
data class InvoiceChain(
    val baseNumber: String,
    val base: Invoice?,
    val members: List<Invoice>,
) {
    fun roleOf(invoice: Invoice): ChainRole =
        when (invoice.nav.operation.takeIf { invoice.isChainMember }) {
            NavOperation.STORNO -> ChainRole.STORNO
            NavOperation.MODIFY -> ChainRole.MODIFICATION
            NavOperation.CREATE, null -> ChainRole.ORIGINAL
        }

    val stornos: List<Invoice> get() = members.filter { it.nav.operation == NavOperation.STORNO }

    /** The members before [member]: what it changes besides the original. */
    fun before(member: Invoice): List<Invoice> = members.takeWhile { it.id != member.id }
}

/**
 * The one owner of storno and modification chains: which invoices form one, what a storno does not
 * reverse, what blocks a member's VAT, and when a storno needs no review. A chain is found by the
 * original's number within the direction and the issuer: the issuer's törzsszám when both invoices
 * have one, the normalised name only when neither has one.
 */
@Component
class InvoiceChains(
    private val invoices: Invoices,
) {
    fun of(invoice: Invoice): InvoiceChain? = ofAll(listOf(invoice))[invoice.id]

    /** The chain of each of [list] that is in one, with one query per direction. */
    fun ofAll(list: List<Invoice>): Map<InvoiceId, InvoiceChain> {
        val candidates =
            list
                .mapNotNull { invoice -> baseNumberOf(invoice)?.let { invoice.direction to it.second } }
                .groupBy({ it.first }, { it.second })
                .flatMap { (direction, numbers) -> invoices.chainCandidates(direction, numbers.toSet()) }
        return list.mapNotNull { invoice -> chainOf(invoice, candidates)?.let { invoice.id to it } }.toMap()
    }

    /**
     * The invoices of every storno's chain whose gross amounts, in one currency, sum to zero: the original
     * and its stornos and modifications together owe nothing (NAV: a storno with its original and the
     * earlier modifications sums to zero, EN p.177), one set per chain. At most [MAX_STORNOS] stornos per
     * direction.
     */
    fun cancelledOut(): List<Set<InvoiceId>> {
        val stornos = InvoiceDirection.entries.flatMap { invoices.stornos(it, MAX_STORNOS) }
        return ofAll(invoices.findAll(stornos))
            .values
            .filter(::sumsToZero)
            .map { chain -> (listOfNotNull(chain.base) + chain.members).map { it.id }.toSet() }
            .distinct()
    }

    private fun sumsToZero(chain: InvoiceChain): Boolean {
        val all = listOfNotNull(chain.base) + chain.members
        if (chain.base == null || all.map { it.currency }.distinct().size != 1) return false
        val gross = all.map { it.grossAmount ?: return false }
        return gross.fold(BigDecimal.ZERO, BigDecimal::add).signum() == 0
    }

    /**
     * Per VAT rate, the figures of [storno] that are not exactly the negation of its original plus the
     * modifications before it (NAV: a storno mirrors its original with every sign reversed, EN p.177).
     * Forint figures count only for a foreign-currency invoice: a forint invoice's are its amounts.
     */
    fun differences(
        storno: Invoice,
        chain: InvoiceChain,
    ): List<MirrorDifference> {
        val base = chain.base ?: return emptyList()
        val reversed = totals(listOf(base) + chain.before(storno))
        val actual = totals(listOf(storno))
        val fields = if (storno.currency == "HUF") listOf(MirrorField.NET, MirrorField.VAT) else MirrorField.entries
        return (reversed.keys + actual.keys)
            .sortedWith(compareBy(nullsLast()) { it.toBigDecimalOrNull() })
            .flatMap { rate ->
                fields.mapNotNull { field ->
                    val expected = (reversed[rate]?.get(field) ?: BigDecimal.ZERO).negate()
                    val printed = actual[rate]?.get(field) ?: BigDecimal.ZERO
                    if (expected.compareTo(printed) == 0) null else MirrorDifference(rate, field, expected, printed)
                }
            }
    }

    /**
     * What stops a chain member's VAT: its original missing, a modification or a sales-side correction
     * (their VAT effect is not sourced), a storno that does not mirror its original, an original whose
     * treatment a storno correction is not sourced for, or a storno linked to another partner.
     */
    fun issues(
        invoice: Invoice,
        chain: InvoiceChain,
    ): List<Issue> {
        if (!invoice.isChainMember) return emptyList()
        val ref = ref(invoice, chain)
        val base = chain.base
        return when {
            base == null -> {
                listOf(issue("MODIFICATION_BASE_MISSING", blocking = true, ref))
            }

            invoice.direction == InvoiceDirection.OUTBOUND -> {
                listOf(issue("SALE_CORRECTION_PERIOD_UNSOURCED", blocking = true, ref))
            }

            invoice.nav.operation == NavOperation.MODIFY -> {
                listOf(issue("MODIFICATION_VAT_UNSUPPORTED", blocking = true, ref))
            }

            else -> {
                stornoIssues(invoice, chain, base, ref)
            }
        }
    }

    /** [issues], and for a purchase storno whose original is not settled yet, a warning that it waits for the original. */
    fun reviewIssues(
        invoice: Invoice,
        chain: InvoiceChain,
    ): List<Issue> {
        val base = chain.base
        val waits = isPurchaseStorno(invoice) && base != null && !settled(base)
        return issues(invoice, chain) +
            listOfNotNull(if (waits) issue("STORNO_BASE_NOT_CONFIRMED", blocking = false, ref(invoice, chain)) else null)
    }

    /**
     * A purchase storno needs no review when its original is confirmed and classified, it mirrors the
     * original exactly, and nothing else blocks it ([issues]).
     */
    fun autoConfirmable(
        storno: Invoice,
        chain: InvoiceChain,
    ): Boolean {
        val base = chain.base ?: return false
        return isPurchaseStorno(storno) && settled(base) && issues(storno, chain).isEmpty()
    }

    private fun stornoIssues(
        storno: Invoice,
        chain: InvoiceChain,
        base: Invoice,
        ref: List<Pair<String, Any?>>,
    ): List<Issue> =
        buildList {
            differences(storno, chain).forEach { d ->
                val currency = if (d.field == MirrorField.NET_HUF || d.field == MirrorField.VAT_HUF) "HUF" else storno.currency
                val params =
                    ref +
                        listOf("rate" to d.rate, "field" to d.field, "expected" to d.expected, "actual" to d.actual, "currency" to currency)
                add(issue("STORNO_NOT_MIRROR", blocking = true, params, variant = d.field.name))
            }
            if (base.lines.any { it.vatTreatment != null && it.vatTreatment !in STORNO_TREATMENTS }) {
                add(issue("STORNO_TREATMENT_UNSOURCED", blocking = true, ref))
            }
            val partner = storno.partnerLink?.partnerId
            val basePartner = base.partnerLink?.partnerId
            if (partner != null && basePartner != null && partner != basePartner) add(issue("STORNO_PARTNER_DIFFERS", blocking = true, ref))
        }

    /** The original counts as it is: confirmed, not only read by Claude, and every line classified. */
    private fun settled(base: Invoice): Boolean =
        base.status == InvoiceStatus.CONFIRMED &&
            base.verification != Verification.AI_UNVERIFIED &&
            (base.classificationStatus == ClassificationStatus.CLASSIFIED || base.classificationStatus == ClassificationStatus.CONFIRMED) &&
            base.lines.isNotEmpty() &&
            base.lines.all { it.vatTreatment != null }

    private fun isPurchaseStorno(invoice: Invoice) =
        invoice.isChainMember && invoice.nav.operation == NavOperation.STORNO && invoice.direction == InvoiceDirection.INBOUND

    private fun ref(
        invoice: Invoice,
        chain: InvoiceChain,
    ): List<Pair<String, Any?>> =
        listOf(
            "invoiceId" to invoice.id,
            "invoiceIds" to invoice.id,
            "number" to (invoice.invoiceNumber ?: "–"),
            "baseNumber" to chain.baseNumber,
        )

    /** The printed number of the chain's original and its normalised form: the member's reference, or the invoice's own number. */
    private fun baseNumberOf(invoice: Invoice): Pair<String, String>? {
        val printed = (if (invoice.isChainMember) invoice.nav.originalInvoiceNumber else invoice.invoiceNumber) ?: return null
        return InvoiceKeys.normalisedNumber(printed)?.let { printed to it }
    }

    private fun chainOf(
        invoice: Invoice,
        candidates: List<Invoice>,
    ): InvoiceChain? {
        val (printed, number) = baseNumberOf(invoice) ?: return null
        val same = candidates.filter { it.direction == invoice.direction && sameIssuer(it, invoice) }
        val members =
            same
                .filter { it.isChainMember && InvoiceKeys.normalisedNumber(it.nav.originalInvoiceNumber) == number }
                .sortedWith(MEMBER_ORDER)
        if (!invoice.isChainMember) return if (members.isEmpty()) null else InvoiceChain(printed, invoice, members)
        val base = same.firstOrNull { !it.isChainMember && InvoiceKeys.normalisedNumber(it.invoiceNumber) == number }
        return InvoiceChain(printed, base, members)
    }

    private fun sameIssuer(
        a: Invoice,
        b: Invoice,
    ): Boolean {
        val x = InvoiceKeys.taxNumberBase(a.supplierTaxNumber)
        val y = InvoiceKeys.taxNumberBase(b.supplierTaxNumber)
        return when {
            x != null && y != null -> x == y
            x == null && y == null -> name(a) != null && name(a) == name(b)
            else -> false
        }
    }

    private fun name(invoice: Invoice): String? =
        invoice.supplierName
            ?.lowercase()
            ?.filter(Char::isLetterOrDigit)
            ?.takeIf { it.isNotEmpty() }

    /** Per VAT rate (percent text), the summed figures of [list]. */
    private fun totals(list: List<Invoice>): Map<String, Map<MirrorField, BigDecimal>> =
        list
            .flatMap { it.lines }
            .groupBy { line ->
                line.vatRate
                    ?.movePointRight(2)
                    ?.stripTrailingZeros()
                    ?.toPlainString() ?: NO_RATE
            }.mapValues { (_, lines) ->
                mapOf(
                    MirrorField.NET to lines.sumOf { it.netAmount ?: BigDecimal.ZERO },
                    MirrorField.VAT to lines.sumOf { it.vatAmount ?: BigDecimal.ZERO },
                    MirrorField.NET_HUF to lines.sumOf { it.netHuf?.amount ?: BigDecimal.ZERO },
                    MirrorField.VAT_HUF to lines.sumOf { it.vatHuf?.amount ?: BigDecimal.ZERO },
                )
            }

    companion object {
        /** More stornos than the owner will ever receive; bounds the read of [cancelledOut]. */
        const val MAX_STORNOS = 1000

        private const val NO_RATE = "–"

        /** The original treatments a storno correction is sourced for (Áfa tv. 153/C. § (1); research_notes/storno-modositas.md). */
        private val STORNO_TREATMENTS = setOf(VatTreatment.DOMESTIC_PURCHASE, VatTreatment.NO_VAT_PURCHASE)

        private val MEMBER_ORDER =
            compareBy<Invoice, Int?>(nullsLast()) { it.nav.modificationIndex }
                .thenBy(nullsLast()) { it.issueDate }
                .thenBy { it.id.value }
    }
}

@Schema(name = "ChainInvoice", description = "An invoice of a storno or modification chain")
data class ChainInvoiceRef(
    val invoiceId: InvoiceId,
    val number: String?,
    val issueDate: LocalDate?,
    val operation: NavOperation?,
    val modificationIndex: Int?,
    @field:Schema(description = "Its review status: a storno cancels its original once it is CONFIRMED")
    val status: InvoiceStatus,
) {
    companion object {
        fun of(invoice: Invoice) =
            ChainInvoiceRef(
                invoice.id,
                invoice.invoiceNumber,
                invoice.issueDate,
                invoice.nav.operation,
                invoice.nav.modificationIndex,
                invoice.status,
            )
    }
}

/** Where a purchase storno's VAT counts in its correction period. */
enum class StornoPlacement {
    /** The original's own period: the storno's lines net the original's rows 64–66. */
    ORIGINAL_PERIOD,

    /** A later period: the VAT the original deducted is added back on row 31. */
    ADDED_BACK,

    /** The original never counted in a return, so nothing is added back. */
    NOTHING_DEDUCTED,

    /** Something blocks the correction; the return lists why. */
    BLOCKED,
}

@Schema(name = "StornoCorrection", description = "Where a purchase storno's VAT counts (Áfa tv. 153/C. § (1) a))")
data class StornoCorrectionView(
    @field:Schema(description = "First day of the VAT period the correction counts in") val periodStart: LocalDate,
    @field:Schema(description = "Last day of that VAT period") val periodEnd: LocalDate,
    val placement: StornoPlacement,
    @field:Schema(description = "The return row the deducted VAT is added back on, e.g. \"31\"; null unless ADDED_BACK")
    val row: String?,
    @field:Schema(description = "True while the rule is provisional (its legal text not yet confirmed for the year)")
    val provisional: Boolean,
)

/**
 * Where a purchase storno's VAT correction counts, as the VAT return places it (the filing module
 * implements it; invoice cannot depend on filing). Null for anything but a purchase storno, or while
 * the period cannot be told (no profile, or the business inactive then).
 */
interface StornoCorrections {
    fun of(
        storno: Invoice,
        chain: InvoiceChain,
    ): StornoCorrectionView?
}
