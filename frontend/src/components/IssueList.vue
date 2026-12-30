<script setup lang="ts">
import { computed } from 'vue'
import { ChevronDown, CircleAlert, Info } from '@lucide/vue'
import { invoicesOfIssue } from '@/api/review'
import type { Issue } from '@/api/types'
import { t } from '@/i18n'
import { serverText } from '@/lib/format'
import { explainIssue } from '@/lib/labels'
import { paths } from '@/lib/paths'

/** One line per problem, blocking first; what to do, the backend's detail and the invoices open on click. */
const props = defineProps<{ issues: Issue[] }>()

const sorted = computed(() =>
  [...props.issues]
    .sort((a, b) => Number(b.blocking) - Number(a.blocking))
    .map((issue) => {
      const explained = explainIssue(issue)
      const invoices = invoicesOfIssue(issue)
      // The server writes dates as ISO days ("2026-10-25"); the app writes them as the language does.
      const title = serverText(explained.title)
      const action = explained.action && serverText(explained.action)
      const detail = serverText(explained.detail)
      return { issue, invoices, title, action, detail, more: !!action || !!detail || invoices.length > 0 }
    }),
)
</script>

<template>
  <ul class="issues">
    <li v-for="(item, i) in sorted" :key="`${item.issue.code}-${i}`" :class="{ blocking: item.issue.blocking }">
      <details v-if="item.more">
        <summary class="line">
          <CircleAlert v-if="item.issue.blocking" :size="16" class="icon" aria-hidden="true" />
          <Info v-else :size="16" class="icon" aria-hidden="true" />
          <span class="title">
            <span class="sr-only">{{ item.issue.blocking ? t('common.blocking') : t('common.warning') }}: </span>{{ item.title }}
          </span>
          <ChevronDown :size="16" class="chevron" aria-hidden="true" />
        </summary>
        <div class="more stack-sm">
          <p v-if="item.action">{{ item.action }}</p>
          <p v-if="item.detail" class="detail break">{{ item.detail }}</p>
          <!-- An issue about specific invoices (e.g. AI-read ones nobody checked) links straight to each one's review page. -->
          <div v-if="item.invoices.length" class="invoices">
            <span class="xs secondary">{{ t('common.issueInvoices') }}:</span>
            <ul class="row">
              <li v-for="inv in item.invoices" :key="inv.id">
                <RouterLink :to="paths.invoice(inv.id)" class="small">
                  {{ inv.number ? t('common.invoiceRef', { number: inv.number }) : t('common.invoiceRefId') }}
                </RouterLink>
              </li>
            </ul>
          </div>
        </div>
      </details>
      <div v-else class="line">
        <CircleAlert v-if="item.issue.blocking" :size="16" class="icon" aria-hidden="true" />
        <Info v-else :size="16" class="icon" aria-hidden="true" />
        <span class="title">
          <span class="sr-only">{{ item.issue.blocking ? t('common.blocking') : t('common.warning') }}: </span>{{ item.title }}
        </span>
      </div>
    </li>
  </ul>
</template>

<style scoped>
.issues {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--line);
  border-radius: var(--r-2);
  background: var(--surface);
}

.issues > li {
  list-style: none;
  border-top: 1px solid var(--line);
}

.issues > li:first-child {
  border-top: 0;
}

.line {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  min-height: var(--touch);
  padding: var(--s-2) var(--s-3);
  font-size: var(--t-sm);
}

summary.line {
  cursor: pointer;
  list-style: none;
  border-radius: var(--r-2);
}

summary.line::-webkit-details-marker {
  display: none;
}

summary.line:hover {
  background: var(--surface-2);
}

summary.line:focus-visible {
  outline-offset: -2px;
}

.title {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

.icon {
  flex-shrink: 0;
  color: var(--warning);
}

.blocking .icon {
  color: var(--danger);
}

.chevron {
  flex-shrink: 0;
  color: var(--ink-3);
  transition: transform var(--dur) var(--ease-out);
}

details[open] .chevron {
  transform: rotate(180deg);
}

.more {
  /* Lines up with the title, past the 1rem icon. */
  padding: 0 var(--s-3) var(--s-3) calc(var(--s-3) + 1rem + var(--s-2));
  color: var(--ink-2);
  font-size: var(--t-sm);
}

.detail {
  font-size: var(--t-xs);
  color: var(--ink-3);
}

.invoices ul {
  gap: var(--s-1) var(--s-3);
}

.invoices li {
  list-style: none;
}

.invoices a {
  font-weight: 600;
}
</style>
