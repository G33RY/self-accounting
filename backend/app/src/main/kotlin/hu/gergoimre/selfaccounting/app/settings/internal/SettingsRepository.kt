package hu.gergoimre.selfaccounting.app.settings.internal

import hu.gergoimre.selfaccounting.app.platform.common.SingleRowTable
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.SETTINGS
import hu.gergoimre.selfaccounting.app.platform.i18n.OwnerLanguageStore
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate

/** The owner's settings, one row of `settings`; every write increments its version (the ETag, D6). */
@Repository
class SettingsRepository(
    dsl: DSLContext,
    clock: Clock,
) : OwnerLanguageStore {
    private val row = SingleRowTable(dsl, clock, SETTINGS, SETTINGS.VERSION)

    fun version(): Int = row.version()

    /** The version, locked until the transaction ends: a write based on it is the only one until it commits. */
    fun lockVersion(): Int = row.lockVersion()

    fun setVersion(version: Int) = row.setVersion(version)

    /** The language tag (en, hu) for Telegram and reminders; null until the owner chose one. */
    override fun ownerLanguage(): String? = row.read(SETTINGS.OWNER_LANGUAGE)

    override fun setOwnerLanguage(tag: String) = row.write(SETTINGS.OWNER_LANGUAGE, tag)

    fun managedFrom(): LocalDate? = row.read(SETTINGS.MANAGED_FROM)

    fun setManagedFrom(date: LocalDate) = row.write(SETTINGS.MANAGED_FROM, date)

    fun openingVatCarryForwardHuf(): BigDecimal? = row.read(SETTINGS.OPENING_VAT_CARRY_FORWARD_HUF)

    fun setOpeningVatCarryForwardHuf(huf: BigDecimal?) = row.write(SETTINGS.OPENING_VAT_CARRY_FORWARD_HUF, huf)

    fun ownTaxNumber(): String? = row.read(SETTINGS.OWN_TAX_NUMBER)

    fun setOwnTaxNumber(taxNumber: String) = row.write(SETTINGS.OWN_TAX_NUMBER, taxNumber)
}
