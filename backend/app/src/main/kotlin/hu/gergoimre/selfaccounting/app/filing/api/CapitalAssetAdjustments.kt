package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChange
import hu.gergoimre.selfaccounting.app.filing.internal.CapitalAssetAnswerKey
import hu.gergoimre.selfaccounting.app.filing.internal.CapitalAssetAnswerRepository
import hu.gergoimre.selfaccounting.app.filing.internal.CapitalAssetQuestions
import hu.gergoimre.selfaccounting.app.filing.internal.FilingFigures
import hu.gergoimre.selfaccounting.app.filing.internal.FilingJobs
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.requireHuf
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetKind
import hu.gergoimre.selfaccounting.core.vat.VatSchemeExits
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.YearMonth

/** How the owner answered a capital asset question: nothing is due, VAT owed back (row 35), or an extra deduction (row 75). */
enum class CapitalAssetAdjustmentKind { NONE, PAYABLE, EXTRA_DEDUCTION }

/** The owner's answer to a capital asset question (Áfa tv. 135–136. §): the app files exactly this and never computes it. */
data class CapitalAssetAnswer(
    val adjustment: CapitalAssetAdjustmentKind,
    @field:Schema(description = "In HUF, above zero; given for PAYABLE only (row 35's base)")
    val baseHuf: Money? = null,
    @field:Schema(description = "In HUF, above zero; given for PAYABLE (row 35's tax) and EXTRA_DEDUCTION (row 75)")
    val taxHuf: Money? = null,
)

/** A question's answer as stored, and its ETag: how many times it was written, 0 while it is unanswered. */
data class CapitalAssetAnswerState(
    val answer: CapitalAssetAnswer?,
    val version: Int,
) {
    companion object {
        /** The version of an unanswered question: its first answer makes it 1. */
        const val NONE_RECORDED = 0
    }
}

enum class CapitalAssetQuestionKind { SCHEME_EXIT, ASSET_SALE }

/** The sale line a capital asset question is about. */
data class AssetSaleLine(
    val invoiceId: InvoiceId,
    val invoiceNumber: String?,
    val lineNo: Int,
    val description: String?,
    val taxPoint: LocalDate,
)

/** A purchase line the question may concern, with the VAT it deducted in its own return. */
data class AssetPurchase(
    val invoiceId: InvoiceId,
    val invoiceNumber: String?,
    val partnerName: String?,
    val lineNo: Int,
    val description: String?,
    @field:Schema(description = "The tax point the purchase's VAT was deducted at; null while the line is not in a return")
    val taxPoint: LocalDate?,
    @field:Schema(description = "The owner's mark; null for a purchase not marked as an asset")
    val capitalAsset: CapitalAssetKind?,
    val inUseFrom: YearMonth?,
    val deductedVatHuf: Money,
)

/**
 * A question a VAT return waits for: leaving the VAT scheme ([schemeExitDate], the first day of the exemption) or
 * selling a marked asset ([sale]), with the purchases it may concern and the owner's answer.
 */
data class CapitalAssetQuestion(
    val kind: CapitalAssetQuestionKind,
    val schemeExitDate: LocalDate?,
    val lastDayInScheme: LocalDate?,
    val sale: AssetSaleLine?,
    val purchases: List<AssetPurchase>,
    val answer: CapitalAssetAnswer?,
    @field:Schema(description = "The ETag of the answer: send it back as `If-Match`, 0 while unanswered")
    val version: Int,
)

/** The capital asset questions of the VAT returns (Áfa tv. 135–136. §) and the owner's answers to them. */
@Component
class CapitalAssetAdjustments(
    private val questions: CapitalAssetQuestions,
    private val answers: CapitalAssetAnswerRepository,
    private val filings: FilingService,
    private val profiles: ProfileService,
    private val inputs: FilingInputs,
    private val invoices: Invoices,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val figures: FilingFigures,
    private val requests: JobRequests,
) {
    /** The questions return [id] waits for, as the current inputs give them; none for a return of another kind. */
    fun of(id: FilingId): List<CapitalAssetQuestion> {
        val filing = filings.get(id)
        if (filing.kind != FilingKind.VAT_RETURN) return emptyList()
        val profile = profiles.current()?.profile ?: throw FilingError.PROFILE_MISSING.exception()
        val lines = inputs.vatLines(filing.periodStart, filing.periodEnd).lines
        return questions.of(profile, filing.periodStart, filing.periodEnd, lines).questions
    }

    /** Answers the question of leaving the VAT scheme on [exitDate], only while it is at the version the page showed. */
    fun answerSchemeExit(
        exitDate: LocalDate,
        answer: CapitalAssetAnswer,
        actor: String,
        ifMatch: IfMatch,
    ): CapitalAssetAnswerState {
        requireValid(answer)
        val profile = profiles.current()?.profile ?: throw FilingError.PROFILE_MISSING.exception()
        if (exitDate !in VatSchemeExits.of(profile)) {
            throw FilingError.CAPITAL_ASSET_QUESTION_NOT_FOUND.exception("question" to exitDate)
        }
        return record(CapitalAssetAnswerKey.SchemeExit(exitDate), answer, actor, ifMatch)
    }

    /** Answers the question of the asset sold on line [lineNo] of [invoiceId], only while it is at the version shown. */
    fun answerAssetSale(
        invoiceId: InvoiceId,
        lineNo: Int,
        answer: CapitalAssetAnswer,
        actor: String,
        ifMatch: IfMatch,
    ): CapitalAssetAnswerState {
        requireValid(answer)
        invoices
            .find(invoiceId)
            ?.lines
            ?.firstOrNull { it.lineNo == lineNo }
            ?.soldAssetInvoiceId
            ?: throw FilingError.CAPITAL_ASSET_QUESTION_NOT_FOUND.exception("question" to "$invoiceId/$lineNo")
        return record(CapitalAssetAnswerKey.AssetSale(invoiceId, lineNo), answer, actor, ifMatch)
    }

    private fun requireValid(answer: CapitalAssetAnswer) {
        fun positive(
            amount: Money?,
            field: String,
        ) = amount != null && amount.requireHuf(field).isPositive
        val valid =
            when (answer.adjustment) {
                CapitalAssetAdjustmentKind.NONE -> answer.baseHuf == null && answer.taxHuf == null
                CapitalAssetAdjustmentKind.PAYABLE -> positive(answer.baseHuf, "baseHuf") && positive(answer.taxHuf, "taxHuf")
                CapitalAssetAdjustmentKind.EXTRA_DEDUCTION -> answer.baseHuf == null && positive(answer.taxHuf, "taxHuf")
            }
        if (!valid) throw FilingError.CAPITAL_ASSET_ANSWER_INVALID.exception("adjustment" to answer.adjustment)
    }

    private fun record(
        key: CapitalAssetAnswerKey,
        answer: CapitalAssetAnswer,
        actor: String,
        ifMatch: IfMatch,
    ): CapitalAssetAnswerState =
        checkNotNull(
            tx.execute {
                val previous = answers.find(key)
                val version = previous?.version ?: CapitalAssetAnswerState.NONE_RECORDED
                ifMatch.check(version)
                if (!answers.record(key, answer, version)) IfMatch.lostRace(version)
                audit.record(
                    actor,
                    AuditAction.CAPITAL_ASSET_ADJUSTMENT_SET,
                    "filing",
                    null,
                    key.details() + mapOf("answer" to answer, "previous" to previous?.answer),
                )
                figures.changed(FilingFiguresChange.CAPITAL_ASSET_ADJUSTMENT)
                // The return waiting for the answer was computed without it: recompute now, not at the daily refresh.
                requests.request(FilingJobs.FILINGS_REFRESH, Catalog.text("filing.cause.capitalAssetAdjustment"))
                CapitalAssetAnswerState(answer, version + 1)
            },
        ) { "the transaction returned nothing" }
}
