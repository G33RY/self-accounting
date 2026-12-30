package hu.gergoimre.selfaccounting.app.platform.jobs

import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.ResponseEntity

@Schema(description = "A job run started on request; follow it at /api/v1/job-runs/{runId}")
data class JobStarted(
    val runId: JobRunId,
)

/** 202 with the run to follow: the work goes on after the response (docs/spring-platform-adoption.md §5.5, Q1). */
fun JobExecution.accepted(): ResponseEntity<JobStarted> = ResponseEntity.accepted().body(JobStarted(runId))
