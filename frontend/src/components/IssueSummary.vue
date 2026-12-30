<script setup lang="ts">
import { computed } from 'vue'
import { ChevronRight, CircleAlert, Info } from '@lucide/vue'
import type { Issue } from '@/api/types'
import { has, t, tn } from '@/i18n'
import { issueGroupLink, summarizeIssues, type IssueGroup } from '@/lib/issue-summary'
import { explainIssue } from '@/lib/labels'

/**
 * Issues folded to one line per code with a count ("3 invoices not confirmed yet"), each leading to
 * the items it is about when there is a page for them. For a card that only needs the gist; the
 * full list with explanations is `IssueList`.
 */
const props = defineProps<{ issues: Issue[] }>()

function wording(group: IssueGroup): string {
  const key = `issues.${group.code}.summary`
  if (has(key)) return tn(key, group.count)
  const title = explainIssue(group.first).title.replace(/\.$/, '')
  return group.count > 1 ? t('dashboard.issueCount', { title, count: group.count }) : title
}

const lines = computed(() => summarizeIssues(props.issues).map((group) => ({ group, text: wording(group), to: issueGroupLink(group) })))
</script>

<template>
  <ul class="issue-summary">
    <li v-for="line in lines" :key="line.group.code">
      <component :is="line.to ? 'RouterLink' : 'div'" :to="line.to ?? undefined" class="line" :class="{ link: !!line.to }">
        <CircleAlert v-if="line.group.blocking" :size="16" class="icon blocking" aria-hidden="true" />
        <Info v-else :size="16" class="icon" aria-hidden="true" />
        <span class="text">
          <span class="sr-only">{{ line.group.blocking ? t('common.blocking') : t('common.warning') }}: </span>{{ line.text }}
        </span>
        <ChevronRight v-if="line.to" :size="16" class="chevron" aria-hidden="true" />
      </component>
    </li>
  </ul>
</template>

<style scoped>
.issue-summary {
  display: flex;
  flex-direction: column;
  border-top: 1px solid var(--line);
}

.issue-summary li {
  list-style: none;
}

.line {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  min-height: var(--touch);
  padding: var(--s-1) 0;
  color: var(--ink);
  font-size: var(--t-sm);
  text-decoration: none;
}

.line.link:hover {
  color: var(--accent);
}

.line.link:focus-visible {
  outline-offset: 2px;
}

.text {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

.icon {
  flex-shrink: 0;
  color: var(--warning);
}

.icon.blocking {
  color: var(--danger);
}

.chevron {
  flex-shrink: 0;
  color: var(--ink-3);
}
</style>
