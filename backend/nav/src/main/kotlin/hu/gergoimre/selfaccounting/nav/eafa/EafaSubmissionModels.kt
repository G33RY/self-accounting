package hu.gergoimre.selfaccounting.nav.eafa

import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import java.time.LocalDate

/** Which kind of document one upload carries (spec 2.4, p. 145): the VAT return analytics or the A60. */
enum class DeclarationSchema(
    /** `xsdVersion` of the upload (spec p. 146). */
    val xsdVersion: String,
) {
    VAT_DECLARATION("eardata_2.0"),
    A60("statementData_1.0"),
}

/** The unique header combination whose highest version NAV reports (spec pp. 170–177). */
data class VersionQuery(
    val schema: DeclarationSchema,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    /** `BASE`, `SELF_CHECK` or `CORRECTION` (the A60 knows only `BASE` and `CORRECTION`). */
    val method: String,
    /** `MONTHLY`, `QUARTERLY` or `ANNUAL` (A60: `MONTHLY`, `QUARTERLY`, …). */
    val frequency: String,
    val navCorrection: Boolean,
)

/** NAV's highest version for a [VersionQuery], with the processing ID of the upload that holds it. */
data class DeclarationVersion(
    val version: Int,
    val referenceIndex: Int?,
    val referenceId: String?,
    val processingId: String,
)

/** One finished XML document to upload, already validated against its XSD. */
data class UploadDocument(
    val schema: DeclarationSchema,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val xml: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is UploadDocument &&
            schema == other.schema &&
            periodStart == other.periodStart &&
            periodEnd == other.periodEnd &&
            xml.contentEquals(other.xml)

    override fun hashCode(): Int = (schema.hashCode() * HASH_PRIME + periodStart.hashCode()) * HASH_PRIME + xml.contentHashCode()

    private companion object {
        const val HASH_PRIME = 31
    }
}

/** An upload NAV accepted, all partitions sent; it still needs `manageDeclarationFinalize`. */
data class UploadReceipt(
    val uploadId: String,
    /** The uppercase SHA3-512 of the XML before compression, as announced to NAV. */
    val contentHash: String,
    /** The earlier upload of this taxpayer NAV dropped (only one upload ID is valid at a time, spec p. 143). */
    val cancelledUploadId: String?,
)

/**
 * Where NAV's processing of one upload stands (spec pp. 177–185). [state] is NAV's
 * `declarationStatusCode`: `RECEIVED`, `PROCESSING`, `BEVFELD_CHECK`, `FINISHED`, `SUBMITTED` or
 * `ABORTED`. [messages] lists the technical then the business messages; a business message's
 * `pointer.line` is the analytics `lineNumber`.
 */
data class ProcessingStatus(
    val state: String,
    val stateMessage: String?,
    val messages: List<NavValidationMessage>,
    /** `POST_EVALUATOR_PROCESSING`, `POST_EVALUATED`, `POST_EVALUATOR_FAILED` or `POST_EVALUATOR_ABORTED`. */
    val longRunWarning: String?,
    /**
     * `PENDING_MULTIPLE_APPROVALS`, `PENDING_AUTHORIZATION` or `EBEV_READY` (spec 2.4, pp. 184–185). The
     * spec adds `ebevStatus` to the status answer, but NAV's published earAPI.xsd does not declare it
     * yet, so it is read from the raw answer.
     */
    val ebev: String?,
    val contentHash: String?,
)

/** NAV's `declarationSummary` in thousand forints (spec p. 71). */
data class DeclarationSummaryFigures(
    val residualTax: Long?,
    val accountedTax: Long,
    val payableTax: Long?,
    val deductibleTax: Long?,
    val transferableTax: Long?,
)

/** NAV's answer to a submission: the filed return's hash, its summary (absent for the A60) and the BEVFELD receipt. */
class SubmissionReceipt(
    val contentHash: String?,
    val summary: DeclarationSummaryFigures?,
    val bevfeld: ByteArray?,
)

/**
 * The owner's command to file one prepared return with NAV. The app creates one only from a
 * recorded command (its filing module's `EafaSubmitCommands`); an architecture test fails the build
 * when anything else constructs it or calls [EafaSubmissionClient.submit].
 */
class SubmitCommand(
    val processingId: String,
    val schema: DeclarationSchema,
)

/**
 * The eÁFA operations that prepare and check a return without filing it (spec 2.4, pp. 143–153,
 * 170–185): nothing here can submit. Each call is one attempt; the caller retries.
 */
interface EafaPreparationClient {
    /** NAV's highest version for the header combination, or null when NAV has none. */
    fun highestVersion(query: VersionQuery): DeclarationVersion?

    /** `manageDeclarationUpload`, then every `manageDeclarationPartition`. */
    fun upload(document: UploadDocument): UploadReceipt

    /** `manageDeclarationFinalize` with `preliminaryConfirmation=false`; returns the processing ID. */
    fun finalize(uploadId: String): String

    fun processingStatus(
        processingId: String,
        schema: DeclarationSchema,
    ): ProcessingStatus

    /** The BEVFELD receipt of a submitted return (`queryDeclarationData`), or null when NAV has none. */
    fun bevfeld(
        processingId: String,
        schema: DeclarationSchema,
    ): ByteArray?
}
