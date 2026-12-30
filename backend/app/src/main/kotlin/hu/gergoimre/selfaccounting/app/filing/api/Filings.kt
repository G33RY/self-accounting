package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime

/** The stored filing versions, for the modules that read them. */
@Component
class Filings(
    private val repository: FilingRepository,
) {
    fun insert(
        c: ComputedFiling,
        version: Int,
        state: FilingState,
        revises: FilingId?,
    ): Filing = repository.insert(c, version, state, revises)

    fun get(id: FilingId): Filing? = repository.get(id)

    /** Every version of a period, newest first. */
    fun versions(
        kind: FilingKind,
        periodStart: LocalDate,
    ): List<Filing> = repository.versions(kind, periodStart)

    /** The newest version of each period (superseded ones only on request). */
    fun list(
        kind: FilingKind?,
        includeSuperseded: Boolean,
    ): List<Filing> = repository.list(kind, includeSuperseded)

    fun setState(
        id: FilingId,
        state: FilingState,
    ) = repository.setState(id, state)

    /** Moves [id] from one of [from] to [to] atomically; false when the state changed meanwhile. */
    fun transition(
        id: FilingId,
        from: Set<FilingState>,
        to: FilingState,
    ): Boolean = repository.transition(id, from, to)

    fun markPaid(
        id: FilingId,
        amount: Money,
        paidAt: OffsetDateTime,
    ) = repository.markPaid(id, amount, paidAt.toInstant())
}
