package hu.gergoimre.selfaccounting.app.profile.api

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.profile.events.ProfileChanged
import hu.gergoimre.selfaccounting.app.profile.internal.ProfileVersionId
import hu.gergoimre.selfaccounting.app.profile.internal.ProfileVersionRepository
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

data class ProfileVersion(
    @field:Schema(description = "The version number, also the ETag: send it back as `If-Match` to save the next version")
    val version: Int,
    val profile: TaxpayerProfile,
    val reason: String,
    val createdBy: String,
    val createdAt: OffsetDateTime,
)

/**
 * The taxpayer profile, versioned: every save is a new row, never an edit. A save whose effect
 * reaches back into a period that was already submitted raises an alert and an önellenőrzés
 * question instead of silently changing history.
 */
@Service
class ProfileService(
    private val versions: ProfileVersionRepository,
    private val submittedFilings: SubmittedFilings,
    private val audit: AuditLog,
    private val alerts: AlertService,
    private val questions: QuestionService,
    private val tx: TransactionTemplate,
    private val events: DomainEvents,
    private val clock: Clock,
) {
    fun current(): ProfileVersion? = versions.latest()

    fun history(): List<ProfileVersion> = versions.all()

    /**
     * Saves the next version over the latest one [ifMatch] names. The first save has nothing to be
     * based on, so it needs no `If-Match`; a profile is never deleted, so a client holding an ETag
     * never meets a missing profile.
     */
    fun save(
        profile: TaxpayerProfile,
        reason: String,
        actor: String,
        ifMatch: IfMatch,
    ): ProfileVersion {
        if (reason.isBlank()) throw ProfileError.REASON_REQUIRED.exception()
        val errors = profile.validate()
        if (errors.isNotEmpty()) throw ProfileError.INVALID.exception("errors" to errors.joinToString("; "))

        val (previous, saved) =
            tx.execute {
                val previous = current()
                previous?.let { ifMatch.check(it.version) }
                val basedOn = previous?.version ?: 0
                val saved = versions.insert(basedOn + 1, profile, reason, actor) ?: IfMatch.lostRace(basedOn)
                events.publish { stamp -> ProfileChanged(saved.version, stamp.eventId, stamp.occurredAt) }
                previous to saved
            }
        audit.record(actor, AuditAction.PROFILE_SAVE, "profile_version", ProfileVersionId.of(saved.version), mapOf("reason" to reason))

        if (previous != null) {
            firstDifference(previous.profile, profile, LocalDate.now(clock))?.let { changedFrom ->
                flagSubmittedPeriods(changedFrom, saved.version)
            }
        }
        return saved
    }

    private fun flagSubmittedPeriods(
        changedFrom: LocalDate,
        version: Int,
    ) {
        val list =
            submittedFilings.submittedPeriodsEndingFrom(changedFrom).map {
                Catalog.text("filing.label", "kind" to it.kind, "periodStart" to it.start, "periodEnd" to it.end)
            }
        if (list.isEmpty()) return
        alerts.raise(
            code = "PROFILE_CHANGE_AFFECTS_SUBMITTED",
            severity = Severity.CRITICAL,
            text = Catalog.text("alert.PROFILE_CHANGE_AFFECTS_SUBMITTED", "from" to changedFrom, "filings" to list),
            dedupeKey = "profile-retroactive:$version",
        )
        questions.ask(
            kind = QuestionKind.PROFILE_RETROACTIVE,
            text = Catalog.text("question.PROFILE_RETROACTIVE", "version" to version, "from" to changedFrom, "filings" to list),
            options =
                listOf(
                    QuestionOption("SELF_REVISION", "option.SELF_REVISION.SELF_REVISE"),
                    QuestionOption("KEEP", "option.SELF_REVISION.KEEP_SUBMITTED"),
                ),
            dedupeKey = "profile-retroactive:$version",
            subjectType = "profile_version",
            subjectId = ProfileVersionId.of(version),
        )
    }

    companion object {
        /**
         * The earliest day on which the two profiles answer any question differently, or null when
         * they agree on every day up to [until]. Comparing day by day catches every kind of edit
         * (moved boundary, changed value, removed period) without diffing the period lists.
         */
        fun firstDifference(
            old: TaxpayerProfile,
            new: TaxpayerProfile,
            until: LocalDate,
        ): LocalDate? {
            val start = minOf(old.businessStart, new.businessStart)
            return generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(until) }.firstOrNull { d ->
                old.isActiveOn(d) != new.isActiveOn(d) ||
                    old.insuranceOn(d) != new.insuranceOn(d) ||
                    old.vatStatusOn(d) != new.vatStatusOn(d) ||
                    old.vatFrequencyOn(d) != new.vatFrequencyOn(d) ||
                    old.regimeOn(d) != new.regimeOn(d) ||
                    !sameActivities(old, new, d) ||
                    !sameMunicipality(old, new, d) ||
                    old.hasEuVatNumberOn(d) != new.hasEuVatNumberOn(d)
            }
        }

        // BigDecimal fields compare by value, not scale: 0.45 and 0.450 are the same ratio.
        private fun sameActivities(
            old: TaxpayerProfile,
            new: TaxpayerProfile,
            d: LocalDate,
        ): Boolean {
            val a = old.activitiesOn(d)
            val b = new.activitiesOn(d)
            if (a == null || b == null) return a == b
            return a.size == b.size &&
                a.zip(b).all { (x, y) ->
                    x.teaor == y.teaor && x.costRatio.compareTo(y.costRatio) == 0 &&
                        x.needsSecondaryQualification == y.needsSecondaryQualification
                }
        }

        private fun sameMunicipality(
            old: TaxpayerProfile,
            new: TaxpayerProfile,
            d: LocalDate,
        ): Boolean {
            val a = old.municipalityOn(d)
            val b = new.municipalityOn(d)
            if (a == null || b == null) return a == b
            return a.kshCode == b.kshCode && a.name == b.name && a.hipaRate.compareTo(b.hipaRate) == 0
        }
    }
}
