import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'

const push = vi.fn()
const postForm = vi.fn()
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))
vi.mock('@/api/client', () => ({
  postForm: (...args: unknown[]) => postForm(...args),
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: ByHandView } = await import('./ByHandView.vue')

const pdf = (name = 'example-receipt.pdf', size = 1000) => new File([new Uint8Array(size)], name, { type: 'application/pdf' })

async function give(file: File) {
  const w = mount(ByHandView, { global: { stubs: { RouterLink: true } } })
  const input = w.find('input[type="file"]:not([capture])')
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
  await input.trigger('change')
  await flushPromises()
  return w
}

// The owner's request (2026-12-30): a clear way to start entering an invoice by hand from the documents page.
describe('ByHandView', () => {
  beforeEach(() => {
    push.mockReset()
    postForm.mockReset()
  })
  afterEach(() => setLocale('en'))

  it('says what happens, sends the one file and opens its empty draft to fill in', async () => {
    postForm.mockResolvedValue({ invoiceId: testId(61), documentId: testId(62) })
    const w = await give(pdf())
    expect(w.text()).toContain('the app does not read it')
    expect(postForm).toHaveBeenCalledTimes(1)
    const [url, form] = postForm.mock.calls[0] as [string, FormData]
    expect(url).toBe('/api/v1/invoices/by-hand')
    expect((form.get('file') as File).name).toBe('example-receipt.pdf')
    expect(push).toHaveBeenCalledWith(`/documents/invoice/${testId(61)}`)
  })

  it('shows why the file was refused and stays on the page', async () => {
    postForm.mockRejectedValue(new Error('This file type is not kept.'))
    const w = await give(pdf())
    expect(w.find('[role="alert"]').text()).toContain('This file type is not kept.')
    expect(push).not.toHaveBeenCalled()
  })

  it('refuses a file over the size limit before sending it', async () => {
    const w = await give(pdf('huge.pdf', 26 * 1024 * 1024))
    expect(postForm).not.toHaveBeenCalled()
    expect(w.find('[role="alert"]').text()).toContain('too large')
  })

  it('speaks Hungarian', () => {
    setLocale('hu')
    const w = mount(ByHandView, { global: { stubs: { RouterLink: true } } })
    expect(w.text()).toContain('az app nem olvassa ki')
  })
})
