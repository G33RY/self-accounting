package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.config.ServingOnly
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled

/**
 * The app's only scheduler (docs/spring-platform-adoption.md §5.0): one tick that hands due jobs to
 * the runner. Off in tests (they call [JobDispatcher.tick]) and in the migrate-only run.
 */
@Configuration
@EnableScheduling
@ConditionalOnBooleanProperty("app.scheduling.enabled", matchIfMissing = true)
@ServingOnly
class SchedulingConfiguration(
    private val dispatcher: JobDispatcher,
) {
    @Scheduled(fixedDelayString = "\${app.jobs.tick:15s}", initialDelayString = "\${app.jobs.tick:15s}")
    fun tick() {
        dispatcher.tick()
    }
}
