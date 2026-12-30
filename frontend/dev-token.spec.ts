// @vitest-environment node
import { EventEmitter } from 'node:events'
import type { IncomingMessage, ServerResponse } from 'node:http'
import type { Connect, ViteDevServer } from 'vite'
import { devToken } from './dev-token'

/** A token shaped like the backend's: only its `exp` claim is read. */
function jwt(name: string): string {
  const payload = Buffer.from(JSON.stringify({ exp: Math.floor(Date.now() / 1000) + 3600, name })).toString('base64url')
  return `header.${payload}.signature`
}

/** The plugin's middleware, as Vite's dev server runs it. */
function middleware(): Connect.NextHandleFunction {
  let handler: Connect.NextHandleFunction | undefined
  const server = {
    middlewares: { use: (fn: Connect.NextHandleFunction) => (handler = fn) },
    config: { logger: { error: vi.fn() } },
  } as unknown as ViteDevServer
  const plugin = devToken('http://backend.test')
  ;(plugin.configureServer as (server: ViteDevServer) => void)(server)
  if (!handler) throw new Error('the plugin registered no middleware')
  return handler
}

/** One proxied request: the Authorization header it went on with, and its response to answer. */
async function proxied(handle: Connect.NextHandleFunction) {
  const req = { url: '/api/v1/dashboard', headers: {} } as IncomingMessage
  const res = Object.assign(new EventEmitter(), { statusCode: 200 }) as unknown as ServerResponse
  await new Promise<void>((resolve) => handle(req, res, () => resolve()))
  return { authorization: req.headers.authorization, res }
}

describe('the dev token', () => {
  it('is fetched again after the backend refuses it, as it does after a restart with a new key', async () => {
    const tokens = [jwt('before restart'), jwt('after restart')]
    const fetch = vi.fn(() => Promise.resolve(new Response(JSON.stringify({ token: tokens.shift() }))))
    vi.stubGlobal('fetch', fetch)
    const handle = middleware()

    const first = await proxied(handle)
    first.res.statusCode = 401
    first.res.emit('finish')
    const second = await proxied(handle)

    expect(fetch).toHaveBeenCalledTimes(2)
    expect(second.authorization).not.toBe(first.authorization)
    vi.unstubAllGlobals()
  })

  it('is kept while the backend accepts it', async () => {
    const fetch = vi.fn(() => Promise.resolve(new Response(JSON.stringify({ token: jwt('one') }))))
    vi.stubGlobal('fetch', fetch)
    const handle = middleware()

    const first = await proxied(handle)
    first.res.emit('finish')
    const second = await proxied(handle)

    expect(fetch).toHaveBeenCalledTimes(1)
    expect(second.authorization).toBe(first.authorization)
    vi.unstubAllGlobals()
  })
})
