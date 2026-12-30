<script setup lang="ts">
import { allPages, MAX_PAGE_SIZE } from '@/api/paging'
import { computed, nextTick, ref, watch } from 'vue'
import { ArrowRight, BellOff } from '@lucide/vue'
import { api, errorMessage, unwrap } from '@/api/client'
import { invoicesOfIssue } from '@/api/review'
import type { Alert } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import { t } from '@/i18n'
import { useResource } from '@/lib/async'
import { formatDateTime, serverText } from '@/lib/format'
import { explainIssue, severity } from '@/lib/labels'
import { refreshInbox } from '@/lib/inbox'
import { paths } from '@/lib/paths'
import { subjectLink } from '@/lib/subjects'
import { toast } from '@/lib/toast'

const includeAcked = ref(false)
// The page orders by state and severity, so it reads every page.
const alerts = useResource(() =>
  allPages((cursor) => unwrap(api.GET('/api/v1/alerts', { params: { query: { includeAcked: includeAcked.value, cursor, size: MAX_PAGE_SIZE } } }))),
)
watch(includeAcked, () => void alerts.reload())

const ORDER: Record<string, number> = { CRITICAL: 0, WARNING: 1, INFO: 2 }
const sorted = computed(() =>
  [...(alerts.data.value ?? [])].sort(
    (a, b) => Number(!!a.ackedAt) - Number(!!b.ackedAt) || (ORDER[a.severity] ?? 3) - (ORDER[b.severity] ?? 3) || b.createdAt.localeCompare(a.createdAt),
  ),
)

/** A line about one invoice (an alert listing invoices, e.g. those without a supply date) leads to its page. */
function detailLink(detail: Alert['details'][number]): string | null {
  const invoices = invoicesOfIssue(detail)
  return invoices.length === 1 ? paths.invoice(invoices[0]!.id) : null
}

/** What to do about the alert, from the issues catalog when its code is known there. */
function actionOf(a: Alert): string | undefined {
  return explainIssue({ code: a.code, message: a.text.message, params: a.text.params }).action
}

const pending = ref<string | null>(null)
const errors = ref<Record<string, string>>({})

async function ack(alert: Alert) {
  pending.value = alert.id
  errors.value = { ...errors.value, [alert.id]: '' }
  const index = sorted.value.findIndex((a) => a.id === alert.id)
  try {
    const updated = await unwrap(api.POST('/api/v1/alerts/{id}/ack', { params: { path: { id: alert.id } } }))
    alerts.data.value = includeAcked.value
      ? (alerts.data.value ?? []).map((a) => (a.id === updated.id ? updated : a))
      : (alerts.data.value ?? []).filter((a) => a.id !== updated.id)
    toast(t('alerts.acked'))
    void refreshInbox()
    await nextTick()
    const buttons = document.querySelectorAll<HTMLElement>('[data-ack]')
    const next = buttons[Math.min(index, buttons.length - 1)]
    if (next) next.focus()
    else document.querySelector<HTMLElement>('[data-page-title]')?.focus()
  } catch (e) {
    errors.value = { ...errors.value, [alert.id]: errorMessage(e) }
  } finally {
    pending.value = null
  }
}
</script>

<template>
  <div>
    <PageHeader :title="t('common.nav.alerts')" />

    <label class="checkbox small filter">
      <input v-model="includeAcked" type="checkbox" />
      {{ t('alerts.includeAcked') }}
    </label>

    <AsyncState
      :loading="alerts.loading.value"
      :error="alerts.error.value"
      :has-data="!!alerts.data.value"
      :empty="sorted.length === 0"
      :skeleton-rows="4"
      @retry="alerts.reload"
    >
      <template #empty>
        <div class="panel">
          <EmptyState :title="t('alerts.emptyTitle')" :icon="BellOff">{{ t('alerts.emptyBody') }}</EmptyState>
        </div>
      </template>
      <ul class="panel rows">
        <li v-for="a in sorted" :id="`alert-${a.id}`" :key="a.id" class="alert" :class="{ acked: a.ackedAt }">
          <div class="alert-head">
            <StatusChip v-bind="severity[a.severity] ?? { label: a.severity, tone: 'neutral' }" />
            <span class="xs muted">{{ formatDateTime(a.createdAt) }}</span>
          </div>
          <p class="message">{{ serverText(a.text.message) }}</p>
          <ul v-if="a.details.length" class="details small secondary">
            <li v-for="(d, i) in a.details" :key="i">
              <RouterLink v-if="detailLink(d)" :to="detailLink(d)!">{{ serverText(d.message) }}</RouterLink>
              <template v-else>{{ serverText(d.message) }}</template>
            </li>
          </ul>
          <p v-if="actionOf(a)" class="small secondary">{{ actionOf(a) }}</p>
          <div class="row">
            <RouterLink v-if="subjectLink(a.subjectType, a.subjectId)" :to="subjectLink(a.subjectType, a.subjectId)!.to" class="btn btn-sm btn-ghost">
              {{ subjectLink(a.subjectType, a.subjectId)!.label }}
              <ArrowRight :size="14" aria-hidden="true" />
            </RouterLink>
            <button v-if="!a.ackedAt" type="button" data-ack class="btn btn-sm" :disabled="pending === a.id" @click="ack(a)">
              {{ pending === a.id ? t('alerts.acking') : t('alerts.ack') }}
            </button>
            <span v-else class="xs muted">{{ t('alerts.ackedAt', { date: formatDateTime(a.ackedAt) }) }}</span>
          </div>
          <p v-if="errors[a.id]" class="field-error" role="alert">{{ errors[a.id] }}</p>
        </li>
      </ul>
    </AsyncState>
  </div>
</template>

<style scoped>
.filter {
  margin-bottom: var(--s-3);
}

.alert {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
  padding: var(--s-4);
}

.alert.acked .message {
  color: var(--ink-2);
}

.alert-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
}

.message {
  font-weight: 500;
}

.details {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  padding-left: var(--s-4);
  list-style: disc;
}
</style>
