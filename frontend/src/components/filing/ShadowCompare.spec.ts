import { testId } from '@/test/ids'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { ShadowComparison } from '@/api/types'

const get = vi.fn()
const put = vi.fn()
const postForm = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), PUT: (...args: unknown[]) => put(...args) },
  postForm: (...args: unknown[]) => postForm(...args),
  unwrap: async (p: Promise<{ data?: unknown; error?: unknown }>) => {
    const r = await p
    if (r.error) throw new Error('The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))
vi.mock('@/lib/inbox', () => ({ refreshInbox: vi.fn() }))

const { default: ShadowCompare } = await import('./ShadowCompare.vue')

const accountant = (figures: Record<string, number>, verification: 'OWNER_ENTERED' | 'AI_UNVERIFIED' = 'OWNER_ENTERED'): ShadowComparison['accountant'] => ({
  kind: 'VAT_RETURN',
  periodStart: '2026-07-01',
  periodEnd: '2026-07-31',
  figures,
  unit: 'THOUSAND_HUF',
  verification,
  documentId: verification === 'AI_UNVERIFIED' ? testId(40) : null,
  recordedBy: 'owner',
  recordedAt: '2026-08-21T10:00:00Z',
  version: 1,
})

function comparison(over: Partial<ShadowComparison> = {}): ShadowComparison {
  return {
    filingId: testId(21),
    kind: 'VAT_RETURN',
    periodStart: '2026-07-01',
    periodEnd: '2026-07-31',
    deadline: '2026-08-20',
    status: 'MATCH',
    unit: 'THOUSAND_HUF',
    appFigures: { '06.base': 444, '06.tax': 120, '84.tax': 120, '85.tax': 0, '86.tax': 0 },
    requiredFigures: ['06.base', '06.tax', '84.tax', '85.tax', '86.tax'],
    missingFigures: [],
    differences: [],
    payments: [],
    accountant: accountant({ '06.base': 444, '06.tax': 120, '84.tax': 120, '85.tax': 0, '86.tax': 0 }),
    accountantFiguresVersion: 1,
    ...over,
  }
}

function mountIt() {
  return mount(ShadowCompare, { props: { filingId: testId(21) }, global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } } })
}

const shownFigures = (w: ReturnType<typeof mountIt>) => w.findAll('tbody tr').map((r) => r.attributes('data-figure'))

describe('ShadowCompare', () => {
  beforeEach(() => {
    get.mockReset()
    put.mockReset()
    postForm.mockReset()
  })

  it('shows a match with only the figures in use until asked for all', async () => {
    get.mockResolvedValue({ data: comparison({ payments: [{ taxType: 'VAT', shadowPayable: { amount: '120000', currency: 'HUF' }, paid: { amount: '120000.00', currency: 'HUF' }, paidOn: '2026-08-19', dueDate: '2026-08-20', status: 'MATCH' }] }) })
    const w = mountIt()
    await flushPromises()
    expect(w.find('[data-shadow-status]').text()).toBe('Match')
    expect(shownFigures(w)).toEqual(['06.base', '06.tax', '84.tax'])
    expect(w.find('.payments').text()).toContain('VAT:')
    await w.findAll('button').find((b) => b.text() === 'Show all 5')!.trigger('click')
    expect(shownFigures(w)).toEqual(['06.base', '06.tax', '84.tax', '85.tax', '86.tax'])
  })

  it('highlights a difference with its sign', async () => {
    get.mockResolvedValue({
      data: comparison({
        status: 'DIFFERENCE',
        accountant: accountant({ '06.base': 444, '06.tax': 120, '84.tax': 118, '85.tax': 0, '86.tax': 0 }),
        differences: [{ key: '84.tax', app: 120, accountant: 118, difference: -2 }],
      }),
    })
    const w = mountIt()
    await flushPromises()
    expect(w.find('[data-shadow-status]').text()).toBe('Difference')
    const row = w.find('tr[data-figure="84.tax"]')
    expect(row.classes()).toContain('differs')
    expect(row.find('.diff').text()).toBe('−2')
    expect(w.findAll('tr.differs')).toHaveLength(1)
  })

  it('types the accountant’s figures: a required one left empty stops the save, a full set is sent', async () => {
    get.mockResolvedValue({ data: comparison({ status: 'NOT_RECORDED', accountant: null, missingFigures: ['06.base', '06.tax', '84.tax', '85.tax', '86.tax'] }) })
    put.mockResolvedValue({ data: comparison() })
    const w = mountIt()
    await flushPromises()
    expect(w.text()).toContain('The accountant’s figures aren’t recorded yet.')
    await w.findAll('.actions button').find((b) => b.text() === 'Type the figures')!.trigger('click')
    const ids = w.findAll('form input[inputmode="decimal"]').map((i) => i.attributes('id'))
    expect(ids).toEqual(['shadow-06.base', 'shadow-06.tax', 'shadow-84.tax', 'shadow-85.tax', 'shadow-86.tax'])

    await w.find('#shadow-84\\.tax').setValue('118')
    await w.find('form').trigger('submit')
    expect(put).not.toHaveBeenCalled()
    expect(w.find('#shadow-06\\.base').attributes('aria-invalid')).toBe('true')

    const rest: [string, string][] = [['06.base', '444'], ['06.tax', '120'], ['85.tax', '0'], ['86.tax', '0']]
    for (const [id, v] of rest) await w.find(`#shadow-${id.replace('.', '\\.')}`).setValue(v)
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(put).toHaveBeenCalledWith('/api/v1/filings/{id}/accountant-figures', {
      params: { path: { id: testId(21) }, header: { 'If-Match': '"1"' } },
      body: { figures: { '06.base': 444, '06.tax': 120, '84.tax': 118, '85.tax': 0, '86.tax': 0 }, submissionRef: null },
    })
    expect(w.find('form').exists()).toBe(false)
  })

  it('shows why an uploaded document was not recorded', async () => {
    get.mockResolvedValue({ data: comparison({ status: 'NOT_RECORDED', accountant: null }) })
    postForm.mockResolvedValue(
      comparison({
        status: 'NOT_RECORDED',
        accountant: {
          ...accountant({}, 'AI_UNVERIFIED')!,
          reading: { applied: false, figures: {}, problems: [{ key: 'shadow.reading.wrongPeriod', params: {}, message: 'The document is for June, not July.' }] },
        },
      }),
    )
    const w = mountIt()
    await flushPromises()
    const input = w.find('input[type="file"]')
    Object.defineProperty(input.element, 'files', { value: [new File(['%PDF'], 'accountant-return.pdf', { type: 'application/pdf' })] })
    await input.trigger('change')
    await flushPromises()
    expect(postForm.mock.calls[0]![0]).toBe(`/api/v1/filings/${testId(21)}/accountant-figures/document`)
    expect(w.find('[data-reading-problems]').text()).toContain('Nothing recorded from the document:')
    expect(w.find('[data-reading-problems]').text()).toContain('The document is for June, not July.')
    expect(w.find('table').exists()).toBe(false)
    expect(w.find('[data-verification]').exists()).toBe(false)
    expect(w.text()).toContain('Type the figures')
  })

  it('marks an AI reading and offers to check it', async () => {
    get.mockResolvedValue({ data: comparison({ accountant: accountant({ '06.base': 444, '06.tax': 120, '84.tax': 120, '85.tax': 0, '86.tax': 0 }, 'AI_UNVERIFIED') }) })
    const w = mountIt()
    await flushPromises()
    expect(w.find('[data-verification]').text()).toBe('AI-read · unchecked')
    expect(w.findAll('.actions button').map((b) => b.text())).toContain('Check the figures')
  })
})
