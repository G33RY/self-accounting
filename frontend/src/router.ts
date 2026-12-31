import { ID_PATTERN } from '@/lib/ids'
import { nextTick, ref } from 'vue'
import { createRouter, createWebHistory, type LocationQuery, type LocationQueryRaw, type RouteLocation, type RouteLocationRaw, type RouteRecordRaw } from 'vue-router'
import DashboardView from '@/views/DashboardView.vue'
import { t, type MessageKey } from '@/i18n'

declare module 'vue-router' {
  interface RouteMeta {
    title: MessageKey
    /** Navigation section to highlight. */
    section?: string
  }
}

const idProp = (r: { params: Record<string, unknown> }) => ({ id: String(r.params.id) })

/** The first version's Hungarian query parameters, mapped to the current ones. */
const LEGACY_QUERY: Record<string, Record<string, [string, string]>> = {
  szures: { ellenorzes: ['filter', 'review'], besorolatlan: ['filter', 'open'] },
  nezet: { dokumentumok: ['view', 'files'] },
}

function mapLegacyQuery(query: LocationQuery): LocationQueryRaw {
  const out: LocationQueryRaw = {}
  for (const [key, value] of Object.entries(query)) {
    const mapped = typeof value === 'string' ? LEGACY_QUERY[key]?.[value] : undefined
    if (mapped) out[mapped[0]] = mapped[1]
    else if (key === 'szamla') out.account = value
    else out[key] = value
  }
  return out
}

function legacyRedirect(path: string): (to: RouteLocation) => RouteLocationRaw {
  return (to) => ({ path: path.replace(':id', String(to.params.id)), query: mapLegacyQuery(to.query), hash: to.hash })
}

const routes: RouteRecordRaw[] = [
  { path: '/', name: 'dashboard', component: DashboardView, meta: { title: 'common.nav.dashboard', section: 'dashboard' } },
  { path: '/questions', name: 'questions', component: () => import('@/views/QuestionsView.vue'), meta: { title: 'common.nav.questions', section: 'questions' } },
  { path: '/filings', name: 'filings', component: () => import('@/views/FilingsView.vue'), meta: { title: 'common.nav.filings', section: 'filings' } },
  {
    path: `/filings/:id(${ID_PATTERN})`,
    name: 'filing',
    component: () => import('@/views/FilingDetailView.vue'),
    props: idProp,
    meta: { title: 'common.routes.filing', section: 'filings' },
  },
  {
    path: '/filings/annual-income-tax/:year(\\d{4})',
    name: 'annual-income-tax-guide',
    component: () => import('@/views/AnnualIncomeTaxGuideView.vue'),
    props: (r) => ({ year: Number(r.params.year) }),
    meta: { title: 'filings.annual.routeTitle', section: 'filings' },
  },
  { path: '/documents', name: 'documents', component: () => import('@/views/DocumentsView.vue'), meta: { title: 'common.nav.documents', section: 'documents' } },
  { path: '/documents/upload', name: 'upload', component: () => import('@/views/UploadView.vue'), meta: { title: 'common.routes.upload', section: 'documents' } },
  { path: '/documents/by-hand', name: 'by-hand', component: () => import('@/views/ByHandView.vue'), meta: { title: 'common.routes.byHand', section: 'documents' } },
  {
    path: `/documents/invoice/:id(${ID_PATTERN})`,
    name: 'invoice',
    component: () => import('@/views/InvoiceReviewView.vue'),
    props: idProp,
    meta: { title: 'common.routes.invoice', section: 'documents' },
  },
  {
    path: `/documents/file/:id(${ID_PATTERN})`,
    name: 'document',
    component: () => import('@/views/DocumentDetailView.vue'),
    props: idProp,
    meta: { title: 'common.routes.document', section: 'documents' },
  },
  // The share target lands here (see src/sw.ts); it is the upload page fed with the shared files.
  { path: '/share', name: 'share', component: () => import('@/views/UploadView.vue'), meta: { title: 'common.routes.share', section: 'documents' } },
  { path: '/partners', name: 'partners', component: () => import('@/views/PartnersView.vue'), meta: { title: 'common.nav.partners', section: 'partners' } },
  {
    path: `/partners/:id(${ID_PATTERN})`,
    name: 'partner',
    component: () => import('@/views/PartnerDetailView.vue'),
    props: idProp,
    meta: { title: 'common.routes.partner', section: 'partners' },
  },
  { path: '/assets', name: 'assets', component: () => import('@/views/AssetsView.vue'), meta: { title: 'common.nav.assets', section: 'assets' } },
  {
    path: `/assets/:id(${ID_PATTERN})`,
    name: 'asset',
    component: () => import('@/views/AssetDetailView.vue'),
    props: idProp,
    meta: { title: 'common.routes.asset', section: 'assets' },
  },
  { path: '/bank', name: 'bank', component: () => import('@/views/BankView.vue'), meta: { title: 'common.nav.bank', section: 'bank' } },
  { path: '/calendar', name: 'calendar', component: () => import('@/views/ObligationsView.vue'), meta: { title: 'common.nav.calendar', section: 'calendar' } },
  { path: '/alerts', name: 'alerts', component: () => import('@/views/AlertsView.vue'), meta: { title: 'common.nav.alerts', section: 'alerts' } },
  { path: '/settings', name: 'settings', component: () => import('@/views/SettingsView.vue'), meta: { title: 'common.nav.settings', section: 'settings' } },
  { path: '/settings/profile', name: 'profile-edit', component: () => import('@/views/ProfileEditView.vue'), meta: { title: 'common.routes.profileEdit', section: 'settings' } },
  { path: '/more', name: 'more', component: () => import('@/views/MoreView.vue'), meta: { title: 'common.nav.more', section: 'more' } },

  // The first version used Hungarian paths; links in old Telegram messages and bookmarks still work.
  { path: '/teendok', redirect: legacyRedirect('/questions') },
  { path: '/bevallasok', redirect: legacyRedirect('/filings') },
  { path: `/bevallasok/:id(${ID_PATTERN})`, redirect: legacyRedirect('/filings/:id') },
  { path: '/bizonylatok', redirect: legacyRedirect('/documents') },
  { path: '/bizonylatok/feltoltes', redirect: legacyRedirect('/documents/upload') },
  { path: `/bizonylatok/szamla/:id(${ID_PATTERN})`, redirect: legacyRedirect('/documents/invoice/:id') },
  { path: `/bizonylatok/dokumentum/:id(${ID_PATTERN})`, redirect: legacyRedirect('/documents/file/:id') },
  // An installed app whose manifest predates the rename still shares to the old address.
  { path: '/megosztas', redirect: legacyRedirect('/share') },
  { path: '/naptar', redirect: legacyRedirect('/calendar') },
  { path: '/jelzesek', redirect: legacyRedirect('/alerts') },
  { path: '/beallitasok', redirect: legacyRedirect('/settings') },
  { path: '/beallitasok/profil', redirect: legacyRedirect('/settings/profile') },
  { path: '/tobb', redirect: legacyRedirect('/more') },

  { path: '/:pathMatch(.*)*', name: 'not-found', component: () => import('@/views/NotFoundView.vue'), meta: { title: 'common.notFound.title' } },
]

export const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior: (to, _from, saved) => saved ?? (to.hash ? { el: to.hash } : { top: 0 }),
})

/** The tab title names the page; it is set again when the language changes (see App.vue). */
export function applyDocumentTitle(): void {
  const title = router.currentRoute.value.meta.title
  document.title = title ? t('common.pageTitle', { title: t(title) }) : t('common.appName')
}

// The bank page kept its path, so its old query parameters (?szamla=, ?szures=) are mapped here.
router.beforeEach((to) => {
  if (to.path === '/bank' && ('szamla' in to.query || 'szures' in to.query)) return { path: '/bank', query: mapLegacyQuery(to.query), hash: to.hash }
  return true
})

/**
 * The address of a page that could not be opened: its own code did not arrive (a dropped connection,
 * or a deploy replaced it since this tab loaded the app) or its navigation failed. App.vue says so
 * and offers to load it again; the next navigation that succeeds clears it.
 */
export const pageLoadFailed = ref<string | null>(null)

router.onError((_error, to) => {
  pageLoadFailed.value = to.fullPath
})

let firstNavigation = true

/**
 * After a route change, move focus to the new page's heading so screen-reader and keyboard users
 * land on the content, and name the page in the tab title. The first load keeps the browser's focus.
 */
router.afterEach((to, from, failure) => {
  if (failure) return
  pageLoadFailed.value = null
  applyDocumentTitle()
  if (firstNavigation) {
    firstNavigation = false
    return
  }
  if (to.path === from.path) return
  void nextTick(() => {
    // Lazy pages render their heading after the chunk loads; try again on the next frame.
    const focus = (tries: number) => {
      const heading = document.querySelector<HTMLElement>('[data-page-title]')
      if (heading) heading.focus({ preventScroll: true })
      else if (tries > 0) requestAnimationFrame(() => focus(tries - 1))
      else document.getElementById('main')?.focus({ preventScroll: true })
    }
    focus(10)
  })
})
