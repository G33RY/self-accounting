/**
 * Every in-app address, in one place. Telegram messages and the share sheet link to these, so a
 * change here needs the matching redirect in router.ts (the old Hungarian paths still work).
 */
export const paths = {
  dashboard: '/',
  questions: '/questions',
  filings: '/filings',
  filing: (id: string) => `/filings/${id}`,
  filingPayment: (id: string) => `/filings/${id}#payment`,
  /** The yearly personal income tax (SZJA) figures to check in e-SZJA; there is no filing behind it. */
  annualIncomeTaxGuide: (year: number) => `/filings/annual-income-tax/${year}`,
  documents: '/documents',
  /** The documents page filtered to AI-read invoices nobody has checked yet. */
  /** Every invoice the Overview counts as to check. */
  documentsToCheck: '/documents?filter=review',
  documentsNeedsFix: '/documents?filter=needs-fix',
  /** The documents page showing just these invoices, e.g. the ones an issue names. */
  documentsOfInvoices: (ids: readonly string[]) => `/documents?ids=${ids.join(',')}`,
  incomingFiles: '/documents?view=files',
  upload: '/documents/upload',
  byHand: '/documents/by-hand',
  invoice: (id: string) => `/documents/invoice/${id}`,
  document: (id: string) => `/documents/file/${id}`,
  /** The Web Share Target action (manifest `share_target.action`, see sw.ts). */
  share: '/share',
  partners: '/partners',
  partner: (id: string) => `/partners/${id}`,
  /** The asset library, the VAT register of capital assets. */
  assets: '/assets',
  asset: (id: string) => `/assets/${id}`,
  bank: '/bank',
  /** The bank page with one row's editor open, e.g. to link a credit to its invoice. */
  bankTransaction: (id: string) => `/bank?tx=${id}`,
  calendar: '/calendar',
  alerts: '/alerts',
  alert: (id: string) => `/alerts#alert-${id}`,
  settings: '/settings',
  settingsFilingStart: '/settings#filing-start',
  profileEdit: '/settings/profile',
  more: '/more',
} as const
