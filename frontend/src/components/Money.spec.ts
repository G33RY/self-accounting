import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it } from 'vitest'
import { setLocale } from '@/i18n'
import { formatMoney } from '@/lib/format'
import Money from './Money.vue'

const text = (w: { text(): string }) => w.text().replace(/[  ]/g, ' ')

afterEach(() => setLocale('en'))

describe('Money in English', () => {
  it('shows forints with the code first', () => {
    expect(text(mount(Money, { props: { value: 36000 } }))).toBe('HUF 36,000')
  })

  it('shows a foreign currency with two decimals', () => {
    expect(text(mount(Money, { props: { value: 99.9, currency: 'EUR' } }))).toBe('EUR 99.90')
  })

  it('shows an API amount in the currency it names', () => {
    expect(text(mount(Money, { props: { value: { amount: '99.90', currency: 'EUR' } } }))).toBe('EUR 99.90')
    expect(text(mount(Money, { props: { value: { amount: '36000.00', currency: 'HUF' } } }))).toBe('HUF 36,000')
  })

  it('shows a labelled dash for a missing amount', () => {
    const w = mount(Money, { props: { value: null } })
    expect(w.text()).toBe('–')
    expect(w.attributes('aria-label')).toBe('no data')
  })
})

describe('Money in Hungarian', () => {
  it('shows forints with Ft after', () => {
    setLocale('hu')
    expect(text(mount(Money, { props: { value: 36000 } }))).toBe('36 000 Ft')
  })

  it('shows thousand-forint form values with "e Ft"', () => {
    setLocale('hu')
    expect(text(mount(Money, { props: { value: 120, thousands: true } }))).toBe('120 e Ft')
    expect(text(mount(Money, { props: { value: -4, thousands: true } }))).toBe('\u22124 e Ft')
  })

  it('labels a missing amount in Hungarian', () => {
    setLocale('hu')
    expect(mount(Money, { props: { value: null } }).attributes('aria-label')).toBe('nincs adat')
  })
})

describe('a negative amount, written one way app-wide', () => {
  // The storno box (formatMoney) and the lists and headers (<Money>) write the same thing: the minus
  // sign first, then the amount as a positive one would read.
  const cases: [number, string | undefined][] = [
    [-63499, undefined],
    [-13499, 'HUF'],
    [-1234.5, 'EUR'],
  ]

  it('reads −HUF 63,499 in English, in the component and in text', () => {
    expect(text(mount(Money, { props: { value: -63499 } }))).toBe('\u2212HUF 63,499')
    expect(text(mount(Money, { props: { value: -1234.5, currency: 'EUR' } }))).toBe('\u2212EUR 1,234.50')
    for (const [value, currency] of cases) expect(text(mount(Money, { props: { value, currency } }))).toBe(text({ text: () => formatMoney(value, currency) }))
  })

  it('reads −63 499 Ft in Hungarian, in the component and in text', () => {
    setLocale('hu')
    expect(text(mount(Money, { props: { value: -63499 } }))).toBe('\u221263 499 Ft')
    expect(text(mount(Money, { props: { value: -1234.5, currency: 'EUR' } }))).toBe('\u22121 234,50 EUR')
    for (const [value, currency] of cases) expect(text(mount(Money, { props: { value, currency } }))).toBe(text({ text: () => formatMoney(value, currency) }))
  })
})
