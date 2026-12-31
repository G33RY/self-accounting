import { testId } from '@/test/ids'
import type { Invoice, InvoiceDetail, InvoiceLine } from '@/api/types'

export function lineFixture(overrides: Partial<InvoiceLine> = {}): InvoiceLine {
  return {
    lineNo: 1,
    description: 'Hosting',
    vatRate: 0.27,
    netAmount: '10000',
    vatAmount: '2700',
    grossAmount: '12700',
    deductibleShare: 1,
    vatTreatment: 'DOMESTIC_PURCHASE',
    domesticReverseCharge: false,
    advance: false,
    hufPrinted: false,
    notAsset: false,
    ...overrides,
  }
}

/** A small valid invoice for specs: one domestic purchase line, HUF 10,000 + 27% VAT, read by AI. */
export function invoiceFixture(overrides: Partial<Invoice> = {}): Invoice {
  return {
    id: testId(7),
    direction: 'INBOUND',
    source: 'UPLOAD',
    status: 'NEEDS_REVIEW',
    classificationStatus: 'NEEDS_REVIEW',
    classificationReasons: [],
    verification: 'AI_UNVERIFIED',
    fieldSources: {},
    nav: {},
    periodicSettlement: false,
    sourceIssues: [],
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    version: 2,
    invoiceNumber: 'A-1',
    supplierName: 'Supplier Kft.',
    supplierTaxNumber: '12345678-2-41',
    currency: 'HUF',
    issueDate: '2026-11-30',
    netAmount: '10000',
    vatAmount: '2700',
    grossAmount: '12700',
    lines: [lineFixture()],
    linePeriods: [],
    ...overrides,
  }
}

/** The same invoice as `GET /api/v1/invoices/{id}` answers it, with provenance and check results. */
export function invoiceDetailFixture(overrides: Partial<InvoiceDetail> = {}): InvoiceDetail {
  return { ...invoiceFixture(), provenance: {}, checks: [], findings: [], ...overrides }
}
