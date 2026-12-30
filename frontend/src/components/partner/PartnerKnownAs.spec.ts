import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { toasts } from '@/lib/toast'
import type * as Client from '@/api/client'

const post = vi.fn()
vi.mock('@/api/client', async (actual) => ({
  ...(await actual<typeof Client>()),
  api: { POST: (...args: unknown[]) => post(...args) },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
}))
const { ApiError } = await import('@/api/client')

const { default: PartnerKnownAs } = await import('./PartnerKnownAs.vue')

/** An invented partner known by its NAV name and a name the owner typed. */
const navName = { id: 'i-1', kind: 'NAME', value: 'Kávézó Bt', origin: 'NAV', firstSeen: '2026-10-02', lastSeen: '2026-10-02' }
const ownName = { id: 'i-2', kind: 'NAME', value: 'Kisbolt Kávézó', origin: 'OWNER', firstSeen: null, lastSeen: null }
const partner = { id: 'p-1', version: 3, displayName: 'Kávézó Bt', identifiers: [navName, ownName], addressHistory: [] }

// jsdom lays nothing out, so it has no scrolling.
Element.prototype.scrollIntoView = () => {}

afterEach(() => {
  setLocale('en')
  post.mockReset()
  toasts.value = []
  vi.restoreAllMocks()
})

function mounted() {
  return mount(PartnerKnownAs, { props: { partner: partner as never }, attachTo: document.body, global: { stubs: { RouterLink: RouterLinkStub } } })
}

async function addName(w: ReturnType<typeof mounted>, name: string) {
  await w.find('button[role="combobox"]').trigger('click')
  await w.findAll('[role="option"]').find((o) => o.text() === 'Name')!.trigger('click')
  await w.find('input').setValue(name)
  await w.find('form').trigger('submit')
  await flushPromises()
}

describe('PartnerKnownAs', () => {
  it('says where each name came from in words, a name the owner typed as entered by them', () => {
    const w = mounted()

    const meta = w.findAll('.row-meta').map((m) => m.text())
    expect(meta[0]).toContain('Name · from the NAV invoice data')
    expect(meta[1]).toBe('Name · entered by you')
  })

  it('asks before removing a name, and keeps it when the owner cancels', async () => {
    const ask = vi.spyOn(window, 'confirm').mockReturnValue(false)
    const w = mounted()

    await w.find('button[aria-label="Remove Kávézó Bt"]').trigger('click')

    expect(ask).toHaveBeenCalledWith('Remove “Kávézó Bt”? Invoices that print it will no longer find this partner by it.')
    expect(post).not.toHaveBeenCalled()
  })

  it('says a name counts as one the partner already has instead of claiming it was added', async () => {
    post.mockResolvedValue({ data: { ...partner, version: 4 } })
    const w = mounted()

    await addName(w, 'Kavezo Kft')

    expect(w.find('form [role="status"]').text()).toBe(
      '“Kavezo Kft” counts as a name this partner already has: names that differ only in accents, capitals or the company form match.',
    )
    expect((w.find('input').element as HTMLInputElement).value).toBe('Kavezo Kft')
    w.unmount()
  })

  it('links a tax number another partner already has to that partner', async () => {
    const detail = 'The partner “Example Kft” already has 12345678-2-42. Merge the two partners if they are the same.'
    post.mockRejectedValue(new ApiError(detail, 409, 'http', 'error.partner.identifierTaken', { value: '12345678-2-42', partner: 'Example Kft', partnerId: 'p-9' }))
    const w = mounted()

    await w.find('button[role="combobox"]').trigger('click')
    await w.findAll('[role="option"]').find((o) => o.text() === 'Hungarian tax number')!.trigger('click')
    await w.find('input').setValue('12345678-2-42')
    await w.find('form').trigger('submit')
    await flushPromises()

    const alert = w.find('form [role="alert"]')
    expect(alert.text()).toContain(detail)
    const link = alert.findComponent(RouterLinkStub)
    expect(link.props('to')).toBe('/partners/p-9')
    expect(link.text()).toBe('Open “Example Kft”')
    w.unmount()
  })

  it('confirms a name that is new', async () => {
    const added = { id: 'i-3', kind: 'NAME', value: 'Sarok Kávézó', origin: 'OWNER', firstSeen: null, lastSeen: null }
    post.mockResolvedValue({ data: { ...partner, version: 4, identifiers: [navName, ownName, added] } })
    const w = mounted()

    await addName(w, 'Sarok Kávézó')

    expect(toasts.value.map((t) => t.message)).toEqual(['Identifier added.'])
    w.unmount()
  })
})
