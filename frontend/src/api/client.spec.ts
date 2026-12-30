import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

/** Node's Request needs an absolute URL, where a browser resolves the app's relative ones. */
class PageRequest extends Request {
  constructor(input: RequestInfo | URL, init?: RequestInit) {
    super(typeof input === 'string' ? new URL(input, 'http://localhost') : input, init)
  }
}
globalThis.Request = PageRequest

const { ApiError, postForm, unwrap, api } = await import('./client')
type ApiError = InstanceType<typeof ApiError>

const fetchMock = vi.fn<(request: Request) => Promise<Response>>()

function problem(status: number, code: string, detail = 'Detail from the server.'): Response {
  return new Response(JSON.stringify({ status, code, detail }), { status, headers: { 'Content-Type': 'application/problem+json' } })
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
}

const keys = () => fetchMock.mock.calls.map(([request]) => request.headers.get('Idempotency-Key'))

describe('the API client', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    sessionStorage.clear()
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('sends a fresh Idempotency-Key with every POST and none with a GET', async () => {
    fetchMock.mockImplementation(() => Promise.resolve(json({})))

    await unwrap(api.POST('/api/v1/alerts/{id}/ack', { params: { path: { id: 'a' } } }))
    await unwrap(api.POST('/api/v1/alerts/{id}/ack', { params: { path: { id: 'a' } } }))
    await unwrap(api.GET('/api/v1/dashboard'))

    const [first, second, get] = keys()
    expect(first).toMatch(/^[0-9a-f-]{36}$/)
    expect(second).toMatch(/^[0-9a-f-]{36}$/)
    expect(second).not.toBe(first)
    expect(get).toBeNull()
  })

  it('sends a POST again with the same key while the server is still working on it', async () => {
    fetchMock.mockResolvedValueOnce(problem(409, 'request.idempotency_in_progress')).mockResolvedValueOnce(json({ ok: true }))

    const answer = unwrap(api.POST('/api/v1/alerts/{id}/ack', { params: { path: { id: 'a' } } }))
    await vi.runAllTimersAsync()

    await expect(answer).resolves.toEqual({ ok: true })
    expect(keys()).toHaveLength(2)
    expect(keys()[1]).toBe(keys()[0])
  })

  it('sends a multipart POST again with the given key and the same body when its answer was lost', async () => {
    fetchMock.mockRejectedValueOnce(new TypeError('Failed to fetch')).mockResolvedValueOnce(json({ id: 'f' }))
    // A text part only: jsdom's File cannot go through Node's Request in a test.
    const form = new FormData()
    form.append('submissionRef', '26-123')

    const answer = postForm('/api/v1/filings/f/mark-submitted', form, { idempotencyKey: 'share-1-0', ifMatch: 3 })
    await vi.runAllTimersAsync()

    await expect(answer).resolves.toEqual({ id: 'f' })
    expect(keys()).toEqual(['share-1-0', 'share-1-0'])
    expect(fetchMock.mock.calls.map(([request]) => request.headers.get('If-Match'))).toEqual(['"3"', '"3"'])
    const bodies = await Promise.all(fetchMock.mock.calls.map(([request]) => request.text()))
    expect(bodies[1]).toBe(bodies[0])
  })

  it('gives up after three attempts and says the server could not be reached', async () => {
    fetchMock.mockRejectedValue(new TypeError('Failed to fetch'))

    const answer = unwrap(api.POST('/api/v1/alerts/{id}/ack', { params: { path: { id: 'a' } } }))
    const settled = expect(answer).rejects.toMatchObject({ kind: 'network' })
    await vi.runAllTimersAsync()

    await settled
    expect(fetchMock).toHaveBeenCalledTimes(3)
  })

  it('reloads the page on 401 to sign in again, but not on 403, which is a missing permission', async () => {
    fetchMock.mockResolvedValueOnce(problem(403, 'auth.forbidden', 'Ehhez nincs jogosultságod.'))
    const forbidden = await unwrap(api.GET('/api/v1/dashboard')).catch((e: unknown) => e)
    expect(forbidden).toBeInstanceOf(ApiError)
    expect(forbidden).toMatchObject({ status: 403, code: 'auth.forbidden', message: 'Ehhez nincs jogosultságod.' })
    // reauthenticate() notes the time of each reload it makes, to reload at most once a minute.
    expect(sessionStorage.getItem('reauth-at')).toBeNull()

    fetchMock.mockResolvedValueOnce(new Response(null, { status: 401 }))
    await expect(unwrap(api.GET('/api/v1/dashboard'))).rejects.toMatchObject({ kind: 'auth' })
    expect(sessionStorage.getItem('reauth-at')).not.toBeNull()
  })

  it('shows the server’s detail and keeps the problem code for the page to branch on', async () => {
    fetchMock.mockResolvedValueOnce(problem(404, 'error.profile.missing', 'No profile yet.'))

    await expect(unwrap(api.GET('/api/v1/profile'))).rejects.toMatchObject({ code: 'error.profile.missing', message: 'No profile yet.' })
  })

  it('asks the owner to report a refusal only a bug in the app can cause', async () => {
    fetchMock.mockResolvedValueOnce(problem(422, 'request.idempotency_payload_mismatch'))

    const error = await unwrap(api.POST('/api/v1/alerts/{id}/ack', { params: { path: { id: 'a' } } })).catch((e: unknown) => e)

    expect((error as ApiError).message).toContain('request.idempotency_payload_mismatch')
    expect((error as ApiError).message).toContain('bug')
  })

  it('says to load the latest version when a write was based on old data', async () => {
    fetchMock.mockResolvedValueOnce(problem(409, 'web.etag.version_mismatch', 'The resource has been modified since it was last read'))

    const error = await unwrap(api.POST('/api/v1/alerts/{id}/ack', { params: { path: { id: 'a' } } })).catch((e: unknown) => e)

    expect(error).toMatchObject({ code: 'web.etag.version_mismatch' })
    expect((error as ApiError).message).toMatch(/Load the latest version/)
  })
})
