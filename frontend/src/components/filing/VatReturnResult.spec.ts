import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it } from 'vitest'
import { setLocale } from '@/i18n'
import VatReturnResult from './VatReturnResult.vue'

const result = {
  form: '3165',
  vat: {
    rows: {
      '05': { code: '05', base: 812, tax: 219 },
      '84': { code: '84', base: 0, tax: 219 },
    },
  },
}

function lines() {
  const w = mount(VatReturnResult, { props: { result } })
  return w.findAll('tbody tr').map((tr) => tr.findAll('td').map((td) => td.text()))
}

// On a phone the table stacks each line (no column headers on screen), so every figure must say
// what it is inside its own line rather than rely on a header the reader can no longer see.
describe('VatReturnResult', () => {
  it('names the tax base and the tax next to their figures in each line, for the stacked phone layout', () => {
    const [ordinary] = lines()

    expect(ordinary).toHaveLength(3)
    const [, base, tax] = ordinary!
    expect(base).toMatch(/^Tax base\s*812/)
    expect(tax).toMatch(/^Tax\s*219/)
  })

  it('leaves a total line without a base empty, with no label left over', () => {
    const total = lines()[1]!

    expect(total[1]).toBe('')
    expect(total[2]).toMatch(/^Tax\s*219/)
  })
})

describe('VatReturnResult names the unit once', () => {
  afterEach(() => setLocale('en'))

  for (const [language, unit] of [
    ['en', 'HUF thousand'],
    ['hu', 'ezer forintban'],
  ] as const) {
    it(`in the table's caption, and in no figure of it (${language})`, () => {
      setLocale(language, { remember: false })
      const w = mount(VatReturnResult, { props: { result } })

      const caption = w.find('caption')
      expect(caption.text()).toContain(unit)
      expect(caption.classes()).not.toContain('sr-only')
      const figures = w.findAll('tbody td.n').map((td) => td.text())
      expect(figures.filter((f) => /HUF|thousand|e Ft|ezer/.test(f))).toEqual([])
    })
  }
})

// Line 31 is the deducted VAT added back for a cancelled purchase invoice (Áfa tv. 153/C. § (1) a));
// its words are the filing guide's own (guide.vat.row.31).
describe('VatReturnResult, line 31', () => {
  afterEach(() => setLocale('en'))

  for (const [language, description] of [
    ['en', 'Payable-increasing items (deducted VAT added back for a cancelled purchase invoice)'],
    ['hu', 'Fizetendő adót növelő tétel összesen (érvénytelenített beszerzési számla levont adója)'],
  ] as const) {
    it(`has its description, not a dash (${language})`, () => {
      setLocale(language, { remember: false })
      const w = mount(VatReturnResult, { props: { result: { form: '2665', vat: { rows: { '31': { code: '31', base: 0, tax: 27 } } } } } })

      expect(w.find('tbody tr td.wide').text()).toBe(description)
    })
  }
})

// Lines 35 and 75 hold the owner's answers to the capital asset questions; line 77 is the part of line 76 that is
// VAT on capital asset purchases.
describe('VatReturnResult, capital asset lines 35, 75 and 77', () => {
  afterEach(() => setLocale('en'))

  for (const [language, descriptions] of [
    [
      'en',
      [
        'VAT to pay back on a capital asset, as you answered',
        'Further VAT to deduct on a capital asset, as you answered',
        'Of line 76: purchases of capital assets',
      ],
    ],
    [
      'hu',
      [
        'Tárgyi eszköz miatt visszafizetendő áfa, a válaszod szerint',
        'Tárgyi eszköz miatt további levonható áfa, a válaszod szerint',
        'A 76. sorból: tárgyi eszközök beszerzése',
      ],
    ],
  ] as const) {
    it(`have their descriptions, not a dash (${language})`, () => {
      setLocale(language, { remember: false })
      const rows = { '35': { code: '35', base: 0, tax: 12 }, '75': { code: '75', base: 0, tax: 8 }, '77': { code: '77', base: 0, tax: 54 } }
      const w = mount(VatReturnResult, { props: { result: { form: '2665', vat: { rows } } } })

      expect(w.findAll('tbody tr td.wide').map((td) => td.text())).toEqual(descriptions)
    })
  }
})

// Goods acquired from another member state go on the A60's sheet 02 (26A60 guide).
describe('VatReturnResult, A60 sheet of goods acquired', () => {
  afterEach(() => setLocale('en'))

  for (const [language, label] of [
    ['en', '02 · goods acquired'],
    ['hu', '02 · Közösségen belüli termékbeszerzés'],
  ] as const) {
    it(`names the sheet, not its code (${language})`, () => {
      setLocale(language, { remember: false })
      const a60 = [{ sheet: 'GOODS_ACQUIRED', euVatNumber: 'DE123456789', netHuf: 365670 }]
      const w = mount(VatReturnResult, { props: { result: { form: '2665', a60Form: '26A60', vat: { rows: {}, a60 } } } })

      expect(w.text()).toContain(label)
      expect(w.text()).not.toContain('GOODS_ACQUIRED')
    })
  }
})

// The A60 lines are kept in whole forints, while the main sheet above is in thousands as entered;
// the form takes the A60 in thousands too (GuideRows: toWholeThousandForint), so the table says both.
describe('VatReturnResult names the A60 lines’ unit', () => {
  afterEach(() => setLocale('en'))

  const withA60 = { ...result, a60Form: '31A60', vat: { ...result.vat, a60Required: true, a60: [{ sheet: 'SERVICES_SUPPLIED', euVatNumber: 'DE123456789', netHuf: 1234567 }] } }

  for (const [language, caption] of [
    ['en', 'Net in HUF, before the form rounds it to HUF thousand.'],
    ['hu', 'Nettó forintban, mielőtt a nyomtatvány ezer forintra kerekíti.'],
  ] as const) {
    it(`in the A60 table's caption (${language})`, () => {
      setLocale(language, { remember: false })
      const w = mount(VatReturnResult, { props: { result: withA60 } })

      expect(w.find('table.a60 caption').text()).toBe(caption)
    })
  }
})
