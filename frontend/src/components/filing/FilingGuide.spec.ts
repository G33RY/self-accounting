import { testId } from '@/test/ids'
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { FilingGuide as Guide, Text } from '@/api/types'
import { setLocale } from '@/i18n'

const fetchBlob = vi.fn()
vi.mock('@/api/client', () => ({
  fetchBlob: (...args: unknown[]) => fetchBlob(...args),
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: FilingGuide } = await import('./FilingGuide.vue')

const text = (key: string, message: string): Text => ({ key, params: {}, message })

/** Shaped like FilingGuides.vat() answers for an approved quarterly VAT return. */
function vatGuide(overrides: Partial<Guide> = {}): Guide {
  return {
    filingId: testId(7),
    form: '2665',
    surface: text('guide.surface.eAfa', 'eÁFA (eafa.nav.gov.hu), or ÁNYK with the XML'),
    steps: [text('guide.vat.step.open', 'Open eÁFA.'), text('guide.vat.step.compare', 'Compare every row.')],
    sections: [
      {
        title: text('guide.section.main', 'Main sheet'),
        rows: [{ sheet: '2665A', row: null, column: null, label: text('guide.vat.main.frequency', 'Return frequency'), value: 'N', unit: 'TEXT', prefill: null }],
      },
      {
        title: text('guide.section.rows', '2665 rows (thousand forints)'),
        rows: [
          { sheet: '2665A-01-01', row: '05', column: 'c', label: text('guide.vat.row.05', 'Supplies at 5%'), value: '12345', unit: 'THOUSAND_HUF', prefill: 'FROM_ONLINE_SZAMLA' },
          { sheet: '2665A-01-01', row: '82', column: 'c', label: text('guide.vat.row.82', 'Claim carried over'), value: '0', unit: 'THOUSAND_HUF', prefill: 'BY_HAND' },
          { sheet: '2665A-01-01', row: '84', column: 'c', label: text('guide.vat.row.84', 'Tax to pay'), value: '36', unit: 'THOUSAND_HUF', prefill: 'COMPUTED' },
        ],
      },
    ],
    invoicesNotInOnlineSzamla: [{ id: testId(42), invoiceNumber: 'INV-1', partnerName: 'Acme Ltd', link: `https://example.test/documents/invoice/${testId(42)}` }],
    xml: { available: true, url: `/api/v1/filings/${testId(7)}/anyk-xml`, template: null, reason: null },
    notes: [text('guide.vat.note.prefill', 'Check every row.')],
    issues: [],
    ...overrides,
  }
}

function mountGuide(guide: Guide) {
  return mount(FilingGuide, { props: { guide, xmlFileName: '2665-2026-01-01-v1.xml' }, global: { stubs: { RouterLink: RouterLinkStub } } })
}

describe('FilingGuide', () => {
  const writeText = vi.fn()

  beforeEach(() => {
    writeText.mockReset().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    fetchBlob.mockReset().mockResolvedValue(new Blob(['<xml/>'], { type: 'application/xml' }))
  })

  afterEach(() => {
    setLocale('en')
  })

  it('lists every value with its place on the form, formatted as thousand forints', () => {
    const w = mountGuide(vatGuide())
    const rows = w.findAll('[data-guide-row]')
    expect(rows).toHaveLength(4)
    expect(rows[1]!.find('th').text()).toBe('2665A-01-01 · row 05 · column c')
    expect(rows[1]!.text()).toContain('Supplies at 5%')
    expect(rows[1]!.text()).toContain('12,345\u00a0HUF thousand')
    expect(rows[0]!.text()).toContain('N')
    expect(w.text()).toContain('eÁFA (eafa.nav.gov.hu), or ÁNYK with the XML')
    expect(w.findAll('ol li').map((li) => li.text())).toEqual(['Open eÁFA.', 'Compare every row.'])
  })

  it('writes the dates of its steps the way the app writes a day, never as ISO dates', () => {
    const open = text('guide.vat.step.open', 'Open eÁFA and open the 2026-11-01 – 2026-11-30 period.')
    const steps = () => mountGuide(vatGuide({ steps: [open] })).findAll('ol li').map((li) => li.text().replace(/\u00A0/g, ' '))

    expect(steps()).toEqual(['Open eÁFA and open the 1 November 2026 – 30 November 2026 period.'])
    setLocale('hu')
    expect(steps()).toEqual(['Open eÁFA and open the 2026. november 1. – 2026. november 30. period.'])
  })

  it('lets no line of a step end on the hyphen of a word like ÁFA-bevallás', () => {
    const step = text('guide.vat.step.compare', 'Vesd össze az ÁFA-bevallás és -befizetés sorait.')

    expect(mountGuide(vatGuide({ steps: [step] })).find('ol li').text()).toBe('Vesd össze az ÁFA-\u2060bevallás és -\u2060befizetés sorait.')
  })

  it('copies the bare digits, not the formatted amount', async () => {
    const w = mountGuide(vatGuide())
    await w.findAll('[data-guide-row]')[1]!.find('button').trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith('12345')
  })

  it('says for each row whether NAV pre-fills it, it is typed by hand or the form computes it', () => {
    const w = mountGuide(vatGuide())
    expect(w.findAll('[data-prefill]').map((p) => p.text())).toEqual([
      'NAV pre-fills this from Online Számla — check it matches',
      'Enter by hand',
      'Computed by the form',
    ])
  })

  it('links the invoices NAV does not have to their review page', () => {
    const w = mountGuide(vatGuide())
    const link = w.find('[data-guide-missing]').findComponent(RouterLinkStub)
    expect(link.props('to')).toBe(`/documents/invoice/${testId(42)}`)
    expect(w.find('[data-guide-missing]').text()).toContain('Acme Ltd')
  })

  it('downloads the ÁNYK XML when the server offers one', async () => {
    const createObjectURL = vi.fn(() => 'blob:xml')
    const revokeObjectURL = vi.fn()
    Object.assign(URL, { createObjectURL, revokeObjectURL })
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)

    const w = mountGuide(vatGuide())
    await w.find('[data-xml-download]').trigger('click')
    await flushPromises()

    expect(fetchBlob).toHaveBeenCalledWith(`/api/v1/filings/${testId(7)}/anyk-xml`)
    expect(click).toHaveBeenCalledOnce()
    expect((click.mock.contexts[0] as HTMLAnchorElement).download).toBe('2665-2026-01-01-v1.xml')
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:xml')
  })

  it('shows why there is no XML instead of the button', () => {
    const guide = vatGuide({
      form: '2658',
      sections: [],
      invoicesNotInOnlineSzamla: [],
      xml: { available: false, url: null, template: null, reason: text('guide.xml.noFieldIds', 'NAV publishes no field-id table for 2658.') },
    })
    const w = mountGuide(guide)
    expect(w.find('[data-xml-download]').exists()).toBe(false)
    expect(w.find('[data-guide-xml]').text()).toContain('NAV publishes no field-\u2060id table for 2658.')
    expect(w.find('[data-guide-xml]').text()).toContain('The XML is offered only for the VAT return')
  })

  it('gives a VAT return’s own refusal without claiming the XML is for other returns only', () => {
    const w = mountGuide(vatGuide({ xml: { available: false, url: null, template: null, reason: text('guide.xml.taxNumber', 'Add your tax number to the server settings.') } }))
    expect(w.find('[data-xml-download]').exists()).toBe(false)
    expect(w.find('[data-guide-xml]').text()).toContain('Add your tax number to the server settings.')
    expect(w.find('[data-guide-xml]').text()).not.toContain('only for the VAT return')
  })

  it('formats amounts the Hungarian way and still copies the bare digits', async () => {
    setLocale('hu')
    const w = mountGuide(vatGuide())
    const row = w.findAll('[data-guide-row]')[1]!
    expect(row.find('th').text()).toBe('2665A-01-01 · 05. sor · c oszlop')
    expect(row.text()).toMatch(/12\s345\se Ft/)
    await row.find('button').trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith('12345')
  })
})
