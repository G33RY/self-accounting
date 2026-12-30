import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it } from 'vitest'
import type { Issue } from '@/api/types'
import { setLocale } from '@/i18n'
import IssueList from './IssueList.vue'

afterEach(() => setLocale('en'))

/** An invented blocking issue and an invented warning, as the server words them. */
const issues = [
  { code: 'SOMETHING_UNKNOWN', key: 'SOMETHING_UNKNOWN', params: {}, message: 'Example blocking problem', blocking: true },
  { code: 'OTHER_UNKNOWN', key: 'OTHER_UNKNOWN', params: {}, message: 'Example warning', blocking: false },
] as unknown as Issue[]

const spoken = () => mount(IssueList, { props: { issues } }).findAll('.title').map((title) => title.text())

describe('IssueList', () => {
  it('tells a screen reader which line blocks, with one colon after the word', () => {
    expect(spoken()).toEqual(['Blocker: Example blocking problem', 'Warning: Example warning'])
  })

  it('does the same in Hungarian', () => {
    setLocale('hu')
    expect(spoken()).toEqual(['Akadály: Example blocking problem', 'Figyelmeztetés: Example warning'])
  })
})

describe('IssueList dates', () => {
  /** Intl and the formatter keep a date whole with no-break spaces; compare with plain ones. */
  const plain = (s: string) => s.replace(/\u00A0/g, ' ')
  /** An invented issue as the server words it, with ISO dates in its message. */
  const dated = [
    {
      code: 'SUPPLY_DATE_UNKNOWN',
      key: 'REPEATED',
      params: {},
      message: 'Invoice EX-2026-0101 bills the period 2026-10-01 – 2026-10-31 without a payment due date (and 2 more like it)',
      blocking: true,
    },
  ] as unknown as Issue[]
  const texts = () => {
    const w = mount(IssueList, { props: { issues: dated } })
    return plain(w.text())
  }

  it("writes a problem's dates the way the app writes a day, not as ISO dates", () => {
    expect(texts()).toContain('the period 1 October 2026 – 31 October 2026 without')
    expect(texts()).not.toMatch(/\d{4}-\d{2}-\d{2}/)
  })

  it('does the same in Hungarian', () => {
    setLocale('hu')
    expect(texts()).toContain('the period 2026. október 1. – 2026. október 31. without')
    expect(texts()).not.toMatch(/\d{4}-\d{2}-\d{2}/)
  })
})

describe('IssueList hyphenated words', () => {
  it('lets no line end on the hyphen of HIPA-bevallás or of a word starting with one, -különbözet', () => {
    const hipa = [{ code: 'OTHER_UNKNOWN', key: 'OTHER_UNKNOWN', params: {}, message: 'Hiányzik a HIPA-bevallás és -különbözet adata', blocking: false }] as unknown as Issue[]

    expect(mount(IssueList, { props: { issues: hipa } }).find('.title').text()).toContain('HIPA-\u2060bevallás és -\u2060különbözet')
  })
})

// The owner's request (2026-12-30): the tax-number blocker said to edit the server's settings and restart; it now says where in the app.
describe('IssueList, the missing tax number', () => {
  const missing = [{ code: 'OWN_TAX_NUMBER_NOT_SET', key: 'issue.OWN_TAX_NUMBER_NOT_SET', params: {}, message: 'x', blocking: true }] as unknown as Issue[]

  it('says to enter it in Settings, in both languages, and never to restart', () => {
    expect(mount(IssueList, { props: { issues: missing } }).text()).toContain('Enter it in Settings, under “Your tax number”.')
    setLocale('hu')
    const hu = mount(IssueList, { props: { issues: missing } }).text()
    expect(hu).toContain('Add meg a Beállításokban, „Az adószámod” résznél.')
    expect(hu).not.toContain('indítsd újra')
  })
})

describe('IssueList, an invoice without a date', () => {
  /** An invented invoice with no issue date, as the server sends its blocking issue. */
  const undated = [
    {
      code: 'INVOICE_DATE_MISSING',
      key: 'INVOICE_DATE_MISSING',
      params: { invoiceId: '0190a4b2-7c00-7000-8000-000000000301', number: 'EX-2031-0007', partner: 'Example Supplier Kft' },
      message: 'Invoice EX-2031-0007 from Example Supplier Kft: no issue date.',
      blocking: true,
    },
  ] as unknown as Issue[]

  for (const [language, title] of [
    ['en', 'Invoice EX-2031-0007 from Example Supplier Kft has no issue date, so its period is unknown.'],
    ['hu', 'A(z) EX-2031-0007 számlán (Example Supplier Kft) nincs kiállítási dátum, így nem tudni, melyik időszakba tartozik.'],
  ] as const) {
    it(`names the invoice by its number and partner, and links to it (${language})`, () => {
      setLocale(language, { remember: false })
      const w = mount(IssueList, { props: { issues: undated }, global: { stubs: { RouterLink: { props: ['to'], template: '<a :href="to"><slot /></a>' } } } })

      expect(w.find('.title').text()).toBe(`${language === 'en' ? 'Blocker' : 'Akadály'}: ${title}`)
      expect(w.find('.invoices a').attributes('href')).toContain('0190a4b2-7c00-7000-8000-000000000301')
      expect(w.text()).not.toMatch(/\b0190a4b2/)
    })
  }
})
