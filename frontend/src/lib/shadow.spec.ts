import { testId } from '@/test/ids'
import { afterEach, describe, expect, it } from 'vitest'
import type { ShadowComparison } from '@/api/types'
import { setLocale } from '@/i18n'
import { comparisonRows, entryItems, entryKeys, figureHint, figureLabel, figureShort, isNotable, readEntry } from './shadow'

function vat(over: Partial<ShadowComparison> = {}): ShadowComparison {
  return {
    filingId: testId(21),
    kind: 'VAT_RETURN',
    periodStart: '2026-07-01',
    periodEnd: '2026-07-31',
    deadline: '2026-08-20',
    status: 'MATCH',
    unit: 'THOUSAND_HUF',
    appFigures: { '84.tax': 120, '85.tax': 0, '86.tax': 0, '06.base': 444, '06.tax': 120 },
    requiredFigures: ['84.tax', '85.tax', '86.tax', '06.base', '06.tax'],
    missingFigures: [],
    differences: [],
    payments: [],
    accountant: null,
    accountantFiguresVersion: 0,
    ...over,
  }
}

const recorded = (figures: Record<string, number>): ShadowComparison['accountant'] => ({
  kind: 'VAT_RETURN',
  periodStart: '2026-07-01',
  periodEnd: '2026-07-31',
  figures,
  unit: 'THOUSAND_HUF',
  verification: 'OWNER_ENTERED',
  recordedBy: 'owner',
  recordedAt: '2026-08-21T10:00:00Z',
  version: 1,
})

afterEach(() => setLocale('en'))

describe('comparisonRows', () => {
  it('lines up both sides in return order, with the backend’s difference', () => {
    const rows = comparisonRows(
      vat({
        status: 'DIFFERENCE',
        accountant: recorded({ '84.tax': 118, '85.tax': 0, '86.tax': 0, '06.base': 444, '06.tax': 120, '07.tax': 2 }),
        differences: [
          { key: '84.tax', app: 120, accountant: 118, difference: -2 },
          { key: '07.tax', app: 0, accountant: 2, difference: 2 },
        ],
      }),
    )
    expect(rows.map((r) => [r.key, r.app, r.accountant, r.difference])).toEqual([
      ['06.base', 444, 444, 0],
      ['06.tax', 120, 120, 0],
      ['07.tax', 0, 2, 2],
      ['84.tax', 120, 118, -2],
      ['85.tax', 0, 0, 0],
      ['86.tax', 0, 0, 0],
    ])
  })

  it('marks a required figure the accountant has not recorded, with no difference to show', () => {
    const rows = comparisonRows(vat({ status: 'NOT_RECORDED', accountant: recorded({ '84.tax': 120 }), missingFigures: ['85.tax', '86.tax'] }))
    expect(rows.find((r) => r.key === '86.tax')).toMatchObject({ accountant: null, difference: null, missing: true })
  })

  it('folds away only the rows that are zero on both sides', () => {
    const rows = comparisonRows(vat({ accountant: recorded({ '84.tax': 120, '85.tax': 0, '86.tax': 0, '06.base': 444, '06.tax': 120 }) }))
    expect(rows.filter(isNotable).map((r) => r.key)).toEqual(['06.base', '06.tax', '84.tax'])
  })
})

describe('figureLabel', () => {
  it('names a VAT row as "Lines of the return" does, with its part, and the other returns by their tax', () => {
    expect(figureLabel('07.base', 'VAT_RETURN')).toBe('07 · Domestic sales, 27% — base')
    expect(figureLabel('84.tax', 'VAT_RETURN')).toBe('84 · Payable')
    expect(figureLabel('03.tax', 'VAT_RETURN')).toBe('03 · tax')
    expect(figureLabel('SZOCHO', 'CONTRIBUTIONS_2658')).toBe('Social contribution tax (szocho)')
    expect(figureLabel('tax', 'HIPA')).toBe('Local business tax (HIPA)')
    setLocale('hu')
    expect(figureLabel('07.base', 'VAT_RETURN')).toBe('07 · Belföldi értékesítés, 27% — alap')
    expect(figureLabel('86.tax', 'VAT_RETURN')).toBe('86 · Következő időszakra átvitt követelés')
  })
})

describe('figureShort', () => {
  it('abbreviates the 2658 taxes for the table and keeps the full name as the hint', () => {
    expect(figureShort('SZOCHO', 'CONTRIBUTIONS_2658')).toBe('Szocho')
    expect(figureHint('SZOCHO', 'CONTRIBUTIONS_2658')).toBe('Social contribution tax (szocho)')
    expect(figureHint('84.tax', 'VAT_RETURN')).toBeNull()
  })
})

describe('entryItems', () => {
  it('puts a VAT row’s title over its base and tax, and names a tax-only row in full', () => {
    expect(entryItems(['07.base', '07.tax', '84.tax'], 'VAT_RETURN')).toEqual([
      { key: '07.base', label: 'Base', labelPrefix: '07 · Domestic sales, 27%', heading: '07 · Domestic sales, 27%' },
      { key: '07.tax', label: 'Tax', labelPrefix: '07 · Domestic sales, 27%', heading: undefined },
      { key: '84.tax', label: '84 · Payable' },
    ])
  })
})

describe('entryKeys', () => {
  it('offers the required figures, the app’s non-zero ones and whatever the accountant has recorded', () => {
    const c = vat({ requiredFigures: ['84.tax', '85.tax', '86.tax'], appFigures: { '84.tax': 0, '85.tax': 0, '86.tax': 0, '06.base': 10, '06.tax': 0 }, accountant: recorded({ '07.tax': 3 }) })
    expect(entryKeys(c)).toEqual(['06.base', '06.tax', '07.base', '07.tax', '84.tax', '85.tax', '86.tax'])
  })
})

describe('readEntry', () => {
  const required = ['84.tax', '85.tax', '86.tax']

  it('sends the typed whole amounts and leaves an empty optional figure out', () => {
    const { figures, errors } = readEntry({ '84.tax': '1,234', '85.tax': '0', '86.tax': '0', '06.base': '' }, required, 'VAT_RETURN')
    expect(errors).toEqual({})
    expect(figures).toEqual({ '84.tax': 1234, '85.tax': 0, '86.tax': 0 })
  })

  it('stops at an empty required figure, a fraction or a negative payable', () => {
    const { errors } = readEntry({ '84.tax': '-1', '85.tax': '', '86.tax': '1.5', '06.tax': '-3' }, required, 'VAT_RETURN')
    expect(Object.keys(errors).sort()).toEqual(['84.tax', '85.tax', '86.tax'])
    expect(errors['85.tax']).toBe('Needed: 0 if empty on the accountant’s return.')
  })

  it('refuses a negative contribution, which is never a credit', () => {
    expect(readEntry({ TB: '-5', SZOCHO: '7' }, ['TB', 'SZOCHO'], 'CONTRIBUTIONS_2658').errors).toEqual({ TB: 'Can’t be negative.' })
  })
})
