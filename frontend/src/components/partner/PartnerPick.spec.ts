import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'

const get = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args) },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
}))

const { default: PartnerPick } = await import('./PartnerPick.vue')

/** Invented partners, one of them the private individuals' partner the server names in English. */
const partners = [
  { id: '0190a4b2-7c00-7000-8000-000000000401', displayName: 'Felhő Kft', kind: 'BUSINESS', country: 'HU', taxNumber: '11111111' },
  { id: '0190a4b2-7c00-7000-8000-000000000402', displayName: 'Private individuals (not identified)', kind: 'PRIVATE_PERSON', country: 'HU', taxNumber: null },
]

// jsdom lays nothing out, so it has no scrolling.
Element.prototype.scrollIntoView = () => {}

afterEach(() => {
  setLocale('en')
  get.mockReset()
})

async function typed(text: string, props: Record<string, unknown> = {}) {
  get.mockResolvedValue({ data: { items: partners, nextCursor: null } })
  const w = mount(PartnerPick, { props: { id: 'pick', modelValue: '', ...props }, attachTo: document.body })
  await w.find('input').setValue(text)
  await new Promise((resolve) => setTimeout(resolve, 250))
  await flushPromises()
  return w
}

describe('PartnerPick', () => {
  it('says it is loading, not that nothing matches, while the typed search waits to be sent', async () => {
    get.mockResolvedValue({ data: { items: [], nextCursor: null } })
    const w = mount(PartnerPick, { props: { id: 'pick', modelValue: '' }, attachTo: document.body })
    await flushPromises()
    await w.find('input').setValue('nyom')

    expect(w.find('.fcombo-note').text()).toBe('Loading…')
    w.unmount()
  })

  it('searches the partners on the server and shows each with its tax number and country', async () => {
    const w = await typed('felho')

    expect(get).toHaveBeenLastCalledWith('/api/v1/partners', expect.objectContaining({ params: { query: { q: 'felho', size: 20 } } }))
    const first = w.findAll('[role="option"]')[0]!
    expect(first.find('.opt-label').text()).toBe('Felhő Kft')
    expect(first.find('.opt-hint').text()).toBe('11111111 · HU')
    w.unmount()
  })

  it('names the private individuals’ partner in the owner’s language', async () => {
    setLocale('hu')
    const w = await typed('magán')

    expect(w.findAll('.opt-label').map((o) => o.text())).toContain('Magánszemélyek (nem azonosított)')
    w.unmount()
  })

  it('offers a new partner first and reports it instead of choosing it', async () => {
    const w = await typed('x', { newOption: { label: '+ New partner from this invoice' } })
    await w.findAll('[role="option"]')[0]!.trigger('click')

    expect(w.emitted('create-new')).toHaveLength(1)
    expect(w.emitted('update:modelValue')).toBeUndefined()
    w.unmount()
  })

  it('counts only partners as results, not the new-partner choice, and says when none matches', async () => {
    const w = await typed('felho', { newOption: { label: '+ New partner from this invoice' } })
    expect(w.find('[role="status"]').text()).toBe('2 results')
    w.unmount()

    get.mockResolvedValue({ data: { items: [], nextCursor: null } })
    const none = mount(PartnerPick, { props: { id: 'pick', modelValue: '', newOption: { label: '+ New partner from this invoice' } }, attachTo: document.body })
    await none.find('input').setValue('nyomda')
    await new Promise((resolve) => setTimeout(resolve, 250))
    await flushPromises()
    expect(none.find('[role="status"]').text()).toBe('No partner matches')
    expect(none.find('.fcombo-note').text()).toBe('No partner matches')
    expect(none.findAll('[role="option"]').map((o) => o.find('.opt-label').text())).toEqual(['+ New partner from this invoice'])
    none.unmount()
  })
})
