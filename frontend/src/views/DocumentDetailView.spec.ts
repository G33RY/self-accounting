import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'

/** An invented October 2026 VAT return, already filed. */
const filing = {
  id: testId(70),
  kind: 'VAT_RETURN',
  periodStart: '2026-10-01',
  periodEnd: '2026-10-31',
  state: 'SUBMITTED',
}

const base = {
  sha256: 'a'.repeat(64),
  mimeType: 'image/png',
  sizeBytes: 2048,
  storageKey: 'x',
  emailFrom: null,
  emailSubject: null,
  extractionAttempts: 0,
  lastError: null,
  receivedAt: '2026-11-12T09:30:00Z',
}

/** NAV's receipt for the return above, uploaded by the owner when they filed it by hand. */
const receipt = {
  ...base,
  id: testId(71),
  source: 'UPLOAD',
  fileName: 'igazolas.png',
  status: 'FILING',
  invoiceId: null,
  filingId: filing.id,
  filingRole: 'HAND_FILING_RECEIPT',
}
/** The VAT return's XML the app sent to NAV through eÁFA. */
const sentXml = {
  ...base,
  id: testId(74),
  source: 'NAV',
  fileName: 'vat_declaration-2026-10-01-v1.xml',
  mimeType: 'application/xml',
  status: 'FILING',
  invoiceId: null,
  filingId: filing.id,
  filingRole: 'SENT_TO_NAV',
}
/** An invoice from an invented supplier, already read into an invoice. */
const invoiceFile = { ...base, id: testId(72), source: 'EMAIL', fileName: 'szamla.png', status: 'LINKED', invoiceId: testId(73), filingId: null, filingRole: null }

let current: Record<string, unknown> = receipt

vi.mock('@/api/client', () => ({
  api: {
    GET: (url: string) => {
      if (url === '/api/v1/documents/{id}') return Promise.resolve({ data: current })
      if (url === '/api/v1/filings/{id}') return Promise.resolve({ data: filing })
      return Promise.resolve({ data: undefined })
    },
  },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => String(e),
}))

const { default: DocumentDetailView } = await import('./DocumentDetailView.vue')

let w: VueWrapper | undefined
afterEach(() => {
  w?.unmount()
  w = undefined
  current = receipt
  setLocale('en', { remember: false })
})

async function opened(doc: Record<string, unknown>) {
  current = doc
  w?.unmount()
  w = mount(DocumentDetailView, { props: { id: String(doc.id) }, global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

const links = () => w!.findAllComponents(RouterLinkStub).map((l) => ({ to: l.props('to'), text: l.text() }))

describe('DocumentDetailView', () => {
  it('names the return a filing document belongs to, never an invoice', async () => {
    await opened(receipt)

    expect(w!.text()).toContain('VAT return, October 2026')
    expect(w!.text()).not.toContain('Linked to an invoice')
    expect(w!.text()).not.toContain('Incoming files')
  })

  it('names the return in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    await opened(receipt)

    expect(w!.text()).toContain('ÁFA-bevallás, 2026. október')
    expect(w!.text()).not.toContain('Számlához kapcsolva')
    expect(w!.text()).not.toContain('Beérkezett fájlok')
  })

  it('leads back to its return, not to the incoming files', async () => {
    await opened(receipt)

    const back = links()[0]!
    expect(back.to).toBe(`/filings/${filing.id}`)
    expect(back.text).toBe('VAT return, October 2026')
    expect(links().filter((l) => l.to === `/filings/${filing.id}`).length).toBeGreaterThanOrEqual(2)
  })

  it('says the sent XML’s time is when it went to NAV for checking, not when it was received', async () => {
    await opened(sentXml)

    const terms = w!.findAll('dt').map((d) => d.text())
    expect(terms).toContain('Sent to NAV for checking')
    expect(terms).not.toContain('Received')
    expect(w!.text()).toContain('VAT return, October 2026')
  })

  it('says what the sent time means in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    await opened(sentXml)

    const terms = w!.findAll('dt').map((d) => d.text())
    expect(terms).toContain('Ellenőrzésre elküldve a NAV-nak')
    expect(terms).not.toContain('Érkezett')
  })

  it('a receipt NAV gave is received, not sent', async () => {
    await opened({ ...receipt, filingRole: 'HAND_FILING_RECEIPT' })

    expect(w!.findAll('dt').map((d) => d.text())).toContain('Received')
  })

  it('says which document of the return it is, so the sent XML and NAV’s receipt tell apart', async () => {
    const role = async (filingRole: string) => (await opened({ ...sentXml, filingRole })).find('[data-filing-role]').text()

    expect(await role('SENT_TO_NAV')).toBe('Sent to NAV')
    expect(await role('NAV_RECEIPT')).toBe('NAV’s receipt')
    expect(await role('HAND_FILING_RECEIPT')).toBe('By-hand receipt')
    expect(await role('ACCOUNTANT_RETURN')).toBe('Accountant’s return')
  })

  it('says which document it is in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    const role = async (filingRole: string) => (await opened({ ...sentXml, filingRole })).find('[data-filing-role]').text()

    expect(await role('SENT_TO_NAV')).toBe('Elküldve a NAV-nak')
    expect(await role('NAV_RECEIPT')).toBe('A NAV nyugtája')
    expect(await role('HAND_FILING_RECEIPT')).toBe('Kézi beküldés nyugtája')
    expect(await role('ACCOUNTANT_RETURN')).toBe('A könyvelő bevallása')
  })

  it('the XML the app sent is made by the app, not received from NAV', async () => {
    await opened(sentXml)

    const source = w!.findAll('dt').find((d) => d.text() === 'Source')!.element.nextElementSibling!.textContent
    expect(source).toBe('Made by the app, sent to NAV')
  })

  it('names the sent XML’s source in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    await opened(sentXml)

    const source = w!.findAll('dt').find((d) => d.text() === 'Forrás')!.element.nextElementSibling!.textContent
    expect(source).toBe('Az app készítette, elküldve a NAV-nak')
  })

  it('NAV’s receipt keeps NAV as its source', async () => {
    await opened({ ...sentXml, filingRole: 'NAV_RECEIPT', fileName: 'nyugta.xml' })

    expect(w!.findAll('dt').find((d) => d.text() === 'Source')!.element.nextElementSibling!.textContent).toBe('NAV')
  })

  it('shows an invoice file as before: its status, and the way back to the incoming files', async () => {
    await opened(invoiceFile)

    expect(w!.text()).toContain('Linked to an invoice')
    expect(links()[0]).toEqual({ to: '/documents?view=files', text: 'Incoming files' })
    expect(links().some((l) => l.to === `/documents/invoice/${testId(73)}`)).toBe(true)
  })
})
