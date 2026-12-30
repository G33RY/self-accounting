package hu.gergoimre.selfaccounting.app.invoice.api

import com.fasterxml.jackson.annotation.JsonUnwrapped
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoicePartnerLinks
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceReview
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.Partners
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.core.classify.SupplyDate
import hu.gergoimre.selfaccounting.core.classify.SupplyDateGap
import hu.gergoimre.selfaccounting.core.classify.SupplyDateRule
import hu.gergoimre.selfaccounting.core.classify.VatLines
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

@Schema(name = "FilingImpact", description = "A return a change affected, rendered in the request's Accept-Language")
data class FilingImpactView(
    val outcome: ImpactOutcome,
    val filingId: UUID?,
    @field:Schema(description = "The self-revision alert, for SELF_REVISION_NEEDED") val alertId: AlertId?,
    @field:Schema(description = "The return, e.g. \"VAT return (form 2665) 2026-11-01 – 2026-11-30\"") val label: String?,
    val message: String,
)

@Schema(
    name = "SupplyDate",
    description = "The invoice's supply date (teljesítés) and the rule that gave it, or why it cannot be determined",
)
data class SupplyDateView(
    @field:Schema(description = "Null while it cannot be determined") val date: LocalDate?,
    @field:Schema(description = "The rule that decided; null while it cannot be determined") val rule: SupplyDateRule?,
    @field:Schema(description = "Which rule gave the date and why, or what is missing, in the request's language") val message: String,
    @field:Schema(description = "True when it cannot be determined: every return the invoice may belong to waits for it") val blocking:
        Boolean,
    @field:Schema(description = "What it waits for, while it cannot be determined; the page asks the owner for it") val missing:
        SupplyDateGap? = null,
    @field:Schema(
        description =
            "True when the due date that decided is the issue date, because the owner said the partner's invoices fall due on " +
                "their issue date (the partner's DUE_ON_ISSUE decision); the invoice prints none and the owner entered none",
    )
    val dueOnIssue: Boolean = false,
    @field:Schema(
        description =
            "For an invoice with goods acquired from another member state: the day their VAT is due, the issue date but at " +
                "the latest the 15th of the month after the supply (Áfa tv. 63. § (1)); it decides their VAT return",
    )
    val acquisitionTaxPoint: LocalDate? = null,
)

@Schema(
    description =
        "An invoice with each field's provenance, its failed checks, its other findings, " +
            "and (after a change) the returns it affected",
)
data class InvoiceDetail(
    @get:JsonUnwrapped val invoice: Invoice,
    @field:Schema(
        description = "Per field (lines as lines[<0-based index>].<part>): current value, source, confidence, originalValue, navValue",
    )
    val provenance: Map<String, FieldProvenance>,
    @field:Schema(description = "Failed checks: blocking ones stop a confirm unless overridden, the others ask for a look")
    val checks: List<InvoiceCheck>,
    @field:Schema(description = "Checks that need nothing: NAV's value used, a bank payment of the gross amount")
    val findings: List<InvoiceCheck>,
    @field:Schema(description = "The supply date the VAT period follows; null while the issue date or currency is missing")
    val supplyDate: SupplyDateView?,
    @field:Schema(description = "Present after a change: what it did to the returns")
    val filingImpact: List<FilingImpactView>?,
    @field:Schema(description = "The partner the invoice is with; null while nobody is linked")
    val partner: InvoicePartnerView? = null,
    @field:Schema(description = "The storno or modification chain the invoice is in; null when it is in none")
    val chain: InvoiceChainView? = null,
    @field:Schema(description = "For a sales invoice: how bank credits and cash pay it, and its cash payments; null for a purchase")
    val cashPayments: CashPaymentsView? = null,
)

@Schema(name = "CashPayments", description = "How a sales invoice is paid: by bank credits and in cash, as revenue counts it")
data class CashPaymentsView(
    @field:Schema(description = "The cash payments the owner recorded, by date") val payments: List<CashPaymentView>,
    @field:Schema(description = "Paid by bank credits; null while the invoice is incomplete and nothing can be counted on it")
    val paidByBank: Money?,
    @field:Schema(description = "Paid in cash, as far as it counts (never beyond the invoice); null while incomplete")
    val paidInCash: Money?,
    @field:Schema(description = "Still unpaid: the most a new cash payment may be; null while incomplete") val open: Money?,
    @field:Schema(
        description =
            "Asked when the invoice has a paid date no bank credit covers and no cash is recorded: record the open part on that day?",
    )
    val suggestion: CashSuggestionView?,
)

@Schema(name = "CashPayment")
data class CashPaymentView(
    val id: UUID,
    val date: LocalDate,
    val amount: Money,
)

@Schema(name = "CashSuggestion", description = "The cash payment the invoice's paid date suggests, with the question in words")
data class CashSuggestionView(
    val date: LocalDate,
    val amount: Money,
    @field:Schema(description = "The question, in the request's language") val message: String,
)

@Schema(
    name = "InvoiceChain",
    description = "The invoice's place in a storno or modification chain (NAV links each member to the original)",
)
data class InvoiceChainView(
    val role: ChainRole,
    @field:Schema(description = "The original's number, as the members print it") val baseNumber: String,
    @field:Schema(description = "The original; null while it is not in the app") val base: ChainInvoiceRef?,
    @field:Schema(description = "For the original: the storno that cancels it, the latest when several") val cancelledBy: ChainInvoiceRef?,
    @field:Schema(description = "The stornos and modifications of the original, in modification-index order")
    val members: List<ChainInvoiceRef>,
    @field:Schema(
        description =
            "For a storno with its original, and for an original its latest storno: whether that storno reverses " +
                "the original exactly; null otherwise",
    )
    val reversesExactly: Boolean?,
    @field:Schema(description = "For a storno: the figures it does not reverse exactly") val differences: List<MirrorDifference>,
    @field:Schema(description = "For a purchase storno: where its VAT correction counts; null otherwise")
    val correction: StornoCorrectionView? = null,
)

data class InvoicePartnerView(
    val id: PartnerId,
    val displayName: String,
    val link: InvoicePartnerBasis,
    val linkedBy: String?,
    val linkedAt: OffsetDateTime?,
)

/** Builds [InvoiceDetail] for the invoice and re-extraction endpoints. */
@Component
class InvoiceDetails(
    private val review: InvoiceReview,
    private val partnerLinks: InvoicePartnerLinks,
    private val partners: Partners,
    private val core: CoreInvoices,
    private val messages: Messages,
    private val chains: InvoiceChains,
    private val corrections: StornoCorrections,
    private val cash: CashPaymentService,
) {
    fun of(
        invoice: Invoice,
        impact: List<FilingImpact>? = null,
    ): InvoiceDetail {
        val supply = core.supplyDate(invoice)
        val (failed, findings) = (review.checks(invoice) + partnerChecks(invoice) + supplyCheck(supply)).partition { it.failed }
        val link = invoice.partnerLink
        val partner =
            link?.let { l ->
                partners
                    .refs(
                        listOf(l.partnerId),
                    )[l.partnerId]
                    ?.let { InvoicePartnerView(it.id, it.displayName, l.basis, l.linkedBy, l.linkedAt) }
            }
        val payment = cash.coverage(invoice)
        return InvoiceDetail(
            invoice.copy(payment = payment),
            InvoiceFields.provenance(invoice),
            failed,
            findings,
            supplyDate(supply, invoice),
            impact?.map(::view),
            partner,
            chains.of(invoice)?.let { chainView(invoice, it) },
            cashView(invoice, payment),
        )
    }

    private fun cashView(
        invoice: Invoice,
        payment: InvoicePayment?,
    ): CashPaymentsView? {
        if (invoice.direction != InvoiceDirection.OUTBOUND) return null
        val recorded = cash.of(invoice.id)
        val coverage = if (invoice.status == InvoiceStatus.CANCELLED) null else payment
        return CashPaymentsView(
            payments = recorded.map { CashPaymentView(it.id.value, it.date, it.amount) },
            paidByBank = coverage?.byBank,
            paidInCash = coverage?.inCash,
            open = coverage?.unpaid,
            suggestion =
                cash.question(invoice, coverage, recorded)?.let {
                    CashSuggestionView(it.date, it.amount, messages.forRequest(it.message))
                },
        )
    }

    private fun chainView(
        invoice: Invoice,
        chain: InvoiceChain,
    ): InvoiceChainView {
        val role = chain.roleOf(invoice)
        val storno = role == ChainRole.STORNO && chain.base != null
        val differences = if (storno) chains.differences(invoice, chain) else emptyList()
        val cancelledBy = if (role == ChainRole.ORIGINAL) chain.stornos.lastOrNull() else null
        return InvoiceChainView(
            role = role,
            baseNumber = chain.baseNumber,
            base = chain.base?.let(ChainInvoiceRef::of),
            cancelledBy = cancelledBy?.let(ChainInvoiceRef::of),
            members = chain.members.map(ChainInvoiceRef::of),
            reversesExactly =
                when {
                    storno -> differences.isEmpty()
                    cancelledBy != null -> chains.differences(cancelledBy, chain).isEmpty()
                    else -> null
                },
            differences = differences,
            correction = if (role == ChainRole.STORNO) corrections.of(invoice, chain) else null,
        )
    }

    /**
     * The owner's chosen partner while the printed tax number is another partner's (INFO, design
     * §4.2), and a printed name several partners share with no tax number to tell them apart
     * (a WARNING: the owner picks the partner).
     */
    private fun partnerChecks(invoice: Invoice): List<InvoiceCheck> {
        val party = partnerLinks.party(invoice) ?: return emptyList()
        val link = invoice.partnerLink
        val strongHolders = partners.holdersOfStrongIdentifiers(party)
        return when {
            link?.basis == InvoicePartnerBasis.OWNER && strongHolders.isNotEmpty() && link.partnerId !in strongHolders -> {
                val holder = partners.refs(strongHolders).values.firstOrNull() ?: return emptyList()
                listOf(InvoiceCheck.of(null, "PARTNER_LINK_DIFFERS", CheckLevel.INFO, "partner" to holder.displayName))
            }

            link == null && strongHolders.isEmpty() && partners.holdersOfName(party.name).size > 1 -> {
                listOf(InvoiceCheck.of(null, "PARTNER_AMBIGUOUS", CheckLevel.WARNING, "name" to party.name))
            }

            else -> {
                emptyList()
            }
        }
    }

    /**
     * A supply date that cannot be determined, as a WARNING on each field to fill in, so the page's
     * problems list it with the rest and marks every field it asks for; it blocks the VAT returns,
     * not the confirm.
     */
    private fun supplyCheck(supply: SupplyDate?): List<InvoiceCheck> {
        val issue = (supply as? SupplyDate.Undetermined)?.issue ?: return emptyList()
        return SUPPLY_FIELDS.getValue(issue.key.substringAfter('.')).map { field ->
            InvoiceCheck(field, SUPPLY_DATE_UNKNOWN, CheckLevel.WARNING, issue.asText())
        }
    }

    private fun supplyDate(
        supply: SupplyDate?,
        invoice: Invoice,
    ): SupplyDateView? =
        when (supply) {
            null -> {
                null
            }

            is SupplyDate.Determined -> {
                val acquired = invoice.lines.any { it.vatTreatment == VatTreatment.EU_GOODS_PURCHASE }
                SupplyDateView(
                    supply.date,
                    supply.rule,
                    messages.forRequest(supply.basis),
                    blocking = false,
                    dueOnIssue = supply.dueOnIssue,
                    acquisitionTaxPoint =
                        invoice.issueDate?.takeIf { acquired }?.let {
                            VatLines.goodsAcquisitionTaxPoint(
                                it,
                                supply.date,
                            )
                        },
                )
            }

            is SupplyDate.Undetermined -> {
                SupplyDateView(null, null, messages.forRequest(supply.issue.asText()), blocking = true, missing = supply.gap)
            }
        }

    private fun view(i: FilingImpact) =
        FilingImpactView(i.outcome, i.filingId, i.alertId, i.label?.let(messages::forRequest), messages.forRequest(i.message))

    private companion object {
        const val SUPPLY_DATE_UNKNOWN = "SUPPLY_DATE_UNKNOWN"

        private val PERIOD_DAYS = listOf("billingPeriodStart", "billingPeriodEnd")

        /** The fields each case of an unknown supply date asks the owner to fill in (core SupplyDates). */
        val SUPPLY_FIELDS =
            mapOf(
                "kind" to listOf("billingKind"),
                "dueDate" to listOf("paymentDueDate"),
                "paidDate" to listOf("paidDate"),
                "period" to PERIOD_DAYS,
                "periodReversed" to PERIOD_DAYS,
                "periodTooLong" to PERIOD_DAYS,
                "supplyDate" to listOf("deliveryDate"),
                "importVatPaid" to listOf("paidDate"),
            )
    }
}
