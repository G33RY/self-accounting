import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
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
  it('shows the line and the asset of an asset-link entry, the asset as a link', async () => {
    invoiceHistory.mockResolvedValue([
      {
        ...manualDraft,
        id: 'h-asset',
        action: 'INVOICE_LINE_IN_ASSET',
        actionLabel: text('Line added to an asset'),
        details: '{"line":1,"assetId":"a-1","assetName":"Laptop"}',
        detailLines: [
          { text: text('Line: 1'), detail: 'line', link: null },
          { text: text('Asset: Laptop'), detail: 'assetId', link: { type: 'asset', id: 'a-1' } },
        ],
      },
    ])
    const w = mount(InvoiceHistory, { props: { invoiceId: 'inv-1', currency: 'HUF', refreshKey: 0 }, global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(w.text()).toContain('Line added to an asset')
    expect(w.text()).toContain('Line: 1')
    const link = w.findComponent(RouterLinkStub)
    expect(link.text()).toBe('Asset: Laptop')
    expect(link.props('to')).toBe('/assets/a-1')
  })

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
