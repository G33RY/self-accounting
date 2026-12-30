import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'

const get = vi.fn()
const put = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), PUT: (...args: unknown[]) => put(...args) },
  unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string } }>) => {
    const r = await p
    if (r.error) throw new Error(r.error.detail ?? 'The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { chooseLanguage } = await import('./language')

describe('chooseLanguage', () => {
  beforeEach(() => {
    get.mockReset()
    put.mockReset()
  })
  afterEach(() => setLocale('en'))

  it('saves the language on the server based on the settings as they are now', async () => {
    get.mockResolvedValue({ data: { language: 'en', managedFromSource: 'NONE', version: 7 } })
    put.mockResolvedValue({ data: { language: 'hu', managedFromSource: 'NONE', version: 8 } })

    await chooseLanguage('hu')

    expect(put).toHaveBeenCalledWith('/api/v1/settings', { params: { header: { 'If-Match': '"7"' } }, body: { language: 'hu' } })
  })
})
