package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.invoice.api.AssetSale
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.InvoiceVatLineRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE_VAT_LINE
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.forintAmount
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetKind
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.YearMonth

/** The `invoice_vat_line` rows of an invoice. */
@Repository
class InvoiceLineRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    fun replace(
        invoiceId: InvoiceId,
        lines: List<InvoiceLine>,
    ) {
        val now = clock.instant().utc()
        dsl.deleteFrom(INVOICE_VAT_LINE).where(INVOICE_VAT_LINE.INVOICE_ID.eq(invoiceId.value)).execute()
        lines.forEach { line ->
            dsl
                .insertInto(INVOICE_VAT_LINE)
                .set(INVOICE_VAT_LINE.ID, Ids.newId(clock))
                .set(INVOICE_VAT_LINE.INVOICE_ID, invoiceId.value)
                .set(INVOICE_VAT_LINE.LINE_NO, line.lineNo)
                .set(INVOICE_VAT_LINE.DESCRIPTION, line.description)
                .set(INVOICE_VAT_LINE.VAT_RATE, line.vatRate)
                .set(INVOICE_VAT_LINE.NET_AMOUNT, line.netAmount)
                .set(INVOICE_VAT_LINE.VAT_AMOUNT, line.vatAmount)
                .set(INVOICE_VAT_LINE.GROSS_AMOUNT, line.grossAmount)
                .set(INVOICE_VAT_LINE.NET_HUF, line.netHuf?.forintAmount())
                .set(INVOICE_VAT_LINE.VAT_HUF, line.vatHuf?.forintAmount())
                .set(INVOICE_VAT_LINE.VAT_TREATMENT, line.vatTreatment?.name)
                .set(INVOICE_VAT_LINE.DEDUCTIBLE_SHARE, line.deductibleShare)
                .set(INVOICE_VAT_LINE.TAX_POINT, line.taxPoint)
                .set(INVOICE_VAT_LINE.VAT_EXEMPTION_CASE, line.vatExemptionCase)
                .set(INVOICE_VAT_LINE.VAT_OUT_OF_SCOPE_CASE, line.vatOutOfScopeCase)
                .set(INVOICE_VAT_LINE.DOMESTIC_REVERSE_CHARGE, line.domesticReverseCharge)
                .set(INVOICE_VAT_LINE.SUPPLY_KIND, line.supplyKind?.name)
                .set(INVOICE_VAT_LINE.ADVANCE, line.advance)
                .set(INVOICE_VAT_LINE.HUF_PRINTED, line.hufPrinted)
                .set(INVOICE_VAT_LINE.TREATMENT_BASIS, line.treatmentBasis?.let { JSONB.valueOf(json.write(it)) })
                .set(INVOICE_VAT_LINE.CAPITAL_ASSET, line.capitalAsset?.name)
                .set(INVOICE_VAT_LINE.CAPITAL_ASSET_IN_USE_FROM, line.capitalAssetInUseFrom?.atDay(1))
                .set(INVOICE_VAT_LINE.SOLD_ASSET_INVOICE_ID, line.soldAssetInvoiceId?.value)
                .set(INVOICE_VAT_LINE.CREATED_AT, now)
                .set(INVOICE_VAT_LINE.UPDATED_AT, now)
                .execute()
        }
    }

    /** Every sale line the owner linked to the purchase of the asset it sells. */
    fun assetSales(): List<AssetSale> =
        dsl
            .select(INVOICE_VAT_LINE.INVOICE_ID, INVOICE_VAT_LINE.LINE_NO, INVOICE_VAT_LINE.SOLD_ASSET_INVOICE_ID)
            .from(INVOICE_VAT_LINE)
            .where(INVOICE_VAT_LINE.SOLD_ASSET_INVOICE_ID.isNotNull)
            .orderBy(INVOICE_VAT_LINE.INVOICE_ID, INVOICE_VAT_LINE.LINE_NO)
            .fetch { r ->
                AssetSale(
                    InvoiceId(checkNotNull(r.value1()) { "invoice_id is null" }),
                    checkNotNull(r.value2()) { "line_no is null" },
                    InvoiceId(checkNotNull(r.value3()) { "sold_asset_invoice_id is null" }),
                )
            }

    /** The invoices with a line the owner marked as a capital asset. */
    fun withCapitalAssets(): List<InvoiceId> =
        dsl
            .selectDistinct(INVOICE_VAT_LINE.INVOICE_ID)
            .from(INVOICE_VAT_LINE)
            .where(INVOICE_VAT_LINE.CAPITAL_ASSET.isNotNull)
            .fetch { InvoiceId(checkNotNull(it.value1()) { "invoice_id is null" }) }

    /** The lines of [invoiceId] in line order. */
    fun of(invoiceId: InvoiceId): List<InvoiceLine> =
        dsl
            .selectFrom(INVOICE_VAT_LINE)
            .where(INVOICE_VAT_LINE.INVOICE_ID.eq(invoiceId.value))
            .orderBy(INVOICE_VAT_LINE.LINE_NO)
            .fetch(::map)

    private fun map(r: InvoiceVatLineRecord) =
        InvoiceLine(
            lineNo = r.lineNo,
            description = r.description,
            vatRate = r.vatRate,
            netAmount = r.netAmount,
            vatAmount = r.vatAmount,
            grossAmount = r.grossAmount,
            netHuf = r.netHuf?.let(Forint::of),
            vatHuf = r.vatHuf?.let(Forint::of),
            vatTreatment = r.vatTreatment?.let(VatTreatment::valueOf),
            deductibleShare = checkNotNull(r.deductibleShare) { "deductible_share is null" },
            taxPoint = r.taxPoint,
            vatExemptionCase = r.vatExemptionCase,
            vatOutOfScopeCase = r.vatOutOfScopeCase,
            domesticReverseCharge = checkNotNull(r.domesticReverseCharge) { "domestic_reverse_charge is null" },
            supplyKind = r.supplyKind?.let(SupplyKind::valueOf),
            advance = checkNotNull(r.advance) { "advance is null" },
            hufPrinted = checkNotNull(r.hufPrinted) { "huf_printed is null" },
            treatmentBasis = r.treatmentBasis?.let { json.read(it.data(), Text::class.java) },
            capitalAsset = r.capitalAsset?.let(CapitalAssetKind::valueOf),
            capitalAssetInUseFrom = r.capitalAssetInUseFrom?.let(YearMonth::from),
            soldAssetInvoiceId = r.soldAssetInvoiceId?.let(::InvoiceId),
        )
}
