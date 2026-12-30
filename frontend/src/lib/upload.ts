import { postForm } from '@/api/client'
import type { UploadResult } from '@/api/types'
import { t } from '@/i18n'

/** What the backend stores (FileTypes.kt); anything else is refused there too. */
export const ACCEPTED_TYPES = 'application/pdf,image/jpeg,image/png,image/gif,image/webp,image/heic,application/xml,text/xml,.pdf,.xml,.heic'

/** application.yaml: spring.servlet.multipart.max-file-size / max-request-size. */
export const MAX_FILE_BYTES = 25 * 1024 * 1024
export const MAX_REQUEST_BYTES = 60 * 1024 * 1024

export type FileOutcome =
  | { file: File; state: 'stored'; documentId: string }
  | { file: File; state: 'duplicate'; documentId: string }
  | { file: File; state: 'rejected'; reason: string }

/**
 * Uploads files to /api/v1/documents in batches under the request size limit. A file the server
 * refuses (wrong type, too large) is reported on its own and does not stop the others. [intent]
 * names an upload that outlives the page (a shared batch, uploaded again after a reload): each
 * request's Idempotency-Key is derived from it, so the server stores that batch once.
 */
export async function uploadDocuments(files: File[], intent?: string): Promise<FileOutcome[]> {
  const outcomes: FileOutcome[] = []
  const batches: File[][] = []
  let current: File[] = []
  let size = 0
  for (const file of files) {
    if (file.size > MAX_FILE_BYTES) {
      outcomes.push({ file, state: 'rejected', reason: t('common.upload.tooLarge') })
      continue
    }
    if (size + file.size > MAX_REQUEST_BYTES && current.length) {
      batches.push(current)
      current = []
      size = 0
    }
    current.push(file)
    size += file.size
  }
  if (current.length) batches.push(current)

  for (const [index, batch] of batches.entries()) {
    const form = new FormData()
    for (const file of batch) form.append('files', file, file.name)
    const results = await postForm<UploadResult[]>('/api/v1/documents', form, { idempotencyKey: intent && `${intent}-${index}` })
    batch.forEach((file, i) => {
      const r = results[i]
      if (!r) outcomes.push({ file, state: 'rejected', reason: t('common.upload.noAnswer') })
      else if (r.error) outcomes.push({ file, state: 'rejected', reason: r.error.message })
      else if (!r.documentId) outcomes.push({ file, state: 'rejected', reason: t('common.upload.noAnswer') })
      else outcomes.push({ file, state: r.duplicate ? 'duplicate' : 'stored', documentId: r.documentId })
    })
  }
  return outcomes
}
