import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const get = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args) },
  unwrap: async (call: Promise<{ data?: unknown; error?: unknown; response: Response }>) => {
    const { data, error } = await call
    if (error) throw new Error(String((error as { detail?: string }).detail))
    return data
  },
}))

const { followRun, startJob } = await import('./jobs')

const RUN_ID = '01900000-0000-7000-8000-000000000001'

function run(outcome: string, extra: Record<string, unknown> = {}) {
  return { data: { id: RUN_ID, job: 'nav-sync', outcome, attempt: 1, trigger: 'MANUAL', startedAt: '2026-12-27T09:00:00Z', ...extra }, response: new Response() }
}

describe('following a job run', () => {
  beforeEach(() => {
    get.mockReset()
    vi.useFakeTimers()
  })
  afterEach(() => vi.useRealTimers())

  it('asks again while the run is going and returns it once it has succeeded', async () => {
    get.mockResolvedValueOnce(run('RUNNING')).mockResolvedValueOnce(run('RUNNING')).mockResolvedValueOnce(run('SUCCEEDED'))

    const done = followRun(RUN_ID)
    await vi.runAllTimersAsync()

    await expect(done).resolves.toMatchObject({ outcome: 'SUCCEEDED' })
    expect(get).toHaveBeenCalledTimes(3)
    expect(get).toHaveBeenCalledWith('/api/v1/job-runs/{id}', { params: { path: { id: RUN_ID } } })
  })

  it('treats a run with nothing to do as finished', async () => {
    get.mockResolvedValueOnce(run('IDLE'))

    await expect(followRun(RUN_ID)).resolves.toMatchObject({ outcome: 'IDLE' })
  })

  it('says what failed and when it is tried again', async () => {
    get.mockResolvedValueOnce(run('FAILED', { error: 'NAV is down', nextAttemptAt: '2026-12-27T09:05:00Z' }))

    await expect(followRun(RUN_ID)).rejects.toThrow(/NAV is down.*tries again/)
  })

  it('says in the chosen language what a failed run did, when the run says so', async () => {
    const summary = { key: 'job.result.taxpayerLookupsWithFailures', params: { count: '1', failed: '1' }, message: 'NAV-nál lekérdezett adószámok: 1, sikertelen: 1.' }
    get.mockResolvedValueOnce(run('FAILED', { summary, error: 'Tax numbers looked up at NAV: 1, failed: 1.' }))

    await expect(followRun(RUN_ID)).rejects.toThrow('NAV-nál lekérdezett adószámok: 1, sikertelen: 1.')
  })

  it('says what failed when there is no retry left', async () => {
    get.mockResolvedValueOnce(run('TIMED_OUT', { error: 'timed out after PT20M' }))

    await expect(followRun(RUN_ID)).rejects.toThrow('timed out after PT20M')
  })

  it('stops waiting after half an hour and says the run is still going', async () => {
    get.mockResolvedValue(run('RUNNING'))

    const done = followRun(RUN_ID)
    const failed = expect(done).rejects.toThrow(/still running/i)
    await vi.advanceTimersByTimeAsync(31 * 60_000)

    await failed
  })

  it('follows the run a start answered with', async () => {
    get.mockResolvedValueOnce(run('SUCCEEDED'))

    await expect(startJob(Promise.resolve({ data: { runId: RUN_ID }, response: new Response() }))).resolves.toMatchObject({ id: RUN_ID })
  })

  it('passes on the server refusing a start while the job runs', async () => {
    const refused = Promise.resolve({ error: { detail: 'The job nav-sync is already running.' }, response: new Response(null, { status: 409 }) })

    await expect(startJob(refused)).rejects.toThrow('already running')
    expect(get).not.toHaveBeenCalled()
  })
})
