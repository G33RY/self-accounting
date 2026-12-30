package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.partner.api.PartnerError
import hu.gergoimre.selfaccounting.app.platform.common.AppException
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/** The owner's answers to "are these the same partner?": a merge, or a pair remembered as different. */
@Component
class PartnerMergeAnswers(
    private val merges: PartnerMerges,
    private val repo: PartnerRepository,
    private val mergeRepo: PartnerMergeRepository,
    private val alerts: AlertService,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    /** The owner's answer to "same partner?": merge the two, or remember to keep them apart. */
    @ApplicationModuleListener
    fun onAnswer(event: QuestionAnswered) {
        if (event.kind != QuestionKind.PARTNER_MERGE) return
        when (val answer = MergeAnswer.parse(event.answer)) {
            is MergeAnswer.Merge -> {
                mergeAnswered(answer, event.actor)
            }

            is MergeAnswer.KeepSeparate -> {
                tx.executeWithoutResult {
                    mergeRepo.refuse(answer.a, answer.b, event.actor)
                    audit.record(
                        event.actor,
                        AuditAction.PARTNER_MERGE_REFUSED,
                        SUBJECT,
                        answer.a,
                        mapOf("partnerId" to answer.b.toString()),
                    )
                }
            }

            null -> {
                // Not an option this module offered: nothing of the partners changes.
            }
        }
    }

    /**
     * Either side may have been merged with a third partner since the question was asked: the merge
     * is between what they became. Decisions that differ cannot be settled by a button, so the owner
     * gets an alert pointing to the partner page, where the merge asks which value stays.
     */
    private fun mergeAnswered(
        answer: MergeAnswer.Merge,
        actor: String,
    ) {
        val survivor = mergeRepo.canonical(answer.survivor) ?: return
        val absorbed = mergeRepo.canonical(answer.absorbed) ?: return
        if (survivor == absorbed) return
        try {
            merges.merge(survivor, absorbed, emptyMap(), actor, null, null)
        } catch (e: AppException) {
            if (e.errorType != PartnerError.MERGE_CONFLICT) throw e
            val names = repo.findAll(listOf(survivor, absorbed)).associate { it.id to it.displayName }
            tx.executeWithoutResult {
                alerts.raise(
                    code = "PARTNER_MERGE_CONFLICT",
                    severity = Severity.WARNING,
                    text =
                        Catalog.text(
                            "alert.PARTNER_MERGE_CONFLICT",
                            "survivor" to names[survivor],
                            "absorbed" to names[absorbed],
                        ),
                    dedupeKey = "partner-merge-conflict:$survivor:$absorbed",
                    subjectType = SUBJECT,
                    subjectId = survivor,
                )
            }
        }
    }

    private companion object {
        const val SUBJECT = PartnerMergeSuggestions.SUBJECT
    }
}
