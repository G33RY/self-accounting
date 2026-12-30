package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.invoice.api.CheckLevel
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.FxRateSource
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceCheck
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceError
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceKeys
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.LinePatch
import hu.gergoimre.selfaccounting.app.invoice.api.ReadingIssues
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.requireHuf
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * What the owner's changes make of an invoice, checked against the rules before anything is
 * written: a correction, a confirmation, a new reading taken. The caller writes the result.
 */
@Component
class InvoiceEdits(
    private val repo: Invoices,
    private val review: InvoiceReview,
    private val forints: InvoiceForints,
    private val clock: Clock,
) {
    /** An owner's correction, checked; nothing is written yet. */
    data class Correction(
        val invoice: Invoice,
        val changes: Map<String, Map<String, String?>>,
        val navChanged: List<String>,
        val reason: String?,
        val humanClassified: Boolean,
        /** The owner changed a capital asset mark or a sold asset's link, which no field diff shows. */
        val assetMarksChanged: Boolean,
    )

    /** [current] with [patch] applied, refused as [InvoiceService.patch] says. */
    fun corrected(
        current: Invoice,
        patch: InvoicePatch,
    ): Correction {
        requireAllowed(current.id, patch)
        val currency = patch.currency ?: current.currency
        val fxRate = patch.fxRate ?: current.fxRate
        val byHand = Catalog.text("classification.manualOn", "date" to LocalDate.now(clock))
        val lines = patch.lines?.let { patchedLines(it, byHand) }
        var updated =
            forints.of(withPatchedDetails(withPatchedBilling(withPatchedParties(current, patch), patch), patch, currency, fxRate, lines))
        val humanClassified = lines != null && lines.isNotEmpty() && lines.all { it.vatTreatment != null }
        if (humanClassified) {
            updated =
                updated.copy(
                    classificationStatus = ClassificationStatus.CONFIRMED,
                    classificationReasons = listOf(byHand),
                )
        }
        updated = withDedupeKey(updated, current)
        requireAssetMarks(updated)

        val changes = InvoiceFields.diff(InvoiceFields.values(current), InvoiceFields.values(updated))
        val held = InvoiceFields.values(current)
        // Only a value that is NAV's needs a reason: one the AI read differently from NAV is not NAV's.
        val navChanged = changes.keys.filter { held[it] != null && held[it] == current.navValues?.get(it) }
        val reason = patch.reason?.trim()?.takeIf { it.isNotEmpty() }
        if (navChanged.isNotEmpty() && reason == null) {
            throw InvoiceError.NAV_CORRECTION_NEEDS_REASON.exception("fields" to navChanged.map { Catalog.text("field.$it") })
        }
        updated = updated.copy(fieldSources = current.fieldSources + changes.keys.associateWith { FieldSource.OWNER })
        val assetMarksChanged = lines != null && assetMarks(current.lines) != assetMarks(updated.lines)
        return Correction(updated, changes, navChanged, reason, humanClassified, assetMarksChanged)
    }

    /** Confirming goes through its own action, a currency is an ISO 4217 code and the rate source one of [FxRateSource]. */
    private fun requireAllowed(
        id: InvoiceId,
        patch: InvoicePatch,
    ) {
        val refusal =
            when {
                patch.status == InvoiceStatus.CONFIRMED -> {
                    InvoiceError.CONFIRM_VIA_ACTION.exception("id" to id)
                }

                patch.currency != null && !patch.currency.matches(CURRENCY_CODE) -> {
                    InvoiceError.BAD_CURRENCY.exception("currency" to patch.currency)
                }

                patch.fxRateSource != null && FxRateSource.entries.none { it.name == patch.fxRateSource } -> {
                    InvoiceError.BAD_FX_RATE_SOURCE.exception("source" to patch.fxRateSource)
                }

                else -> {
                    null
                }
            }
        if (refusal != null) throw refusal
    }

    /**
     * A capital asset mark, with the month the asset was first put to use, belongs on a purchase line; a sale
     * line names the asset it sells by another invoice that is a purchase (the owner's decision of 2026-12-30).
     */
    private fun requireAssetMarks(invoice: Invoice) {
        for (line in invoice.lines) {
            val markRefused =
                (line.capitalAsset == null) != (line.capitalAssetInUseFrom == null) ||
                    (line.capitalAsset != null && invoice.direction != InvoiceDirection.INBOUND)
            if (markRefused) throw InvoiceError.BAD_CAPITAL_ASSET.exception("line" to line.lineNo)
            val sold = line.soldAssetInvoiceId ?: continue
            val purchase = if (sold == invoice.id) null else repo.find(sold)
            if (invoice.direction != InvoiceDirection.OUTBOUND || purchase?.direction != InvoiceDirection.INBOUND) {
                throw InvoiceError.BAD_SOLD_ASSET.exception("line" to line.lineNo)
            }
        }
    }

    private fun assetMarks(lines: List<InvoiceLine>) =
        lines.map { Triple(it.capitalAsset, it.capitalAssetInUseFrom, it.soldAssetInvoiceId) }

    /** The owner's lines, numbered from 1; the forint amounts follow in [InvoiceForints]. */
    private fun patchedLines(
        patches: List<LinePatch>,
        byHand: Text,
    ): List<InvoiceLine> {
        val lines =
            patches.mapIndexed { i, l ->
                InvoiceLine(
                    lineNo = i + 1,
                    description = l.description,
                    vatRate = l.vatRate,
                    netAmount = l.netAmount,
                    vatAmount = l.vatAmount,
                    grossAmount = l.grossAmount,
                    netHuf = l.netHuf?.requireHuf("lines.$i.netHuf"),
                    vatHuf = l.vatHuf?.requireHuf("lines.$i.vatHuf"),
                    vatTreatment = l.vatTreatment,
                    deductibleShare = l.deductibleShare ?: BigDecimal.ONE,
                    taxPoint = l.taxPoint,
                    vatExemptionCase = l.vatExemptionCase,
                    vatOutOfScopeCase = l.vatOutOfScopeCase,
                    domesticReverseCharge = l.domesticReverseCharge ?: false,
                    supplyKind = l.supplyKind,
                    advance = l.advance ?: false,
                    hufPrinted = l.netHuf != null && l.vatHuf != null,
                    treatmentBasis = l.vatTreatment?.let { byHand },
                    capitalAsset = l.capitalAsset,
                    capitalAssetInUseFrom = l.capitalAssetInUseFrom,
                    soldAssetInvoiceId = l.soldAssetInvoiceId?.let(::InvoiceId),
                )
            }
        if (lines.any { it.deductibleShare < BigDecimal.ZERO || it.deductibleShare > BigDecimal.ONE }) {
            throw InvoiceError.BAD_DEDUCTIBLE_SHARE.exception()
        }
        return lines
    }

    /** [current] with the patched invoice number, direction and partner details. */
    private fun withPatchedParties(
        current: Invoice,
        patch: InvoicePatch,
    ): Invoice =
        current.copy(
            direction = patch.direction ?: current.direction,
            invoiceNumber = patch.invoiceNumber ?: current.invoiceNumber,
            supplierName = patch.supplierName ?: current.supplierName,
            supplierTaxNumber = patch.supplierTaxNumber ?: current.supplierTaxNumber,
            supplierEuVatNumber = patch.supplierEuVatNumber ?: current.supplierEuVatNumber,
            supplierCountry = patch.supplierCountry ?: current.supplierCountry,
            customerName = patch.customerName ?: current.customerName,
            customerTaxNumber = patch.customerTaxNumber ?: current.customerTaxNumber,
            customerEuVatNumber = patch.customerEuVatNumber ?: current.customerEuVatNumber,
            customerCountry = patch.customerCountry ?: current.customerCountry,
        )

    /** [current] with the patched billing: what it bills, the period and the payment day (core SupplyDates). */
    private fun withPatchedBilling(
        current: Invoice,
        patch: InvoicePatch,
    ): Invoice =
        current.copy(
            billingKind = patch.billingKind ?: current.billingKind,
            billingPeriodStart = patch.billingPeriodStart ?: current.billingPeriodStart,
            billingPeriodEnd = patch.billingPeriodEnd ?: current.billingPeriodEnd,
            paidDate = patch.paidDate ?: current.paidDate,
        )

    /** [current] with the patched dates, amounts, exchange rate, status and lines. */
    private fun withPatchedDetails(
        current: Invoice,
        patch: InvoicePatch,
        currency: String?,
        fxRate: BigDecimal?,
        lines: List<InvoiceLine>?,
    ): Invoice =
        current.copy(
            issueDate = patch.issueDate ?: current.issueDate,
            deliveryDate = patch.deliveryDate ?: current.deliveryDate,
            paymentDueDate = patch.paymentDueDate ?: current.paymentDueDate,
            currency = currency,
            netAmount = patch.netAmount ?: current.netAmount,
            vatAmount = patch.vatAmount ?: current.vatAmount,
            grossAmount = patch.grossAmount ?: current.grossAmount,
            fxRate = fxRate,
            fxRateDate = patch.fxRateDate ?: current.fxRateDate,
            fxRateSource = patch.fxRateSource ?: current.fxRateSource,
            goodsOrServices = patch.goodsOrServices ?: current.goodsOrServices,
            reverseChargeText = patch.reverseChargeText ?: current.reverseChargeText,
            status = patch.status ?: current.status,
            lines = lines ?: current.lines,
            // Lines typed by the owner replace what the source reported, problems included.
            sourceIssues = if (lines != null) emptyList() else current.sourceIssues,
        )

    /** [updated] under its new dedupe key, refused when another invoice has it; [current]'s key when it has none. */
    private fun withDedupeKey(
        updated: Invoice,
        current: Invoice,
    ): Invoice {
        val newKey =
            InvoiceKeys.dedupeKey(
                updated.direction,
                updated.invoiceNumber,
                updated.supplierTaxNumber,
                updated.supplierEuVatNumber,
                updated.supplierName,
            )
        if (newKey != null && newKey != current.dedupeKey && takenByAnother(newKey, current.id)) {
            throw InvoiceError.DUPLICATE.exception("key" to newKey)
        }
        return updated.copy(dedupeKey = newKey ?: current.dedupeKey)
    }

    /** The confirmed [invoice], with the blocking checks the owner overrode; refused as [InvoiceService.confirm] says. */
    fun confirmed(
        invoice: Invoice,
        overrideReason: String?,
        actor: String,
    ): Pair<Invoice, List<InvoiceCheck>> {
        val id = invoice.id
        if (invoice.status == InvoiceStatus.CANCELLED) throw InvoiceError.CANCELLED.exception("id" to id)
        val blocking = review.checks(invoice).filter { it.level == CheckLevel.BLOCKING }
        val reason = overrideReason?.trim()?.takeIf { it.isNotEmpty() }
        if (blocking.isNotEmpty() && reason == null) {
            throw InvoiceError.BLOCKING_CHECKS.exception("id" to id, "checks" to blocking.joinToString { it.code })
        }
        val now = OffsetDateTime.now(clock)
        return Pair(
            invoice.copy(
                status = InvoiceStatus.CONFIRMED,
                verification =
                    if (invoice.verification ==
                        Verification.AI_UNVERIFIED
                    ) {
                        Verification.OWNER_VERIFIED
                    } else {
                        invoice.verification
                    },
                verifiedAt = now,
                verifiedBy = actor,
            ),
            blocking,
        )
    }

    /** What taking a reading changes, checked; nothing is written yet. */
    data class Rereading(
        val invoice: Invoice,
        val taken: List<String>,
        val skipped: List<String>,
        val changes: Map<String, Map<String, String?>>,
    )

    /** [current] with [reading]'s values taken, as [InvoiceService.applyReading] says. */
    fun reread(
        current: Invoice,
        reading: InvoiceData,
        fields: List<String>?,
    ): Rereading {
        fields?.firstOrNull { it !in InvoiceFields.NAMES }?.let { throw InvoiceError.UNKNOWN_FIELD.exception("field" to it) }
        val now = InvoiceFields.values(current)
        val proposed = InvoiceFields.values(reading)
        val differing = InvoiceFields.NAMES.filter { now[it] != proposed[it] }
        val nav = differing.filter { current.fieldSources[it] == FieldSource.NAV }
        if (fields != null) fields.firstOrNull { it in nav }?.let { throw InvoiceError.NAV_VALUE_KEPT.exception("field" to it) }
        val skipped =
            if (fields ==
                null
            ) {
                differing.filter { current.fieldSources[it] == FieldSource.OWNER } + nav
            } else {
                differing.filter { it !in fields }
            }
        val taken = differing.filter { it !in skipped }
        val taking = InvoiceFields.take(current, reading, taken)
        val withReading =
            if (InvoiceFields.LINES in taken) {
                taking.copy(sourceIssues = ReadingIssues.replaced(current.sourceIssues, reading.sourceIssues))
            } else {
                taking
            }
        val updated =
            withDedupeKey(
                forints.of(withReading.copy(fieldSources = current.fieldSources + taken.associateWith { FieldSource.CLAUDE })),
                current,
            )
        return Rereading(updated, taken, skipped, InvoiceFields.diff(now, InvoiceFields.values(updated)))
    }

    /**
     * Another invoice has [dedupeKey]. The invoice itself can have it already when a write that came
     * first gave it that key: then this write lost the race (409), it is no duplicate.
     */
    private fun takenByAnother(
        dedupeKey: String,
        id: InvoiceId,
    ): Boolean = repo.findIdByDedupeKey(dedupeKey).let { it != null && it != id }

    private companion object {
        val CURRENCY_CODE = Regex("[A-Z]{3}")
    }
}
