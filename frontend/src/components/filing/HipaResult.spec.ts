import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it } from 'vitest'
import { setLocale } from '@/i18n'
import HipaResult from './HipaResult.vue'

/** Spaces as a reader sees them: the number formats put no-break spaces between groups. */
const plain = (text: string) => text.replace(/[\s\u2060]+/gu, ' ').trim()

/** An invented year: 214 liable days in one municipality, an advance part paid. */
const result = {
  form: '26HIPAK',
  revenueTotal: 3650000,
  hipa: {
    year: 2026,
    liableDays: 214,
    annualisedRevenue: 6224802.31,
    band: { revenueUpTo: 12000000, base: 2500000 },
    base: 1465753,
    shares: [{ municipality: { name: 'Példaváros', kshCode: '99999', hipaRate: 0.02 }, liableDays: 214, base: 1465753, tax: 29315 }],
    tax: 29315,
    advancePaid: 10000,
    payable: 19315,
    refund: 0,
    nextYearAdvance: 29315,
  },
}

const rows = (w: ReturnType<typeof mount>) =>
  w.findAll('dt').map((dt) => `${plain(dt.text())}: ${plain(dt.element.nextElementSibling?.textContent ?? '')}`)

// The owner's request (2026-12-30): no raw JSON on the return page; the HIPA return shows its figures instead.
describe('HipaResult', () => {
  afterEach(() => setLocale('en'))

  it('shows how the year’s local business tax is worked out, down to what is left to pay', () => {
    const w = mount(HipaResult, { props: { result } })
    expect(plain(w.text())).toContain('Form 26HIPAK')
    expect(rows(w)).toEqual([
      'Revenue for the year: HUF 3,650,000',
      'Days liable to the tax: 214',
      'Tax base (from the revenue band, for the liable days): HUF 1,465,753',
      'Példaváros, at 2%: HUF 29,315',
      'Tax for the year: HUF 29,315',
      'Advance already paid: HUF 10,000',
      'Left to pay: HUF 19,315',
      'Advance for next year: HUF 29,315',
    ])
  })

  it('shows a refund instead of a payment when the advance was more than the tax', () => {
    const w = mount(HipaResult, { props: { result: { ...result, hipa: { ...result.hipa, advancePaid: 40000, payable: 0, refund: 10685 } } } })
    expect(rows(w)).toContain('To be refunded: HUF 10,685')
    expect(rows(w).some((r) => r.startsWith('Left to pay'))).toBe(false)
  })

  it('says so when nothing could be worked out yet', () => {
    const w = mount(HipaResult, { props: { result: {} } })
    expect(plain(w.text())).toBe('There are no figures for this return yet: resolve the issues above first.')
  })

  it('speaks Hungarian', () => {
    setLocale('hu')
    const w = mount(HipaResult, { props: { result } })
    expect(rows(w)).toEqual([
      'Éves bevétel: 3 650 000 Ft',
      'Adókötelezettség napjai: 214',
      'Adóalap (a bevételi sávból, az adóköteles napokra): 1 465 753 Ft',
      'Példaváros, 2%-os mértékkel: 29 315 Ft',
      'Az évi adó: 29 315 Ft',
      'Már befizetett előleg: 10 000 Ft',
      'Még fizetendő: 19 315 Ft',
      'Előleg a következő évre: 29 315 Ft',
    ])
  })
})
