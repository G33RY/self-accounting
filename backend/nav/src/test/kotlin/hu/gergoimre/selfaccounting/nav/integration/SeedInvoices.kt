package hu.gergoimre.selfaccounting.nav.integration

import hu.gergoimre.selfaccounting.nav.common.NavTime
import hu.gergoimre.selfaccounting.nav.onlineszamla.Address
import hu.gergoimre.selfaccounting.nav.onlineszamla.HuTaxNumber
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataCodec
import hu.gergoimre.selfaccounting.nav.xml.osa.base.AddressType
import hu.gergoimre.selfaccounting.nav.xml.osa.base.InvoiceAppearanceType
import hu.gergoimre.selfaccounting.nav.xml.osa.base.InvoiceCategoryType
import hu.gergoimre.selfaccounting.nav.xml.osa.base.PaymentMethodType
import hu.gergoimre.selfaccounting.nav.xml.osa.base.SimpleAddressType
import hu.gergoimre.selfaccounting.nav.xml.osa.base.TaxNumberType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.CustomerInfoType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.CustomerTaxNumberType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.CustomerVatDataType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.CustomerVatStatusType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.DetailedReasonType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceData
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceDetailType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceHeadType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceMainType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceReferenceType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.InvoiceType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineAmountsNormalType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineGrossAmountDataType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineModificationReferenceType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineNatureIndicatorType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineNetAmountDataType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineOperationType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LineVatDataType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.LinesType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.SummaryByVatRateType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.SummaryGrossDataType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.SummaryNormalType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.SummaryType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.SupplierInfoType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.UnitOfMeasureType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.VatRateGrossDataType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.VatRateNetDataType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.VatRateType
import hu.gergoimre.selfaccounting.nav.xml.osa.data.VatRateVatDataType
import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDate

/** The party data the seed invoices need, taken from queryTaxpayer so NAV's address checks pass. */
data class SeedParty(
    val name: String,
    val taxNumber: HuTaxNumber?,
    val address: Address,
    val communityVatNumber: String? = null,
    /** As a supplier: its alanyi adómentesség flag (AAM invoices). */
    val individualExemption: Boolean = false,
)

/** The invoice currency and its forint rate. */
data class SeedCurrency(
    val code: String,
    val exchangeRate: BigDecimal,
) {
    companion object {
        val HUF = SeedCurrency("HUF", BigDecimal.ONE)
    }
}

/** One invoice line: [rate] is the VAT marker; amounts are in the invoice currency. */
data class SeedLine(
    val description: String,
    val quantity: BigDecimal,
    val unitPrice: BigDecimal,
    val rate: SeedRate,
    val modifiesLine: Int? = null,
)

sealed interface SeedRate {
    data class Percentage(
        val rate: BigDecimal,
    ) : SeedRate

    data class Exemption(
        val case: String,
        val reason: String,
    ) : SeedRate

    data class OutOfScope(
        val case: String,
        val reason: String,
    ) : SeedRate
}

/**
 * Builds InvoiceData for the NAV TEST seed: one-currency invoices with SERVICE lines and HUF totals
 * computed from the [currency]'s exchange rate. Not a general invoice builder; the app's own will live elsewhere.
 */
class SeedInvoice(
    val invoiceNumber: String,
    val issueDate: LocalDate,
    val deliveryDate: LocalDate,
    val supplier: SeedParty,
    /** Null means a private person: NAV then forbids every customer detail except the status. */
    val customer: SeedParty?,
    val customerStatus: CustomerVatStatusType,
    val lines: List<SeedLine>,
    val currency: SeedCurrency = SeedCurrency.HUF,
    val reference: Pair<String, Int>? = null,
) {
    fun toInvoiceData(): InvoiceData =
        InvoiceData().apply {
            invoiceNumber = this@SeedInvoice.invoiceNumber
            invoiceIssueDate = NavTime.date(issueDate)
            isCompletenessIndicator = false
            invoiceMain = InvoiceMainType().apply { invoice = invoice() }
        }

    private fun invoice() =
        InvoiceType().apply {
            invoiceReference = invoiceReference()
            invoiceHead =
                InvoiceHeadType().apply {
                    supplierInfo = supplierInfo()
                    customerInfo = customerInfo()
                    invoiceDetail = invoiceDetail()
                }
            invoiceLines =
                LinesType().apply {
                    isMergedItemIndicator = false
                    lines.forEachIndexed { i, l -> line += line(i + 1, l) }
                }
            invoiceSummary = summary()
        }

    private fun invoiceReference() =
        reference?.let { (original, index) ->
            InvoiceReferenceType().apply {
                originalInvoiceNumber = original
                isModifyWithoutMaster = false
                modificationIndex = index
            }
        }

    private fun invoiceDetail() =
        InvoiceDetailType().apply {
            invoiceCategory = InvoiceCategoryType.NORMAL
            invoiceDeliveryDate = NavTime.date(deliveryDate)
            currencyCode = currency.code
            exchangeRate = currency.exchangeRate
            paymentMethod = PaymentMethodType.TRANSFER
            paymentDate = NavTime.date(issueDate.plusDays(8))
            invoiceAppearance = InvoiceAppearanceType.ELECTRONIC
        }

    /** The XML NAV receives; fails the test if it breaks invoiceData.xsd, before anything is sent. */
    fun toXml(): ByteArray {
        val bytes = InvoiceDataCodec.encode(toInvoiceData())
        val violations = InvoiceDataCodec.schemaViolations(bytes)
        check(violations.isEmpty()) { "$invoiceNumber is not valid InvoiceData: $violations" }
        return bytes
    }

    fun net(l: SeedLine): BigDecimal = (l.quantity * l.unitPrice).setScale(2)

    fun vat(l: SeedLine): BigDecimal =
        when (val r = l.rate) {
            is SeedRate.Percentage -> (net(l) * r.rate).setScale(2, java.math.RoundingMode.HALF_UP)
            else -> BigDecimal.ZERO.setScale(2)
        }

    fun huf(amount: BigDecimal): BigDecimal = (amount * currency.exchangeRate).setScale(2, java.math.RoundingMode.HALF_UP)

    val netTotal: BigDecimal get() = lines.sumOf(::net)
    val vatTotal: BigDecimal get() = lines.sumOf(::vat)
    val grossTotal: BigDecimal get() = netTotal + vatTotal

    private fun supplierInfo() =
        SupplierInfoType().apply {
            supplierTaxNumber = taxNumber(supplier.taxNumber ?: error("supplier needs a tax number"))
            communityVatNumber = supplier.communityVatNumber
            supplierName = supplier.name
            supplierAddress = address(supplier.address)
            if (supplier.individualExemption) isIndividualExemption = true
        }

    private fun customerInfo() =
        CustomerInfoType().apply {
            customerVatStatus = customerStatus
            val c = customer ?: return@apply
            customerName = c.name
            customerAddress = address(c.address)
            customerVatData = customerVatData(c)
        }

    private fun customerVatData(c: SeedParty) =
        when (customerStatus) {
            CustomerVatStatusType.DOMESTIC -> {
                CustomerVatDataType().apply {
                    customerTaxNumber = customerTaxNumber(c.taxNumber ?: error("domestic customer needs a tax number"))
                }
            }

            CustomerVatStatusType.OTHER -> {
                CustomerVatDataType().apply { communityVatNumber = c.communityVatNumber }
            }

            CustomerVatStatusType.PRIVATE_PERSON -> {
                null
            }
        }

    private fun customerTaxNumber(t: HuTaxNumber) =
        CustomerTaxNumberType().apply {
            taxpayerId = t.taxpayerId
            vatCode = t.vatCode
            countyCode = t.countyCode
        }

    private fun line(
        number: Int,
        l: SeedLine,
    ) = LineType().apply {
        lineNumber = BigInteger.valueOf(number.toLong())
        lineModificationReference =
            l.modifiesLine?.let {
                LineModificationReferenceType().apply {
                    lineNumberReference = BigInteger.valueOf(it.toLong())
                    lineOperation = LineOperationType.CREATE
                }
            }
        isLineExpressionIndicator = true
        lineNatureIndicator = LineNatureIndicatorType.SERVICE
        lineDescription = l.description
        quantity = l.quantity
        unitOfMeasure = UnitOfMeasureType.HOUR
        unitPrice = l.unitPrice
        unitPriceHUF = huf(l.unitPrice)
        lineAmountsNormal =
            LineAmountsNormalType().apply {
                lineNetAmountData =
                    LineNetAmountDataType().apply {
                        lineNetAmount = net(l)
                        lineNetAmountHUF = huf(net(l))
                    }
                lineVatRate = vatRate(l.rate)
                lineVatData =
                    LineVatDataType().apply {
                        lineVatAmount = vat(l)
                        lineVatAmountHUF = huf(vat(l))
                    }
                lineGrossAmountData =
                    LineGrossAmountDataType().apply {
                        lineGrossAmountNormal = net(l) + vat(l)
                        lineGrossAmountNormalHUF = huf(net(l)) + huf(vat(l))
                    }
            }
    }

    private fun summary() =
        SummaryType().apply {
            summaryNormal =
                SummaryNormalType().apply {
                    lines.groupBy { it.rate }.forEach { (rate, group) -> summaryByVatRate += summaryByVatRate(rate, group) }
                    invoiceNetAmount = netTotal
                    invoiceNetAmountHUF = huf(netTotal)
                    invoiceVatAmount = vatTotal
                    invoiceVatAmountHUF = huf(vatTotal)
                }
            summaryGrossData =
                SummaryGrossDataType().apply {
                    invoiceGrossAmount = grossTotal
                    invoiceGrossAmountHUF = huf(netTotal) + huf(vatTotal)
                }
        }

    private fun summaryByVatRate(
        rate: SeedRate,
        group: List<SeedLine>,
    ): SummaryByVatRateType {
        val net = group.sumOf(::net)
        val vat = group.sumOf(::vat)
        return SummaryByVatRateType().apply {
            vatRate = vatRate(rate)
            vatRateNetData =
                VatRateNetDataType().apply {
                    vatRateNetAmount = net
                    vatRateNetAmountHUF = huf(net)
                }
            vatRateVatData =
                VatRateVatDataType().apply {
                    vatRateVatAmount = vat
                    vatRateVatAmountHUF = huf(vat)
                }
            vatRateGrossData =
                VatRateGrossDataType().apply {
                    vatRateGrossAmount = net + vat
                    vatRateGrossAmountHUF = huf(net) + huf(vat)
                }
        }
    }

    private fun vatRate(rate: SeedRate) =
        VatRateType().apply {
            when (rate) {
                is SeedRate.Percentage -> vatPercentage = rate.rate
                is SeedRate.Exemption -> vatExemption = reason(rate.case, rate.reason)
                is SeedRate.OutOfScope -> vatOutOfScope = reason(rate.case, rate.reason)
            }
        }

    private fun reason(
        case: String,
        reason: String,
    ) = DetailedReasonType().apply {
        setCase(case)
        setReason(reason)
    }

    private fun taxNumber(t: HuTaxNumber) =
        TaxNumberType().apply {
            taxpayerId = t.taxpayerId
            vatCode = t.vatCode
            countyCode = t.countyCode
        }

    private fun address(a: Address) =
        AddressType().apply {
            simpleAddress =
                SimpleAddressType().apply {
                    countryCode = a.countryCode
                    postalCode = a.postalCode
                    city = a.city
                    additionalAddressDetail = a.street ?: error("address needs a street")
                }
        }
}
