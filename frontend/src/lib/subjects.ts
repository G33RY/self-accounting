import { t } from '@/i18n'
import { paths } from './paths'

/** Where a question's or alert's subject lives in the app (subject types are lower_snake in the API). */
export function subjectLink(type: string | null | undefined, id: string | null | undefined): { to: string; label: string } | null {
  if (!type) return null
  switch (type.toLowerCase()) {
    case 'filing':
      return id ? { to: paths.filing(id), label: t('common.subjects.filing') } : null
    case 'invoice':
      return id ? { to: paths.invoice(id), label: t('common.subjects.invoice') } : null
    case 'partner':
      return id ? { to: paths.partner(id), label: t('common.subjects.partner') } : null
    case 'document':
      return id ? { to: paths.document(id), label: t('common.subjects.document') } : null
    case 'bank_import':
    case 'bank_transaction':
      return { to: paths.bank, label: t('common.subjects.bank') }
    case 'profile_version':
      return { to: paths.settings, label: t('common.subjects.profile') }
    case 'settings':
      return { to: paths.settingsFilingStart, label: t('common.subjects.settings') }
    default:
      return null
  }
}
