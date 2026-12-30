import { api, unwrap } from '@/api/client'
import type { JobRun, JobStarted } from '@/api/types'
import { t } from '@/i18n'
import { formatDateTime } from '@/lib/format'

/** Longer than the longest job's timeout (nav-sync, 20 minutes), so a run still going is not given up on early. */
const MAX_WAIT_MS = 30 * 60_000
const FIRST_POLL_MS = 500
const MAX_POLL_MS = 3_000

const wait = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms))

/**
 * Starts a job through its button's endpoint (`202 { runId }`) and waits for the run to finish. A
 * start while the job runs is the server's 409 "already running", shown as it says.
 */
export async function startJob(start: Promise<{ data?: JobStarted; error?: unknown; response: Response }>): Promise<JobRun> {
  const { runId } = await unwrap(start)
  return followRun(runId)
}

/** Follows `/api/v1/job-runs/{id}` until the run has finished; a run that failed throws what went wrong. */
export async function followRun(runId: string): Promise<JobRun> {
  const giveUpAt = Date.now() + MAX_WAIT_MS
  let delay = FIRST_POLL_MS
  for (;;) {
    const run = await unwrap(api.GET('/api/v1/job-runs/{id}', { params: { path: { id: runId } } }))
    if (run.outcome === 'SUCCEEDED' || run.outcome === 'IDLE') return run
    if (run.outcome !== 'RUNNING') throw new Error(failure(run))
    if (Date.now() >= giveUpAt) throw new Error(t('common.jobs.stillRunning'))
    await wait(delay)
    delay = Math.min(delay * 2, MAX_POLL_MS)
  }
}

function failure(run: JobRun): string {
  const error = run.summary?.message ?? run.error ?? run.outcome
  return run.nextAttemptAt
    ? t('common.jobs.failedRetrying', { error, at: formatDateTime(run.nextAttemptAt) })
    : t('common.jobs.failed', { error })
}
