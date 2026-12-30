import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import FormCombobox, { type ComboOption } from './FormCombobox.vue'

const countries: ComboOption[] = [
  { value: 'HU', label: 'Magyarország (HU)', group: 'Hungary' },
  { value: 'DE', label: 'Németország (DE)', group: 'EU member states' },
  { value: 'AT', label: 'Ausztria (AT)', group: 'EU member states' },
  { value: 'CH', label: 'Svájc (CH)', group: 'Other countries', hint: 'Not in the EU' },
]

/** The combobox inside a parent that holds its model, as a form does. */
function mountCombo(props: Record<string, unknown> = {}, initial = '') {
  const model = ref(initial)
  const selected: ComboOption[] = []
  const Host = defineComponent({
    setup: () => () =>
      h(FormCombobox, {
        id: 'country',
        options: countries,
        ...props,
        modelValue: model.value,
        'onUpdate:modelValue': (v: string) => (model.value = v),
        onSelect: (o: ComboOption) => selected.push(o),
      }),
  })
  const w = mount(Host, { attachTo: document.body })
  return { w, model, selected, input: () => w.find('input[role="combobox"]') }
}

const optionTexts = (w: VueWrapper) => w.findAll('[role="option"]').map((o) => o.find('.opt-label').text())

// jsdom lays nothing out, so it has no scrolling.
Element.prototype.scrollIntoView = () => {}

let mounted: VueWrapper | undefined
afterEach(() => {
  mounted?.unmount()
  mounted = undefined
  vi.useRealTimers()
})

describe('FormCombobox', () => {
  it('is an editable combobox with a list popup, following the ARIA pattern', async () => {
    const { w, input } = mountCombo()
    mounted = w
    const box = input()
    expect(box.attributes('aria-autocomplete')).toBe('list')
    expect(box.attributes('aria-expanded')).toBe('false')
    const listId = box.attributes('aria-controls')!
    expect(w.find(`#${listId}`).attributes('role')).toBe('listbox')

    await box.trigger('keydown', { key: 'ArrowDown' })
    expect(box.attributes('aria-expanded')).toBe('true')
    const active = box.attributes('aria-activedescendant')!
    expect(w.find(`#${active}`).text()).toContain('Magyarország (HU)')

    await box.trigger('keydown', { key: 'ArrowDown' })
    expect(w.find(`#${box.attributes('aria-activedescendant')}`).text()).toContain('Németország (DE)')

    await box.trigger('keydown', { key: 'Escape' })
    expect(box.attributes('aria-expanded')).toBe('false')
    expect(box.attributes('aria-activedescendant')).toBeUndefined()
  })

  it('finds an option by its name without accents and in any case, or by its code', async () => {
    const { w, input } = mountCombo()
    mounted = w
    await input().setValue('nemet')
    expect(optionTexts(w)).toEqual(['Németország (DE)'])

    await input().setValue('SVÁJC')
    expect(optionTexts(w)).toEqual(['Svájc (CH)'])

    await input().setValue('at')
    expect(optionTexts(w)).toEqual(['Ausztria (AT)'])

    await input().setValue('xyz')
    expect(optionTexts(w)).toEqual([])
    expect(w.find('[role="status"]').text()).toBe('No matches')
  })

  it('chooses only with Enter or a click, sending the code and the whole option', async () => {
    const { w, input, model, selected } = mountCombo()
    mounted = w
    await input().setValue('nemet')
    await input().trigger('keydown', { key: 'Enter' })
    expect(model.value).toBe('DE')
    expect(selected.map((o) => o.value)).toEqual(['DE'])
    expect((input().element as HTMLInputElement).value).toBe('Németország (DE)')

    await input().setValue('svajc')
    await w.find('[role="option"]').trigger('click')
    expect(model.value).toBe('CH')
  })

  it('leaving the field after typing chooses nothing and shows the chosen option again', async () => {
    const { w, input, model } = mountCombo({}, 'HU')
    mounted = w
    expect((input().element as HTMLInputElement).value).toBe('Magyarország (HU)')
    await input().setValue('nemet')
    await input().trigger('keydown', { key: 'Tab' })
    await input().trigger('blur')
    expect(model.value).toBe('HU')
    expect((input().element as HTMLInputElement).value).toBe('Magyarország (HU)')
  })

  it('shows the options under labelled groups, with their hints', async () => {
    const { w, input } = mountCombo()
    mounted = w
    await input().trigger('keydown', { key: 'ArrowDown' })
    const groups = w.findAll('[role="group"]')
    expect(groups.map((g) => w.find(`#${g.attributes('aria-labelledby')}`).text())).toEqual(['Hungary', 'EU member states', 'Other countries'])
    expect(groups[1]!.findAll('[role="option"]')).toHaveLength(2)
    expect(groups[2]!.find('[role="option"]').text()).toContain('Not in the EU')
  })

  it('shows a saved value that is not in the list as it is, so nothing is lost', () => {
    const { w, input } = mountCombo({ labelFor: (v: string) => `${v} (unknown)` }, 'XK')
    mounted = w
    expect((input().element as HTMLInputElement).value).toBe('XK (unknown)')
  })

  it('shows the option whose value is empty, such as "no rate", when nothing else is chosen', () => {
    const { w, input } = mountCombo({ options: [{ value: '27', label: '27 %' }, { value: '', label: 'No rate on the line' }] }, '')
    mounted = w
    expect((input().element as HTMLInputElement).value).toBe('No rate on the line')
  })

  it('accepts a typed value that is not in the list when allowed, offering it as the last option', async () => {
    const rates: ComboOption[] = [
      { value: '27', label: '27 %' },
      { value: '5', label: '5 %' },
    ]
    const { w, input, model } = mountCombo({ options: rates, allowCustom: true, labelFor: (v: string) => `${v} %` })
    mounted = w
    await input().setValue('23')
    expect(optionTexts(w)).toEqual(['Use “23”'])
    await input().trigger('keydown', { key: 'Enter' })
    expect(model.value).toBe('23')
    expect((input().element as HTMLInputElement).value).toBe('23 %')

    // Typed and left: the typed value is what the field holds.
    await input().setValue('21')
    await input().trigger('blur')
    expect(model.value).toBe('21')

    // A typed listed label is the listed option.
    await input().setValue('5 %')
    await input().trigger('blur')
    expect(model.value).toBe('5')
  })

  it('loads options for what is typed, waiting for a pause and cancelling the older request', async () => {
    vi.useFakeTimers()
    const signals: AbortSignal[] = []
    const load = vi.fn((q: string, signal: AbortSignal) => {
      signals.push(signal)
      return Promise.resolve([{ value: `id-${q}`, label: `Partner ${q}` }])
    })
    const { w, input, model } = mountCombo({ options: undefined, load, selectedLabel: 'Earlier partner' }, 'id-old')
    mounted = w
    expect((input().element as HTMLInputElement).value).toBe('Earlier partner')

    await input().setValue('ac')
    await vi.advanceTimersByTimeAsync(100)
    await input().setValue('acme')
    expect(load).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(200)
    expect(load).toHaveBeenCalledTimes(1)
    expect(load).toHaveBeenLastCalledWith('acme', expect.any(AbortSignal))
    await flushPromises()
    expect(optionTexts(w)).toEqual(['Partner acme'])
    expect(w.find('[role="status"]').text()).toBe('1 result')

    await input().setValue('acme k')
    await vi.advanceTimersByTimeAsync(200)
    await input().setValue('acme kft')
    await vi.advanceTimersByTimeAsync(200)
    expect(signals[1]!.aborted).toBe(true)
    await flushPromises()
    await input().trigger('keydown', { key: 'Enter' })
    expect(model.value).toBe('id-acme kft')
  })

  it('marks the list busy while loading and says when loading failed', async () => {
    vi.useFakeTimers()
    let fail: (e: Error) => void = () => {}
    const load = vi.fn(() => new Promise<ComboOption[]>((_, reject) => (fail = reject)))
    const { w, input } = mountCombo({ options: undefined, load, noMatchText: 'No partner matches' })
    mounted = w
    await input().setValue('acme')
    await vi.advanceTimersByTimeAsync(200)
    expect(w.find('[role="listbox"]').attributes('aria-busy')).toBe('true')
    fail(new Error('offline'))
    await flushPromises()
    expect(w.find('[role="listbox"]').attributes('aria-busy')).toBeUndefined()
    expect(w.find('[role="status"]').text()).toBe('Could not load the list. Type again to retry.')
  })

  it('says "No partner matches" in the caller\'s words', async () => {
    const { w, input } = mountCombo({ noMatchText: 'No partner matches' })
    mounted = w
    await input().setValue('xyz')
    expect(w.find('[role="status"]').text()).toBe('No partner matches')
  })

  it('opens on the chosen option, active and scrolled into view, even deep in a long list', async () => {
    const towns: ComboOption[] = Array.from({ length: 3000 }, (_, i) => ({ value: String(10000 + i), label: `Example town ${i}` }))
    const scrolled: string[] = []
    const scroll = vi.spyOn(Element.prototype, 'scrollIntoView').mockImplementation(function (this: Element) {
      scrolled.push(this.id)
    })
    try {
      for (const chosen of ['10005', '12750']) {
        const { w, input } = mountCombo({ options: towns }, chosen)
        await input().trigger('click')
        await flushPromises()
        const active = input().attributes('aria-activedescendant')!
        expect(w.find(`#${active}`).attributes('aria-selected')).toBe('true')
        expect(w.find(`#${active}`).text()).toContain(`Example town ${Number(chosen) - 10000}`)
        expect(scrolled).toContain(active)
        w.unmount()
        scrolled.length = 0
      }
    } finally {
      scroll.mockRestore()
    }
  })

  it('suits a phone: a search keyboard and a named clear button that empties the field', async () => {
    const { w, input, model } = mountCombo({}, 'DE')
    mounted = w
    expect(input().attributes('inputmode')).toBe('search')
    expect(input().attributes('enterkeyhint')).toBe('search')
    const clear = w.find('button.fcombo-clear')
    expect(clear.attributes('aria-label')).toBe('Clear')
    await clear.trigger('click')
    expect(model.value).toBe('')
    expect((input().element as HTMLInputElement).value).toBe('')
  })
})
