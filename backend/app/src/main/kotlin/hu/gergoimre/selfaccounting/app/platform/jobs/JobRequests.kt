package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component
import java.time.Clock

/** How the rest of the app asks for job runs (docs/spring-platform-adoption.md §5.2, §5.5). */
@Component
class JobRequests(
    private val runner: JobRunner,
    private val states: ScheduledJobRepository,
    private val clock: Clock,
) {
    /**
     * Asks for a run at the next tick. Requests made before it starts coalesce into one run, which
     * gets every [cause]. For listeners and start-up checks.
     */
    fun request(
        name: String,
        cause: Text? = null,
    ) {
        val job = job(name)
        val now = clock.instant()
        states.ensure(job.name, now)
        states.request(job.name, cause, now)
    }

    /**
     * Claims [name] and starts it now, for an owner's button or a start-up run; a job in GAVE_UP
     * starts afresh. Throws `jobs.already_running` (409) while another run holds it.
     */
    fun start(
        name: String,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): JobExecution = runner.launch(job(name), trigger) ?: throw JobError.ALREADY_RUNNING.exception("job" to name)

    private fun job(name: String): ScheduledJob = runner.job(name) ?: throw JobError.NOT_FOUND.exception("job" to name)
}
