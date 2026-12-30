import { describe, expect, it } from 'vitest'
import type { TaxpayerProfile } from '@/api/types'
import { setLocale } from '@/i18n'
import { fromForm, toForm } from './profile-form'

const open = { start: '2026-06-01', end: null }
const profile = {
  businessStart: '2026-06-01',
  businessEnd: null,
  insurance: [{ range: open, value: 'SECONDARY' }],
  vatStatus: [{ range: open, value: 'VAT_REGISTERED' }],
  vatFrequency: [{ range: open, value: 'MONTHLY' }],
  incomeTaxRegime: [{ range: open, value: 'ATALANYADO' }],
  activities: [{ range: open, value: [{ teaor: '6201', costRatio: 0.45, needsSecondaryQualification: false }] }],
  localBusinessTax: [{ range: open, value: { name: 'Budapest', kshCode: '13578', hipaRate: 0.02 } }],
  hasEuVatNumber: [{ range: open, value: true }],
} as unknown as TaxpayerProfile

describe('profile form', () => {
  it('round-trips a profile unchanged', () => {
    const { profile: back, errors } = fromForm(toForm(profile))
    expect(errors).toEqual({})
    expect(back).toEqual(profile)
  })

  it('shows ratios as percents in the form', () => {
    const form = toForm(profile)
    expect(form.activities[0]!.value[0]!.costPercent).toBe('45')
    expect(form.localBusinessTax[0]!.value.hipaPercent).toBe('2')
  })

  it('flags an open period followed by a later one as overlapping, on the later one', () => {
    const form = toForm(profile)
    form.insurance.push({ start: '2027-01-01', end: '', value: 'PRIMARY' })
    const { profile: back, errors } = fromForm(form)
    expect(back).toBeUndefined()
    expect(errors['insurance.1.start']).toBe('Overlaps the period from 1 June 2026; give that one an earlier end.')
  })

  it('accepts a closed period followed by a new one', () => {
    const form = toForm(profile)
    form.insurance[0]!.end = '2026-12-31'
    form.insurance.push({ start: '2027-01-01', end: '', value: 'PRIMARY' })
    expect(fromForm(form).errors).toEqual({})
  })

  it('words its messages in the language chosen when it validates', () => {
    const form = toForm(profile)
    form.businessStart = ''
    setLocale('hu')
    try {
      expect(fromForm(form).errors.businessStart).toBe('Add meg a vállalkozás kezdetét.')
    } finally {
      setLocale('en')
    }
    expect(fromForm(form).errors.businessStart).toBe('Enter the date the business started.')
  })

  it('flags a date typed only partly instead of saving it', () => {
    const form = toForm(profile)
    form.businessStart = '27/12/20'
    form.vatStatus[0]!.end = '2026. 13. 01.'
    const { profile: back, errors } = fromForm(form)
    expect(back).toBeUndefined()
    expect(errors.businessStart).toBe('Not a valid date.')
    expect(errors['vatStatus.0.end']).toBe('Not a valid date.')
  })

  it('names each invalid field', () => {
    const form = toForm(profile)
    form.businessStart = ''
    form.activities[0]!.value[0]!.teaor = '62'
    form.activities[0]!.value[0]!.costPercent = '140'
    form.vatStatus[0]!.end = '2026-01-01'
    const { errors } = fromForm(form)
    expect(Object.keys(errors).sort()).toEqual(['activities.0.0.cost', 'activities.0.0.teaor', 'businessStart', 'vatStatus.0.end'])
  })
})
