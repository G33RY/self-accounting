package hu.gergoimre.selfaccounting.app.settings.api

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.platform.common.HuTaxNumberFormat
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChange
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChanged
import hu.gergoimre.selfaccounting.app.settings.internal.SettingsRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/** Where [OwnTaxNumber.get] comes from: NAV_TAX_NUMBER on the server, the Settings page, or nowhere yet. */
enum class OwnTaxNumberSource { ENV, SETTINGS, NONE }

/**
 * The owner's own adószám: it tells the owner's invoices from others' and heads the returns. NAV_TAX_NUMBER
 * on the server wins (it is also the NAV technical user's taxpayer, so the two never differ while NAV is
 * on); without it the owner enters it on the Settings page, read on every call so no restart is needed.
 */
@Component
class OwnTaxNumber(
    private val settings: SettingsRepository,
    private val audit: AuditLog,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
    private val managedFrom: ManagedFrom,
    props: AppProperties,
) {
    private val env: String? =
        props.nav.taxNumber
            .trim()
            .ifBlank { null }

    /** The adószám as configured or entered; null while neither is set. */
    fun get(): String? = env ?: settings.ownTaxNumber()

    fun source(): OwnTaxNumberSource =
        when {
            env != null -> OwnTaxNumberSource.ENV
            settings.ownTaxNumber() != null -> OwnTaxNumberSource.SETTINGS
            else -> OwnTaxNumberSource.NONE
        }

    /** [raw] as a whole adószám, or the reason it is not one: a wrong check digit is named as such. */
    private fun wholeTaxNumber(raw: String): String {
        if (HuTaxNumberFormat.check(raw) == HuTaxNumberFormat.Problem.CHECKSUM) {
            throw SettingsError.OWN_TAX_NUMBER_CHECK_DIGIT.exception("value" to raw)
        }
        return HuTaxNumberFormat.normalisedWhole(raw) ?: throw SettingsError.OWN_TAX_NUMBER_INVALID.exception("value" to raw)
    }

    /**
     * The owner's entry on the Settings page, a whole adószám with a correct check digit; returns
     * whether it changed. While NAV_TAX_NUMBER is set only its own value is accepted (as no change).
     */
    fun set(
        raw: String,
        actor: String,
    ): Boolean {
        val taxNumber = wholeTaxNumber(raw)
        if (env != null) {
            if (HuTaxNumberFormat.normalisedWhole(env) == taxNumber) return false
            throw SettingsError.OWN_TAX_NUMBER_FROM_ENV.exception("taxNumber" to env)
        }
        val before = settings.ownTaxNumber()
        if (before == taxNumber) return false
        tx.executeWithoutResult {
            settings.setOwnTaxNumber(taxNumber)
            events.publish { stamp -> SettingsChanged(SettingsChange.OWN_TAX_NUMBER, managedFrom.get(), stamp.eventId, stamp.occurredAt) }
        }
        audit.record(
            actor,
            AuditAction.SETTINGS_CHANGE,
            "settings",
            null,
            mapOf("ownTaxNumber" to mapOf("before" to before, "after" to taxNumber)),
        )
        return true
    }
}
