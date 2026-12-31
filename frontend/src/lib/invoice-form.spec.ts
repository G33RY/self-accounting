import { afterEach, describe, expect, it } from 'vitest'
import { setLocale } from '@/i18n'
import { invoiceFixture, lineFixture } from '@/test/invoice'
import { addLine, applyValue, arithmeticHints, buildPatch, displayValue, fieldLabel, formFromInvoice, formValue, fromApiString, lineHuf, relocalizeForm } from './invoice-form'

afterEach(() => setLocale('en'))

describe('the review form', () => {
  it('shows rates as percents and saves nothing when nothing changed', () => {
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'en')
    expect(form.lines[0]?.vatRate).toBe('27')
    expect(form.lines[0]?.deductibleShare).toBe('100')
    expect(buildPatch(form, inv, 'en')).toEqual({ patch: {}, errors: {}, changed: false })
  })

  it('sends only the changed header fields, and all lines once a line changed', () => {
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'en')
    form.header.invoiceNumber = 'A-2'
    expect(buildPatch(form, inv, 'en').patch).toEqual({ invoiceNumber: 'A-2' })

    form.lines[0]!.netAmount = '10,500'
    const { patch } = buildPatch(form, inv, 'en')
    expect(patch?.lines?.[0]).toMatchObject({ netAmount: '10500', vatRate: 0.27, deductibleShare: 1 })
  })

  it('reads amounts in the chosen language', () => {
    setLocale('hu')
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'hu')
    form.header.netAmount = '10 000,5'
    expect(buildPatch(form, inv, 'hu').patch).toEqual({ netAmount: '10000.5' })
  })

  it('names fields that are not numbers, out-of-range percents and a bad currency', () => {
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'en')
    form.header.grossAmount = '12a'
    form.header.currency = 'EURO'
    form.lines[0]!.vatRate = '127'
    const result = buildPatch(form, inv, 'en')
    expect(result.patch).toBeNull()
    expect(Object.keys(result.errors).sort()).toEqual(['currency', 'grossAmount', 'lines.0.vatRate'])
    expect(result.errors.grossAmount).toMatch(/number/i)
  })

  it('sends what the invoice bills, its period and its payment day when the owner sets them', () => {
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'en')
    form.header.billingKind = 'PERIODIC'
    form.header.billingPeriodStart = '2026-10-01'
    form.header.billingPeriodEnd = '2026-10-31'
    form.header.paidDate = '2026-11-03'
    expect(buildPatch(form, inv, 'en').patch).toEqual({
      billingKind: 'PERIODIC',
      billingPeriodStart: '2026-10-01',
      billingPeriodEnd: '2026-10-31',
      paidDate: '2026-11-03',
    })
    form.header.billingPeriodEnd = '2026-10-32'
    expect(buildPatch(form, inv, 'en').errors).toEqual({ billingPeriodEnd: 'Not a real date.' })
  })

  it('refuses a billed period that ends before it starts, saying how to fix it', () => {
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'en')
    form.header.billingPeriodStart = '2026-10-31'
    form.header.billingPeriodEnd = '2026-10-01'
    const result = buildPatch(form, inv, 'en')
    expect(result.patch).toBeNull()
    expect(result.errors).toEqual({ billingPeriodEnd: 'The period cannot end before it starts: check both days.' })
  })

  it('names what an invoice bills in words', () => {
    expect(fieldLabel('billingKind')).toBe('What it bills')
    expect(displayValue('billingKind', 'PREPAYMENT', 'EUR')).toBe('A prepayment')
    setLocale('hu')
    expect(displayValue('billingKind', 'PERIODIC', 'EUR')).toBe('Időszakos')
  })

  it('names a date that does not exist', () => {
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'en')
    form.header.issueDate = '2026-02-31'
    expect(buildPatch(form, inv, 'en').errors).toEqual({ issueDate: 'Not a real date.' })
  })

  it('keeps a line’s saved forints until its amounts or the rate change, then lets the server work them out again', () => {
    const inv = invoiceFixture({ currency: 'EUR', fxRate: 400, lines: [lineFixture({ netAmount: '100', vatAmount: '27', grossAmount: '127', netHuf: { amount: '39000', currency: 'HUF' }, vatHuf: { amount: '10530', currency: 'HUF' } })] })
    const form = formFromInvoice(inv, 'en')
    const line = form.lines[0]!
    expect(lineHuf(form, inv, line, 'netHuf', 'en')).toBe(39000)

    line.description = 'Renamed'
    expect(buildPatch(form, inv, 'en').patch?.lines?.[0]).toMatchObject({ netHuf: { amount: '39000', currency: 'HUF' }, vatHuf: { amount: '10530', currency: 'HUF' } })

    form.header.fxRate = '410'
    expect(lineHuf(form, inv, line, 'netHuf', 'en')).toBe(41000)
    expect(buildPatch(form, inv, 'en').patch?.lines?.[0]).toMatchObject({ netHuf: null, vatHuf: null })
  })

  it('needs a VAT treatment on every line only when confirming', () => {
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'en')
    addLine(form, 'en')
    expect(buildPatch(form, inv, 'en').errors).toEqual({})
    expect(buildPatch(form, inv, 'en', { requireTreatment: true }).errors).toHaveProperty(['lines.1.vatTreatment'])
  })

  it('keeps typed numbers when the language switches', () => {
    const form = formFromInvoice(invoiceFixture(), 'en')
    form.header.netAmount = '1234.5'
    form.header.invoiceNumber = '1.5'
    relocalizeForm(form, 'en', 'hu')
    expect(form.header.netAmount).toBe('1234,5')
    expect(form.header.invoiceNumber).toBe('1.5')
    expect(formValue(form, 'netAmount', 'hu')).toBe(1234.5)
  })
})

describe('a line in the asset library', () => {
  const ASSET = '0190a0b0-0000-7000-8000-000000000001'
  const SOLD = '0190a0b0-0000-7000-8000-000000000002'

  it('keeps its asset link, sale link and "not an asset" mark when the owner edits another field', () => {
    const inv = invoiceFixture({
      lines: [
        lineFixture({ lineNo: 1, description: 'Laptop', assetId: ASSET }),
        lineFixture({ lineNo: 2, description: 'Cable', notAsset: true }),
        lineFixture({ lineNo: 3, description: 'Old printer', soldAssetId: SOLD }),
      ],
    })
    const form = formFromInvoice(inv, 'en')
    form.lines[0]!.description = 'Laptop, 14 inch'
    const lines = buildPatch(form, inv, 'en').patch?.lines
    expect(lines?.map((l) => [l.description, l.assetId, l.soldAssetId, l.notAsset])).toEqual([
      ['Laptop, 14 inch', ASSET, null, false],
      ['Cable', null, null, true],
      ['Old printer', null, SOLD, false],
    ])
  })

  it('keeps a line\'s link when the line above it is removed', () => {
    const inv = invoiceFixture({ lines: [lineFixture({ lineNo: 1, description: 'Cable' }), lineFixture({ lineNo: 2, description: 'Laptop', assetId: ASSET })] })
    const form = formFromInvoice(inv, 'en')
    form.lines.splice(0, 1)
    expect(buildPatch(form, inv, 'en').patch?.lines?.map((l) => [l.description, l.assetId])).toEqual([['Laptop', ASSET]])
  })

  it('saves a changed link alone, and a new line in no asset', () => {
    const inv = invoiceFixture()
    const form = formFromInvoice(inv, 'en')
    expect(buildPatch(form, inv, 'en').changed).toBe(false)
    form.lines[0]!.links.notAsset = true
    expect(buildPatch(form, inv, 'en').patch?.lines?.[0]?.notAsset).toBe(true)
    addLine(form, 'en')
    expect(buildPatch(form, inv, 'en').patch?.lines?.[1]).toMatchObject({ assetId: null, soldAssetId: null, notAsset: false })
  })
})

describe('arithmetic hints', () => {
  it('stays quiet when the sums add up, within a forint of rounding', () => {
    const form = formFromInvoice(invoiceFixture({ grossAmount: '12701' }), 'en')
    expect(arithmeticHints(form, 'en')).toEqual([])
  })

  it('points at the VAT, gross and totals that do not add up', () => {
    const form = formFromInvoice(invoiceFixture(), 'en')
    form.lines[0]!.vatAmount = '2000'
    const codes = arithmeticHints(form, 'en').map((h) => `${h.field}:${h.code}`)
    expect(codes).toEqual(['lines.0.vatAmount:lineVat', 'lines.0.grossAmount:lineGross', 'vatAmount:vatTotal'])
  })

  it('does not ask for VAT on an EU goods line, whose rate is the one the buyer self-assesses at', () => {
    const form = formFromInvoice(invoiceFixture(), 'en')
    form.lines[0]!.vatTreatment = 'EU_GOODS_PURCHASE'
    form.lines[0]!.vatAmount = '0'
    form.lines[0]!.grossAmount = form.lines[0]!.netAmount
    form.header.vatAmount = '0'
    form.header.grossAmount = form.header.netAmount
    expect(arithmeticHints(form, 'en')).toEqual([])
  })

  it('reports what the sum should be', () => {
    const form = formFromInvoice(invoiceFixture(), 'en')
    form.header.grossAmount = '13000'
    expect(arithmeticHints(form, 'en')).toEqual([{ field: 'grossAmount', code: 'grossTotal', expected: 12700, actual: 13000 }])
  })
})

describe('values from the server', () => {
  it('reads amounts and rates sent as strings into numbers, and leaves text alone', () => {
    expect(fromApiString('lines.0.netAmount', '10000.5')).toBe(10000.5)
    expect(fromApiString('lines.0.vatRate', '0.27')).toBe(0.27)
    expect(fromApiString('supplierTaxNumber', '12345678-2-41')).toBe('12345678-2-41')
    expect(fromApiString('lines', '0.27|10000|2700|12700')).toBe('0.27|10000|2700|12700')
    expect(fromApiString('netAmount', null)).toBeNull()
  })

  it('puts a NAV value sent as a string into the form in the chosen language', () => {
    setLocale('hu')
    const form = formFromInvoice(invoiceFixture(), 'hu')
    applyValue(form, 'lines.0.netAmount', '10000.5', 'hu')
    applyValue(form, 'lines.0.vatRate', '0.05', 'hu')
    expect(form.lines[0]).toMatchObject({ netAmount: '10000,5', vatRate: '5' })
  })

  it('words the combined lines field of a proposal', () => {
    expect(fieldLabel('lines')).toBe('Lines')
    expect(displayValue('lines', '0.27|10000|2700|12700; 0.05|100||105', 'HUF').replace(/\u00a0/g, ' ')).toBe(
      '27% · net HUF 10,000 · VAT HUF 2,700 · gross HUF 12,700; 5% · net HUF 100 · VAT – · gross HUF 105',
    )
  })

  it('takes a NAV value for one field and leaves the others alone', () => {
    const form = formFromInvoice(invoiceFixture({ lines: [lineFixture()] }), 'en')
    expect(applyValue(form, 'supplierTaxNumber', '87654321-2-41', 'en')).toBe(true)
    expect(applyValue(form, 'notAField', 'x', 'en')).toBe(false)
    expect(form.header.supplierTaxNumber).toBe('87654321-2-41')
    expect(form.header.invoiceNumber).toBe('A-1')
  })
})

describe('an invoice’s history, to the fillér', () => {
  // An invented purchase of HUF 13,808.28 + 3,728.24 VAT = 17,536.52: the history shows the figures the page shows.
  it('shows an amount with fillér as it is, not rounded', () => {
    expect(displayValue('grossAmount', 17536.52, 'HUF')).toBe('HUF\u00A017,536.52')
    expect(displayValue('lines', '0.27|13808.28|3728.24|17536.52', 'HUF')).toBe('27% · net HUF\u00A013,808.28 · VAT HUF\u00A03,728.24 · gross HUF\u00A017,536.52')
  })
})
