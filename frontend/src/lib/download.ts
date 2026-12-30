import { fetchBlob } from '@/api/client'

/**
 * Saves the file at `url` as `fileName`. It goes through the API client, so a refusal or an
 * expired sign-in is an error to show, never a saved error page.
 */
export async function downloadFile(url: string, fileName: string): Promise<void> {
  const blob = await fetchBlob(url)
  const href = URL.createObjectURL(blob)
  try {
    const a = document.createElement('a')
    a.href = href
    a.download = fileName
    document.body.append(a)
    a.click()
    a.remove()
  } finally {
    URL.revokeObjectURL(href)
  }
}
