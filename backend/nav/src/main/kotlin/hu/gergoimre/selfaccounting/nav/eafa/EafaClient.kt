package hu.gergoimre.selfaccounting.nav.eafa

import hu.gergoimre.selfaccounting.nav.common.DateWindows
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavHttpTransport
import hu.gergoimre.selfaccounting.nav.common.NavRequestAuth
import hu.gergoimre.selfaccounting.nav.common.NavTime
import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import hu.gergoimre.selfaccounting.nav.common.NavXml
import hu.gergoimre.selfaccounting.nav.common.NavXmlEndpoint
import hu.gergoimre.selfaccounting.nav.common.navNormalized
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceAppearance
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceCategory
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDigest
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDirection
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceOperation
import hu.gergoimre.selfaccounting.nav.onlineszamla.PaymentMethod
import hu.gergoimre.selfaccounting.nav.xml.ear.api.AdditionalInvoiceTaxCodeQueryParamsType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.AnalyticsListItemType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.BasicEVatRequestType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.GeneralErrorResponseType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.InvoiceDigestType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.InvoiceDirectionType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.InvoiceNumberQueryType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryDeclarationListRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryDeclarationListResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryInvoiceTaxCodeRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryInvoiceTaxCodeResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryTaxCodeCatalogRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryTaxCodeCatalogResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.SoftwareOperationType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.SoftwareType
import java.time.Clock
import java.time.LocalDate

/**
 * Read-only NAV eÁFA M2M client (`/analyticsService/v2`): the queries that need only the
 * "VM2M Kényelmi szolgáltatások, lekérdezések" right. It deliberately has no upload, finalize or
 * submission operations; see docs/eafa-m2m.md for that flow.
 *
 * Errors surface as [NavApiException]; a missing eÁFA right shows up as [isMissingPermission].
 */
class EafaClient(
    private val config: EafaConfig,
    clock: Clock,
    transport: NavHttpTransport = NavHttpTransport(config.http),
    requestIds: () -> String = { NavRequestAuth.randomRequestId(config.software.requestIdPrefix) },
) {
    private val auth = NavRequestAuth(config.credentials, clock, requestIds)
    private val endpoint =
        NavXmlEndpoint(
            baseUrl = config.baseUrl,
            transport = transport,
            xml = API_XML,
            technicalMessages = { (it as? GeneralErrorResponseType)?.technicalValidationMessages.orEmpty() },
        )

    /** The tax-code catalogue in force on [taxpointDate] (from 2021-01-01). */
    fun queryTaxCodeCatalog(taxpointDate: LocalDate): TaxCodeCatalog {
        val response =
            endpoint.call<QueryTaxCodeCatalogResponse>("queryTaxCodeCatalog") {
                QueryTaxCodeCatalogRequest().signed().apply { this.taxpointDate = NavTime.date(taxpointDate) }
            }
        val catalog = response.taxCodeCatalog ?: return TaxCodeCatalog(null, null, emptyList())
        return TaxCodeCatalog(
            validFrom = catalog.validFrom?.let(NavTime::toLocalDate),
            validTo = catalog.validTo?.let(NavTime::toLocalDate),
            taxCodes =
                catalog.taxCodes.map { code ->
                    TaxCode(
                        standardTaxCode = code.standardTaxCode,
                        transactionCode = code.transactionCode,
                        mandatorySubpage = code.mandatorySubpage?.value(),
                        payable = code.isPayableTaxCode,
                        deductible = code.isDeductibleTaxCode,
                        descriptions = code.taxCodeDescription.associate { (it.localization?.name ?: "HU") to it.description },
                        declarationLines =
                            code.declarationLineData.map { line ->
                                DeclarationLine(
                                    lineNumber = line.declarationLineNumber.intValueExact(),
                                    fields = line.declarationFieldData.map { DeclarationField(it.fieldId, it.fieldType?.name) },
                                )
                            },
                    )
                },
        )
    }

    /**
     * The tax codes eÁFA assigned to an Online Számla invoice, and its VAT-relevant warnings. With
     * [perLine] the codes come per invoice line. [supplierTaxNumber] is only allowed for INBOUND.
     */
    fun queryInvoiceTaxCode(
        invoiceNumber: String,
        direction: InvoiceDirection,
        supplierTaxNumber: String? = null,
        batchIndex: Int? = null,
        perLine: Boolean = true,
    ): InvoiceTaxCodes {
        require(
            supplierTaxNumber == null || direction == InvoiceDirection.INBOUND,
        ) { "supplierTaxNumber is only allowed for INBOUND queries" }
        val response =
            endpoint.call<QueryInvoiceTaxCodeResponse>("queryInvoiceTaxCode") {
                QueryInvoiceTaxCodeRequest().signed().apply {
                    invoiceNumberQuery =
                        InvoiceNumberQueryType().apply {
                            this.invoiceNumber = invoiceNumber
                            invoiceDirection = InvoiceDirectionType.valueOf(direction.name)
                            this.batchIndex = batchIndex
                            this.supplierTaxNumber = supplierTaxNumber
                        }
                    additionalInvoiceTaxCodeQueryParams = AdditionalInvoiceTaxCodeQueryParamsType().apply { isInvoiceItemLine = perLine }
                }
            }
        return InvoiceTaxCodes(
            invoice = response.invoiceDigest?.let(::digest),
            taxCodes =
                response.taxCodeInformation.map { info ->
                    InvoiceTaxCode(
                        standardTaxCode = info.standardTaxCode,
                        lineNumber = info.lineNumber?.intValueExact(),
                        positions =
                            info.taxPosition.map {
                                TaxPosition(
                                    it.positionType.name,
                                    it.taxBase?.navNormalized(),
                                    it.taxAmount?.navNormalized(),
                                    it.deductionOptions?.deductionRate?.navNormalized(),
                                    it.deductionOptions?.deductionAmount?.navNormalized(),
                                )
                            },
                    )
                },
            warnings =
                response.vatRelevantWarning.map {
                    NavValidationMessage(
                        it.validationResultCode.name,
                        it.validationErrorCode,
                        it.message,
                    )
                },
        )
    }

    /**
     * Declarations and A60 statements submitted through eÁFA M2M with a tax point in [from]..[to]. Longer
     * ranges are split into 35-day windows (NAV's limit); [from] must not be in the future. NAV returns at most
     * 100 per window.
     */
    fun queryDeclarationList(
        from: LocalDate,
        to: LocalDate,
    ): List<SubmittedDeclaration> =
        DateWindows
            .split(from, to)
            .flatMap { (start, end) ->
                val response =
                    endpoint.call<QueryDeclarationListResponse>("queryDeclarationList") {
                        QueryDeclarationListRequest().signed().apply {
                            taxpointDateFrom = NavTime.date(start)
                            taxpointDateTo = NavTime.date(end)
                        }
                    }
                response.declarationList
                    ?.declarationListItem
                    .orEmpty()
                    .map(::declaration) +
                    response.statementList
                        ?.statementListItem
                        .orEmpty()
                        .map(::declaration)
            }.distinctBy { it.processingId }

    private fun declaration(item: AnalyticsListItemType): SubmittedDeclaration {
        val declaration = item.declarationInfo
        val statement = item.statementInfo
        return SubmittedDeclaration(
            processingId = item.declarationProcessingId,
            schema = item.declarationSchema.value(),
            periodStart = (declaration?.declarationPeriodStart ?: statement?.statementPeriodStart)?.let(NavTime::toLocalDate),
            periodEnd = (declaration?.declarationPeriodEnd ?: statement?.statementPeriodEnd)?.let(NavTime::toLocalDate),
            version = (declaration?.version ?: statement?.version)?.intValueExact(),
            declarationType = declaration?.declarationType?.name,
            declarationKind = declaration?.declarationKind?.name,
            originalRequestVersion = item.originalRequestVersion,
        )
    }

    private fun digest(d: InvoiceDigestType) =
        InvoiceDigest(
            invoiceNumber = d.invoiceNumber,
            batchIndex = d.batchIndex,
            operation = InvoiceOperation.valueOf(d.invoiceOperation.name),
            category = InvoiceCategory.valueOf(d.invoiceCategory.name),
            issueDate = NavTime.toLocalDate(d.invoiceIssueDate),
            supplierTaxNumber = d.supplierTaxNumber,
            supplierGroupMemberTaxNumber = d.supplierGroupMemberTaxNumber,
            supplierName = d.supplierName,
            customerTaxNumber = d.customerTaxNumber,
            customerGroupMemberTaxNumber = d.customerGroupMemberTaxNumber,
            customerName = d.customerName,
            paymentMethod = d.paymentMethod?.let { PaymentMethod.valueOf(it.name) },
            paymentDate = d.paymentDate?.let(NavTime::toLocalDate),
            appearance = d.invoiceAppearance?.let { InvoiceAppearance.valueOf(it.name) },
            source = d.source?.name,
            deliveryDate = d.invoiceDeliveryDate?.let(NavTime::toLocalDate),
            currency = d.currency,
            netAmount = d.invoiceNetAmount?.navNormalized(),
            netAmountHuf = d.invoiceNetAmountHUF?.navNormalized(),
            vatAmount = d.invoiceVatAmount?.navNormalized(),
            vatAmountHuf = d.invoiceVatAmountHUF?.navNormalized(),
            transactionId = d.transactionId,
            index = d.index,
            originalInvoiceNumber = d.originalInvoiceNumber,
            modificationIndex = d.modificationIndex,
            insertedAt = NavTime.toInstant(d.insDate),
            completenessIndicator = d.isCompletenessIndicator,
        )

    private fun <T : BasicEVatRequestType> T.signed(): T =
        apply {
            val signed = auth.sign(config.requestVersion)
            header = signed.header
            user = signed.user
            software = softwareType
        }

    private val softwareType: SoftwareType =
        config.software.let { s ->
            SoftwareType().apply {
                softwareId = s.softwareId
                softwareName = s.softwareName
                softwareOperation = SoftwareOperationType.valueOf(s.softwareOperation.name)
                softwareMainVersion = s.softwareMainVersion
                softwareDevName = s.softwareDevName
                softwareDevContact = s.softwareDevContact
                softwareDevCountryCode = s.softwareDevCountryCode
                softwareDevTaxNumber = s.softwareDevTaxNumber
            }
        }

    companion object {
        private val PERMISSION_ERRORS = setOf("FORBIDDEN", "QUERY_ROLE_FORBIDDEN", "FILING_ROLE_FORBIDDEN")

        private val API_XML =
            NavXml(
                hu.gergoimre.selfaccounting.nav.xml.ear.api.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.ear.base.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.ear.data.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.ntca.ObjectFactory::class.java,
            )

        /** True when NAV refused because the technical user lacks the eÁFA M2M right for the operation. */
        val NavApiException.isMissingPermission: Boolean get() = errorCode in PERMISSION_ERRORS
    }
}
