import { testId } from '@/test/ids'
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'

const get = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), POST: vi.fn() },
  unwrap: async (p: Promise<{ data?: unknown; error?: unknown }>) => (await p).data,
}))

const { default: ObligationsView } = await import('./ObligationsView.vue')

/** An invented obligation two weeks ahead, of the given kind. */
function upcoming(kind: string, over: Record<string, unknown> = {}) {
  const deadline = new Date(Date.now() + 14 * 86_400_000).toISOString().slice(0, 10)
  return {
    key: `${kind}:2031-03-01..2031-03-31`,
    obligation: { kind, formCode: null, deadline, period: { start: '2031-03-01', end: '2031-03-31' }, provisional: false, provisionalReasons: [] },
    done: false,
    doneReason: null,
    filingId: null,
    filingState: null,
    payableHuf: null,
    ...over,
  }
}

async function calendar(items: unknown[]) {
  get.mockResolvedValue({ data: items })
  const w = mount(ObligationsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

const markButtons = (w: Awaited<ReturnType<typeof calendar>>) => w.findAll('button').filter((b) => b.text() === 'Mark as done')

describe('ObligationsView, marking an obligation done by hand', () => {
  // The A60 is filed with the VAT return it belongs to (Áfa tv. 4/A. sz. melléklet), and is done by it, like the return itself.
  it('offers no "Mark as done" for an A60 whose VAT return is blocked, as for the blocked VAT return itself', async () => {
    const w = await calendar([
      upcoming('VAT_RETURN', { filingId: testId(7), filingState: 'BLOCKED' }),
      upcoming('EU_RECAPITULATIVE_STATEMENT', { filingId: testId(7), filingState: 'BLOCKED' }),
    ])

    expect(w.findAll('li').length).toBeGreaterThanOrEqual(2)
    expect(markButtons(w)).toEqual([])
  })

  it('still offers it for what the app does not prepare', async () => {
    const w = await calendar([upcoming('CHAMBER_FEE')])

    expect(markButtons(w).length).toBe(1)
  })
})
