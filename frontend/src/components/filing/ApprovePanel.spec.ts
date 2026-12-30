import { testId } from '@/test/ids'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Filing } from '@/api/types'
import { setLocale } from '@/i18n'
import { PROVISIONAL_CONFIRMATION } from '@/lib/labels'

const post = vi.fn()
vi.mock('@/api/client', () => ({
  api: { POST: (...args: unknown[]) => post(...args) },
  unwrap: async (p: Promise<{ data?: unknown; error?: unknown }>) => {
    const r = await p
    if (r.error) throw new Error('The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: ApprovePanel } = await import('./ApprovePanel.vue')

function filing(provisionalInputs: string[]): Filing {
  return { id: testId(7), rowVersion: 4, payableHuf: { amount: '36000', currency: 'HUF' }, provisionalInputs } as unknown as Filing
}

describe('ApprovePanel', () => {
  beforeEach(() => {
    post.mockReset().mockResolvedValue({ data: { id: testId(7), state: 'APPROVED' } })
  })

  afterEach(() => {
    setLocale('en')
  })

  it('approves a final filing with one click and no confirmation text', async () => {
    const w = mount(ApprovePanel, { props: { filing: filing([]) } })
    expect(w.find('input').exists()).toBe(false)
    expect(w.find('button').text()).toBe('Approve the tax return')
    await w.find('button').trigger('click')
    await flushPromises()
    expect(post).toHaveBeenCalledWith('/api/v1/filings/{id}/approve', { params: { path: { id: testId(7) }, header: { 'If-Match': '"4"' } }, body: { confirmation: null } })
    expect(w.emitted('approved')).toHaveLength(1)
  })

  it('does not approve provisional numbers until the phrase is typed exactly', async () => {
    const w = mount(ApprovePanel, { props: { filing: filing(['minimumWage (tervezet)']) } })
    expect(w.text()).toContain('Based on provisional figures: minimum wage.')
    expect(w.text()).not.toContain('tervezet')
    expect(w.find('label').text()).toBe(`Type this Hungarian phrase exactly as shown: ${PROVISIONAL_CONFIRMATION}`)
    const button = w.find('button')
    expect(button.attributes('aria-disabled')).toBe('true')

    await w.find('input').setValue('elozetes')
    await button.trigger('click')
    expect(post).not.toHaveBeenCalled()
    expect(w.find('input').attributes('aria-invalid')).toBe('true')

    await w.find('input').setValue(` ${PROVISIONAL_CONFIRMATION.toLocaleLowerCase('hu-HU')} `)
    expect(button.attributes('aria-disabled')).toBe('false')
    await button.trigger('click')
    await flushPromises()
    expect(post).toHaveBeenCalledWith('/api/v1/filings/{id}/approve', {
      params: { path: { id: testId(7) }, header: { 'If-Match': '"4"' } },
      body: { confirmation: PROVISIONAL_CONFIRMATION.toLocaleLowerCase('hu-HU') },
    })
  })

  it('shows the server refusal and stays on the panel', async () => {
    post.mockResolvedValue({ error: { detail: 'nope' } })
    const w = mount(ApprovePanel, { props: { filing: filing([]) } })
    await w.find('button').trigger('click')
    await flushPromises()
    expect(w.find('[role="alert"]').text()).toBe('The server returned an error.')
    expect(w.emitted('approved')).toBeUndefined()
  })

  it('speaks Hungarian when the owner picks it, with the same phrase to type', () => {
    setLocale('hu')
    const w = mount(ApprovePanel, { props: { filing: filing(['minimumWage (tervezet)']) } })
    expect(w.find('h2').text()).toBe('Jóváhagyás')
    expect(w.text()).toContain('Előzetes számokra épül: minimálbér.')
    expect(w.find('label').text()).toBe(`Írd be: ${PROVISIONAL_CONFIRMATION}`)
    expect(w.find('button').text()).toBe('Jóváhagyom a bevallást')
  })
})
