import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'
import DocumentPreview from './DocumentPreview.vue'

/** What the mocked pdf.js and file fetch do in each test. */
const scene = vi.hoisted(() => ({
  pageSize: { width: 595, height: 842 },
  render: (): Promise<void> => Promise.resolve(),
  fetchBlob: (): Promise<Blob> => Promise.resolve(new Blob(['%PDF'], { type: 'application/pdf' })),
  drawn: [] as { width: number; height: number }[],
}))

vi.mock('@/api/client', () => ({
  api: { GET: vi.fn() },
  unwrap: vi.fn(() => Promise.resolve({ id: testId(71), fileName: 'invented-receipt.pdf', mimeType: 'application/pdf' })),
  fetchBlob: vi.fn(() => scene.fetchBlob()),
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))
vi.mock('pdfjs-dist', () => ({
  GlobalWorkerOptions: {},
  getDocument: () => ({
    promise: Promise.resolve({
      numPages: 1,
      getPage: () =>
        Promise.resolve({
          getViewport: ({ scale }: { scale: number }) => ({ width: scene.pageSize.width * scale, height: scene.pageSize.height * scale }),
          render: ({ canvas }: { canvas: HTMLCanvasElement }) => {
            scene.drawn.push({ width: canvas.width, height: canvas.height })
            return { promise: scene.render() }
          },
          cleanup: vi.fn(),
        }),
    }),
    destroy: vi.fn(() => Promise.resolve()),
  }),
}))
vi.mock('pdfjs-dist/build/pdf.worker.min.mjs?worker&url', () => ({ default: 'worker.js' }))

/** The smallest canvas the major browsers draw: iOS Safari's 16,777,216 pixels, 32,767 pixels a side elsewhere. */
const BROWSER_CANVAS_PIXELS = 16_777_216
const BROWSER_CANVAS_SIDE = 32_767

let toBlob: (canvas: HTMLCanvasElement) => Blob | null

beforeEach(() => {
  scene.pageSize = { width: 595, height: 842 }
  scene.render = () => Promise.resolve()
  scene.fetchBlob = () => Promise.resolve(new Blob(['%PDF'], { type: 'application/pdf' }))
  scene.drawn = []
  // A browser encodes a canvas within its limits and gives null for one beyond them.
  toBlob = (canvas) =>
    canvas.width * canvas.height <= BROWSER_CANVAS_PIXELS && Math.max(canvas.width, canvas.height) <= BROWSER_CANVAS_SIDE ? new Blob(['png']) : null
  vi.spyOn(HTMLCanvasElement.prototype, 'toBlob').mockImplementation(function (this: HTMLCanvasElement, done: BlobCallback) {
    done(toBlob(this))
  })
  URL.createObjectURL = vi.fn(() => 'blob:page')
  URL.revokeObjectURL = vi.fn()
})

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  setLocale('en')
})

function open() {
  return mount(DocumentPreview, { props: { documentId: testId(71) }, global: { stubs: { RouterLink: true } } })
}

describe('the preview of a long receipt', () => {
  it('draws a page taller than a browser canvas allows, instead of an empty preview', async () => {
    scene.pageSize = { width: 226, height: 14_000 }
    const w = open()
    await flushPromises()

    expect(w.findAll('img')).toHaveLength(1)
    for (const c of scene.drawn) {
      expect(c.width * c.height).toBeLessThanOrEqual(BROWSER_CANVAS_PIXELS)
      expect(Math.max(c.width, c.height)).toBeLessThanOrEqual(BROWSER_CANVAS_SIDE)
    }
  })

  it('says so and what to do when the browser still cannot draw a page, in English and Hungarian', async () => {
    toBlob = () => null
    const w = open()
    await flushPromises()
    expect(w.find('[role="alert"]').text()).toBe('A page of this file is too large to show here. Use “Open the file” to see it.')

    setLocale('hu')
    const hu = open()
    await flushPromises()
    expect(hu.find('[role="alert"]').text()).toBe('A fájl egyik oldala túl nagy ahhoz, hogy itt megjelenjen. Nézd meg a „Fájl megnyitása” gombbal.')
  })
})

describe('a preview that never finishes drawing', () => {
  it('stops waiting after a minute and says what happened and what to do, in English and Hungarian', async () => {
    vi.useFakeTimers()
    scene.render = () => new Promise(() => {})
    const w = open()
    await flushPromises()
    expect(w.text()).toContain('Loading the document…')

    await vi.advanceTimersByTimeAsync(60_000)
    expect(w.text()).not.toContain('Loading the document…')
    expect(w.find('[role="alert"]').text()).toBe('Drawing the document took too long. Reload the page to try again, or use “Open the file” to see it.')

    setLocale('hu')
    const hu = open()
    await flushPromises()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(hu.find('[role="alert"]').text()).toBe('A bizonylat kirajzolása túl sokáig tartott. Töltsd újra az oldalt, és próbáld újra, vagy nézd meg a „Fájl megnyitása” gombbal.')
  })
})

describe('a preview whose file does not arrive', () => {
  it('says what happened and what to do, in English and Hungarian', async () => {
    scene.fetchBlob = () => Promise.reject(new Error('The server did not answer in time.'))
    const w = open()
    await flushPromises()
    expect(w.find('[role="alert"]').text()).toBe(
      'The preview could not be loaded: The server did not answer in time. Reload the page to try again, or use “Open the file” to see it.',
    )

    setLocale('hu')
    const hu = open()
    await flushPromises()
    expect(hu.find('[role="alert"]').text()).toBe(
      'Az előnézetet nem sikerült betölteni: The server did not answer in time. Töltsd újra az oldalt, és próbáld újra, vagy nézd meg a „Fájl megnyitása” gombbal.',
    )
  })
})
