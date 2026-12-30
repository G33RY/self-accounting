import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { AuditEntry } from '@/api/types'
import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'

const invoiceHistory = vi.fn()
vi.mock('@/api/review', async (original) => ({ ...(await original<object>()), invoiceHistory: (...args: unknown[]) => invoiceHistory(...args) }))

const { default: InvoiceHistory } = await import('./InvoiceHistory.vue')

const text = (message: string) => ({ key: 'x', params: {}, message })

/** An invented hand-made draft's entry as the server sends it in Hungarian: the reason stored as a catalog text. */
const manualDraft = {
  id: testId(901),
  action: 'INVOICE_MANUAL_DRAFT',
  actionLabel: text('Kézzel létrehozott tervezet'),
  actor: 'system',
  actorLabel: text('az alkalmazás'),
  at: '2026-12-20T09:00:00Z',
  details: JSON.stringify({ documentId: testId(902), reason: { key: 'manualDraft.extractionFailed', params: { attempts: '3' } } }),
  detailLines: [{ detail: 'reason', text: text('Indok: a kiolvasás 3 próbálkozás után sem sikerült'), link: null }],
} as unknown as AuditEntry

afterEach(() => setLocale('en', { remember: false }))

describe('InvoiceHistory', () => {
  // The owner's words: one History reason showed in English on the Hungarian screen.
  it("shows an entry's reason as the server words it in the reader's language", async () => {
    setLocale('hu', { remember: false })
    invoiceHistory.mockResolvedValue([manualDraft])
    const w = mount(InvoiceHistory, { props: { invoiceId: testId(903), currency: 'HUF', refreshKey: 0 } })
    await flushPromises()

    expect(w.text()).toContain('Indok: a kiolvasás 3 próbálkozás után sem sikerült')
    expect(w.text()).not.toContain('manualDraft')
  })
})
