import { testId } from '@/test/ids'
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Filing, NavSubmissionDocument, NavSubmissionView } from '@/api/types'
import { setLocale } from '@/i18n'

const get = vi.fn()
const post = vi.fn()
const fetchBlob = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), POST: (...args: unknown[]) => post(...args) },
  fetchBlob: (...args: unknown[]) => fetchBlob(...args),
  unwrap: async (p: Promise<{ data?: unknown; error?: unknown }>) => {
    const r = await p
    if (r.error) throw new Error('The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))
const toast = vi.fn()
vi.mock('@/lib/toast', () => ({ toast: (...args: unknown[]) => toast(...args) }))

const { default: NavSubmissionPanel } = await import('./NavSubmissionPanel.vue')

const filing = {
  id: testId(7),
  rowVersion: 4,
  kind: 'VAT_RETURN',
  state: 'APPROVED',
  periodStart: '2026-11-01',
  periodEnd: '2026-11-30',
  revisesFilingId: null,
  // The rule book's VAT return form for 2026 (RuleBook: FormCodes("2665", …)).
  result: { form: '2665' },
} as unknown as Filing

function doc(over: Partial<NavSubmissionDocument> = {}): NavSubmissionDocument {
  return {
    document: 'VAT_DECLARATION',
    state: 'READY',
    method: 'BASE',
    navCorrection: false,
    navVersion: 1,
    processingId: 'PROC-VAT',
    navStatus: 'FINISHED',
    ebevStatus: null,
    longRunWarning: null,
    readyAt: '2026-12-27T10:05:00Z',
    expiresAt: '2027-01-26T10:05:00Z',
    issues: [],
    messages: [{ level: 'WARN', code: 'PE0001', text: 'tax code differs', line: 1, invoiceId: testId(9), invoiceNumber: 'E-2026-11' }],
    xmlDocumentId: testId(3),
    xmlSha3: 'A'.repeat(128),
    lineCount: 1,
    summary: { residualTax: null, accountedTax: 32, payableTax: 32, deductibleTax: null, transferableTax: null },
    navSummary: null,
    commandedBy: null,
    commandChannel: null,
    commandedAt: null,
    submittedAt: null,
    receiptDocumentId: null,
    lastError: null,
    ...over,
  }
}

function view(over: Partial<NavSubmissionView> = {}): NavSubmissionView {
  return { enabled: true, notOffered: null, documents: [doc()], canSubmit: true, canSubmitA60Only: false, canSkip: true, canUndoSkip: false, canRecheck: false, ...over }
}

async function panel(v: NavSubmissionView, attachTo?: HTMLElement) {
  get.mockResolvedValue({ data: v })
  const w = mount(NavSubmissionPanel, { props: { filing }, attachTo, global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

describe('NavSubmissionPanel', () => {
  beforeEach(() => {
    get.mockReset()
    toast.mockReset()
    post.mockReset().mockResolvedValue({ data: view({ documents: [doc({ state: 'SUBMITTED', submittedAt: '2026-12-27T10:10:00Z' })], canSubmit: false, canSkip: false }) })
  })

  afterEach(() => {
    setLocale('en')
  })

  it('shows what NAV said and that nothing is filed until the owner submits', async () => {
    const w = await panel(view())

    expect(w.text()).toContain('Checked, ready to submit')
    expect(w.text()).toContain('Nothing is filed until you press Submit to NAV')
    expect(w.text()).toContain('tax code differs')
    expect(w.findComponent(RouterLinkStub).exists()).toBe(true)
    expect(w.text()).toContain('Download the XML')
  })

  it('"Download the XML" downloads the XML sent to NAV instead of opening its page', async () => {
    fetchBlob.mockReset().mockResolvedValue(new Blob(['<xml/>'], { type: 'application/xml' }))
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:xml'), revokeObjectURL: vi.fn() })
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    const w = await panel(view())

    const link = w.findAll('a').find((a) => a.text() === 'Download the XML')
    expect(link!.attributes('download')).toMatch(/\.xml$/)
    await link!.trigger('click')
    await flushPromises()

    expect(fetchBlob).toHaveBeenCalledWith(`/api/v1/documents/${testId(3)}/file`)
    expect(click).toHaveBeenCalledTimes(1)
    expect((click.mock.contexts[0] as HTMLAnchorElement).download).toMatch(/\.xml$/)
    click.mockRestore()
  })

  it('"Download the XML" shows that it is downloading, then that the download started', async () => {
    let finish: (b: Blob) => void = () => {}
    fetchBlob.mockReset().mockReturnValue(new Promise<Blob>((resolve) => (finish = resolve)))
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:xml'), revokeObjectURL: vi.fn() })
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    const w = await panel(view())

    await w.findAll('a').find((a) => a.text() === 'Download the XML')!.trigger('click')
    expect(w.find('[data-document="VAT_DECLARATION"]').text()).toContain('Downloading…')
    finish(new Blob(['<xml/>'], { type: 'application/xml' }))
    await flushPromises()

    expect(toast).toHaveBeenCalledWith('Download started: vat_declaration-2026-11-01-v1.xml')
    expect(w.text()).not.toContain('Downloading…')
    click.mockRestore()
  })

  it('a failed XML download says so and what to do, without saying it twice', async () => {
    fetchBlob.mockReset().mockRejectedValue(new Error('Something went wrong on the server. Try again later.'))
    const w = await panel(view())

    await w.findAll('a').find((a) => a.text() === 'Download the XML')!.trigger('click')
    await flushPromises()

    expect(w.find('[role="alert"]').text()).toBe('The XML could not be downloaded: Something went wrong on the server. Try again later.')
    expect(toast).not.toHaveBeenCalled()
  })

  it('the XML download’s feedback speaks Hungarian', async () => {
    setLocale('hu')
    fetchBlob.mockReset().mockRejectedValue(new Error('Hiba történt a szerveren. Próbáld újra később.'))
    const w = await panel(view())

    await w.findAll('a').find((a) => a.text() === 'Az XML letöltése')!.trigger('click')
    await flushPromises()

    expect(w.find('[role="alert"]').text()).toBe('Az XML nem tölthető le: Hiba történt a szerveren. Próbáld újra később.')
  })

  it('the sent XML’s own page opens from its return, beside the download', async () => {
    const page = (w: Awaited<ReturnType<typeof panel>>) =>
      w.findAllComponents(RouterLinkStub).find((l) => l.props('to') === `/documents/file/${testId(3)}`)

    expect(page(await panel(view()))?.text()).toBe('Open the XML')
    setLocale('hu')
    expect(page(await panel(view()))?.text()).toBe('Az XML megnyitása')
  })

  it('the link to NAV’s receipt is in plain words, without NAV’s internal code', async () => {
    const filed = view({ documents: [doc({ state: 'SUBMITTED', submittedAt: '2026-12-27T10:10:00Z', receiptDocumentId: testId(4) })], canSubmit: false })
    const link = (w: Awaited<ReturnType<typeof panel>>) => w.findAllComponents(RouterLinkStub).find((l) => l.props('to') === `/documents/file/${testId(4)}`)!.text()

    expect(link(await panel(filed))).toBe('Open the receipt')
    setLocale('hu')
    expect(link(await panel(filed))).toBe('A nyugta megnyitása')
  })

  it('the first press only opens the confirmation; only its button submits, with confirm SUBMIT', async () => {
    const w = await panel(view())

    await w.find('[data-nav-submit]').trigger('click')
    expect(post).not.toHaveBeenCalled()
    const confirm = w.find('[data-nav-confirm]')
    // A return is named with its own form, as everywhere (filingTitle): "VAT return (form 2665)".
    expect(confirm.text().replace(/\u00A0/g, ' ')).toContain('Submit VAT return (form 2665), November 2026 to NAV?')
    expect(confirm.text()).toContain('This files the return with NAV. It cannot be undone; a mistake needs a self-check.')
    // Intl puts a no-break space between the currency and the number.
    expect(confirm.text().replace(/\u00A0/g, ' ')).toContain('Payable: HUF 32,000')
    expect(confirm.text()).toContain('Invoice lines: 1')
    expect(confirm.text()).toContain('tax code differs')
    expect(confirm.text()).toContain(`XML hash (SHA3-512): ${'A'.repeat(128)}`)

    await w.find('[data-nav-submit-confirm]').trigger('click')
    await flushPromises()

    expect(post).toHaveBeenCalledTimes(1)
    expect(post).toHaveBeenCalledWith('/api/v1/filings/{id}/nav-submission/submit', {
      params: { path: { id: testId(7) }, header: { 'If-Match': '"4"' } },
      body: { confirm: 'SUBMIT' },
    })
    expect(w.text()).toContain('Filed with NAV')
    expect(w.emitted('changed')).toHaveLength(1)
  })

  it('cancel closes the confirmation without a call', async () => {
    const w = await panel(view())

    await w.find('[data-nav-submit]').trigger('click')
    await w.findAll('[data-nav-confirm] button')[1]!.trigger('click')

    expect(w.find('[data-nav-confirm]').exists()).toBe(false)
    expect(post).not.toHaveBeenCalled()
  })

  it('skipping needs no confirmation and says to file by hand', async () => {
    post.mockResolvedValue({ data: view({ documents: [doc({ state: 'SKIPPED' })], canSubmit: false, canSkip: false, canUndoSkip: true }) })
    const w = await panel(view())

    await w.find('[data-nav-skip]').trigger('click')
    await flushPromises()

    expect(post).toHaveBeenCalledWith('/api/v1/filings/{id}/nav-submission/skip', { params: { path: { id: testId(7) }, header: { 'If-Match': '"4"' } } })
    expect(w.text()).toContain('File it by hand with the guide')
    expect(w.find('[data-nav-unskip]').exists()).toBe(true)
  })

  it('a version that is not offered says why and offers no submit', async () => {
    const w = await panel(
      view({ documents: [], canSubmit: false, canSkip: false, notOffered: { key: 'filing.nav.notOffered.markedSubmitted', params: {}, message: 'You marked this return submitted by hand.' } }),
    )

    expect(w.find('[data-not-offered]').text()).toBe('You marked this return submitted by hand.')
    expect(w.find('[data-nav-submit]').exists()).toBe(false)
  })

  it('every state says what happens next', async () => {
    const states = ['BLOCKED', 'PREPARING', 'PROCESSING', 'READY', 'SUBMITTING', 'SUBMITTED', 'SUBMIT_UNCONFIRMED', 'PENDING_AUTHORIZATION', 'EBEV_READY', 'ABORTED', 'EXPIRED', 'GAVE_UP', 'SKIPPED'] as const
    for (const state of states) {
      const w = await panel(view({ documents: [doc({ state, messages: [] })] }))
      const line = w.find('[data-document="VAT_DECLARATION"] p.small').text()
      expect(line, state).not.toBe('')
      expect(line, state).not.toContain('filings.nav')
      w.unmount()
    }
  })

  it('a refused submit stays on the confirmation with the reason', async () => {
    post.mockResolvedValue({ error: { detail: 'nope' } })
    const w = await panel(view())

    await w.find('[data-nav-submit]').trigger('click')
    await w.find('[data-nav-submit-confirm]').trigger('click')
    await flushPromises()

    expect(w.find('[data-nav-confirm] [role="alert"]').text()).toBe('The server returned an error.')
    expect(w.emitted('changed')).toBeUndefined()
  })

  it('Escape closes the confirmation without a call', async () => {
    const w = await panel(view())

    await w.find('[data-nav-submit]').trigger('click')
    await w.find('[data-nav-confirm]').trigger('keydown', { key: 'Escape' })

    expect(w.find('[data-nav-confirm]').exists()).toBe(false)
    expect(post).not.toHaveBeenCalled()
  })

  it('separates the level from NAV’s code with a space', async () => {
    const w = await panel(view())

    expect(w.find('[data-document="VAT_DECLARATION"] .messages li').text()).toMatch(/^Warning PE0001: tax code differs/)
  })

  it('says what checking with NAV again does', async () => {
    const w = await panel(view({ documents: [doc({ state: 'ABORTED' })], canSubmit: false, canRecheck: true }))

    expect(w.text()).toContain('Sends this version to NAV for checking again. Use it once what NAV named is fixed; nothing is filed.')
  })

  it('speaks Hungarian', async () => {
    setLocale('hu')
    const w = await panel(view())

    expect(w.find('h2').text()).toBe('Beküldés a NAV-nak')
    await w.find('[data-nav-submit]').trigger('click')
    expect(w.find('[data-nav-confirm]').text()).toContain('Ezzel beküldöd a bevallást a NAV-nak. Nem vonható vissza; hibát csak önellenőrzéssel lehet javítani.')
    expect(w.find('[data-nav-confirm]').text().replace(/[\u00A0\u202F]/g, ' ')).toContain('Fizetendő: 32 000 Ft')
  })

  it('the pop-up after a submit says what the page says: Filed with NAV', async () => {
    const w = await panel(view())

    await w.find('[data-nav-submit]').trigger('click')
    await w.find('[data-nav-submit-confirm]').trigger('click')
    await flushPromises()

    expect(toast).toHaveBeenCalledWith('Filed with NAV.')
    expect(w.find('[data-document="VAT_DECLARATION"] p.small').text()).toContain('Filed with NAV.')
  })

  it('a filed return says there is nothing more to do', async () => {
    const w = await panel(view({ documents: [doc({ state: 'SUBMITTED', submittedAt: '2026-12-27T10:10:00Z' })], canSubmit: false, canSkip: false }))

    expect(w.find('[data-document="VAT_DECLARATION"] p.small').text()).toBe(
      'Filed with NAV. Nothing more to do; the app follows NAV’s processing and tells you if anything is needed.',
    )
  })

  it('tells the page whether NAV filed the return only once NAV’s state is in, so the page does not guess', async () => {
    let answer: (value: unknown) => void = () => undefined
    get.mockReturnValue(new Promise((resolve) => (answer = resolve)))
    const w = mount(NavSubmissionPanel, { props: { filing }, global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()
    expect(w.emitted('filed')).toBeUndefined()

    answer({ data: view() })
    await flushPromises()
    expect(w.emitted('filed')).toEqual([[false]])
  })

  it('a panel that cannot load tells the page NAV did not file it, so filing by hand stays possible', async () => {
    get.mockResolvedValue({ error: { detail: 'down' } })
    const w = mount(NavSubmissionPanel, { props: { filing }, global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(w.emitted('filed')).toEqual([[false]])
  })

  it('the XML hash and the XML link are on separate lines in the confirmation', async () => {
    const w = await panel(view())

    await w.find('[data-nav-submit]').trigger('click')
    const hash = w.find('[data-nav-confirm] [data-xml-hash]')
    expect(hash.text()).toBe(`XML hash (SHA3-512): ${'A'.repeat(128)}`)
    expect(hash.element.nextElementSibling?.tagName).toBe('BR')
  })

  it('tells the page whether NAV filed the return', async () => {
    const ready = await panel(view())
    expect(ready.emitted('filed')?.at(-1)).toEqual([false])

    const filed = await panel(view({ documents: [doc({ state: 'SUBMITTED' })], canSubmit: false, canSkip: false }))
    expect(filed.emitted('filed')?.at(-1)).toEqual([true])
  })

  it('explains the date of a checked return: how long NAV keeps it, not the filing deadline', async () => {
    const w = await panel(view())

    expect(w.find('[data-document="VAT_DECLARATION"] p.small').text()).toBe(
      'NAV checked it. Nothing is filed until you press Submit to NAV; or file it by hand. ' +
        'NAV keeps the checked return until 26 January 2027 (30 days after its check); after that it must be sent for checking again. ' +
        'This is not the filing deadline.',
    )
  })

  it('in Hungarian a suffix joins the day without its period: január 26-ig, never január 26.-ig', async () => {
    setLocale('hu')
    const w = await panel(view())
    const line = w.find('[data-document="VAT_DECLARATION"] p.small').text().replace(/\u00A0/g, ' ')

    expect(line).toContain('A NAV 2027. január 26-ig őrzi az ellenőrzött bevallást')
    expect(line).not.toContain('.-ig')
  })

  it('a failed NAV check says to correct the cause and let the app make a new version, not to approve again', async () => {
    const w = await panel(view({ documents: [doc({ state: 'ABORTED' })], canSubmit: false, canRecheck: true }))
    const line = w.find('[data-document="VAT_DECLARATION"] p.small').text()

    expect(line).toBe(
      'NAV’s check failed; nothing was filed. Correct what NAV names below; the app then makes a new version of the return ' +
        'for you to approve and sends it to NAV for checking. Or file it by hand with the guide.',
    )
  })

  it('the confirmation takes the focus on its least destructive button, Cancel, so the keyboard is at its actions at once', async () => {
    const host = document.body.appendChild(document.createElement('div'))
    const w = await panel(view(), host)

    await w.find('[data-nav-submit]').trigger('click')
    await flushPromises()

    expect(w.find('[data-nav-confirm]').element.contains(document.activeElement)).toBe(true)
    expect(document.activeElement?.textContent?.trim()).toBe('Cancel')
    w.unmount()
    host.remove()
  })
})
