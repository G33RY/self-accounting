package hu.gergoimre.selfaccounting.app.settings.api

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.i18n.Language
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.settings.internal.SettingsRepository
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.LocalDate

data class Settings(
    @field:Schema(description = "Language of Telegram messages, buttons and reminders", allowableValues = ["en", "hu"])
    val language: String,
    @field:Schema(
        description =
            "First day of the first period the app files (a month start). Earlier periods were filed by the accountant. " +
                "Null until set; once set it cannot be cleared, and null in a PUT leaves it unchanged. While managedFromSource is ENV " +
                "it is read-only: a PUT with another date is 409.",
    )
    val managedFrom: LocalDate? = null,
    @field:Schema(
        description =
            "Where managedFrom comes from: ENV (MANAGED_FROM on the server, read-only here), SETTINGS (set on this page), " +
                "NONE (not set: no returns are prepared). Ignored in a PUT.",
    )
    val managedFromSource: ManagedFromSource = ManagedFromSource.NONE,
    @field:Schema(
        description =
            "Row 86 (carried forward) of the accountant's last VAT return before managedFrom, in thousand forints. " +
                "Null in a PUT leaves it unchanged.",
    )
    val openingVatCarryForward: BigDecimal? = null,
    @field:Schema(
        description =
            "The owner's own adószám, written 12345678-1-42. Null until set; null in a PUT leaves it unchanged. A PUT takes it " +
                "with or without hyphens and refuses anything but a whole adószám with a correct check digit (400). While " +
                "ownTaxNumberSource is ENV it is read-only: a PUT with another number is 409.",
    )
    val ownTaxNumber: String? = null,
    @field:Schema(
        description =
            "Where ownTaxNumber comes from: ENV (NAV_TAX_NUMBER on the server, read-only here), SETTINGS (set on this page), " +
                "NONE (not set: invoices wait for it). Ignored in a PUT.",
    )
    val ownTaxNumberSource: OwnTaxNumberSource = OwnTaxNumberSource.NONE,
    @field:Schema(description = "The settings' ETag value: a PUT sends it back as `If-Match`. Ignored in a PUT.")
    val version: Int = 0,
)

/** The owner's settings page. The web UI's own language follows the browser (Accept-Language). */
@Service
class SettingsService(
    private val messages: Messages,
    private val audit: AuditLog,
    private val managedFrom: ManagedFrom,
    private val ownTaxNumber: OwnTaxNumber,
    private val settings: SettingsRepository,
    private val tx: TransactionTemplate,
) {
    fun get(): Settings =
        Settings(
            messages.ownerLanguage.tag,
            managedFrom.get(),
            managedFrom.source(),
            managedFrom.openingVatCarryForward(),
            ownTaxNumber.get(),
            ownTaxNumber.source(),
            settings.version(),
        )

    /**
     * Saves the page over the version [ifMatch] names, all of it or nothing. The settings row stays
     * locked from the check to the commit, so a second save based on the same version waits and then
     * fails the check; the save's own writes each increment the version, and the save as a whole is
     * one version more.
     */
    fun update(
        request: Settings,
        actor: String,
        ifMatch: IfMatch,
    ): Settings {
        val language =
            Language.of(request.language)
                ?: throw SettingsError.UNKNOWN_LANGUAGE.exception(
                    "language" to request.language,
                    "supported" to Language.entries.joinToString { it.tag },
                )
        tx.executeWithoutResult {
            val version = settings.lockVersion()
            ifMatch.check(version)
            setLanguage(language, actor)
            // Which periods are tasks, and the first managed VAT period's row 82, follow from these (SettingsChanged).
            request.managedFrom?.let { managedFrom.set(it, actor) }
            request.openingVatCarryForward?.let { managedFrom.setOpeningVatCarryForward(it, actor) }
            // Which invoices are the owner's, and so their classification, follow from it (SettingsChanged).
            request.ownTaxNumber?.let { ownTaxNumber.set(it, actor) }
            settings.setVersion(version + 1)
        }
        return get()
    }

    private fun setLanguage(
        language: Language,
        actor: String,
    ) {
        val before = messages.ownerLanguage
        if (language == before) return
        messages.ownerLanguage = language
        audit.record(
            actor,
            AuditAction.SETTINGS_CHANGE,
            "settings",
            null,
            mapOf("language" to mapOf("before" to before.tag, "after" to language.tag)),
        )
    }
}
