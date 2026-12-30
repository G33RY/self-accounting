import { testId } from '@/test/ids'
import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick } from 'vue'
import StatusChip from '@/components/StatusChip.vue'
import type { Obligation } from '@/api/types'
import { setLocale } from '@/i18n'
import { explainIssue, explainProvisional, filingKindLabel, filingKindShort, filingState, filingTitle, isExternal, jobName, notPrepared, obligationDone, obligationTitle, showsPayable } from './labels'

afterEach(() => setLocale('en'))

describe('explainIssue', () => {
  it('explains a known code in plain words and keeps the engine message as detail', () => {
    const e = explainIssue({ code: 'INSURANCE_MISSING', message: 'No insurance status for 2026-07' })
    expect(e.title).toMatch(/insurance status/)
    expect(e.action).toMatch(/Profile/)
    expect(e.detail).toBe('No insurance status for 2026-07')
  })

  it('follows the chosen language', () => {
    setLocale('hu')
    const e = explainIssue({ code: 'INSURANCE_MISSING', message: 'No insurance status for 2026-07' })
    expect(e.title).toMatch(/biztosítási státusz/)
    expect(e.action).toMatch(/Profil/)
  })

  it('titles an issue merged from repeats with its count, keeping the action', () => {
    const e = explainIssue({
      code: 'INVOICE_NOT_REVIEWED',
      key: 'INVOICE_NOT_REVIEWED.many',
      message: '18 invoices: their data has not been confirmed yet.',
      params: { count: '18', invoiceIds: [1, 2] },
    })
    expect(e).toEqual({ title: '18 invoices: their data has not been confirmed yet.', action: expect.stringMatching(/Documents/), detail: '' })
  })

  it('falls back to the engine message for an unknown code', () => {
    expect(explainIssue({ code: 'SOMETHING_NEW', message: 'Something happened' })).toEqual({ title: 'Something happened', detail: '' })
  })
})

describe('explainProvisional', () => {
  it('names the input in plain words and quotes no rule-book source note', () => {
    expect(explainProvisional('minimumWage (Example agreement, https://example.org/wage)')).toBe('minimum wage')
    expect(explainProvisional('workingDays (deadline)')).toBe('working days of the deadline')
    setLocale('hu')
    expect(explainProvisional('minimumWage (Example agreement, https://example.org/wage)')).toBe('minimálbér')
    expect(explainProvisional('deadlines')).toBe('határidők')
  })

  it('leaves unknown inputs as they are', () => {
    expect(explainProvisional('somethingElse')).toBe('somethingElse')
  })
})

describe('obligationTitle', () => {
  it('names the kind in the chosen language and adds the form code, saying it is the form, when there is one', () => {
    expect(obligationTitle({ kind: 'VAT_RETURN', formCode: '2665' })).toBe('VAT return (form\u00A02665)')
    expect(obligationTitle({ kind: 'CHAMBER_FEE', formCode: null })).toBe('Chamber fee')
    setLocale('hu')
    expect(obligationTitle({ kind: 'VAT_RETURN', formCode: '2665' })).toBe('ÁFA-bevallás (nyomtatvány:\u00A02665)')
  })
})

describe('filingKindLabel', () => {
  it('names a kind of return without a form number, which belongs to a year', () => {
    expect(filingKindLabel.VAT_RETURN).toBe('VAT return')
    expect(filingKindLabel.CONTRIBUTIONS_2658).toBe('Contributions return')
    setLocale('hu')
    expect(filingKindLabel.VAT_RETURN).toBe('ÁFA-bevallás')
    expect(filingKindLabel.CONTRIBUTIONS_2658).toBe('Járulékbevallás')
  })

  it('names a kind in the returns filter without a form number too', () => {
    expect(filingKindShort.CONTRIBUTIONS_2658).toBe('Contributions')
    setLocale('hu')
    expect(filingKindShort.CONTRIBUTIONS_2658).toBe('Járulék')
  })
})

describe('filingTitle', () => {
  // A no-break space keeps the number with its word: on a phone "(form" / "2665)" read as two.
  it("names a return's form once, with NAV's full code its result was computed for, in both languages", () => {
    expect(filingTitle({ kind: 'VAT_RETURN', result: { form: '2665' } })).toBe('VAT return (form\u00A02665)')
    expect(filingTitle({ kind: 'CONTRIBUTIONS_2658', result: { form: '2658' } })).toBe('Contributions return (form\u00A02658)')
    setLocale('hu')
    expect(filingTitle({ kind: 'VAT_RETURN', result: { form: '2665' } })).toBe('ÁFA-bevallás (nyomtatvány:\u00A02665)')
    expect(filingTitle({ kind: 'CONTRIBUTIONS_2658', result: { form: '2658' } })).toBe('Járulékbevallás (nyomtatvány:\u00A02658)')
  })

  it('names a HIPA return by its form the same way, with the rule book\'s code of its year', () => {
    expect(filingTitle({ kind: 'HIPA', result: { form: '26HIPAK' } })).toBe('Local business tax (HIPA) return (form\u00A026HIPAK)')
    expect(obligationTitle({ kind: 'LOCAL_BUSINESS_TAX_RETURN', formCode: '26HIPAK' })).toBe('Local business tax (HIPA) return (form\u00A026HIPAK)')
    setLocale('hu')
    expect(filingTitle({ kind: 'HIPA', result: { form: '26HIPAK' } })).toBe('HIPA-bevallás (nyomtatvány:\u00A026HIPAK)')
  })

  it("names a 2027 return with its own year's code", () => {
    expect(filingTitle({ kind: 'VAT_RETURN', result: { form: '2765' } })).toBe('VAT return (form\u00A02765)')
  })

  it('shows no number rather than a short one when the result names no form', () => {
    expect(filingTitle({ kind: 'VAT_RETURN', result: {} })).toBe('VAT return')
    expect(filingTitle({ kind: 'VAT_RETURN', result: { form: null } })).toBe('VAT return')
  })
})

describe('notPrepared', () => {
  const obligation = (kind: Obligation['kind']) => ({ kind }) as Obligation

  it('flags a return this app prepares while it has no filing and is not done', () => {
    expect(notPrepared({ obligation: obligation('VAT_RETURN'), done: false })).toBe(true)
    expect(notPrepared({ obligation: obligation('VAT_RETURN'), done: false, filingId: testId(7) })).toBe(false)
    expect(notPrepared({ obligation: obligation('VAT_RETURN'), done: true })).toBe(false)
  })

  it('never flags what is done outside the app', () => {
    expect(notPrepared({ obligation: obligation('ANNUAL_INCOME_TAX_RETURN'), done: false })).toBe(false)
  })
})

describe('a filing the accountant filed (EXTERNAL)', () => {
  it('is recognised, and counts as done for the calendar', () => {
    expect(isExternal('EXTERNAL')).toBe(true)
    expect(isExternal('APPROVED')).toBe(false)
    expect(isExternal(null)).toBe(false)
    expect(obligationDone({ done: false, filingState: 'EXTERNAL' })).toBe(true)
    expect(obligationDone({ done: false, filingState: 'AWAITING_APPROVAL' })).toBe(false)
    expect(obligationDone({ done: true })).toBe(true)
  })

  it('gets a muted chip that names the accountant', () => {
    expect(filingState.EXTERNAL).toEqual({ label: 'Filed by the accountant', tone: 'neutral' })
    setLocale('hu')
    expect(filingState.EXTERNAL.label).toBe('A könyvelő küldte be')
  })
})

it('reads labels at access time, so they follow a language switch', () => {
  const en = filingState.SUBMITTED.label
  setLocale('hu')
  expect(filingState.SUBMITTED.label).not.toBe(en)
})

it('turns a status chip on the screen Hungarian when the language switches after it was shown', async () => {
  // A page binds a chip as `v-bind="filingState[f.state]"`; the same state before and after the
  // switch must still repaint the chip in the new language, like the rest of the page.
  const Page = defineComponent(() => () => h('div', [h('h1', filingState.SUBMITTED.label), h(StatusChip, filingState.BLOCKED)]))
  const wrapper = mount(Page)
  expect(wrapper.findComponent(StatusChip).text()).toBe('Blocked')
  setLocale('hu')
  await nextTick()
  expect(wrapper.find('h1').text()).toBe('Beküldve')
  expect(wrapper.findComponent(StatusChip).text()).toBe('Elakadt')
})

describe('jobName', () => {
  afterEach(() => setLocale('en'))

  it('names the NAV line-VAT correction in plain Hungarian, as the line VAT of NAV invoices', () => {
    setLocale('hu')
    expect(jobName['nav-invoice-remap']).toBe('NAV-számlák soronkénti áfájának javítása')
  })
})

describe('a return’s amount', () => {
  it('is payable only once nothing blocks the return', () => {
    expect(showsPayable('BLOCKED')).toBe(false)
    expect(showsPayable('AWAITING_APPROVAL')).toBe(true)
    expect(showsPayable('APPROVED')).toBe(true)
  })
})
