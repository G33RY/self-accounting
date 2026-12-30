package hu.gergoimre.selfaccounting.nav.eafa.declaration

import hu.gergoimre.selfaccounting.nav.common.NavTime
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementFrequencyType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementInfoType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementMethodType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementModificationReferenceType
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
import java.math.BigInteger

/** The A60 (`statementData.xsd`, `statementData_1.0`) as NAV's JAXB types; [EafaXmlWriter.statement] marshals and checks it. */
internal object EafaStatementXml {
    fun statementData(document: StatementDocument): StatementData =
        StatementData().apply {
            statementInfo = statementInfo(document.header)
            if (document.servicesSupplied.isNotEmpty()) {
                intraCommunitySupplyOfServicesList =
                    IntraCommunitySupplyOfServicesListType().apply {
                        intraCommunitySupplyOfServicesItem += document.servicesSupplied.map(::supplied)
                    }
            }
            if (document.servicesReceived.isNotEmpty()) {
                intraCommunityAcquisitionsOfServicesList =
                    IntraCommunityAcquisitionsOfServicesListType().apply {
                        intraCommunityAcquisitionsOfServicesItem += document.servicesReceived.map(::received)
                    }
            }
        }

    private fun statementInfo(header: StatementHeader) =
        StatementInfoType().apply {
            modificationReference =
                header.reference?.let {
                    StatementModificationReferenceType().apply {
                        statementReferenceId = it.processingId
                        statementReferenceIndex = BigInteger.valueOf(it.index.toLong())
                        barCodeReference = it.barCode
                    }
                }
            taxIdentificationNumber = header.taxIdentificationNumber?.let(::BigInteger)
            surName = header.surname
            firstName = header.firstName
            vatIdentificationNumber = header.vatIdentificationNumber
            statementMethod = StatementMethodType.fromValue(header.method)
            statementFrequency = StatementFrequencyType.fromValue(header.frequency)
            statementPeriodStart = NavTime.date(header.periodStart)
            statementPeriodEnd = NavTime.date(header.periodEnd)
            version = BigInteger.valueOf(header.version.toLong())
        }

    private fun supplied(line: StatementServiceLine) =
        IntraCommunitySupplyOfServicesItemType().apply {
            countryCode = StatementCountryCodeType.fromValue(line.countryCode)
            customerVatIdentificationNumber = line.vatNumber
            valueOfSupplyOfServicesWithoutVAT = BigInteger.valueOf(line.valueThousands)
            category = line.category?.let { CategoryType.fromValue(it.name) }
            reasonsForCorrectionForSupplyAndAcquisitionsOfServices = line.reasons?.let(::reasons)
            sourceDocumentList = sources(line.sourceDocuments)
        }

    private fun received(line: StatementServiceLine) =
        IntraCommunityAcquisitionsOfServicesItemType().apply {
            countryCode = StatementCountryCodeType.fromValue(line.countryCode)
            serviceProviderVatIdentificationNumber = line.vatNumber
            valueOfAcquisitionsOfServicesWithoutVAT = BigInteger.valueOf(line.valueThousands)
            category = line.category?.let { CategoryType.fromValue(it.name) }
            reasonsForCorrectionForSupplyAndAcquisitionsOfServices = line.reasons?.let(::reasons)
            sourceDocumentList = sources(line.sourceDocuments)
        }

    private fun reasons(reasons: CorrectionReasons) =
        ReasonsForCorrectionForSupplyAndAcquisitionsOfServicesType().apply {
            isTaxIdentificationNumberOrCountryCodeCorrection = reasons.taxIdOrCountryCode
            isAmountDataCorrection = reasons.amount
            isPeriodDateCorrection = reasons.periodDate
        }

    private fun sources(documents: List<StatementSourceDocument>) =
        documents.takeIf { it.isNotEmpty() }?.let { list ->
            SourceDocumentListType().apply {
                sourceDocumentItem +=
                    list.map {
                        SourceDocumentItemType().apply {
                            sourceDocumentId = it.sourceDocumentId
                            standardTaxCode = it.standardTaxCode
                            taxBase = navAmount(it.taxBase)
                            taxBaseInInvoiceCurrency = it.taxBaseInInvoiceCurrency?.let(::navAmount)
                            currency = it.currency
                        }
                    }
            }
        }
}
