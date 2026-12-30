import { testId } from '@/test/ids'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const postForm = vi.fn()
vi.mock('@/api/client', () => ({ postForm: (...args: unknown[]) => postForm(...args) }))

const { uploadDocuments, MAX_FILE_BYTES } = await import('./upload')

function fakeFile(name: string, size: number): File {
  const file = new File(['x'], name, { type: 'application/pdf' })
  Object.defineProperty(file, 'size', { value: size })
  return file
}

describe('uploadDocuments', () => {
  beforeEach(() => {
    postForm.mockReset()
  })

  it('reports stored, duplicate and refused files one by one', async () => {
    postForm.mockResolvedValueOnce([
      { documentId: testId(1), duplicate: false, fileName: 'a.pdf', error: null },
      { documentId: testId(2), duplicate: true, fileName: 'b.pdf', error: null },
      {
        documentId: null,
        duplicate: false,
        fileName: 'c.exe',
        error: {
          key: 'error.document.unsupportedType',
          params: { fileName: 'c.exe', type: 'application/x-msdownload' },
          message: 'c.exe: a(z) application/x-msdownload fájltípus nem támogatott.',
        },
      },
    ])
    const out = await uploadDocuments([fakeFile('a.pdf', 10), fakeFile('b.pdf', 10), fakeFile('c.exe', 10)])
    expect(out.map((o) => o.state)).toEqual(['stored', 'duplicate', 'rejected'])
    // The server's message is already in the chosen language: it is shown as sent.
    expect(out[2]).toMatchObject({ reason: 'c.exe: a(z) application/x-msdownload fájltípus nem támogatott.' })
  })

  it('refuses a file over 25 MB without sending it, and still uploads the rest', async () => {
    postForm.mockResolvedValueOnce([{ documentId: testId(5), duplicate: false, fileName: 'ok.pdf', error: null }])
    const out = await uploadDocuments([fakeFile('huge.pdf', MAX_FILE_BYTES + 1), fakeFile('ok.pdf', 10)])
    expect(postForm).toHaveBeenCalledTimes(1)
    const form = postForm.mock.calls[0]![1] as FormData
    expect(form.getAll('files')).toHaveLength(1)
    expect(out.find((o) => o.file.name === 'huge.pdf')?.state).toBe('rejected')
    expect(out.find((o) => o.file.name === 'ok.pdf')?.state).toBe('stored')
  })

  it('names each request of a shared batch after the share, so opening it again uploads it once', async () => {
    postForm.mockImplementation((_url: string, form: FormData) =>
      Promise.resolve(form.getAll('files').map((_, i) => ({ documentId: testId(i + 1), duplicate: false, fileName: 'x', error: null }))),
    )
    const twenty = 20 * 1024 * 1024
    const files = () => [fakeFile('1.pdf', twenty), fakeFile('2.pdf', twenty), fakeFile('3.pdf', twenty), fakeFile('4.pdf', twenty)]

    await uploadDocuments(files(), 'share-7')
    await uploadDocuments(files(), 'share-7')
    await uploadDocuments(files())

    expect(postForm.mock.calls.map((call) => call[2]?.idempotencyKey)).toEqual(['share-7-0', 'share-7-1', 'share-7-0', 'share-7-1', undefined, undefined])
  })

  it('splits files into requests that stay under the 60 MB request limit', async () => {
    postForm.mockImplementation((_url: string, form: FormData) =>
      Promise.resolve(form.getAll('files').map((_, i) => ({ documentId: testId(i + 1), duplicate: false, fileName: 'x', error: null }))),
    )
    const twenty = 20 * 1024 * 1024
    const out = await uploadDocuments([fakeFile('1.pdf', twenty), fakeFile('2.pdf', twenty), fakeFile('3.pdf', twenty), fakeFile('4.pdf', twenty)])
    expect(postForm).toHaveBeenCalledTimes(2)
    expect(out.every((o) => o.state === 'stored')).toBe(true)
  })
})
