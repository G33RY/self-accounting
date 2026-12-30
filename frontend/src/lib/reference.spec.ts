import { describe, expect, it } from 'vitest'
import type { ReferenceLists } from '@/api/types'
import { activityOptions, costRatioOptions, countryOptions, currencyOptions, settlementOptions, vatRateOptions } from './reference'

const lists = {
  currencies: [
    { code: 'HUF', decimals: 0, mnbQuoted: true, group: 'COMMON' },
    { code: 'EUR', decimals: 2, mnbQuoted: true, group: 'COMMON' },
    { code: 'GBP', decimals: 2, mnbQuoted: true, group: 'MNB' },
    { code: 'BRL', decimals: 2, mnbQuoted: false, group: 'OTHER' },
  ],
  countries: [
    { code: 'HU', eu: true, group: 'HOME' },
    { code: 'AT', eu: true, group: 'EU' },
    { code: 'DE', eu: true, group: 'EU' },
    { code: 'GR', eu: true, group: 'EU' },
    { code: 'CH', eu: false, group: 'OTHER' },
    { code: 'US', eu: false, group: 'OTHER' },
  ],
  vatRates: {
    options: [
      { kind: 'RATE', value: '0.27' },
      { kind: 'RATE', value: '0.18' },
      { kind: 'RATE', value: '0.05' },
      { kind: 'NO_RATE' },
      { kind: 'OTHER' },
    ],
    source: 'Áfa tv. 82. §',
    certainty: 'CONFIRMED',
  },
  costRatios: [
    { year: 2026, values: ['0.45', '0.80', '0.90'], source: 'Szja tv. 53. §', certainty: 'CONFIRMED' },
    { year: 2027, values: ['0.45', '0.80', '0.90'], source: 'Szja tv. 53. §', certainty: 'CONFIRMED' },
  ],
  vatTreatments: { INBOUND: ['DOMESTIC_PURCHASE', 'UNSUPPORTED'], OUTBOUND: ['DOMESTIC_SALE', 'UNSUPPORTED'] },
  fxRateSources: ['MNB', 'INVOICE'],
} as unknown as ReferenceLists

describe('reference choice lists', () => {
  it('names countries in the language, Hungary first, then the EU and the rest by name, each with its code', () => {
    const en = countryOptions(lists.countries, 'en')
    expect(en.map((o) => o.label)).toEqual(['Hungary (HU)', 'Austria (AT)', 'Germany (DE)', 'Greece (GR)', 'Switzerland (CH)', 'United States (US)'])
    expect(en.map((o) => o.group)).toEqual(['Hungary', 'EU member states', 'EU member states', 'EU member states', 'Other countries', 'Other countries'])
    const hu = countryOptions(lists.countries, 'hu')
    expect(hu.map((o) => o.label)).toEqual(['Magyarország (HU)', 'Ausztria (AT)', 'Görögország (GR)', 'Németország (DE)', 'Egyesült Államok (US)', 'Svájc (CH)'])
    expect(hu.map((o) => o.value)).toEqual(['HU', 'AT', 'GR', 'DE', 'US', 'CH'])
  })

  it('names currencies by code and name, and says when MNB publishes no rate', () => {
    const options = currencyOptions(lists.currencies, 'en')
    expect(options.map((o) => o.label)).toEqual(['HUF — Hungarian Forint', 'EUR — Euro', 'GBP — British Pound', 'BRL — Brazilian Real'])
    expect(options.map((o) => o.group)).toEqual(['Most used', 'Most used', 'Quoted by MNB', 'Other currencies'])
    expect(options.map((o) => o.hint)).toEqual([undefined, undefined, undefined, 'MNB publishes no rate: you will enter the rate'])
  })

  it('offers the Hungarian VAT rates as percents and "no rate" as an empty value', () => {
    expect(vatRateOptions(lists.vatRates, 'en')).toEqual([
      { value: '27', label: '27 %' },
      { value: '18', label: '18 %' },
      { value: '5', label: '5 %' },
      { value: '', label: 'No rate on the line', hint: 'Exempt, reverse charge or out of scope' },
    ])
  })

  it('offers the cost ratios of the period start year as percents, keeping a saved one that is not listed', () => {
    expect(costRatioOptions(lists.costRatios, '2026-06-01', '', 'en').map((o) => o.label)).toEqual(['45 %', '80 %', '90 %'])
    expect(costRatioOptions(lists.costRatios, '2026-06-01', '40', 'en').map((o) => o.value)).toEqual(['45', '80', '90', '40'])
    expect(costRatioOptions(lists.costRatios, '2031-01-01', '45', 'en').map((o) => o.value)).toEqual(['45'])
    expect(costRatioOptions(lists.costRatios, '', '', 'en').map((o) => o.value)).toEqual([])
  })

  it('labels TEÁOR classes with their code and the name in the language', () => {
    const items = [{ code: '6210', nameHu: 'Számítógépes programozás', nameEn: 'Computer programming activities' }]
    expect(activityOptions(items, 'en')).toEqual([{ value: '6210', label: '6210 — Computer programming activities' }])
    expect(activityOptions(items, 'hu')).toEqual([{ value: '6210', label: '6210 — Számítógépes programozás' }])
  })

  it('labels settlements with their KSH code and county', () => {
    const items = [
      { kshCode: '13578', name: 'Budapest', county: 'főváros' },
      { kshCode: '21333', name: 'Kisváros', county: 'Pest' },
    ]
    expect(settlementOptions(items)).toEqual([
      { value: '13578', label: 'Budapest (KSH 13578)', hint: 'Capital' },
      { value: '21333', label: 'Kisváros (KSH 21333)', hint: 'Pest county' },
    ])
  })
})
