<script setup lang="ts">
import { computed, type Component } from 'vue'
import { useRoute } from 'vue-router'
import { Bell, CalendarDays, FileStack, FileText, Inbox, Landmark, LayoutDashboard, Menu, Package, Settings, Users } from '@lucide/vue'
import { t, tn } from '@/i18n'
import { inboxCounts } from '@/lib/inbox'
import { paths } from '@/lib/paths'

interface Item {
  section: string
  to: string
  label: string
  icon: Component
  badge?: number
  badgeLabel?: string
  urgent?: boolean
}

const route = useRoute()

const items = computed<Item[]>(() => [
  { section: 'dashboard', to: paths.dashboard, label: t('common.nav.dashboard'), icon: LayoutDashboard },
  {
    section: 'questions',
    to: paths.questions,
    label: t('common.nav.questions'),
    icon: Inbox,
    badge: inboxCounts.value.questions,
    badgeLabel: tn('common.nav.openQuestions', inboxCounts.value.questions),
  },
  { section: 'filings', to: paths.filings, label: t('common.nav.filings'), icon: FileText },
  { section: 'documents', to: paths.documents, label: t('common.nav.documents'), icon: FileStack },
  { section: 'partners', to: paths.partners, label: t('common.nav.partners'), icon: Users },
  { section: 'assets', to: paths.assets, label: t('common.nav.assets'), icon: Package },
  { section: 'bank', to: paths.bank, label: t('common.nav.bank'), icon: Landmark },
  { section: 'calendar', to: paths.calendar, label: t('common.nav.calendar'), icon: CalendarDays },
  {
    section: 'alerts',
    to: paths.alerts,
    label: t('common.nav.alerts'),
    icon: Bell,
    badge: inboxCounts.value.alerts,
    badgeLabel: tn('common.nav.unackedAlerts', inboxCounts.value.alerts),
    urgent: inboxCounts.value.criticalAlerts > 0,
  },
  { section: 'settings', to: paths.settings, label: t('common.nav.settings'), icon: Settings },
])

/** The phone's bottom bar: the four sections opened most on a phone, then More (frontend/README.md, Navigation). */
const MOBILE_SECTIONS = ['dashboard', 'questions', 'documents', 'partners']
const mobileItems = computed(() => items.value.filter((i) => MOBILE_SECTIONS.includes(i.section)))
const moreActive = computed(() => !MOBILE_SECTIONS.includes(route.meta.section ?? '') && route.meta.section !== undefined)
const moreBadge = computed(() => inboxCounts.value.alerts)

const isActive = (item: Item) => route.meta.section === item.section
</script>

<template>
  <nav class="sidebar" :aria-label="t('common.nav.main')">
    <RouterLink :to="paths.dashboard" class="brand">
      <span class="brand-mark" aria-hidden="true">EV</span>
      <span>
        <span class="brand-name">{{ t('common.appName') }}</span>
        <span class="brand-sub">{{ t('common.appTagline') }}</span>
      </span>
    </RouterLink>
    <ul>
      <li v-for="item in items" :key="item.section">
        <RouterLink :to="item.to" class="side-link" :class="{ active: isActive(item) }" :aria-current="isActive(item) ? 'page' : undefined">
          <component :is="item.icon" :size="18" aria-hidden="true" />
          <span class="side-label">{{ item.label }}</span>
          <span v-if="item.badge" class="badge" :class="{ urgent: item.urgent }">
            <span aria-hidden="true">{{ item.badge }}</span>
            <span class="sr-only">, {{ item.badgeLabel }}</span>
          </span>
        </RouterLink>
      </li>
    </ul>
  </nav>

  <nav class="tabbar" data-bottom-bar :aria-label="t('common.nav.main')">
    <ul>
      <li v-for="item in mobileItems" :key="item.section">
        <RouterLink :to="item.to" class="tab" :class="{ active: isActive(item) }" :aria-current="isActive(item) ? 'page' : undefined">
          <span class="tab-icon">
            <component :is="item.icon" :size="22" aria-hidden="true" />
            <span v-if="item.badge" class="dot-badge" aria-hidden="true">{{ item.badge }}</span>
          </span>
          <span class="tab-label">{{ item.label }}<span v-if="item.badge" class="sr-only">, {{ item.badgeLabel }}</span></span>
        </RouterLink>
      </li>
      <li>
        <RouterLink :to="paths.more" class="tab" :class="{ active: moreActive }" :aria-current="moreActive ? 'page' : undefined">
          <span class="tab-icon">
            <Menu :size="22" aria-hidden="true" />
            <span v-if="moreBadge" class="dot-badge" :class="{ urgent: inboxCounts.criticalAlerts > 0 }" aria-hidden="true">{{ moreBadge }}</span>
          </span>
          <span class="tab-label">{{ t('common.nav.more') }}<span v-if="moreBadge" class="sr-only">, {{ tn('common.nav.unackedAlerts', moreBadge) }}</span></span>
        </RouterLink>
      </li>
    </ul>
  </nav>
</template>

<style scoped>
.sidebar {
  display: none;
}

.tabbar {
  position: fixed;
  z-index: 40;
  left: 0;
  right: 0;
  bottom: 0;
  padding-bottom: env(safe-area-inset-bottom);
  background: color-mix(in srgb, var(--surface) 94%, transparent);
  backdrop-filter: saturate(1.4) blur(12px);
  border-top: 1px solid var(--line);
}

.tabbar ul {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
}

.tabbar li {
  list-style: none;
}

.tab {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  min-height: 3.5rem;
  padding: var(--s-1) 0;
  color: var(--ink-3);
  text-decoration: none;
  font-size: 0.6875rem;
  font-weight: 500;
}

.tab:hover {
  color: var(--ink);
}

.tab.active {
  color: var(--accent);
}

.tab:focus-visible {
  outline-offset: -4px;
}

.tab-icon {
  position: relative;
  display: grid;
  place-items: center;
  width: 3.5rem;
  height: 1.75rem;
  border-radius: var(--r-pill);
  transition: background-color var(--dur) var(--ease-out);
}

.tab.active .tab-icon {
  background: var(--accent-soft);
}

.dot-badge {
  position: absolute;
  top: -4px;
  right: 6px;
  min-width: 1.1rem;
  height: 1.1rem;
  padding: 0 4px;
  border-radius: var(--r-pill);
  background: var(--accent);
  color: var(--accent-ink);
  font-size: 0.6875rem;
  font-weight: 700;
  line-height: 1.1rem;
  text-align: center;
  font-variant-numeric: tabular-nums;
}

.dot-badge.urgent {
  background: var(--danger);
  color: var(--danger-ink);
}

@media (min-width: 60rem) {
  .tabbar {
    display: none;
  }

  .sidebar {
    position: sticky;
    top: 0;
    display: flex;
    flex-direction: column;
    gap: var(--s-5);
    height: 100dvh;
    padding: var(--s-5) var(--s-3);
    background: var(--rail);
    border-right: 1px solid var(--line);
    overflow-y: auto;
  }

  .sidebar ul {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .sidebar li {
    list-style: none;
  }
}

.brand {
  display: flex;
  align-items: center;
  gap: var(--s-3);
  padding: 0 var(--s-2);
  color: var(--ink);
  text-decoration: none;
}

.brand:hover {
  color: var(--ink);
}

.brand-mark {
  display: grid;
  place-items: center;
  width: 2.25rem;
  height: 2.25rem;
  border-radius: var(--r-2);
  background: var(--accent);
  color: var(--accent-ink);
  font-weight: 700;
  font-size: var(--t-sm);
  letter-spacing: 0.02em;
}

.brand-name {
  display: block;
  font-weight: 600;
}

.brand-sub {
  display: block;
  font-size: var(--t-xs);
  color: var(--ink-3);
}

.side-link {
  display: flex;
  align-items: center;
  gap: var(--s-3);
  min-height: 2.5rem;
  padding: 0 var(--s-3);
  border-radius: var(--r-2);
  color: var(--ink-2);
  text-decoration: none;
  font-weight: 500;
  transition: background-color var(--dur) var(--ease-out);
}

.side-link:hover {
  background: var(--surface-2);
  color: var(--ink);
}

.side-link.active {
  background: var(--surface);
  color: var(--accent);
  box-shadow: var(--shadow-1);
}

.side-label {
  flex: 1;
}

.badge {
  min-width: 1.4rem;
  padding: 0 6px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-size: var(--t-xs);
  font-weight: 700;
  line-height: 1.4rem;
  text-align: center;
  font-variant-numeric: tabular-nums;
}

.badge.urgent {
  background: var(--danger);
  color: var(--danger-ink);
}
</style>
