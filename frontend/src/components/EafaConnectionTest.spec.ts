import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { JobRun } from '@/api/types'
import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'

const get = vi.fn()
const post = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), POST: (...args: unknown[]) => post(...args) },
  unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string } }>) => {
    const r = await p
    if (r.error) throw new Error(r.error.detail ?? 'The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: EafaConnectionTest } = await import('./EafaConnectionTest.vue')

const run = (over: Partial<JobRun>): JobRun => ({
    id: testId(9),
    job: 'eafa-connection-test',
    trigger: 'MANUAL',
    attempt: 1,
    startedAt: '2026-12-27T09:00:00Z',
    finishedAt: '2026-12-27T09:00:02Z',
    outcome: 'SUCCEEDED',
    summary: null,
    error: null,
    nextAttemptAt: null,
    scheduledFor: null,
  ...over,
})

const connected = run({
  summary: {
    key: 'job.result.eafaConnection.connected',
    params: {},
    message: "Connected to NAV's test system. NAV accepted the technical user of tax number 12345676.",
  },
})
const refused = run({
  outcome: 'FAILED',
  summary: {
    key: 'job.result.eafaConnection.wrongLogin',
    params: {},
    message: "The login was refused by NAV's test system (NAV: INVALID_SECURITY_USER, “hibás login”). Check NAV_LOGIN.",
  },
})

/** The button's run answers with [finished] at once. */
function serveRun(finished: JobRun) {
  post.mockResolvedValue({ data: { runId: finished.id }, response: new Response() })
  get.mockImplementation((path: string) => (path === '/api/v1/job-runs/{id}' ? Promise.resolve({ data: finished }) : Promise.resolve({ data: null })))
}

const button = (w: ReturnType<typeof mount>) => w.find('button')

describe('Test the eÁFA connection', () => {
  beforeEach(() => {
    get.mockReset()
    post.mockReset()
  })
  afterEach(() => setLocale('en', { remember: false }))

  it('says it only reads and has not been tested yet, then runs the test with the button and shows NAV’s answer', async () => {
    serveRun(connected)
    const w = mount(EafaConnectionTest, { props: { lastRun: null } })
    expect(w.text()).toContain('It sends nothing to NAV and changes nothing there.')
    expect(w.text()).toContain('Not tested yet.')
    expect(button(w).text()).toBe('Test the eÁFA connection')

    await button(w).trigger('click')
    expect(button(w).attributes('disabled')).toBeDefined()
    expect(button(w).text()).toBe('Testing…')
    await flushPromises()

    expect(post).toHaveBeenCalledWith('/api/v1/jobs/{name}/run', { params: { path: { name: 'eafa-connection-test' } } })
    expect(post).toHaveBeenCalledTimes(1)
    const result = w.find('[data-eafa-result]')
    expect(result.classes()).toContain('notice-success')
    expect(result.text()).toContain('Connected')
    expect(result.text()).toContain('tax number 12345676')
    expect(result.text()).toContain('Tested 27 Dec 2026, 10:00')
    expect(button(w).attributes('disabled')).toBeUndefined()
    expect(w.emitted('tested')).toHaveLength(1)
  })

  it('shows the last test on opening, and a refusal as not connected with what NAV said', () => {
    const w = mount(EafaConnectionTest, { props: { lastRun: refused } })

    const result = w.find('[data-eafa-result]')
    expect(result.classes()).toContain('notice-danger')
    expect(result.text()).toContain('Not connected')
    expect(result.text()).toContain('INVALID_SECURITY_USER')
    expect(w.text()).not.toContain('Not tested yet.')
  })

  it('says when an unreachable NAV is tried again by itself', async () => {
    serveRun(
      run({
        outcome: 'FAILED',
        nextAttemptAt: '2026-12-27T09:01:02Z',
        summary: { key: 'job.result.eafaConnection.unreachable', params: {}, message: "The app could not reach NAV's test system: the connection failed." },
        error: 'internal',
      }),
    )
    const w = mount(EafaConnectionTest, { props: { lastRun: null } })
    await button(w).trigger('click')
    await flushPromises()

    const result = w.find('[data-eafa-result]')
    expect(result.classes()).toContain('notice-warning')
    expect(result.text()).toContain('NAV could not be reached')
    expect(result.text()).toContain('the connection failed')
    expect(result.text()).toContain('It tries again by itself at')
    expect(result.text()).not.toContain('internal')
  })

  it('hides the previous result while a new test runs, so an old failure is not read as the new answer', async () => {
    post.mockReturnValue(new Promise(() => {}))
    const w = mount(EafaConnectionTest, { props: { lastRun: refused } })
    await button(w).trigger('click')

    expect(w.find('[data-eafa-result]').exists()).toBe(false)
    expect(w.text()).toContain('Waiting for NAV’s answer')
  })

  it('keeps the button usable and says why when the test could not start', async () => {
    post.mockResolvedValue({ error: { detail: 'The job “eÁFA connection test” is already running.' } })
    const w = mount(EafaConnectionTest, { props: { lastRun: null } })
    await button(w).trigger('click')
    await flushPromises()

    expect(w.find('[role="alert"]').text()).toBe('The job “eÁFA connection test” is already running.')
    expect(button(w).attributes('disabled')).toBeUndefined()
  })

  it('speaks Hungarian', () => {
    setLocale('hu', { remember: false })
    const w = mount(EafaConnectionTest, { props: { lastRun: connected } })

    expect(button(w).text()).toBe('eÁFA-kapcsolat kipróbálása')
    expect(w.find('[data-eafa-result]').text()).toContain('Kapcsolat rendben')
    expect(w.find('[data-eafa-result]').text()).toContain('Kipróbálva: ')
    expect(w.text()).toContain('Semmit nem küld a NAV-nak')
  })
})
