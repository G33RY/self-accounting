package hu.gergoimre.selfaccounting.nav.eafa

import hu.gergoimre.selfaccounting.nav.common.NavCrypto
import hu.gergoimre.selfaccounting.nav.common.NavHttpTransport
import hu.gergoimre.selfaccounting.nav.common.NavRequestAuth
import hu.gergoimre.selfaccounting.nav.common.NavTime
import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import hu.gergoimre.selfaccounting.nav.common.NavValidationPointer
import hu.gergoimre.selfaccounting.nav.common.NavXml
import hu.gergoimre.selfaccounting.nav.common.NavXmlEndpoint
import hu.gergoimre.selfaccounting.nav.xml.ear.api.BasicEVatRequestType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.DeclarationSchemaType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.DeclarationVersionQueryParamsType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.GeneralErrorResponseType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.ManageDeclarationFinalizeRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.ManageDeclarationFinalizeResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.ManageDeclarationPartitionRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.ManageDeclarationPartitionResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.ManageDeclarationSubmissionRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.ManageDeclarationSubmissionResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.ManageDeclarationUploadRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.ManageDeclarationUploadResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryDeclarationDataRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryDeclarationDataResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryDeclarationProcessingStatusRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryDeclarationProcessingStatusResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryDeclarationVersionRequest
import hu.gergoimre.selfaccounting.nav.xml.ear.api.QueryDeclarationVersionResponse
import hu.gergoimre.selfaccounting.nav.xml.ear.api.SoftwareOperationType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.SoftwareType
import hu.gergoimre.selfaccounting.nav.xml.ear.api.StatementVersionQueryParamsType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.DeclarationFrequencyType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.DeclarationMethodType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementFrequencyType
import hu.gergoimre.selfaccounting.nav.xml.ear.base.StatementMethodType
import hu.gergoimre.selfaccounting.nav.xml.ear.data.DeclarationSummaryType
import hu.gergoimre.selfaccounting.nav.xml.ntca.CryptoType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.time.Clock
import java.util.zip.GZIPOutputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants

/**
 * The eÁFA M2M operations that upload, check and file a VAT return or an A60 (spec 2.4, pp. 143–153,
 * 164–185). The preparing half is [EafaPreparationClient]; [submit] files the return and is called
 * only for the owner's recorded command. Every call is one attempt (like [NavHttpTransport]); a
 * timeout does not mean NAV failed (spec p. 25), so the caller settles it by a read-only query.
 */
class EafaSubmissionClient(
    private val config: EafaConfig,
    clock: Clock,
    transport: NavHttpTransport = NavHttpTransport(config.http),
    requestIds: () -> String = { NavRequestAuth.randomRequestId(config.software.requestIdPrefix) },
    private val maxPartitionBytes: Int = MAX_PARTITION_BYTES,
) : EafaPreparationClient {
    private val auth = NavRequestAuth(config.credentials, clock, requestIds)
    private val endpoint =
        NavXmlEndpoint(
            baseUrl = config.baseUrl,
            transport = transport,
            xml = API_XML,
            technicalMessages = { (it as? GeneralErrorResponseType)?.technicalValidationMessages.orEmpty() },
        )

    override fun highestVersion(query: VersionQuery): DeclarationVersion? {
        val response =
            endpoint.call<QueryDeclarationVersionResponse>("queryDeclarationVersion") {
                QueryDeclarationVersionRequest().signed().apply {
                    declarationSchema = schemaType(query.schema)
                    when (query.schema) {
                        DeclarationSchema.VAT_DECLARATION -> {
                            declarationVersionQueryParams =
                                DeclarationVersionQueryParamsType().apply {
                                    declarationPeriodStart = NavTime.date(query.periodStart)
                                    declarationPeriodEnd = NavTime.date(query.periodEnd)
                                    declarationMethod = DeclarationMethodType.valueOf(query.method)
                                    declarationFrequency = DeclarationFrequencyType.valueOf(query.frequency)
                                    isNavCorrection = query.navCorrection
                                }
                        }

                        DeclarationSchema.A60 -> {
                            statementVersionQueryParams =
                                StatementVersionQueryParamsType().apply {
                                    statementPeriodStart = NavTime.date(query.periodStart)
                                    statementPeriodEnd = NavTime.date(query.periodEnd)
                                    statementMethod = StatementMethodType.valueOf(query.method)
                                    statementFrequency = StatementFrequencyType.valueOf(query.frequency)
                                    isNavCorrection = query.navCorrection
                                }
                        }
                    }
                }
            }
        response.declarationVersion?.let {
            return DeclarationVersion(
                it.version.intValueExact(),
                it.declarationReferenceIndex?.intValueExact(),
                it.declarationReferenceId,
                it.declarationProcessingId,
            )
        }
        return response.statementVersion?.let {
            DeclarationVersion(
                it.version.intValueExact(),
                it.statementReferenceIndex?.intValueExact(),
                it.statementReferenceId,
                it.declarationProcessingId,
            )
        }
    }

    override fun upload(document: UploadDocument): UploadReceipt {
        val contentHash = NavCrypto.sha3x512(document.xml)
        val partitions = partitions(gzip(document.xml))
        val started =
            endpoint.call<ManageDeclarationUploadResponse>("manageDeclarationUpload") {
                ManageDeclarationUploadRequest().signed().apply {
                    partitionCount = BigInteger.valueOf(partitions.size.toLong())
                    this.contentHash = sha3(contentHash)
                    declarationSchema = schemaType(document.schema)
                    xsdVersion = document.schema.xsdVersion
                    requestPeriodStart = NavTime.date(document.periodStart)
                    requestPeriodEnd = NavTime.date(document.periodEnd)
                }
            }
        partitions.forEachIndexed { index, bytes ->
            val chunkHash = NavCrypto.sha3x512(bytes)
            endpoint.callMultipart(
                "manageDeclarationPartition",
                ManageDeclarationPartitionResponse::class.java,
                bytes,
                "partition-${index + 1}.gz",
            ) {
                ManageDeclarationPartitionRequest().signed(listOf(chunkHash)).apply {
                    declarationUploadId = started.declarationUploadId
                    partition = BigInteger.valueOf(index + 1L)
                }
            }
        }
        return UploadReceipt(started.declarationUploadId, contentHash, started.cancelledDeclarationUploadId)
    }

    override fun finalize(uploadId: String): String =
        endpoint
            .call<ManageDeclarationFinalizeResponse>("manageDeclarationFinalize") {
                ManageDeclarationFinalizeRequest().signed().apply {
                    declarationUploadId = uploadId
                    isPreliminaryConfirmation = false
                }
            }.declarationProcessingId

    override fun processingStatus(
        processingId: String,
        schema: DeclarationSchema,
    ): ProcessingStatus {
        val (response, raw) =
            endpoint.callRaw("queryDeclarationProcessingStatus", QueryDeclarationProcessingStatusResponse::class.java) {
                QueryDeclarationProcessingStatusRequest().signed().apply {
                    declarationProcessingId = processingId
                    declarationSchema = schemaType(schema)
                }
            }
        val status = requireNotNull(response.declarationProcessingStatus) { "NAV sent no processing status for $processingId" }
        return ProcessingStatus(
            state = status.declarationStatus.declarationStatusCode.value(),
            stateMessage = status.declarationStatus.declarationStatusMessage,
            messages =
                status.technicalValidationMessages.map(NavXmlEndpoint::technical) +
                    status.businessValidationMessages.map {
                        NavValidationMessage(
                            it.validationResultCode.name,
                            it.validationErrorCode,
                            it.message,
                            it.pointer?.let { p -> NavValidationPointer(p.tag, p.value, p.lineNumber?.intValueExact(), null) },
                        )
                    },
            longRunWarning = status.longRunWarningStatus?.longRunWarningStatusCode?.value(),
            ebev = firstText(raw, "ebevProcessingStatusCode"),
            contentHash = status.contentHash?.value,
        )
    }

    override fun bevfeld(
        processingId: String,
        schema: DeclarationSchema,
    ): ByteArray? =
        endpoint
            .call<QueryDeclarationDataResponse>("queryDeclarationData") {
                QueryDeclarationDataRequest().signed().apply {
                    declarationProcessingId = processingId
                    declarationSchema = schemaType(schema)
                }
            }.declarationData
            ?.bevfeldData

    /** `manageDeclarationSubmission`: files the prepared return with NAV. It cannot be undone. */
    fun submit(command: SubmitCommand): SubmissionReceipt {
        val response =
            endpoint.call<ManageDeclarationSubmissionResponse>("manageDeclarationSubmission") {
                ManageDeclarationSubmissionRequest().signed().apply {
                    declarationProcessingId = command.processingId
                    declarationSchema = schemaType(command.schema)
                }
            }
        return SubmissionReceipt(response.contentHash?.value, response.declarationSummary?.let(::summary), response.bevfeldData)
    }

    private fun summary(s: DeclarationSummaryType) =
        DeclarationSummaryFigures(
            residualTax = s.sumResidualTax?.longValueExact(),
            accountedTax = s.sumAccountedTax.longValueExact(),
            payableTax = s.sumPayableTax?.longValueExact(),
            deductibleTax = s.sumDeductibleTax?.longValueExact(),
            transferableTax = s.sumTransferableTax?.longValueExact(),
        )

    /** The gzip bytes cut into partitions of at most [maxPartitionBytes], at most [MAX_PARTITIONS] of them. */
    private fun partitions(gzip: ByteArray): List<ByteArray> {
        val parts = (gzip.indices step maxPartitionBytes).map { gzip.copyOfRange(it, minOf(it + maxPartitionBytes, gzip.size)) }
        require(
            parts.size <= MAX_PARTITIONS,
        ) { "the compressed document needs ${parts.size} partitions; NAV accepts at most $MAX_PARTITIONS" }
        return parts
    }

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun sha3(hash: String) =
        CryptoType().apply {
            cryptoType = "SHA3-512"
            value = hash
        }

    private fun schemaType(schema: DeclarationSchema) = DeclarationSchemaType.fromValue(schema.name)

    private fun <T : BasicEVatRequestType> T.signed(operationHashes: List<String> = emptyList()): T =
        apply {
            val signed = auth.sign(config.requestVersion, operationHashes)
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
        /** NAV's partition limit, 128 MB of compressed bytes (spec p. 149; NAV's sample client uses 128 000 000). */
        const val MAX_PARTITION_BYTES = 128_000_000

        /** At most 16 partitions per upload (spec pp. 25, 145). */
        const val MAX_PARTITIONS = 16

        private val API_XML =
            NavXml(
                hu.gergoimre.selfaccounting.nav.xml.ear.api.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.ear.base.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.ear.data.ObjectFactory::class.java,
                hu.gergoimre.selfaccounting.nav.xml.ntca.ObjectFactory::class.java,
            )

        private val STAX: XMLInputFactory =
            XMLInputFactory.newFactory().apply {
                setProperty(XMLInputFactory.SUPPORT_DTD, false)
                setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
            }

        /** The text of the first element named [localName] in any namespace, or null. */
        private fun firstText(
            xml: ByteArray,
            localName: String,
        ): String? {
            val reader = STAX.createXMLStreamReader(ByteArrayInputStream(xml))
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.localName == localName) {
                        return reader.elementText.trim().takeIf { it.isNotEmpty() }
                    }
                }
                return null
            } finally {
                reader.close()
            }
        }
    }
}
