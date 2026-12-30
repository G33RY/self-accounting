package hu.gergoimre.selfaccounting.nav.onlineszamla

import hu.gergoimre.selfaccounting.nav.common.DateWindows
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavCrypto
import hu.gergoimre.selfaccounting.nav.common.NavHttpTransport
import hu.gergoimre.selfaccounting.nav.common.NavRequestAuth
import hu.gergoimre.selfaccounting.nav.common.NavTime
import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import hu.gergoimre.selfaccounting.nav.common.NavValidationPointer
import hu.gergoimre.selfaccounting.nav.common.NavXml
import hu.gergoimre.selfaccounting.nav.common.NavXmlEndpoint
import hu.gergoimre.selfaccounting.nav.common.navNormalized
import hu.gergoimre.selfaccounting.nav.xml.osa.api.BasicOnlineInvoiceRequestType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.BusinessValidationResultType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.DateIntervalParamType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.DateTimeIntervalParamType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.GeneralErrorResponseType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.InvoiceChainQueryType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.InvoiceDigestType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.InvoiceDirectionType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.InvoiceNumberQueryType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.InvoiceOperationListType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.InvoiceOperationType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.InvoiceQueryParamsType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.ManageInvoiceOperationType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.ManageInvoiceRequest
import hu.gergoimre.selfaccounting.nav.xml.osa.api.ManageInvoiceResponse
import hu.gergoimre.selfaccounting.nav.xml.osa.api.MandatoryQueryParamsType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryInvoiceChainDigestRequest
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryInvoiceChainDigestResponse
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryInvoiceDataRequest
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryInvoiceDataResponse
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryInvoiceDigestRequest
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryInvoiceDigestResponse
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryTaxpayerRequest
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryTaxpayerResponse
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryTransactionStatusRequest
import hu.gergoimre.selfaccounting.nav.xml.osa.api.QueryTransactionStatusResponse
import hu.gergoimre.selfaccounting.nav.xml.osa.api.SoftwareOperationType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.SoftwareType
import hu.gergoimre.selfaccounting.nav.xml.osa.api.TokenExchangeRequest
import hu.gergoimre.selfaccounting.nav.xml.osa.api.TokenExchangeResponse
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.Base64

/**
 * NAV Online Számla v3.0 client (`/invoiceService/v3`). One instance per technical user; thread-safe.
 *
 * Every call raises [NavApiException] when NAV answers with an error and
 * [hu.gergoimre.selfaccounting.nav.common.NavTransportException] when no answer arrives. Each call sends one
 * request and never retries; the caller (in the app, the nav-sync job) retries by its own policy.
 */
class OnlineSzamlaClient(
    private val config: OnlineSzamlaConfig,
    clock: Clock,
    private val transport: NavHttpTransport = NavHttpTransport(config.http),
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

    /** Requests a data-reporting token. NAV only issues one if the user has the "Számlák kezelése" right. */
    fun tokenExchange(): ExchangeToken {
        val response = endpoint.call<TokenExchangeResponse>("tokenExchange") { TokenExchangeRequest().signed() }
        return ExchangeToken(
            token = NavCrypto.decryptExchangeToken(response.encodedExchangeToken, config.credentials.exchangeKey),
            validFrom = NavTime.toInstant(response.tokenValidityFrom),
            validTo = NavTime.toInstant(response.tokenValidityTo),
        )
    }

    /**
     * Reports up to 100 invoices in one transaction and returns its transactionId; poll
     * [queryTransactionStatus] for the outcome. Fetches a fresh exchange token first. Sent once and
     * never retried, so an invoice is never reported twice by this client.
     */
    fun manageInvoice(invoices: List<InvoiceSubmission>): String {
        require(invoices.size in 1..MAX_INVOICES_PER_TRANSACTION) { "manageInvoice takes 1 to 100 invoices, got ${invoices.size}" }
        val token = tokenExchange()
        val encoded = invoices.map { it.operation.name to Base64.getEncoder().encodeToString(it.invoiceData) }
        val hashes = encoded.map { (operation, data) -> NavCrypto.operationHash(operation, data) }
        val response =
            endpoint.call<ManageInvoiceResponse>("manageInvoice") {
                ManageInvoiceRequest().signed(hashes).apply {
                    exchangeToken = token.token
                    invoiceOperations =
                        InvoiceOperationListType().apply {
                            isCompressedContent = false
                            invoices.forEachIndexed { i, submission ->
                                invoiceOperation +=
                                    InvoiceOperationType().apply {
                                        index = i + 1
                                        invoiceOperation = ManageInvoiceOperationType.valueOf(submission.operation.name)
                                        invoiceData = submission.invoiceData
                                    }
                            }
                        }
                }
            }
        return response.transactionId
    }

    fun queryTransactionStatus(transactionId: String): TransactionStatus {
        val response =
            endpoint.call<QueryTransactionStatusResponse>("queryTransactionStatus") {
                QueryTransactionStatusRequest().signed().apply {
                    this.transactionId = transactionId
                    isReturnOriginalRequest = false
                }
            }
        val results = response.processingResults
        return TransactionStatus(
            transactionId = transactionId,
            originalRequestVersion = results?.originalRequestVersion,
            results =
                results?.processingResult.orEmpty().map { r ->
                    ProcessingResult(
                        index = r.index,
                        batchIndex = r.batchIndex,
                        status = InvoiceProcessingStatus.valueOf(r.invoiceStatus.name),
                        technicalMessages = r.technicalValidationMessages.map(NavXmlEndpoint::technical),
                        businessMessages = r.businessValidationMessages.map(::business),
                        compressedContent = r.isCompressedContentIndicator,
                    )
                },
        )
    }

    /** One page of invoices issued between [from] and [to] (at most 35 days apart). Pages start at 1. */
    fun queryInvoiceDigest(
        direction: InvoiceDirection,
        from: LocalDate,
        to: LocalDate,
        page: Int = 1,
    ): Page<InvoiceDigest> =
        digestPage(direction, page) {
            invoiceIssueDate =
                DateIntervalParamType().apply {
                    dateFrom = NavTime.date(from)
                    dateTo = NavTime.date(to)
                }
        }

    /** One page of invoices NAV received between [from] and [to] (at most 35 days apart). */
    fun queryInvoiceDigestByInsDate(
        direction: InvoiceDirection,
        from: Instant,
        to: Instant,
        page: Int = 1,
    ): Page<InvoiceDigest> =
        digestPage(direction, page) {
            insDate =
                DateTimeIntervalParamType().apply {
                    dateTimeFrom = NavTime.timestamp(from)
                    dateTimeTo = NavTime.timestamp(to)
                }
        }

    /** All digests for invoices issued in [from]..[to], any length: split into 35-day windows and every page read. */
    fun queryAllInvoiceDigests(
        direction: InvoiceDirection,
        from: LocalDate,
        to: LocalDate,
    ): List<InvoiceDigest> =
        DateWindows.split(from, to).flatMap { (start, end) -> allPages { page -> queryInvoiceDigest(direction, start, end, page) } }

    /**
     * All digests NAV received in [from]..[to]. Use this for the daily sync: an invoice reported late
     * (old issue date) still shows up by its receipt time.
     */
    fun queryAllInvoiceDigestsByInsDate(
        direction: InvoiceDirection,
        from: Instant,
        to: Instant,
    ): List<InvoiceDigest> =
        DateWindows
            .split(from, to)
            .flatMap { (start, end) -> allPages { page -> queryInvoiceDigestByInsDate(direction, start, end, page) } }
            .distinct()

    /**
     * The full invoice, or null when NAV has none with that number. For INBOUND invoices NAV needs the
     * supplier's tax number whenever several suppliers used the same invoice number; [operation] is
     * copied into the result because InvoiceData itself does not say whether it was a CREATE, MODIFY or STORNO.
     */
    fun queryInvoiceData(
        invoiceNumber: String,
        direction: InvoiceDirection,
        supplierTaxNumber: String? = null,
        batchIndex: Int? = null,
        operation: InvoiceOperation? = null,
    ): QueriedInvoiceData? {
        val response =
            endpoint.call<QueryInvoiceDataResponse>("queryInvoiceData") {
                QueryInvoiceDataRequest().signed().apply {
                    invoiceNumberQuery =
                        InvoiceNumberQueryType().apply {
                            this.invoiceNumber = invoiceNumber
                            invoiceDirection = InvoiceDirectionType.valueOf(direction.name)
                            this.batchIndex = batchIndex
                            this.supplierTaxNumber = supplierTaxNumber
                        }
                }
            }
        val result = response.invoiceDataResult ?: return null
        val xml = InvoiceDataCodec.plainBytes(result.invoiceData, result.isCompressedContentIndicator)
        val audit =
            result.auditData?.let {
                AuditData(
                    insertedAt = NavTime.toInstant(it.insdate),
                    transactionId = it.transactionId,
                    index = it.index,
                    batchIndex = it.batchIndex,
                    source = it.source?.name,
                    originalRequestVersion = it.originalRequestVersion,
                )
            }
        val data = InvoiceDataCodec.decode(xml, compressed = false)
        return QueriedInvoiceData(InvoiceDataMapper.toNavInvoices(data, direction, operation, audit), xml, audit)
    }

    /** Fetches the full invoice for a digest row, carrying over its operation and batch index. */
    fun queryInvoiceData(
        digest: InvoiceDigest,
        direction: InvoiceDirection,
    ): QueriedInvoiceData? =
        queryInvoiceData(
            invoiceNumber = digest.invoiceNumber,
            direction = direction,
            supplierTaxNumber = if (direction == InvoiceDirection.INBOUND) digest.supplierTaxNumber else null,
            batchIndex = digest.batchIndex,
            operation = digest.operation,
        )

    /**
     * One page of the modification chain of [invoiceNumber]: the base invoice, its modifications and
     * stornos. [taxNumber] is the supplier's tax number for INBOUND and the customer's for OUTBOUND, as NAV defines it.
     */
    fun queryInvoiceChainDigest(
        invoiceNumber: String,
        direction: InvoiceDirection,
        taxNumber: String? = null,
        page: Int = 1,
    ): Page<InvoiceChainElement> {
        val response =
            endpoint.call<QueryInvoiceChainDigestResponse>("queryInvoiceChainDigest") {
                QueryInvoiceChainDigestRequest().signed().apply {
                    this.page = page
                    invoiceChainQuery =
                        InvoiceChainQueryType().apply {
                            this.invoiceNumber = invoiceNumber
                            invoiceDirection = InvoiceDirectionType.valueOf(direction.name)
                            this.taxNumber = taxNumber
                        }
                }
            }
        val result = response.invoiceChainDigestResult ?: return Page(page, 0, emptyList())
        return Page(
            currentPage = result.currentPage,
            availablePage = result.availablePage,
            items =
                result.invoiceChainElement.map { element ->
                    val digest = element.invoiceChainDigest
                    val reference = element.invoiceReferenceData
                    InvoiceChainElement(
                        invoiceNumber = digest.invoiceNumber,
                        batchIndex = digest.batchIndex,
                        operation = InvoiceOperation.valueOf(digest.invoiceOperation.name),
                        supplierTaxNumber = digest.supplierTaxNumber,
                        customerTaxNumber = digest.customerTaxNumber,
                        insertedAt = NavTime.toInstant(digest.insDate),
                        originalRequestVersion = digest.originalRequestVersion,
                        originalInvoiceNumber = reference?.originalInvoiceNumber,
                        modifyWithoutMaster = reference?.isModifyWithoutMaster,
                        modificationTimestamp = reference?.modificationTimestamp?.let(NavTime::toInstant),
                        modificationIndex = reference?.modificationIndex,
                        maxLineNumber = element.invoiceLines?.maxLineNumber?.intValueExact(),
                    )
                },
        )
    }

    /** Every element of the modification chain, all pages. */
    fun queryAllInvoiceChainDigests(
        invoiceNumber: String,
        direction: InvoiceDirection,
        taxNumber: String? = null,
    ): List<InvoiceChainElement> = allPages { page -> queryInvoiceChainDigest(invoiceNumber, direction, taxNumber, page) }

    /** Looks up a Hungarian taxpayer by the 8-digit törzsszám. */
    fun queryTaxpayer(taxNumber: String): TaxpayerInfo {
        require(Regex("[0-9]{8}").matches(taxNumber)) { "queryTaxpayer takes the 8-digit törzsszám" }
        val response =
            endpoint.call<QueryTaxpayerResponse>("queryTaxpayer") {
                QueryTaxpayerRequest().signed().apply { this.taxNumber = taxNumber }
            }
        val data = response.taxpayerData
        return TaxpayerInfo(
            taxNumber = taxNumber,
            valid = response.isTaxpayerValidity,
            infoDate = response.infoDate?.let(NavTime::toInstant),
            name = data?.taxpayerName,
            shortName = data?.taxpayerShortName,
            taxNumberDetail = data?.taxNumberDetail?.let { HuTaxNumber(it.taxpayerId, it.vatCode, it.countyCode) },
            incorporation = data?.incorporation?.let { TaxpayerIncorporation.valueOf(it.name) },
            vatGroupMembership = data?.vatGroupMembership,
            addresses =
                data?.taxpayerAddressList?.taxpayerAddressItem.orEmpty().map { item ->
                    val a = item.taxpayerAddress
                    val street = listOfNotNull(a.streetName, a.publicPlaceCategory, a.number).joinToString(" ").ifBlank { null }
                    TaxpayerAddress(item.taxpayerAddressType.name, Address(a.countryCode, a.postalCode, a.city, a.region, street))
                },
        )
    }

    private fun digestPage(
        direction: InvoiceDirection,
        page: Int,
        mandatory: MandatoryQueryParamsType.() -> Unit,
    ): Page<InvoiceDigest> {
        require(page >= 1) { "pages start at 1" }
        val response =
            endpoint.call<QueryInvoiceDigestResponse>("queryInvoiceDigest") {
                QueryInvoiceDigestRequest().signed().apply {
                    this.page = page
                    invoiceDirection = InvoiceDirectionType.valueOf(direction.name)
                    invoiceQueryParams =
                        InvoiceQueryParamsType().apply {
                            mandatoryQueryParams = MandatoryQueryParamsType().apply(mandatory)
                        }
                }
            }
        val result = response.invoiceDigestResult ?: return Page(page, 0, emptyList())
        return Page(result.currentPage, result.availablePage, result.invoiceDigest.map(::digest))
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

    private fun <T> allPages(fetch: (Int) -> Page<T>): List<T> {
        val first = fetch(1)
        // availablePage comes from NAV; cap it so a bad answer cannot make us loop for ever.
        val last = first.availablePage.coerceAtMost(MAX_PAGES)
        return first.items + (2..last).flatMap { fetch(it).items }
    }

    private fun <T : BasicOnlineInvoiceRequestType> T.signed(operationHashes: List<String> = emptyList()): T =
        apply {
            val signed = auth.sign(REQUEST_VERSION, operationHashes)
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
        const val REQUEST_VERSION = "3.0"
        private const val MAX_PAGES = 10_000

        /** manageInvoice takes at most 100 invoices per request. */
        private const val MAX_INVOICES_PER_TRANSACTION = 100

        private val API_XML =
            NavXml(
                hu.gergoimre.selfaccounting.nav.xml.osa.api.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.osa.data.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.osa.base.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.ntca.ObjectFactory::class.java,
            )

        private fun business(b: BusinessValidationResultType) =
            NavValidationMessage(
                resultCode = b.validationResultCode.name,
                errorCode = b.validationErrorCode,
                message = b.message,
                pointer = b.pointer?.let { NavValidationPointer(it.tag, it.value, it.line?.intValueExact(), it.originalInvoiceNumber) },
            )
    }
}
