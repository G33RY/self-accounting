import { mount, RouterLinkStub } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import type { InvoiceChain } from '@/api/types'
import { setLocale } from '@/i18n'
import InvoiceChainNotice from './InvoiceChainNotice.vue'

// "this is a storno invoice. it dont look likje it can handle it." Invented numbers.
const original = { invoiceId: 'a1', number: 'SZ-2026-0105', issueDate: '2026-01-28', operation: 'CREATE' as const, modificationIndex: null, status: 'CONFIRMED' as const }
const storno = { invoiceId: 's1', number: 'SZ-2026-0105-S', issueDate: '2026-02-03', operation: 'STORNO' as const, modificationIndex: 1, status: 'CONFIRMED' as const }
const waiting = { ...storno, status: 'NEEDS_REVIEW' as const }

const chain = (over: Partial<InvoiceChain>): InvoiceChain => ({
  role: 'STORNO',
  baseNumber: 'SZ-2026-0105',
  base: original,
  cancelledBy: null,
  members: [storno],
  reversesExactly: true,
  differences: [],
  correction: null,
  ...over,
})

const render = (c: InvoiceChain) => mount(InvoiceChainNotice, { props: { chain: c, currency: 'HUF', modificationIndex: null, invoiceId: 's1' }, global: { stubs: { RouterLink: RouterLinkStub } } })

const links = (w: ReturnType<typeof render>) => w.findAllComponents(RouterLinkStub).map((l) => [l.text(), l.props().to])

describe('an invoice in a storno chain', () => {
  it('the original says which storno cancelled it, with a link to the storno', () => {
    const w = render(chain({ role: 'ORIGINAL', base: original, cancelledBy: storno, reversesExactly: true }))
    expect(links(w)[0]).toEqual(['Cancelled by storno invoice SZ-2026-0105-S (3 February 2026)', '/documents/invoice/s1'])
    // Its own sentence, not run on after the link's closing bracket.
    expect(w.findAll('p').map((p) => p.text())).toContain('This invoice still counts in its own month’s VAT return; the storno corrects it there or later.')
    expect(w.text()).not.toContain('waits for your review')
  })

  it('the original does not claim to be cancelled while its storno waits for review', () => {
    const w = render(chain({ role: 'ORIGINAL', base: original, cancelledBy: waiting, reversesExactly: false }))
    expect(links(w)[0]).toEqual(['Storno invoice SZ-2026-0105-S (3 February 2026) waits for your review', '/documents/invoice/s1'])
    expect(w.text()).toContain('It does not reverse this invoice exactly.')
    expect(w.text()).not.toContain('Cancelled by')
  })

  it('reads the same way in Hungarian', () => {
    setLocale('hu')
    try {
      expect(links(render(chain({ role: 'ORIGINAL', base: original, cancelledBy: storno, reversesExactly: true })))[0]?.[0]).toBe('Sztornózta: SZ-2026-0105-S sztornó számla (2026. február 3.)')
      const w = render(chain({ role: 'ORIGINAL', base: original, cancelledBy: waiting, reversesExactly: false }))
      expect(links(w)[0]?.[0]).toBe('A(z) SZ-2026-0105-S sztornó számla (2026. február 3.) az ellenőrzésedre vár')
      expect(w.text()).toContain('Nem fordítja vissza pontosan ezt a számlát.')
    } finally {
      setLocale('en')
    }
  })

  it('reads without slips in Hungarian: what nothing deducted means, the provisional year, the changes heading', () => {
    setLocale('hu')
    try {
      const nothing = render(chain({ correction: { periodStart: '2026-02-01', periodEnd: '2026-02-28', placement: 'NOTHING_DEDUCTED', row: null, provisional: false } }))
      expect(nothing.text()).toContain('Nincs visszafizetendő levont áfa, mert az eredeti egy áfabevallásban sem szerepelt.')
      const provisional = render(chain({ correction: { periodStart: '2027-02-01', periodEnd: '2027-02-28', placement: 'ADDED_BACK', row: '31', provisional: true } }))
      expect(provisional.text()).toContain('Ideiglenes: a 2027. évi szabály még nincs megerősítve.')
      const withChanges = render(chain({ role: 'ORIGINAL', base: original, cancelledBy: storno, reversesExactly: true }))
      expect(withChanges.text()).toContain('A számla sztornói és módosításai')
    } finally {
      setLocale('en')
    }
  })

  it('the storno links back to its original, says it reverses it exactly and where its VAT counts', () => {
    const w = render(chain({ correction: { periodStart: '2026-02-01', periodEnd: '2026-02-28', placement: 'ADDED_BACK', row: '31', provisional: false } }))
    expect(links(w)[0]).toEqual(['Storno of invoice SZ-2026-0105', '/documents/invoice/a1'])
    expect(w.text()).toContain('Reverses the original exactly.')
    expect(w.text()).toContain('Counts in February 2026: the VAT deducted on the original is added back on row 31 (VAT Act § 153/C (1) a)).')
    expect(w.text()).not.toContain('Provisional')
  })

  it('a storno that does not mirror its original names the figure that differs', () => {
    const w = render(chain({ reversesExactly: false, differences: [{ rate: '27', field: 'VAT', expected: '-2700', actual: '-2699' }] }))
    expect(w.text()).toContain('It does not reverse the original exactly, so it waits for your review:')
    expect(w.text()).toContain('on the 27% VAT lines its VAT is')
    expect(w.text()).not.toContain('Reverses the original exactly.')
  })

  it('a storno whose original is not in the app yet says so, without a link', () => {
    const w = render(chain({ base: null, reversesExactly: null }))
    expect(w.text()).toContain('The original invoice SZ-2026-0105 is not in the app yet. Its VAT return cannot be filed until NAV brings the original.')
    expect(links(w)).toEqual([])
  })

  it('marks a correction made under a provisional rule', () => {
    const w = render(chain({ correction: { periodStart: '2027-02-01', periodEnd: '2027-02-28', placement: 'ADDED_BACK', row: '31', provisional: true } }))
    expect(w.text()).toContain('Provisional: the rule for 2027 is not confirmed yet.')
  })

  it('a storno still waiting for review says where it will count, in the future, in both languages', () => {
    // The page's own invoice is s1: waiting for review, or confirmed.
    const at = (placement: 'ORIGINAL_PERIOD' | 'ADDED_BACK', confirmed = false) =>
      chain({ members: [confirmed ? storno : waiting], correction: { periodStart: '2026-03-01', periodEnd: '2026-03-31', placement, row: '31', provisional: false } })
    expect(render(at('ORIGINAL_PERIOD')).text()).toContain('Will count in March 2026: it will cancel the original on rows 64–66 (VAT Act § 153/C (1) a)).')
    expect(render(at('ADDED_BACK')).text()).toContain('Will count in March 2026: the VAT deducted on the original will be added back on row 31 (VAT Act § 153/C (1) a)).')
    expect(render(at('ORIGINAL_PERIOD', true)).text()).toContain('Counts in March 2026: it cancels the original on rows 64–66 (VAT Act § 153/C (1) a)).')
    setLocale('hu')
    try {
      expect(render(at('ORIGINAL_PERIOD')).text()).toContain('Ebben az időszakban fog számítani: 2026. március. A 64–66. sorban majd kioltja az eredetit (Áfa tv. 153/C. § (1) a)).')
      expect(render(at('ORIGINAL_PERIOD', true)).text()).toContain('Ebben az időszakban számít: 2026. március. A 64–66. sorban kioltja az eredetit (Áfa tv. 153/C. § (1) a)).')
    } finally {
      setLocale('en')
    }
  })

  it('the original of an inexact storno says what holds now and what happens after the review, without contradicting itself', () => {
    const now = render(chain({ role: 'ORIGINAL', base: original, cancelledBy: waiting, reversesExactly: false })).findAll('p').map((p) => p.text())
    expect(now).toContain('It does not reverse this invoice exactly.')
    expect(now).toContain(
      'For now this invoice counts in full in its own month’s VAT return. Once you review and confirm the storno, it corrects this invoice by its own figures, in that return or a later one.',
    )
    expect(now.join(' ')).not.toContain('the storno corrects it there or later')
    const confirmed = render(chain({ role: 'ORIGINAL', base: original, cancelledBy: storno, reversesExactly: false })).findAll('p').map((p) => p.text())
    expect(confirmed).toContain('This invoice still counts in its own month’s VAT return; the storno corrects it by its own figures, there or later.')
    setLocale('hu')
    try {
      const hu = render(chain({ role: 'ORIGINAL', base: original, cancelledBy: waiting, reversesExactly: false })).text()
      expect(hu).toContain(
        'Egyelőre ez a számla teljes összegével a saját hónapja áfabevallásában szerepel. Ha ellenőrizted és jóváhagytad a sztornót, az a saját összegeivel helyesbíti ezt a számlát, abban vagy egy későbbi áfabevallásban.',
      )
    } finally {
      setLocale('en')
    }
  })
})

describe('a modification of an invoice', () => {
  const modification = { invoiceId: 'm1', number: 'SZ-2026-0105-M1', issueDate: '2026-02-10', operation: 'MODIFY' as const, modificationIndex: 1, status: 'NEEDS_REVIEW' as const }
  const renderModification = (status: 'NEEDS_REVIEW' | 'CONFIRMED') =>
    mount(InvoiceChainNotice, {
      props: {
        chain: chain({ role: 'MODIFICATION', reversesExactly: null, members: [{ ...modification, status }] }),
        currency: 'HUF',
        modificationIndex: 1,
        invoiceId: 'm1',
      },
      global: { stubs: { RouterLink: RouterLinkStub } },
    })
  const paragraphs = (w: ReturnType<typeof renderModification>) => w.findAll('p').map((p) => p.text())

  it('is laid out as a storno is: the link to its original, what it does, then whether it waits for review', () => {
    const w = renderModification('NEEDS_REVIEW')
    expect(links(w)[0]).toEqual(['Modification 1 of invoice SZ-2026-0105', '/documents/invoice/a1'])
    expect(paragraphs(w)).toEqual([
      'Modification 1 of invoice SZ-2026-0105',
      'It changes the original invoice. The app does not put a modification’s VAT effect in the VAT return yet: enter it in the return by hand.',
      'It waits for your review.',
    ])
    expect(paragraphs(renderModification('CONFIRMED'))[2]).toBe('You confirmed it.')
  })

  it('reads the same way in Hungarian', () => {
    setLocale('hu')
    try {
      expect(paragraphs(renderModification('NEEDS_REVIEW'))).toEqual([
        'A(z) SZ-2026-0105 számla 1. módosítása',
        'Az eredeti számlát módosítja. A módosítás áfahatását az app még nem veszi fel az áfabevallásba: rögzítsd kézzel a bevallásban.',
        'Az ellenőrzésedre vár.',
      ])
      expect(paragraphs(renderModification('CONFIRMED'))[2]).toBe('Jóváhagytad.')
    } finally {
      setLocale('en')
    }
  })
})
