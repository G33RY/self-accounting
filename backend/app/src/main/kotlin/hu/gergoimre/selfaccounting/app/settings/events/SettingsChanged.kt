package hu.gergoimre.selfaccounting.app.settings.events

import hu.gergoimre.platform.core.event.DomainEvent
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class SettingsChange {
    /** The owner moved the switchover date on the Settings page. */
    MANAGED_FROM,

    /** MANAGED_FROM on the server differs from the value last applied (at start-up). */
    MANAGED_FROM_ENVIRONMENT,

    /** The accountant's last row 86, the first managed VAT period's carry-forward. */
    OPENING_VAT_CARRY_FORWARD,

    /** The owner's own tax number entered on the Settings page: which invoices are theirs, and the returns' header. */
    OWN_TAX_NUMBER,
}

/**
 * A setting the invoices or the returns depend on changed: which periods are the app's, the opening
 * carry-forward, or the owner's tax number.
 */
data class SettingsChanged(
    val change: SettingsChange,
    val managedFrom: LocalDate?,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
