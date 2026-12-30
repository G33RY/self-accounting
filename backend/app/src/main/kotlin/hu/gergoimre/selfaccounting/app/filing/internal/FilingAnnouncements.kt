package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingButtons
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChange
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Button
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.rules.ProvisionalInputs
import org.springframework.stereotype.Component

/**
 * What the owner hears about a new filing version: the approval request on Telegram, the alert of a
 * blocked one, and the alert and question of a self-revision.
 */
@Component
class FilingAnnouncements(
    private val alerts: AlertService,
    private val questions: QuestionService,
    private val notifications: NotificationService,
    private val messages: Messages,
    private val props: AppProperties,
    private val figures: FilingFigures,
) {
    /** A new version: its alert or approval request, and the tax reserve follows what it owes. */
    fun announce(filing: Filing) {
        figures.changed(FilingFiguresChange.NEW_VERSION)
        when (filing.state) {
            FilingState.AWAITING_APPROVAL -> {
                requestApproval(filing)
            }

            FilingState.BLOCKED -> {
                alertBlocked(filing)
            }

            else -> {
                // Nothing to do for the other states.
            }
        }
    }

    /** Closes the open alerts of [filing], a version that was replaced. */
    fun withdraw(filing: Filing) {
        figures.changed(FilingFiguresChange.NEW_VERSION)
        alerts.ackObsolete("system", subjectType = "filing", subjectId = filing.id)
    }

    /**
     * Raises the CRITICAL alert and the question; returns the alert's id. A [revision] that cannot be
     * completed names what blocks it instead of amounts it does not have, and asks nothing yet: the
     * question comes with the version that can be completed.
     */
    fun flagSelfRevision(
        submitted: Filing,
        revision: Filing,
        check: RevisionCheck?,
        causes: List<Text>,
    ): AlertId? {
        figures.changed(FilingFiguresChange.NEW_VERSION)
        if (revision.state == FilingState.BLOCKED) return alertBlockedRevision(submitted, revision)
        val alert =
            alerts.raise(
                code = "SELF_REVISION_NEEDED",
                severity = Severity.CRITICAL,
                text =
                    Catalog.text(
                        if (submitted.state ==
                            FilingState.APPROVED
                        ) {
                            "alert.SELF_REVISION_NEEDED.approved"
                        } else {
                            "alert.SELF_REVISION_NEEDED"
                        },
                        submitted.labelParams(
                            "submittedPayable" to (submitted.payableHuf ?: Forint.ZERO),
                            "newPayable" to (revision.payableHuf ?: Forint.ZERO),
                            "version" to submitted.version,
                            "newVersion" to revision.version,
                        ),
                    ),
                dedupeKey = "self-revision:${revision.id}",
                subjectType = "filing",
                subjectId = revision.id,
                details =
                    causes + listOfNotNull(check?.summary) + (check?.issues?.filter { !it.blocking }?.map { it.asText() } ?: emptyList()) +
                        Catalog.text("alert.SELF_REVISION_NEEDED.surchargeNotComputed"),
            )
        questions.ask(
            kind = QuestionKind.SELF_REVISION,
            text = Catalog.text("question.SELF_REVISION", submitted.labelParams("version" to revision.version)),
            options =
                listOf(
                    QuestionOption("SELF_REVISE", "option.SELF_REVISION.SELF_REVISE"),
                    QuestionOption("KEEP_SUBMITTED", "option.SELF_REVISION.KEEP_SUBMITTED"),
                ),
            dedupeKey = "self-revision:${revision.id}",
            subjectType = "filing",
            subjectId = revision.id,
        )
        return alert?.id
    }

    private fun alertBlockedRevision(
        submitted: Filing,
        revision: Filing,
    ): AlertId? {
        val blocking = revision.issues.filter { it.blocking }
        return alerts
            .raise(
                code = "SELF_REVISION_NEEDED",
                severity = Severity.CRITICAL,
                text =
                    Catalog.text(
                        "alert.SELF_REVISION_NEEDED.blocked",
                        submitted.labelParams("version" to submitted.version, "newVersion" to revision.version, "count" to blocking.size),
                    ),
                dedupeKey = "self-revision:${revision.id}",
                subjectType = "filing",
                subjectId = revision.id,
                details = listed(blocking),
            )?.id
    }

    private fun alertBlocked(filing: Filing) {
        val blocking = filing.issues.filter { it.blocking }
        alerts.raise(
            code = "FILING_BLOCKED",
            severity = Severity.WARNING,
            text = Catalog.text("alert.FILING_BLOCKED", filing.labelParams("count" to blocking.size, "filing" to filing.id)),
            dedupeKey = "filing-blocked:${filing.id}",
            subjectType = "filing",
            subjectId = filing.id,
            details = listed(blocking),
        )
    }

    /** The first blocking issues as the alert's details, and how many more there are. */
    private fun listed(blocking: List<Issue>): List<Text> =
        blocking.take(MAX_LISTED_ISSUES).map { it.asText() } +
            listOfNotNull(
                if (blocking.size > MAX_LISTED_ISSUES) {
                    Catalog.text("alert.more", "count" to blocking.size - MAX_LISTED_ISSUES)
                } else {
                    null
                },
            )

    private fun requestApproval(filing: Filing) {
        val text =
            buildString {
                append(
                    "📝 ${messages.forOwner("telegram.filing.awaitingApproval", filing.labelParams("version" to filing.version))}\n",
                )
                append("${messages.forOwner("telegram.filing.payable", "amount" to (filing.payableHuf ?: Forint.ZERO))}\n")
                filing.deadline?.let { append("${messages.forOwner("telegram.filing.deadline", "date" to it)}\n") }
                filing.payments.forEach {
                    val payment =
                        if (it.taxType == null) {
                            messages.forOwner(it.label)
                        } else {
                            messages.forOwner("telegram.filing.paymentTax", "tax" to it.taxType)
                        }
                    append(
                        "• ${messages.forOwner(
                            "telegram.filing.payment",
                            "payment" to payment,
                            "amount" to it.amountHuf,
                            "account" to it.account,
                        )}\n",
                    )
                }
                if (props.ownerTaxId.isNotBlank()) {
                    append("${messages.forOwner("telegram.filing.reference", "reference" to props.ownerTaxId)}\n")
                }
                if (filing.provisionalInputs.isNotEmpty()) {
                    append("\n⚠️ ${messages.forOwner("telegram.filing.provisionalHeader")}\n")
                    filing.provisionalInputs.forEach { append("• ${messages.forOwner(ProvisionalInputs.label(it))}\n") }
                    append("${messages.forOwner("telegram.filing.provisionalFooter")}\n")
                }
                append(link(filing))
            }
        notifications.notify(
            "filing-approval:${filing.id}",
            text,
            listOf(listOf(Button("✅ ${messages.forOwner("telegram.button.approve")}", FilingButtons.approve(filing.id)))),
        )
    }

    private fun link(filing: Filing) = "${props.publicUrl.trimEnd('/')}/filings/${filing.id}"

    private companion object {
        const val MAX_LISTED_ISSUES = 5
    }
}
