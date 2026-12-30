import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it } from 'vitest'
import { setLocale } from '@/i18n'
import VatCarryForward from './VatCarryForward.vue'

/** Spaces as a reader sees them: the number formats put no-break spaces between groups. */
const plain = (text: string) => text.replace(/\s+/gu, ' ').trim()

describe('VatCarryForward', () => {
  afterEach(() => {
    setLocale('en')
  })

  it('shows the claim carried to the next VAT return when there is nothing to pay', () => {
    const w = mount(VatCarryForward, { props: { result: { vat: { payable: 0, carryForward: 4 } }, periodEnd: '2026-11-30' } })
    expect(plain(w.text())).toBe('HUF 4,000 is carried to the next VAT return, which begins with December 2026; it lowers what you pay there.')
  })

  it('says it in Hungarian', () => {
    setLocale('hu')
    const w = mount(VatCarryForward, { props: { result: { vat: { payable: 0, carryForward: 4 } }, periodEnd: '2026-11-30' } })
    expect(plain(w.text())).toBe('4 000 Ft átkerül a következő ÁFA-bevallásba (első hónapja: 2026. december), és csökkenti az ott fizetendő adót.')
  })

  it('shows nothing when no claim is carried forward', () => {
    expect(mount(VatCarryForward, { props: { result: { vat: { payable: 55, carryForward: 0 } }, periodEnd: '2026-07-31' } }).html()).toBe('<!--v-if-->')
    expect(mount(VatCarryForward, { props: { result: {}, periodEnd: '2026-07-31' } }).html()).toBe('<!--v-if-->')
  })
})
