package hu.gergoimre.selfaccounting.app.settings.internal

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.config.ServingOnly
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * On start, a MANAGED_FROM that differs from the value last applied re-evaluates the filings exactly
 * as a Settings change does: open tasks of periods now the accountant's become EXTERNAL and their
 * alerts close; approved or filed versions are kept ([SettingsChanged] requests the filings-refresh run).
 */
@Component
@ServingOnly
class ManagedFromStartup(
    private val props: AppProperties,
    private val managedFrom: ManagedFrom,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun onStart() {
        props.managedFromDate?.let(::apply)
    }

    fun apply(date: LocalDate) {
        managedFrom.applyEnvironment(date)
    }
}
