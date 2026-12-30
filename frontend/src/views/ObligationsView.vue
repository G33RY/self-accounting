<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { CalendarDays } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import type { UpcomingObligation } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import { t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { dateTile, daysUntil, formatDeadlineDay, formatPeriod, formatRelativeDay, serverText, todayIso, toNumber } from '@/lib/format'
import { filingState, notPrepared, obligationDone, obligationTitle, preparedHere, showsPayable } from '@/lib/labels'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

const showPast = ref(false)

function shift(months: number): string {
  const d = new Date()
  d.setMonth(d.getMonth() + months)
  return todayIso(d)
}

const obligations = useResource(() =>
  unwrap(api.GET('/api/v1/obligations', { params: { query: { from: shift(showPast.value ? -12 : -2), to: shift(12) } } })),
)
watch(showPast, () => void obligations.reload())

const today = todayIso()

const groups = computed(() => {
  const all = [...(obligations.data.value ?? [])].sort((a, b) => a.obligation.deadline.localeCompare(b.obligation.deadline))
  const overdue = all.filter((u) => daysUntil(u.obligation.deadline, today) < 0 && !obligationDone(u))
  const upcoming = all.filter((u) => daysUntil(u.obligation.deadline, today) >= 0)
  const past = all.filter((u) => daysUntil(u.obligation.deadline, today) < 0 && obligationDone(u)).reverse()
  return [
    { key: 'overdue', title: t('calendar.groups.overdue'), items: overdue },
    { key: 'upcoming', title: t('calendar.groups.upcoming'), items: upcoming },
    { key: 'past', title: t('calendar.groups.past'), items: past },
  ].filter((g) => g.items.length)
})

function tone(u: UpcomingObligation) {
  if (obligationDone(u)) return 'done'
  const days = daysUntil(u.obligation.deadline, today)
  if (days < 0) return 'danger'
  if (days <= 7) return 'warning'
  return 'neutral'
}

/** A return this app prepares is done by its filing; everything else the owner may mark done by hand. */
const markable = (u: UpcomingObligation) => !obligationDone(u) && !preparedHere(u.obligation.kind)
/** Only a mark made by hand can be taken back; `obligation.done.manual` is the server's stable key for it. */
const undoable = (u: UpcomingObligation) => u.doneReason?.key === 'obligation.done.manual'

/** The obligation whose "mark done" form is open, or whose last action failed. */
const active = ref<string | null>(null)
const marking = ref(false)
const reason = ref('')

async function openMark(u: UpcomingObligation) {
  active.value = u.key
  marking.value = true
  reason.value = ''
  mark.error.value = null
  await nextTick()
  document.getElementById(`done-reason-${u.key}`)?.focus()
}

function closeMark(u: UpcomingObligation) {
  marking.value = false
  void nextTick(() => document.getElementById(`done-btn-${u.key}`)?.focus())
}

const mark = useAction(async (u: UpcomingObligation) => {
  const text = reason.value.trim()
  if (!text) throw new Error(t('calendar.done.reasonRequired'))
  await unwrap(api.POST('/api/v1/obligations/done', { body: { key: u.key, reason: text } }))
  marking.value = false
  toast(t('calendar.done.marked'))
  await obligations.reload()
})

const undo = useAction(async (u: UpcomingObligation) => {
  active.value = u.key
  marking.value = false
  await unwrap(api.POST('/api/v1/obligations/undone', { body: { key: u.key } }))
  toast(t('calendar.done.undone'))
  await obligations.reload()
})
</script>

<template>
  <div>
    <PageHeader :title="t('common.nav.calendar')">
      {{ t('calendar.intro') }}
    </PageHeader>

    <label class="checkbox small filter">
      <input v-model="showPast" type="checkbox" />
      {{ t('calendar.showPast') }}
    </label>

    <AsyncState
      :loading="obligations.loading.value"
      :error="obligations.error.value"
      :has-data="!!obligations.data.value"
      :empty="groups.length === 0"
      :skeleton-rows="6"
      @retry="obligations.reload"
    >
      <template #empty>
        <div class="panel">
          <EmptyState :title="t('calendar.emptyTitle')" :icon="CalendarDays">
            {{ t('calendar.emptyBody') }}
            <template #action><RouterLink :to="paths.settings" class="btn btn-sm">{{ t('calendar.profile') }}</RouterLink></template>
          </EmptyState>
        </div>
      </template>

      <div class="stack-lg">
        <section v-for="g in groups" :key="g.key" :aria-labelledby="`g-${g.key}`">
          <h2 :id="`g-${g.key}`" class="group-title" :class="{ danger: g.key === 'overdue' }">{{ g.title }}</h2>
          <ul class="panel rows">
            <li v-for="u in g.items" :key="u.key">
              <component :is="u.filingId ? 'RouterLink' : 'div'" :to="u.filingId ? paths.filing(u.filingId) : undefined" class="row-link">
                <div class="tile" :class="`tile-${tone(u)}`">
                  <span class="tile-day num">{{ dateTile(u.obligation.deadline).day }}</span>
                  <span class="tile-month">{{ dateTile(u.obligation.deadline).month }}</span>
                </div>
                <div class="row-main">
                  <div class="row-title">{{ obligationTitle(u.obligation) }}</div>
                  <div class="row-meta">
                    {{ formatPeriod(u.obligation.period.start, u.obligation.period.end ?? u.obligation.period.start) }} ·
                    {{ obligationDone(u) ? formatRelativeDay(u.obligation.deadline, today) : formatDeadlineDay(u.obligation.deadline, today) }}
                  </div>
                  <p v-if="u.done && u.doneReason" class="xs secondary">{{ t('calendar.done.reason', { reason: serverText(u.doneReason.message) }) }}</p>
                  <template v-if="u.obligation.provisional">
                    <div class="tags">
                      <StatusChip :label="t('calendar.provisional')" tone="warning" />
                    </div>
                    <ul v-if="u.obligation.provisionalReasons.length" class="reasons xs secondary">
                      <li v-for="(r, i) in u.obligation.provisionalReasons" :key="i">{{ serverText(r.message) }}</li>
                    </ul>
                  </template>
                </div>
                <div class="row-end end">
                  <StatusChip v-if="u.filingState" v-bind="filingState[u.filingState]" />
                  <StatusChip v-else-if="u.done" :label="t('calendar.done.chip')" tone="success" />
                  <StatusChip v-else-if="notPrepared(u)" :label="t('calendar.notPrepared')" tone="neutral" />
                  <Money v-if="toNumber(u.payableHuf) && showsPayable(u.filingState)" :value="u.payableHuf" class="small" />
                </div>
              </component>
              <div v-if="markable(u) || undoable(u)" class="actions">
                <form
                  v-if="marking && active === u.key"
                  class="mark-form"
                  :aria-label="t('calendar.done.formLabel', { title: obligationTitle(u.obligation) })"
                  @submit.prevent="mark.run(u)"
                >
                  <div class="field">
                    <label :for="`done-reason-${u.key}`">{{ t('calendar.done.reasonLabel') }}</label>
                    <input
                      :id="`done-reason-${u.key}`"
                      v-model="reason"
                      class="input"
                      autocomplete="off"
                      required
                      :placeholder="t('calendar.done.reasonPlaceholder')"
                      :aria-invalid="!!mark.error.value"
                      :aria-describedby="mark.error.value ? `done-error-${u.key}` : undefined"
                    />
                  </div>
                  <div class="row">
                    <button type="submit" class="btn btn-primary btn-sm" :disabled="mark.pending.value">
                      {{ mark.pending.value ? t('common.saving') : t('calendar.done.save') }}
                    </button>
                    <button type="button" class="btn btn-sm btn-ghost" @click="closeMark(u)">{{ t('common.cancel') }}</button>
                  </div>
                  <p v-if="mark.error.value" :id="`done-error-${u.key}`" class="field-error" role="alert">{{ mark.error.value }}</p>
                </form>
                <button v-else-if="markable(u)" :id="`done-btn-${u.key}`" type="button" class="btn btn-sm btn-ghost" @click="openMark(u)">
                  {{ t('calendar.done.mark') }}
                </button>
                <button v-else type="button" class="btn btn-sm btn-ghost" :disabled="undo.pending.value" @click="undo.run(u)">
                  {{ undo.pending.value && active === u.key ? t('common.saving') : t('calendar.done.undo') }}
                </button>
                <p v-if="undo.error.value && active === u.key" class="field-error" role="alert">{{ undo.error.value }}</p>
              </div>
            </li>
          </ul>
        </section>
      </div>
    </AsyncState>
  </div>
</template>

<style scoped>
.filter {
  margin-bottom: var(--s-3);
}

.group-title {
  font-size: var(--t-sm);
  color: var(--ink-3);
  margin-bottom: var(--s-2);
}

.group-title.danger {
  color: var(--danger);
}

.tile {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  width: 3rem;
  height: 3rem;
  flex-shrink: 0;
  border-radius: var(--r-2);
  background: var(--surface-2);
  line-height: 1;
}

.tile-danger {
  background: var(--danger-soft);
  color: var(--danger-soft-ink);
}

.tile-warning {
  background: var(--warning-soft);
  color: var(--warning-soft-ink);
}

.tile-done {
  background: var(--success-soft);
  color: var(--success-soft-ink);
}

.tile-day {
  font-size: var(--t-md);
  font-weight: 650;
}

.tile-month {
  font-size: 0.625rem;
  text-transform: uppercase;
  letter-spacing: 0.05em;
  margin-top: 2px;
}

.tags {
  margin-top: var(--s-1);
}

.reasons {
  margin-top: var(--s-1);
  padding-left: var(--s-4);
  list-style: disc;
}

.actions {
  padding: 0 var(--s-4) var(--s-3);
}

.mark-form {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
}

.end {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--s-1);
}
</style>
