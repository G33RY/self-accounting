import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'
import DocumentPreview from './DocumentPreview.vue'

vi.mock('@/api/client', () => ({
  api: { GET: vi.fn() },
  unwrap: vi.fn(() => Promise.resolve({ id: testId(70), fileName: 'invented-upgrade.pdf', mimeType: 'application/pdf' })),
  fetchBlob: vi.fn(() => Promise.resolve(new Blob(['not a pdf'], { type: 'application/pdf' }))),
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))
// pdf.js refuses a damaged file with an English message of its own.
vi.mock('pdfjs-dist', () => ({
  GlobalWorkerOptions: {},
  getDocument: () => ({ promise: Promise.reject(new Error('Invalid PDF structure.')), destroy: vi.fn() }),
}))
vi.mock('pdfjs-dist/build/pdf.worker.min.mjs?worker&url', () => ({ default: 'worker.js' }))

afterEach(() => setLocale('en'))

async function preview() {
  const w = mount(DocumentPreview, { props: { documentId: testId(70) }, global: { stubs: { RouterLink: true } } })
  await flushPromises()
  return w.find('[role="alert"]').text()
}

describe('the preview of a PDF it cannot draw', () => {
  it('says the file may be damaged and what to do, without the PDF reader’s own words', async () => {
    expect(await preview()).toBe(
      'The file cannot be shown here: it may be damaged or not a real PDF. Try “Open the file”; if it does not open there either, upload the document again.',
    )
  })

  it('says the same in Hungarian', async () => {
    setLocale('hu')
    expect(await preview()).toBe(
      'A fájl itt nem jeleníthető meg: lehet, hogy sérült, vagy nem valódi PDF. Próbáld a „Fájl megnyitása” gombbal; ha ott sem nyílik meg, töltsd fel újra a dokumentumot.',
    )
  })
})
