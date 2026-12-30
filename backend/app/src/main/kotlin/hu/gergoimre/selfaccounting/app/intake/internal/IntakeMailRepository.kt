package hu.gergoimre.selfaccounting.app.intake.internal

import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INTAKE_MAIL
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryColumnsRepository
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryTable
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Instant

/** A stored mail as the Worker delivered it. */
class IntakeMail(
    val raw: ByteArray,
    val envelopeFrom: String?,
    val envelopeTo: String?,
    val deliveredBy: String,
)

/** The `intake_mail` rows and their retry columns. */
@Repository
class IntakeMailRepository(
    private val dsl: DSLContext,
    private val retries: RetryColumnsRepository,
) {
    /** Stores the mail as RECEIVED and due at [now], unless a mail with [id] is already stored. */
    fun insertIfAbsent(
        id: IntakeMailId,
        mail: IntakeMail,
        now: Instant,
    ) {
        val at = now.utc()
        dsl
            .insertInto(INTAKE_MAIL)
            .set(INTAKE_MAIL.ID, id.value)
            .set(INTAKE_MAIL.RAW, mail.raw)
            .set(INTAKE_MAIL.ENVELOPE_FROM, mail.envelopeFrom)
            .set(INTAKE_MAIL.ENVELOPE_TO, mail.envelopeTo)
            .set(INTAKE_MAIL.DELIVERED_BY, mail.deliveredBy)
            .set(INTAKE_MAIL.STATUS, IntakeMailStatus.RECEIVED.name)
            .set(INTAKE_MAIL.NEXT_ATTEMPT_AT, at)
            .set(INTAKE_MAIL.CREATED_AT, at)
            .set(INTAKE_MAIL.UPDATED_AT, at)
            .onConflict(INTAKE_MAIL.ID)
            .doNothing()
            .execute()
    }

    fun get(id: IntakeMailId): IntakeMail =
        dsl.selectFrom(INTAKE_MAIL).where(INTAKE_MAIL.ID.eq(id.value)).fetchSingle { r ->
            IntakeMail(r.raw, r.envelopeFrom, r.envelopeTo, r.deliveredBy)
        }

    fun raw(id: IntakeMailId): ByteArray =
        checkNotNull(
            dsl
                .select(INTAKE_MAIL.RAW)
                .from(INTAKE_MAIL)
                .where(INTAKE_MAIL.ID.eq(id.value))
                .fetchSingle()
                .value1(),
        ) { "intake_mail.raw is null" }

    fun status(id: IntakeMailId): IntakeMailStatus =
        IntakeMailStatus.valueOf(
            checkNotNull(
                dsl
                    .select(INTAKE_MAIL.STATUS)
                    .from(INTAKE_MAIL)
                    .where(INTAKE_MAIL.ID.eq(id.value))
                    .fetchSingle()
                    .value1(),
            ) { "intake_mail.status is null" },
        )

    fun setStatus(
        id: IntakeMailId,
        status: IntakeMailStatus,
        now: Instant,
    ) {
        dsl
            .update(INTAKE_MAIL)
            .set(INTAKE_MAIL.STATUS, status.name)
            .set(INTAKE_MAIL.UPDATED_AT, now.utc())
            .where(INTAKE_MAIL.ID.eq(id.value))
            .execute()
    }

    /** Claims the mail until [leaseUntil] if it is due; false when it is not due or another attempt holds it. */
    fun claim(
        id: IntakeMailId,
        now: Instant,
        leaseUntil: Instant,
    ): Boolean = retries.claim(MAILS, id.value, now, leaseUntil)

    fun claimDue(
        now: Instant,
        leaseUntil: Instant,
        batch: Int,
    ): List<IntakeMailId> = retries.claimDue(MAILS, now, leaseUntil, batch).map(::IntakeMailId)

    fun succeeded(
        id: IntakeMailId,
        now: Instant,
    ) = retries.succeeded(MAILS, id.value, now)

    fun failed(
        id: IntakeMailId,
        policy: RetryPolicy,
        error: String?,
        now: Instant,
    ): RetryDecision = retries.failed(MAILS, id.value, policy, error, now)

    fun abandoned(
        id: IntakeMailId,
        error: String?,
        now: Instant,
    ) = retries.abandoned(MAILS, id.value, error, now)

    private companion object {
        val MAILS = RetryTable(INTAKE_MAIL)
    }
}
