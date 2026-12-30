import { api, errorMessage, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import { hasStoredLocale, locale, setLocale, t, type Locale } from '@/i18n'
import { toast } from './toast'

/**
 * The language lives in two places: on this device (localStorage) and on the server, whose setting
 * Telegram's messages follow. Choosing a language here sets both; a device with no choice of its
 * own starts in the server's language.
 */

/** At start-up: a device without its own choice takes the server's setting, without remembering it. */
export async function adoptServerLanguage(): Promise<void> {
  if (hasStoredLocale()) return
  const settings = await unwrap(api.GET('/api/v1/settings'))
  if (!hasStoredLocale() && settings.language !== locale.value) setLocale(settings.language, { remember: false })
}

/** The owner's choice: applied and kept here at once, then sent to the server for Telegram. */
export async function chooseLanguage(next: Locale): Promise<void> {
  setLocale(next)
  try {
    // Only the language changes, so the write is based on the settings as they are now.
    const settings = await unwrap(api.GET('/api/v1/settings'))
    await unwrap(api.PUT('/api/v1/settings', { params: { header: ifMatch(settings.version) }, body: { language: next } }))
  } catch (e) {
    toast(t('common.language.syncFailed', { error: errorMessage(e) }), 'danger', 8000)
  }
}
