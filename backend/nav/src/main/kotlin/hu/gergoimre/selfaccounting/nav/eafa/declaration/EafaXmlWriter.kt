package hu.gergoimre.selfaccounting.nav.eafa.declaration

import hu.gergoimre.selfaccounting.nav.common.NavTime
import hu.gergoimre.selfaccounting.nav.common.NavXml
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import hu.gergoimre.selfaccounting.nav.xml.ear.base.DeclarationFrequencyType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.DeclarationInfoType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.DeclarationKindType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.DeclarationMethodType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.DeclarationTypeType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.ModificationReferenceType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.PartnerStatusType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.PositionTypeType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.SourceDocumentTypeType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementFrequencyType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementInfoType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementMethodType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementModificationReferenceType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.CurrentSelfCheckType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.DeclarationSummaryType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.DeductionOptionsType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.DomesticTaxDataType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.LiabilityChangeType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.PartnerInfoType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.PartnerTaxDataType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.SelfCheckAttachmentType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.SheetListType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.SummaryType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.TaxInformationType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.TaxPositionType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.VatAnalyticsItemType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.VatAnalyticsType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.VatDeclarationData
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.CategoryType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.IntraCommunityAcquisitionsOfServicesItemType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.IntraCommunityAcquisitionsOfServicesListType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.IntraCommunitySupplyOfServicesItemType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.IntraCommunitySupplyOfServicesListType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.ReasonsForCorrectionForSupplyAndAcquisitionsOfServicesType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.SourceDocumentItemType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.SourceDocumentListType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.StatementCountryCodeType
import hu.gergoimre.selfaccounting.nav.xml.ear.statement.StatementData
import org.xml.sax.SAXException
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import javax.xml.XMLConstants
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.Schema
import javax.xml.validation.SchemaFactory

/** A generated document failed NAV's XSD; nothing was sent. [reason] is the validator's message. */
class EafaXmlInvalidException(
    val reason: String,
    cause: Throwable,
) : RuntimeException("The eÁFA XML is not valid against NAV's XSD: $reason", cause)

/**
 * Writes the VAT return analytics (`earData.xsd`, `eardata_2.0`) and the A60 (`statementData.xsd`,
 * `statementData_1.0`) as single-line UTF-8 XML, and checks each against NAV's XSD in
 * `src/main/resources/xsd/ear` before returning it.
 */
object EafaXmlWriter {
    private val xml =
        NavXml(
            hu.gergoimre.selfaccounting.nav.xml.ear.data.ObjectFactory::class.java,
            hu.gergoimre.selfaccounting.nav.xml.ear.base.ObjectFactory::class.java,
            hu.gergoimre.selfaccounting.nav.xml.ear.statement.ObjectFactory::class.java,
            hu.gergoimre.selfaccounting.nav.xml.ntca.ObjectFactory::class.java,
        )

    private val schema: Schema by lazy {
        SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(
            listOf("xsd/ntca/common.xsd", "xsd/ear/earBase.xsd", "xsd/ear/earData.xsd", "xsd/ear/statementData.xsd")
                .map {
                    val url = requireNotNull(EafaXmlWriter::class.java.classLoader.getResource(it)) { "missing $it" }
                    StreamSource(url.openStream(), url.toExternalForm())
                }.toTypedArray(),
        )
    }

    /** `deductionRate` has four decimals (spec p. 68). */
    private const val RATE_SCALE = 4

    fun vatDeclaration(document: VatDeclarationDocument): ByteArray =
        validated(
            xml.marshal(
                VatDeclarationData().apply {
                    declarationInfo = declarationInfo(document.header)
                    vatAnalytics =
                        VatAnalyticsType().apply {
                            totalRowCount = BigInteger.valueOf(document.items.size.toLong())
                            vatAnalyticsItem += document.items.mapIndexed { index, item -> analyticsItem(index + 1, item) }
                        }
                    originalDeclarationSummary = document.originalSummary?.let { summary(SummaryType(), it) }
                    declarationSummary = summary(DeclarationSummaryType(), document.summary)
                    sheetList = document.selfCheck?.let { SheetListType().apply { selfCheckAttachment = selfCheck(it) } }
                },
            ),
        )

    fun statement(document: StatementDocument): ByteArray = validated(xml.marshal(EafaStatementXml.statementData(document)))

    private fun declarationInfo(header: DeclarationHeader) =
        DeclarationInfoType().apply {
            modificationReference =
                header.reference?.let {
                    ModificationReferenceType().apply {
                        declarationReferenceId = it.processingId
                        declarationReferenceIndex = BigInteger.valueOf(it.index.toLong())
                        barCodeReference = it.barCode
                    }
                }
            taxNumber = header.taxNumber
            declarationType = DeclarationTypeType.NONE
            declarationKind = DeclarationKindType.NONE
            declarationFrequency = DeclarationFrequencyType.fromValue(header.frequency)
            declarationPeriodStart = NavTime.date(header.periodStart)
            declarationPeriodEnd = NavTime.date(header.periodEnd)
            version = BigInteger.valueOf(header.version.toLong())
            declarationMethod = DeclarationMethodType.fromValue(header.method)
            isNavCorrection = header.navCorrection
        }

    private fun analyticsItem(
        lineNumber: Int,
        item: AnalyticsItem,
    ) = VatAnalyticsItemType().apply {
        this.lineNumber = BigInteger.valueOf(lineNumber.toLong())
        sourceDocumentId = item.sourceDocumentId
        sourceDocumentIssueDate = NavTime.date(item.issueDate)
        sourceDocumentType = SourceDocumentTypeType.INVOICE
        taxpointDate = NavTime.date(item.taxpointDate)
        isInvoiceModificationOrCancellation = false
        partnerInfo = partner(item.partner)
        taxInformation +=
            TaxInformationType().apply {
                standardTaxCode = item.standardTaxCode
                ownTaxCode = item.ownTaxCode
                taxPosition += item.positions.map(::position)
            }
    }

    private fun partner(partner: AnalyticsPartner) =
        PartnerInfoType().apply {
            partnerStatus = PartnerStatusType.fromValue(partner.status.name)
            partnerTaxData = taxData(partner)
            partnerName = partner.name
        }

    private fun taxData(partner: AnalyticsPartner): PartnerTaxDataType? =
        when {
            partner.taxNumber != null -> {
                PartnerTaxDataType().apply { domesticTaxData = DomesticTaxDataType().apply { taxNumber = partner.taxNumber } }
            }

            partner.communityVatNumber != null -> {
                PartnerTaxDataType().apply { communityVatNumber = partner.communityVatNumber }
            }

            partner.thirdStateTaxId != null -> {
                PartnerTaxDataType().apply { thirdStateTaxId = partner.thirdStateTaxId }
            }

            else -> {
                null
            }
        }

    private fun position(position: AnalyticsPosition) =
        TaxPositionType().apply {
            positionType = PositionTypeType.fromValue(position.type.name)
            taxBase = navAmount(position.base)
            taxAmount = navAmount(position.amount)
            if (position.deductionAmount != null) {
                deductionOptions =
                    DeductionOptionsType().apply {
                        deductionRate = position.deductionRate?.setScale(RATE_SCALE, RoundingMode.HALF_UP)?.stripTrailingZeros()
                        deductionAmount = navAmount(position.deductionAmount)
                    }
            }
        }

    private fun <T : SummaryType> summary(
        target: T,
        figures: DeclarationSummaryFigures,
    ): T =
        target.apply {
            sumResidualTax = figures.residualTax?.let(BigDecimal::valueOf)
            sumAccountedTax = BigDecimal.valueOf(figures.accountedTax)
            sumPayableTax = figures.payableTax?.let(BigDecimal::valueOf)
            sumDeductibleTax = figures.deductibleTax?.let(BigDecimal::valueOf)
            sumTransferableTax = figures.transferableTax?.let(BigDecimal::valueOf)
        }

    private fun selfCheck(sheet: SelfCheckSheet) =
        SelfCheckAttachmentType().apply {
            isRepeatedSelfCheck = if (sheet.repeated) true else null
            currentSelfCheck =
                CurrentSelfCheckType().apply {
                    allowanceBase = sheet.allowanceBase?.let(BigInteger::valueOf)
                    allowanceAmount = sheet.allowanceAmount?.let(BigInteger::valueOf)
                    liabilityChange =
                        LiabilityChangeType().apply {
                            liabilityGrowth = BigInteger.valueOf(sheet.liabilityGrowth)
                            liabilityReduction = sheet.liabilityReduction?.let(BigInteger::valueOf)
                        }
                }
        }

    private fun validated(bytes: ByteArray): ByteArray {
        try {
            schema.newValidator().validate(StreamSource(ByteArrayInputStream(bytes)))
        } catch (e: SAXException) {
            throw EafaXmlInvalidException(e.message ?: e.javaClass.simpleName, e)
        }
        return bytes
    }
}

/** Tax amounts on the analytics lines carry at most two decimals (spec p. 66). */
private const val AMOUNT_SCALE = 2

/** Raw forints, at most two decimals, without trailing zeros (NAV's samples write `7957634.4`). */
internal fun navAmount(value: BigDecimal): BigDecimal =
    value.setScale(AMOUNT_SCALE, RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
