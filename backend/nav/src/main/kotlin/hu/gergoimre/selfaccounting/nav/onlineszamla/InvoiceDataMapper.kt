package hu.gergoimre.selfaccounting.nav.onlineszamla

import hu.gergoimre.selfaccounting.nav.common.NavTime
import hu.gergoimre.selfaccounting.nav.common.navNormalized
import hu.gergoimre.selfaccounting.nav.xml.osa.base.AddressType
import hu.gergoimre.selfaccounting.nav.xml.osa.base.TaxNumberType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.CustomerInfoType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceData
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.SummaryType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.SupplierInfoType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.VatRateType

/** Projects NAV's JAXB `InvoiceData` onto [NavInvoice]. */
object InvoiceDataMapper {
    /**
     * One [NavInvoice] per invoice in the data report: one for an ordinary invoice, one per
     * `batchInvoice` for a batch modification. [operation] and [audit] come from the query that
     * returned the data, since InvoiceData does not carry them.
     */
    fun toNavInvoices(
        data: InvoiceData,
        direction: InvoiceDirection,
        operation: InvoiceOperation? = null,
        audit: AuditData? = null,
    ): List<NavInvoice> {
        val main = data.invoiceMain ?: throw InvoiceDataException("invoiceMain is missing")
        val single = main.invoice
        return if (single != null) {
            listOf(map(data, single, null, direction, operation, audit))
        } else {
            main.batchInvoice.map { map(data, it.invoice, it.batchIndex, direction, operation, audit) }
        }
    }

    private fun map(
        data: InvoiceData,
        invoice: InvoiceType,
        batchIndex: Int?,
        direction: InvoiceDirection,
        operation: InvoiceOperation?,
        audit: AuditData?,
    ): NavInvoice {
        val head = invoice.invoiceHead ?: throw InvoiceDataException("invoiceHead is missing on ${data.invoiceNumber}")
        val detail = head.invoiceDetail
        val start = detail.invoiceDeliveryPeriodStart
        val end = detail.invoiceDeliveryPeriodEnd
        return NavInvoice(
            direction = direction,
            invoiceNumber = data.invoiceNumber,
            issueDate = NavTime.toLocalDate(data.invoiceIssueDate),
            category = InvoiceCategory.valueOf(detail.invoiceCategory.name),
            completeInvoice = data.isCompletenessIndicator,
            batchIndex = batchIndex,
            operation = operation,
            modification =
                invoice.invoiceReference?.let {
                    ModificationReference(it.originalInvoiceNumber, it.isModifyWithoutMaster, it.modificationIndex)
                },
            supplier = supplier(head.supplierInfo),
            customer = head.customerInfo?.let(::customer),
            deliveryDate = NavTime.toLocalDate(detail.invoiceDeliveryDate),
            deliveryPeriod = if (start != null && end != null) DatePeriod(NavTime.toLocalDate(start), NavTime.toLocalDate(end)) else null,
            accountingDeliveryDate = detail.invoiceAccountingDeliveryDate?.let(NavTime::toLocalDate),
            periodicalSettlement = detail.isPeriodicalSettlement,
            smallBusinessIndicator = detail.isSmallBusinessIndicator,
            currency = detail.currencyCode,
            exchangeRate = detail.exchangeRate.navNormalized(),
            utilitySettlement = detail.isUtilitySettlementIndicator,
            selfBilling = detail.isSelfBillingIndicator,
            paymentMethod = detail.paymentMethod?.let { PaymentMethod.valueOf(it.name) },
            paymentDate = detail.paymentDate?.let(NavTime::toLocalDate),
            cashAccounting = detail.isCashAccountingIndicator,
            appearance = detail.invoiceAppearance?.let { InvoiceAppearance.valueOf(it.name) },
            lines =
                invoice.invoiceLines
                    ?.line
                    .orEmpty()
                    .map(::line),
            summary = summary(invoice.invoiceSummary),
            audit = audit,
        )
    }

    private fun supplier(info: SupplierInfoType) =
        Supplier(
            name = info.supplierName,
            taxNumber = taxNumber(info.supplierTaxNumber),
            groupMemberTaxNumber = info.groupMemberTaxNumber?.let(::taxNumber),
            communityVatNumber = info.communityVatNumber,
            address = address(info.supplierAddress),
            bankAccountNumber = info.supplierBankAccountNumber,
            individualExemption = info.isIndividualExemption,
        )

    private fun customer(info: CustomerInfoType): Customer {
        val vat = info.customerVatData
        return Customer(
            vatStatus = CustomerVatStatus.valueOf(info.customerVatStatus.name),
            name = info.customerName,
            taxNumber = vat?.customerTaxNumber?.let(::taxNumber),
            groupMemberTaxNumber = vat?.customerTaxNumber?.groupMemberTaxNumber?.let(::taxNumber),
            communityVatNumber = vat?.communityVatNumber,
            thirdStateTaxId = vat?.thirdStateTaxId,
            address = info.customerAddress?.let(::address),
            bankAccountNumber = info.customerBankAccountNumber,
        )
    }

    private fun taxNumber(t: TaxNumberType) = HuTaxNumber(t.taxpayerId, t.vatCode, t.countyCode)

    private fun address(a: AddressType): Address {
        a.simpleAddress?.let {
            return Address(it.countryCode, it.postalCode, it.city, it.region, it.additionalAddressDetail)
        }
        val d = a.detailedAddress ?: throw InvoiceDataException("address has neither simpleAddress nor detailedAddress")
        val street =
            listOfNotNull(
                d.streetName,
                d.publicPlaceCategory,
                d.number,
                d.building?.let { "$it. ép." },
                d.staircase?.let { "$it. lh." },
                d.floor?.let { "$it. em." },
                d.door?.let { "$it. ajtó" },
                d.lotNumber?.let { "hrsz. $it" },
            ).joinToString(" ").ifBlank { null }
        return Address(d.countryCode, d.postalCode, d.city, d.region, street)
    }

    private fun line(l: LineType): InvoiceLine {
        val normal = l.lineAmountsNormal
        val simplified = l.lineAmountsSimplified
        val amounts =
            when {
                normal != null -> {
                    LineAmounts.Normal(
                        vatRate = VatRates.of(normal.lineVatRate),
                        netAmount = normal.lineNetAmountData.lineNetAmount.navNormalized(),
                        netAmountHuf = normal.lineNetAmountData.lineNetAmountHUF.navNormalized(),
                        vatAmount = normal.lineVatData?.lineVatAmount?.navNormalized(),
                        vatAmountHuf = normal.lineVatData?.lineVatAmountHUF?.navNormalized(),
                        grossAmount = normal.lineGrossAmountData?.lineGrossAmountNormal?.navNormalized(),
                        grossAmountHuf = normal.lineGrossAmountData?.lineGrossAmountNormalHUF?.navNormalized(),
                    )
                }

                simplified != null -> {
                    LineAmounts.Simplified(
                        vatRate = VatRates.of(simplified.lineVatRate),
                        grossAmount = simplified.lineGrossAmountSimplified.navNormalized(),
                        grossAmountHuf = simplified.lineGrossAmountSimplifiedHUF.navNormalized(),
                    )
                }

                else -> {
                    null
                }
            }
        return InvoiceLine(
            lineNumber = l.lineNumber.intValueExact(),
            modificationReference =
                l.lineModificationReference?.let {
                    LineModificationReference(it.lineNumberReference.intValueExact(), LineOperation.valueOf(it.lineOperation.name))
                },
            nature = l.lineNatureIndicator?.let { LineNature.valueOf(it.name) },
            description = l.lineDescription,
            quantity = l.quantity?.navNormalized(),
            unitOfMeasure = l.unitOfMeasure?.name,
            unitOfMeasureOwn = l.unitOfMeasureOwn,
            unitPrice = l.unitPrice?.navNormalized(),
            unitPriceHuf = l.unitPriceHUF?.navNormalized(),
            advance = l.advanceData?.isAdvanceIndicator == true,
            intermediatedService = l.isIntermediatedService,
            amounts = amounts,
            aggregateExchangeRate = l.aggregateInvoiceLineData?.lineExchangeRate?.navNormalized(),
            aggregateDeliveryDate = l.aggregateInvoiceLineData?.lineDeliveryDate?.let(NavTime::toLocalDate),
        )
    }

    private fun summary(s: SummaryType?): InvoiceSummary {
        if (s == null) throw InvoiceDataException("invoiceSummary is missing")
        val normal = s.summaryNormal
        return InvoiceSummary(
            byVatRate =
                normal?.summaryByVatRate.orEmpty().map {
                    VatRateSummary(
                        vatRate = VatRates.of(it.vatRate),
                        netAmount = it.vatRateNetData.vatRateNetAmount.navNormalized(),
                        netAmountHuf = it.vatRateNetData.vatRateNetAmountHUF.navNormalized(),
                        vatAmount = it.vatRateVatData.vatRateVatAmount.navNormalized(),
                        vatAmountHuf = it.vatRateVatData.vatRateVatAmountHUF.navNormalized(),
                        grossAmount = it.vatRateGrossData?.vatRateGrossAmount?.navNormalized(),
                        grossAmountHuf = it.vatRateGrossData?.vatRateGrossAmountHUF?.navNormalized(),
                    )
                },
            simplified =
                s.summarySimplified.map {
                    SimplifiedSummary(
                        VatRates.of(it.vatRate),
                        it.vatContentGrossAmount.navNormalized(),
                        it.vatContentGrossAmountHUF.navNormalized(),
                    )
                },
            netAmount = normal?.invoiceNetAmount?.navNormalized(),
            netAmountHuf = normal?.invoiceNetAmountHUF?.navNormalized(),
            vatAmount = normal?.invoiceVatAmount?.navNormalized(),
            vatAmountHuf = normal?.invoiceVatAmountHUF?.navNormalized(),
            grossAmount = s.summaryGrossData?.invoiceGrossAmount?.navNormalized(),
            grossAmountHuf = s.summaryGrossData?.invoiceGrossAmountHUF?.navNormalized(),
        )
    }
}

/** The [VatRate] of NAV's VatRateType choice. */
private object VatRates {
    fun of(v: VatRateType?): VatRate {
        if (v == null) throw InvoiceDataException("VAT rate is missing")
        return rateOrCase(v) ?: specialScheme(v) ?: throw InvoiceDataException("VAT rate has none of the VatRateType choices")
    }

    /** The VatRateType choices of a rate, a VAT content, an exemption or an out-of-scope case. */
    private fun rateOrCase(v: VatRateType): VatRate? =
        v.vatPercentage?.let { VatRate.Percentage(it.navNormalized()) }
            ?: v.vatContent?.let { VatRate.Content(it.navNormalized()) }
            ?: v.vatExemption?.let { VatRate.Exemption(it.case, it.reason) }
            ?: v.vatOutOfScope?.let { VatRate.OutOfScope(it.case, it.reason) }

    /** The other VatRateType choices: domestic reverse charge, margin scheme, amount mismatch, no VAT charged. */
    private fun specialScheme(v: VatRateType): VatRate? =
        VatRate.DomesticReverseCharge.takeIf { v.isVatDomesticReverseCharge == true }
            ?: v.marginSchemeIndicator?.let { VatRate.MarginScheme(it.name) }
            ?: v.vatAmountMismatch?.let { VatRate.AmountMismatch(it.vatRate.navNormalized(), it.case) }
            ?: VatRate.NoVatCharge.takeIf { v.isNoVatCharge == true }
}

/** The invoice data is not what invoiceData.xsd promises (or uses a structure this projection does not know). */
class InvoiceDataException(
    message: String,
) : RuntimeException(message)
