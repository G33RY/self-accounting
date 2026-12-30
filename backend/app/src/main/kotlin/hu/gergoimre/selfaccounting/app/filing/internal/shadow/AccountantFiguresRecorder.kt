package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import hu.gergoimre.selfaccounting.app.filing.api.FiguresRequest
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingError
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.ShadowComparisons
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.OffsetDateTime

/** Records the accountant's figures of a shadow return: typed by the owner, or read by Claude from their return. */
@Component
class AccountantFiguresRecorder(
    private val filings: FilingRepository,
    private val figures: AccountantFiguresRepository,
    private val managedFrom: ManagedFrom,
    private val documents: DocumentService,
    private val reader: ReturnReader,
    private val audit: AuditLog,
    private val json: Json,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** The current version of the filing's period, which must be the accountant's. */
    fun external(filing: Filing): Filing {
        val latest = filings.versions(filing.kind, filing.periodStart).first()
        if (latest.state != FilingState.EXTERNAL) {
            throw FilingError.SHADOW_NOT_EXTERNAL.exception(latest.labelParams("state" to latest.state))
        }
        return latest
    }

    fun recorded(filing: Filing): AccountantFigures? = figures.find(filing.kind, filing.periodStart)

    /** The owner's typed figures replace the stored ones, only while those are at the version [ifMatch] names; the filing. */
    fun record(
        read: Filing,
        request: FiguresRequest,
        actor: String,
        ifMatch: IfMatch,
    ): Filing =
        checkNotNull(
            tx.execute {
                val previous = figures.find(read.kind, read.periodStart)
                val expectedVersion = AccountantFigures.versionOf(previous)
                ifMatch.check(expectedVersion)
                val filing = external(read)
                val values = ShadowFigureChecks.validated(filing, request.figures, json)
                val ref = request.submissionRef?.trim()?.ifEmpty { null }
                if (ref != null && ref.length > ReturnFigures.MAX_REF) {
                    throw FilingError.SHADOW_SUBMISSION_REF_TOO_LONG.exception("max" to ReturnFigures.MAX_REF)
                }
                val saved =
                    figures.save(
                        AccountantFigures(
                            filing.kind,
                            filing.periodStart,
                            filing.periodEnd,
                            values,
                            ReturnFigures.unit(filing.kind),
                            FiguresVerification.OWNER_ENTERED,
                            previous?.documentId,
                            ref ?: previous?.submissionRef,
                            previous?.reading,
                            actor,
                            OffsetDateTime.now(clock),
                        ),
                        expectedVersion,
                    )
                if (!saved) IfMatch.lostRace(expectedVersion)
                audit.record(
                    actor,
                    AuditAction.SHADOW_FIGURES_RECORDED,
                    "filing",
                    filing.id,
                    mapOf("via" to "TYPED", "figures" to values, "before" to previous?.figures),
                )
                openingCarry(filing, values, actor)
                filing
            },
        ) { "the transaction returned nothing" }

    /**
     * The accountant's return, ÁNYK PDF or NAV receipt: stored under documents, and Claude reads the key figures
     * into an AI-unverified recording. A receipt (no amounts) keeps the stored figures and adds the
     * érkeztetési szám. A reading of another form or period records nothing; its problems are kept.
     */
    fun attach(
        filing: Filing,
        file: IncomingFile,
        actor: String,
    ) {
        val document =
            documents
                .store(
                    file,
                    DocumentSource.UPLOAD,
                    null,
                    actor,
                    kind = ShadowComparisons.DOCUMENTS_KIND,
                    initialStatus = DocumentStatus.FILING,
                ).document
        val reading = read(filing, file.bytes, document.mimeType)
        val previous = figures.find(filing.kind, filing.periodStart)
        val read = reading.figures.takeIf { reading.applied && it.isNotEmpty() }?.let { withBlankRows(filing, it, reading) }
        figures.save(
            AccountantFigures(
                filing.kind,
                filing.periodStart,
                filing.periodEnd,
                read ?: previous?.figures.orEmpty(),
                ReturnFigures.unit(filing.kind),
                if (read != null) FiguresVerification.AI_UNVERIFIED else previous?.verification ?: FiguresVerification.AI_UNVERIFIED,
                document.id,
                reading.submissionRef.takeIf { reading.applied } ?: previous?.submissionRef,
                reading,
                actor,
                OffsetDateTime.now(clock),
            ),
        )
        audit.record(
            actor,
            AuditAction.SHADOW_FIGURES_RECORDED,
            "filing",
            filing.id,
            mapOf("via" to "DOCUMENT", "documentId" to document.id, "figures" to read, "applied" to reading.applied),
        )
    }

    /** The accountant's row 86 for the last period before the take-over is the opening carry, when the owner has not set it. */
    private fun openingCarry(
        filing: Filing,
        values: Map<String, BigDecimal>,
        actor: String,
    ) {
        val carry = values[ROW_86] ?: return
        if (filing.kind != FilingKind.VAT_RETURN || managedFrom.get()?.minusDays(1) != filing.periodEnd) return
        if (managedFrom.openingVatCarryForward() == null) managedFrom.setOpeningVatCarryForward(carry, actor)
    }

    private fun read(
        filing: Filing,
        bytes: ByteArray,
        mimeType: String,
    ): ReturnReading {
        fun failed(key: String) = ReturnReading(null, null, null, null, emptyMap(), listOf(Catalog.text(key)), applied = false)
        if (!reader.enabled) return failed("shadow.reading.off")
        return try {
            ReturnFigures.fromReading(filing.kind, reader.read(bytes, mimeType, filing.kind), filing.periodStart, filing.periodEnd)
        } catch (e: ExtractionException) {
            log.warn("Reading the accountant's return for filing {} failed: {}", filing.id, e.message)
            failed("shadow.reading.failed")
        }
    }

    /** On the '65 an empty row is zero: a clean reading of a return fills the needed rows it did not list. */
    private fun withBlankRows(
        filing: Filing,
        read: Map<String, BigDecimal>,
        reading: ReturnReading,
    ): Map<String, BigDecimal> {
        if (filing.kind != FilingKind.VAT_RETURN || reading.problems.isNotEmpty()) return read
        val required = ReturnFigures.required(filing.kind, ReturnFigures.app(filing, json))
        return required.associateWith { BigDecimal.ZERO } + read
    }

    private companion object {
        const val ROW_86 = "86.tax"
    }
}
