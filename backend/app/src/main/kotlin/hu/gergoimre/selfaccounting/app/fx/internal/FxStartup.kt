package hu.gergoimre.selfaccounting.app.fx.internal

import hu.gergoimre.selfaccounting.app.fx.api.FxRateService
import hu.gergoimre.selfaccounting.app.platform.config.ServingOnly
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/** On start, rates that stored items need and the table lacks are backfilled by the next tick (the start does not wait for MNB). */
@Component
@ServingOnly
class FxStartup(
    private val fx: FxRateService,
    private val requests: JobRequests,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun onStart() {
        if (fx.hasMissing()) requests.request(FxJobs.MNB_RATES_BACKFILL)
    }
}
