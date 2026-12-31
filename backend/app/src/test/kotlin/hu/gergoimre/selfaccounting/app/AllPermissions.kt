package hu.gergoimre.selfaccounting.app

import hu.gergoimre.platform.security.authz.PermissionSet
import hu.gergoimre.selfaccounting.app.asset.api.AssetPermission
import hu.gergoimre.selfaccounting.app.audit.api.AuditPermission
import hu.gergoimre.selfaccounting.app.bank.api.BankPermission
import hu.gergoimre.selfaccounting.app.calendar.api.CalendarPermission
import hu.gergoimre.selfaccounting.app.dashboard.api.DashboardPermission
import hu.gergoimre.selfaccounting.app.document.api.DocumentPermission
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionPermission
import hu.gergoimre.selfaccounting.app.filing.api.FilingPermission
import hu.gergoimre.selfaccounting.app.fx.api.FxPermission
import hu.gergoimre.selfaccounting.app.inbox.api.InboxPermission
import hu.gergoimre.selfaccounting.app.intake.api.IntakePermission
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePermission
import hu.gergoimre.selfaccounting.app.nav.api.NavPermission
import hu.gergoimre.selfaccounting.app.operations.api.OperationsPermission
import hu.gergoimre.selfaccounting.app.partner.api.PartnerPermission
import hu.gergoimre.selfaccounting.app.profile.api.ProfilePermission
import hu.gergoimre.selfaccounting.app.reference.api.ReferencePermission
import hu.gergoimre.selfaccounting.app.settings.api.SettingsPermission
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean

/**
 * Every module's permission catalogue, for a module test that starts only some modules: the roles
 * R__seed_roles.sql seeds name them all, and platform-security refuses to start on an authority no
 * catalogue declares.
 */
@TestConfiguration
class AllPermissions {
    @Bean
    fun everyModulesCatalogue(): PermissionSet =
        PermissionSet(
            listOf(
                InvoicePermission.entries,
                ExtractionPermission.entries,
                DocumentPermission.entries,
                BankPermission.entries,
                FilingPermission.entries,
                ProfilePermission.entries,
                SettingsPermission.entries,
                InboxPermission.entries,
                DashboardPermission.entries,
                CalendarPermission.entries,
                AuditPermission.entries,
                FxPermission.entries,
                NavPermission.entries,
                OperationsPermission.entries,
                IntakePermission.entries,
                ReferencePermission.entries,
                PartnerPermission.entries,
                AssetPermission.entries,
            ).flatten(),
        )
}
