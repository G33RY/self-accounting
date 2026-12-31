import type { AssetPurchaseLine, AssetView } from '@/api/types'
import { testId } from '@/test/ids'

/** A purchase line of an asset: line 1 of an invented laptop invoice, 108,000 Ft VAT deducted. */
export function purchaseFixture(overrides: Partial<AssetPurchaseLine> = {}): AssetPurchaseLine {
  return {
    invoiceId: testId(41),
    invoiceNumber: 'LAP-0077',
    partnerName: 'Example Computers Kft',
    lineNo: 1,
    description: 'Laptop',
    issueDate: '2026-07-10',
    live: true,
    deductedVatHuf: { amount: '108000', currency: 'HUF' },
    deductedVatUnknown: null,
    ...overrides,
  }
}

/** An asset of the library for specs: an invented laptop in use from July 2026, made of one purchase line. */
export function assetFixture(overrides: Partial<AssetView> = {}): AssetView {
  return {
    id: testId(40),
    name: 'Work laptop',
    kind: 'ASSET',
    inUseFrom: '2026-07',
    adjustmentPeriodEnd: '2031-06',
    status: 'IN_USE',
    disposedOn: null,
    purchases: [purchaseFixture()],
    deductedVatHuf: { amount: '108000', currency: 'HUF' },
    deductedVatUnknown: null,
    noLivePurchaseLine: false,
    sale: null,
    lostLinks: [],
    version: 1,
    ...overrides,
  }
}
