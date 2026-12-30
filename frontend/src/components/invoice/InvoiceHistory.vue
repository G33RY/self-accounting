<script setup lang="ts">
import { computed, watch } from 'vue'
import { ArrowRight } from '@lucide/vue'
import { auditChanges, invoiceHistory } from '@/api/review'
import AsyncState from '@/components/AsyncState.vue'
import { has, t } from '@/i18n'
import { useResource } from '@/lib/async'
import { formatDateTime, serverText } from '@/lib/format'
import { displayValue, fieldLabel } from '@/lib/invoice-form'

/** The invoice's audit trail, newest first, with each changed field as before → after. */
const props = defineProps<{ invoiceId: string; currency: string | null | undefined; refreshKey: number }>()

const history = useResource(() => invoiceHistory(props.invoiceId))
watch(() => [props.invoiceId, props.refreshKey], () => void history.reload())

const entries = computed(() =>
  (history.data.value ?? [])
    .slice()
    .sort((a, b) => b.at.localeCompare(a.at))
    .map((e) => {
      const { changes } = auditChanges(e.details)
      const key = `invoice.history.actions.${e.action}`
      return {
        entry: e,
        title: has(key) ? t(key) : serverText(e.actionLabel.message),
        changes,
        // Worded by the server in the reader's language: a reason the app wrote is stored as a catalog text.
        reason: e.detailLines.find((line) => line.detail === 'reason')?.text.message ?? null,
      }
    }),
)
</script>

<template>
  <AsyncState :loading="history.loading.value" :error="history.error.value" :has-data="!!history.data.value" :empty="!entries.length" @retry="history.reload">
    <ol class="history">
      <li v-for="{ entry, title, changes, reason } in entries" :key="entry.id">
        <p class="row-between">
          <strong>{{ title }}</strong>
          <span class="xs muted">{{ t('invoice.history.by', { actor: serverText(entry.actorLabel.message), time: formatDateTime(entry.at) }) }}</span>
        </p>
        <ul v-if="changes.length" class="changes small">
          <li v-for="c in changes" :key="c.field">
            <span class="secondary">{{ fieldLabel(c.field) }}:</span>
            <template v-if="c.hasValues">
              <span class="num before">{{ displayValue(c.field, c.before ?? null, currency) }}</span>
              <ArrowRight :size="14" aria-hidden="true" />
              <span class="sr-only">→</span>
              <span class="num after">{{ displayValue(c.field, c.after ?? null, currency) }}</span>
            </template>
            <span v-else class="muted">{{ t('invoice.history.noValues') }}</span>
          </li>
        </ul>
        <p v-if="reason" class="small">{{ serverText(reason) }}</p>
      </li>
    </ol>
    <template #empty>
      <p class="small secondary">{{ t('invoice.history.empty') }}</p>
    </template>
  </AsyncState>
</template>

<style scoped>
.history {
  display: flex;
  flex-direction: column;
  gap: var(--s-3);
}

.history > li {
  list-style: none;
  padding-bottom: var(--s-3);
  border-bottom: 1px solid var(--line);
}

.history > li:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}

.changes {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  margin-top: var(--s-1);
}

.changes li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--s-1);
  list-style: none;
}

.before {
  color: var(--ink-3);
}

.after {
  font-weight: 600;
}
</style>
