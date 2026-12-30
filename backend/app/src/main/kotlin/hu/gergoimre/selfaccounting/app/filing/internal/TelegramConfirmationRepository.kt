package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.TELEGRAM_CONFIRMATION
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant

/** What a second Telegram button confirms; a token is spent only for the purpose it was issued for. */
enum class ConfirmationPurpose { APPROVE_PROVISIONAL, NAV_SUBMIT }

/** The one-time tokens of the second Telegram button: approving on provisional inputs, or submitting to NAV. */
@Repository
class TelegramConfirmationRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun issue(
        token: String,
        filingId: FilingId,
        expiresAt: Instant,
        purpose: ConfirmationPurpose,
    ) {
        val now = clock.instant().utc()
        dsl
            .insertInto(TELEGRAM_CONFIRMATION)
            .set(TELEGRAM_CONFIRMATION.ID, Ids.newId(clock))
            .set(TELEGRAM_CONFIRMATION.TOKEN, token)
            .set(TELEGRAM_CONFIRMATION.FILING_ID, filingId.value)
            .set(TELEGRAM_CONFIRMATION.PURPOSE, purpose.name)
            .set(TELEGRAM_CONFIRMATION.EXPIRES_AT, expiresAt.utc())
            .set(TELEGRAM_CONFIRMATION.CREATED_AT, now)
            .set(TELEGRAM_CONFIRMATION.UPDATED_AT, now)
            .execute()
    }

    /** Spends [token] if it was issued for [filingId] and [purpose] and is unused and unexpired; false otherwise. */
    fun use(
        token: String,
        filingId: FilingId,
        purpose: ConfirmationPurpose,
    ): Boolean {
        val now = clock.instant().utc()
        return dsl
            .update(TELEGRAM_CONFIRMATION)
            .set(TELEGRAM_CONFIRMATION.USED_AT, now)
            .set(TELEGRAM_CONFIRMATION.UPDATED_AT, now)
            .where(
                TELEGRAM_CONFIRMATION.TOKEN
                    .eq(token)
                    .and(TELEGRAM_CONFIRMATION.FILING_ID.eq(filingId.value))
                    .and(TELEGRAM_CONFIRMATION.PURPOSE.eq(purpose.name))
                    .and(TELEGRAM_CONFIRMATION.USED_AT.isNull)
                    .and(TELEGRAM_CONFIRMATION.EXPIRES_AT.gt(now)),
            ).execute() == 1
    }
}
