package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import hu.gergoimre.selfaccounting.app.filing.internal.FilingDeadlines
import hu.gergoimre.selfaccounting.app.filing.internal.FilingPaymentMatchRepository
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.AccountantFigures
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.AccountantFiguresRecorder
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.AccountantFiguresRepository
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.FigureUnit
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.FiguresVerification
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ReturnFigures
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ReturnReader
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ReturnReading
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ShadowAlerts
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ShadowComparer
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.matching.NavPaymentMatcher
import hu.gergoimre.selfaccounting.core.matching.PayableObligation
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import io.swagger.v3.oas.annotations.media.Schema
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * [MATCH]: every needed figure is recorded and equals the app's. [DIFFERENCE]: a recorded figure, or
 * the tax the bank shows paid, differs. [NOT_RECORDED]: nothing differs, but a needed figure is
 * missing. [CANNOT_COMPUTE]: the app's shadow has a blocking problem, so there is nothing to compare.
 */
enum class ShadowStatus { MATCH, DIFFERENCE, NOT_RECORDED, CANNOT_COMPUTE }

/** [NOT_FOUND]: the deadline passed and no tax debit in the bank is attributed to this period. */
enum class PaymentSignalStatus { MATCH, DIFFERENCE, NOT_FOUND, NOT_DUE }

data class FigureDifference(
    val key: String,
    val app: BigDecimal,
    val accountant: BigDecimal,
    @field:Schema(description = "Accountant minus app, in the comparison's unit.")
    val difference: BigDecimal,
)

/** The shadow's payable for one tax against the NAV payment that bank matching attributes to the period (forints). */
data class PaymentSignal(
    val taxType: TaxType,
    val shadowPayable: Money,
    val paid: Money?,
    val bankTransactionId: BankTransactionId?,
    val paidOn: LocalDate?,
    val dueDate: LocalDate,
    val status: PaymentSignalStatus,
)

data class ShadowComparison(
    val filingId: FilingId,
    val kind: FilingKind,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val deadline: LocalDate?,
    val status: ShadowStatus,
    val unit: FigureUnit,
    @field:Schema(description = "The app's figures: the non-zero ones, and the always-needed ones (VAT 84, 85, 86) even when zero.")
    val appFigures: Map<String, BigDecimal>,
    @field:Schema(description = "The figures a recording must hold (PUT accountant-figures rejects one without them).")
    val requiredFigures: List<String>,
    @field:Schema(description = "Required figures not recorded yet.")
    val missingFigures: List<String>,
    val differences: List<FigureDifference>,
    val payments: List<PaymentSignal>,
    val accountant: AccountantFigures?,
    @field:Schema(description = "The If-Match of PUT accountant-figures: the recorded figures' version, 0 while none are recorded.")
    val accountantFiguresVersion: Int,
)

data class ShadowPhase(
    @field:Schema(description = "First day of the first compared period; null when no shadow phase is set.")
    val shadowFrom: LocalDate?,
    val managedFrom: LocalDate?,
    @field:Schema(description = "Deadline of the first return the app files; the shadow phase is shown until it passes.")
    val firstAppDeadline: LocalDate?,
    val current: Boolean,
    val comparisons: List<ShadowComparison>,
)

/** The dashboard line, e.g. "Shadow phase: 2 of 4 returns match, 1 difference, 1 not recorded". */
data class ShadowPhaseSummary(
    val shadowFrom: LocalDate,
    val managedFrom: LocalDate,
    val firstAppDeadline: LocalDate?,
    val returns: Int,
    val matching: Int,
    val differing: Int,
    val notRecorded: Int,
    val cannotCompute: Int,
)

data class FiguresRequest(
    @field:Schema(description = "Figure key → whole amount (VAT in thousand forints, 2658 and HIPA in forints); see requiredFigures.")
    val figures: Map<String, BigDecimal> = emptyMap(),
    @field:Schema(description = "NAV's érkeztetési szám of the accountant's return; null keeps the stored one.")
    val submissionRef: String? = null,
)

/**
 * The shadow phase: for each return the accountant files in the window [ManagedFrom.shadowFrom] ..
 * the day before [ManagedFrom.get], the app's own computation (the EXTERNAL filing) is compared with
 * what the accountant filed: the figures the owner types or Claude reads from that return, and the tax the bank
 * shows paid for the period. A difference is a WARNING alert listing the figures (either the app or
 * the accountant is wrong: the owner asks the accountant), never an approval task.
 */
@Service
class ShadowComparisons(
    private val filings: FilingRepository,
    private val filingService: FilingService,
    private val managedFrom: ManagedFrom,
    private val deadlines: FilingDeadlines,
    private val profiles: ProfileService,
    private val comparer: ShadowComparer,
    private val recorder: AccountantFiguresRecorder,
    private val shadowAlerts: ShadowAlerts,
    private val clock: Clock,
) {
    fun phase(): ShadowPhase {
        val shadowFrom = managedFrom.shadowFrom()
        val from = managedFrom.get()
        if (shadowFrom == null || from == null) return ShadowPhase(shadowFrom, from, null, false, emptyList())
        val today = LocalDate.now(clock)
        val firstDeadline = profiles.current()?.profile?.let { deadlines.firstAppReturnDeadline(it, from) }
        val current = !today.isBefore(shadowFrom) && (firstDeadline == null || !today.isAfter(firstDeadline))
        return ShadowPhase(shadowFrom, from, firstDeadline, current, comparer.compare(comparer.window(shadowFrom, from)))
    }

    /** The dashboard summary while the shadow phase is current; null otherwise. */
    fun summary(): ShadowPhaseSummary? {
        val phase = phase().takeIf { it.current } ?: return null
        val by = phase.comparisons.groupingBy { it.status }.eachCount()
        return ShadowPhaseSummary(
            phase.shadowFrom!!,
            phase.managedFrom!!,
            phase.firstAppDeadline,
            phase.comparisons.size,
            by[ShadowStatus.MATCH] ?: 0,
            by[ShadowStatus.DIFFERENCE] ?: 0,
            by[ShadowStatus.NOT_RECORDED] ?: 0,
            by[ShadowStatus.CANNOT_COMPUTE] ?: 0,
        )
    }

    fun comparison(filingId: FilingId): ShadowComparison = comparer.compare(listOf(recorder.external(filingService.get(filingId)))).single()

    fun accountantFigures(filingId: FilingId): AccountantFigures? = recorder.recorded(recorder.external(filingService.get(filingId)))

    /**
     * The owner typed the accountant's figures (or confirmed Claude's reading): they replace the stored ones, only
     * while those are at the version the page showed ([ShadowComparison.accountantFiguresVersion]).
     */
    fun record(
        filingId: FilingId,
        request: FiguresRequest,
        actor: String,
        ifMatch: IfMatch,
    ): ShadowComparison = afterChange(recorder.record(filingService.get(filingId), request, actor, ifMatch))

    /**
     * The accountant's return, ÁNYK PDF or NAV receipt: stored under documents, and Claude reads the key figures
     * into an AI-unverified recording. A receipt (no amounts) keeps the stored figures and adds the
     * érkeztetési szám. A reading of another form or period records nothing; its problems are kept.
     */
    fun attach(
        filingId: FilingId,
        file: IncomingFile,
        actor: String,
    ): ShadowComparison {
        val filing = recorder.external(filingService.get(filingId))
        recorder.attach(filing, file, actor)
        return afterChange(filing)
    }

    /** Raises a WARNING alert per return in the window that differs, and closes the ones no longer true. Returns how many were raised. */
    fun check(): Int = shadowAlerts.check()

    private fun afterChange(filing: Filing): ShadowComparison {
        // A VAT period's row 86 is the next shadow's row 82 (CarryForwards).
        if (filing.kind == FilingKind.VAT_RETURN) filingService.refreshAll(Catalog.text("filing.cause.accountantFigures"))
        check()
        return comparison(filings.versions(filing.kind, filing.periodStart).first().id)
    }

    companion object {
        const val DOCUMENTS_KIND = "accountant-returns"
    }
}
