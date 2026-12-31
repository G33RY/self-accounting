<script setup lang="ts">
import { Bell, CalendarDays, ChevronRight, FileText, Landmark, Package, Settings } from '@lucide/vue'
import LanguageSwitch from '@/components/LanguageSwitch.vue'
import PageHeader from '@/components/PageHeader.vue'
import { t, tn } from '@/i18n'
import { inboxCounts } from '@/lib/inbox'
import { paths } from '@/lib/paths'
</script>

<template>
  <div class="stack">
    <PageHeader :title="t('common.nav.more')" />
    <nav :aria-label="t('common.nav.morePages')">
      <ul class="panel rows">
        <li>
          <RouterLink :to="paths.filings" class="row-link">
            <FileText :size="20" class="icon" aria-hidden="true" />
            <span class="row-main">
              <span class="row-title">{{ t('common.nav.filings') }}</span>
              <span class="row-meta block">{{ t('common.more.filings') }}</span>
            </span>
            <ChevronRight :size="18" class="muted" aria-hidden="true" />
          </RouterLink>
        </li>
        <li>
          <RouterLink :to="paths.assets" class="row-link">
            <Package :size="20" class="icon" aria-hidden="true" />
            <span class="row-main">
              <span class="row-title">{{ t('common.nav.assets') }}</span>
              <span class="row-meta block">{{ t('common.more.assets') }}</span>
            </span>
            <ChevronRight :size="18" class="muted" aria-hidden="true" />
          </RouterLink>
        </li>
        <li>
          <RouterLink :to="paths.bank" class="row-link">
            <Landmark :size="20" class="icon" aria-hidden="true" />
            <span class="row-main">
              <span class="row-title">{{ t('common.nav.bank') }}</span>
              <span class="row-meta block">{{ t('common.more.bank') }}</span>
            </span>
            <ChevronRight :size="18" class="muted" aria-hidden="true" />
          </RouterLink>
        </li>
        <li>
          <RouterLink :to="paths.calendar" class="row-link">
            <CalendarDays :size="20" class="icon" aria-hidden="true" />
            <span class="row-main">
              <span class="row-title">{{ t('common.nav.calendar') }}</span>
              <span class="row-meta block">{{ t('common.more.calendar') }}</span>
            </span>
            <ChevronRight :size="18" class="muted" aria-hidden="true" />
          </RouterLink>
        </li>
        <li>
          <RouterLink :to="paths.alerts" class="row-link">
            <Bell :size="20" class="icon" aria-hidden="true" />
            <span class="row-main">
              <span class="row-title">{{ t('common.nav.alerts') }}</span>
              <!-- One line: a line break here would put a space before the comma of ", 2 of them urgent". -->
              <span class="row-meta block">{{ inboxCounts.alerts ? tn('common.nav.unackedAlerts', inboxCounts.alerts) : t('common.more.noAlerts') }}<template v-if="inboxCounts.criticalAlerts">{{ t('common.more.ofWhichUrgent', { count: inboxCounts.criticalAlerts }) }}</template></span>
            </span>
            <span v-if="inboxCounts.alerts" class="count" :class="{ urgent: inboxCounts.criticalAlerts }" aria-hidden="true">{{ inboxCounts.alerts }}</span>
            <ChevronRight :size="18" class="muted" aria-hidden="true" />
          </RouterLink>
        </li>
        <li>
          <RouterLink :to="paths.settings" class="row-link">
            <Settings :size="20" class="icon" aria-hidden="true" />
            <span class="row-main">
              <span class="row-title">{{ t('common.nav.settings') }}</span>
              <span class="row-meta block">{{ t('common.more.settings') }}</span>
            </span>
            <ChevronRight :size="18" class="muted" aria-hidden="true" />
          </RouterLink>
        </li>
      </ul>
    </nav>
    <section aria-labelledby="more-language" class="stack-sm">
      <div class="section-title"><h2 id="more-language">{{ t('common.language.label') }}</h2></div>
      <LanguageSwitch />
    </section>
  </div>
</template>

<style scoped>
.icon {
  color: var(--accent);
  flex-shrink: 0;
}

.block {
  display: block;
}

.count {
  min-width: 1.5rem;
  padding: 0 6px;
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-size: var(--t-xs);
  font-weight: 700;
  line-height: 1.5rem;
  text-align: center;
}

.count.urgent {
  background: var(--danger);
  color: var(--danger-ink);
}
</style>
