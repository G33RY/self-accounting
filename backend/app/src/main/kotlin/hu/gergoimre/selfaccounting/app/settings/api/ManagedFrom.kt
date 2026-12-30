package hu.gergoimre.selfaccounting.app.settings.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChange
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChanged
import hu.gergoimre.selfaccounting.app.settings.internal.SettingsRepository
import hu.gergoimre.selfaccounting.core.money.Forint
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.LocalDate

/** Where [ManagedFrom.get] comes from: the MANAGED_FROM environment variable, the Settings page, or nowhere yet. */
enum class ManagedFromSource { ENV, SETTINGS, NONE }

/**
 * Where the app takes over from the accountant: the first day of the first period it files. A return
 * whose period ends before it (a VAT month or quarter, a 2658 quarter, a HIPA year) was filed by the
 * accountant: never a task, never overdue, and compared in the shadow phase. A longer period running
 * across the date (the year's HIPA return, the annual SZJA return) is the app's. Until it is set the
 * app prepares no returns and one critical alert asks for it.
 *
 * MANAGED_FROM on the server wins over the Settings page; at start-up a new value is recorded through
 * the same path as a Settings change ([ManagedFromStartup]).
 *
 * The shadow phase compares the accountant's returns of the take-over's tax year: from 1 January of
 * the year of the accountant's last period ([shadowFrom]) up to the day before [get]. A later
 * MANAGED_FROM is a longer shadow phase.
 */
@Component
class ManagedFrom(
    private val settings: SettingsRepository,
    private val alerts: AlertService,
    private val audit: AuditLog,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
    props: AppProperties,
) {
    private val env: LocalDate? = props.managedFromDate

    fun get(): LocalDate? = env ?: stored()

    fun source(): ManagedFromSource =
        when {
            env != null -> ManagedFromSource.ENV
            stored() != null -> ManagedFromSource.SETTINGS
            else -> ManagedFromSource.NONE
        }

    /** Whether a period ending on [periodEnd] is the accountant's; null while [get] is unset. */
    fun isExternal(periodEnd: LocalDate): Boolean? = get()?.let { periodEnd.isBefore(it) }

    /** The first day of the first period compared in the shadow phase; null while [get] is unset. */
    fun shadowFrom(): LocalDate? = get()?.minusDays(1)?.withDayOfYear(1)

    /**
     * Row 86 of the accountant's last VAT return, in thousand forints, if the owner entered it. Row 86
     * is filed in thousands, so the API takes thousands; the settings table holds forints.
     */
    fun openingVatCarryForward(): BigDecimal? = settings.openingVatCarryForwardHuf()?.let { Forint.of(it).amountInUnitsOf(Forint.THOUSAND) }

    /**
     * The owner's choice on the Settings page; returns whether it changed. While MANAGED_FROM is set
     * only its own value is accepted (as no change).
     */
    fun set(
        date: LocalDate,
        actor: String,
    ): Boolean {
        if (env != null) {
            if (date == env) return false
            throw SettingsError.MANAGED_FROM_FROM_ENV.exception("managedFrom" to env, "requested" to date)
        }
        return store(date, actor, SettingsChange.MANAGED_FROM)
    }

    /** At start-up: records MANAGED_FROM when it differs from the value last applied; returns whether it changed. */
    fun applyEnvironment(date: LocalDate): Boolean = store(date, ENV_ACTOR, SettingsChange.MANAGED_FROM_ENVIRONMENT)

    /** The accountant's row 86 belongs to the return just before the old date, so a move forgets it. */
    private fun store(
        date: LocalDate,
        actor: String,
        change: SettingsChange,
    ): Boolean {
        if (date.dayOfMonth != 1) throw SettingsError.MANAGED_FROM_NOT_MONTH_START.exception("managedFrom" to date)
        val before = stored()
        if (before == date) return false
        val carry = openingVatCarryForward()
        tx.executeWithoutResult {
            settings.setManagedFrom(date)
            settings.setOpeningVatCarryForwardHuf(null)
            events.publish { stamp -> SettingsChanged(change, date, stamp.eventId, stamp.occurredAt) }
        }
        audit.record(
            actor,
            AuditAction.SETTINGS_CHANGE,
            "settings",
            null,
            mapOf(
                "managedFrom" to mapOf("before" to before, "after" to date),
                "openingVatCarryForward" to mapOf("before" to carry, "after" to null),
            ),
        )
        alerts.ackObsolete(actor, dedupeKey = MISSING_ALERT)
        return true
    }

    private fun stored(): LocalDate? = settings.managedFrom()

    /** Returns whether it changed. */
    fun setOpeningVatCarryForward(
        thousandHuf: BigDecimal,
        actor: String,
    ): Boolean {
        if (thousandHuf.signum() < 0 || thousandHuf.stripTrailingZeros().scale() > 0) {
            throw SettingsError.OPENING_VAT_CARRY_FORWARD.exception("value" to thousandHuf)
        }
        val before = openingVatCarryForward()
        if (before != null && before.compareTo(thousandHuf) == 0) return false
        tx.executeWithoutResult {
            settings.setOpeningVatCarryForwardHuf(Money.ofUnits(thousandHuf, Forint.THOUSAND, Forint.HUF).amount)
            events.publish { stamp -> SettingsChanged(SettingsChange.OPENING_VAT_CARRY_FORWARD, get(), stamp.eventId, stamp.occurredAt) }
        }
        audit.record(
            actor,
            AuditAction.SETTINGS_CHANGE,
            "settings",
            null,
            mapOf("openingVatCarryForward" to mapOf("before" to before, "after" to thousandHuf)),
        )
        return true
    }

    /** The one alert asking for the setting; raised once. */
    fun raiseMissing() {
        alerts.raise(
            "MANAGED_FROM_MISSING",
            Severity.CRITICAL,
            Catalog.text("alert.MANAGED_FROM_MISSING"),
            MISSING_ALERT,
            subjectType = "settings",
        )
    }

    companion object {
        const val MISSING_ALERT = "managed-from-missing"
        const val ENV_ACTOR = Actor.MANAGED_FROM_ENV
    }
}
