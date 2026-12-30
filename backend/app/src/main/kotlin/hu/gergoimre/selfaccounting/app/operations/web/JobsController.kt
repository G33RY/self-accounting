package hu.gergoimre.selfaccounting.app.operations.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.operations.api.OperationsAuthorities
import hu.gergoimre.selfaccounting.app.operations.api.OperationsError
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.jobs.JobJournal
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRun
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRunId
import hu.gergoimre.selfaccounting.app.platform.jobs.JobStarted
import hu.gergoimre.selfaccounting.app.platform.jobs.JobState
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.app.platform.jobs.accepted
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

@Schema(description = "A background job and where it stands, for the dashboard's data sources")
data class JobView(
    val name: String,
    @field:Schema(description = "A cron expression in Budapest time, \"every PT1M\", or \"on request\"") val schedule: String,
    val state: JobState,
    @field:Schema(description = "The outcome of the latest finished run") val lastOutcome: RunOutcome?,
    val lastSuccessAt: Instant?,
    @field:Schema(description = "When a sweep last looked for work, found or not") val lastCheckedAt: Instant?,
    @field:Schema(description = "The next scheduled run; null for a job that runs on request") val nextFireAt: Instant?,
    @field:Schema(description = "When a failed job tries again (state RETRY_PENDING)") val nextAttemptAt: Instant?,
    @field:Schema(description = "The fire time of a missed run that no later run has covered yet") val missedRunAt: Instant?,
)

@RestController
@RequestMapping("/api/v1")
class JobsController(
    private val journal: JobJournal,
    private val requests: JobRequests,
) {
    @HasAuthority(OperationsAuthorities.READ)
    @GetMapping("/jobs")
    fun jobs(): List<JobView> =
        journal.jobs().map { job ->
            val schedule = job.schedule
            JobView(
                name = job.name,
                schedule =
                    when (schedule) {
                        is Schedule.Cron -> schedule.expression
                        is Schedule.Every -> "every ${schedule.interval}"
                        Schedule.OnRequest -> "on request"
                    },
                state = job.state,
                lastOutcome = job.lastOutcome,
                lastSuccessAt = job.lastSuccessAt,
                lastCheckedAt = job.lastCheckedAt,
                nextFireAt = job.nextFireAt,
                nextAttemptAt = job.nextAttemptAt,
                missedRunAt = job.missedRunAt,
            )
        }

    @Operation(summary = "Start any job now, including one that gave up; 409 jobs.already_running while it runs")
    @RequiresIdempotencyKey
    @HasAuthority(OperationsAuthorities.RUN)
    @PostMapping("/jobs/{name}/run")
    fun run(
        @PathVariable name: String,
    ): ResponseEntity<JobStarted> = requests.start(name).accepted()

    @Operation(summary = "The journal, newest first; with latest=true each job's latest run once, in one page")
    @HasAuthority(OperationsAuthorities.READ)
    @GetMapping("/job-runs")
    fun jobRuns(
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "${Pages.DEFAULT_SIZE}") size: Int,
        @RequestParam(defaultValue = "false") latest: Boolean,
    ): PageResponse<JobRun> = if (latest) PageResponse(journal.latestRuns(), null) else journal.page(cursor, size)

    @HasAuthority(OperationsAuthorities.READ)
    @GetMapping("/job-runs/{id}")
    fun jobRun(
        @PathVariable id: UUID,
    ): JobRun = journal.get(JobRunId(id)) ?: throw OperationsError.JOB_RUN_NOT_FOUND.exception("id" to id)
}
