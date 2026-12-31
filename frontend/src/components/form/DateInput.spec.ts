import { afterEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { setLocale } from '@/i18n'
import DateInput from './DateInput.vue'

function render(modelValue: string) {
  return mount(DateInput, { props: { id: 'day', modelValue }, attachTo: document.body })
}

describe('a date field', () => {
  afterEach(() => {
    setLocale('en', { remember: false })
    document.body.innerHTML = ''
  })

  it('shows its date the way the app writes days, and the typing form while it has focus', async () => {
    const w = render('2026-11-20')
    const input = w.find('input')

    expect((input.element as HTMLInputElement).value).toBe('20\u00A0November\u00A02026')
    await input.trigger('focus')
    expect((input.element as HTMLInputElement).value).toBe('2026-11-20')
    await input.trigger('blur')
    expect((input.element as HTMLInputElement).value).toBe('20\u00A0November\u00A02026')
    w.unmount()
  })

  it('writes the day the Hungarian way in Hungarian, and keeps the value a correct ISO date', async () => {
    setLocale('hu', { remember: false })
    const w = render('2026-11-20')
    const input = w.find('input')

    expect((input.element as HTMLInputElement).value).toBe('2026.\u00A0november\u00A020.')
    await input.trigger('focus')
    expect((input.element as HTMLInputElement).value).toBe('2026. 11. 20.')
    await input.setValue('2026. 12. 01.')
    expect(w.emitted('update:modelValue')!.at(-1)).toEqual(['2026-12-01'])
    await input.trigger('blur')
    expect((input.element as HTMLInputElement).value).toBe('2026.\u00A0december\u00A01.')
    w.unmount()
  })

  it('leaves text that is not a date as typed, so the form can flag it', async () => {
    const w = render('')
    const input = w.find('input')
    await input.trigger('focus')
    await input.setValue('2026-13')
    await input.trigger('blur')

    expect((input.element as HTMLInputElement).value).toBe('2026-13')
    w.unmount()
  })

  it('keeps a day typed in words as it was typed, rather than squeezing its digits into a date', async () => {
    const w = render('')
    const input = w.find('input')
    await input.trigger('focus')
    await input.setValue('20 December 2026')

    expect((input.element as HTMLInputElement).value).toBe('20 December 2026')
    expect(w.emitted('update:modelValue')!.at(-1)).toEqual(['20 December 2026'])
    w.unmount()
  })
})
