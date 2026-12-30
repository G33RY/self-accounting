<script setup lang="ts">
import ReloadLatest from '@/components/ReloadLatest.vue'
import { computed, nextTick, ref, useId } from 'vue'
import { CheckCheck, ListChecks, RotateCw, X } from '@lucide/vue'
import type { AcceptedProposal, Invoice, InvoiceProposal, ProposedField } from '@/api/types'
import { acceptProposal, reExtractInvoice } from '@/api/review'
import { t } from '@/i18n'
import { useAction } from '@/lib/async'
import { displayValue, fieldLabel, fromApiString } from '@/lib/invoice-form'

/**
 * "Read again": Claude reads the document once more, optionally with the owner's hint, and the
 * server keeps the answer as a proposal. A proposal is accepted once, saving the invoice: either the
 * ticked fields, or in full (the owner's and NAV's values stay). So nothing is accepted while the
 * form holds unsaved edits, which the saved invoice would overwrite.
 */
const props = defineProps<{ invoice: Invoice; dirty: boolean }>()
const emit = defineEmits<{ accepted: [result: AcceptedProposal]; close: []; /** The invoice changed since this panel read it. */ reload: [] }>()

const hint = ref('')
const proposal = ref<InvoiceProposal | null>(null)
const ticked = ref<Set<string>>(new Set())
const outcome = ref<AcceptedProposal | null>(null)
const tickError = ref<string | null>(null)
const resultHeading = ref<HTMLElement>()
const outcomeEl = ref<HTMLElement>()
const hintId = useId()

const run = useAction(async () => {
  outcome.value = null
  proposal.value = await reExtractInvoice(props.invoice.id, hint.value)
  // The fields accepting in full would change are ticked; the ones it keeps are left to the owner.
  ticked.value = new Set(proposal.value.changes.filter((c) => !c.kept).map((c) => c.field))
  await nextTick()
  resultHeading.value?.focus()
})

const accept = useAction(async (fields?: string[]) => {
  const p = proposal.value
  if (!p) return
  outcome.value = await acceptProposal(props.invoice, p.id, fields)
  emit('accepted', outcome.value)
  await nextTick()
  outcomeEl.value?.focus()
})

function acceptTicked() {
  tickError.value = ticked.value.size ? null : t('invoice.reExtract.noneTicked')
  if (!tickError.value) void accept.run([...ticked.value])
}

function toggle(field: string, on: boolean) {
  const next = new Set(ticked.value)
  if (on) next.add(field)
  else next.delete(field)
  ticked.value = next
  tickError.value = null
}

const currency = computed(() => props.invoice.currency)
const show = (c: ProposedField, value: string | null | undefined) => displayValue(c.field, fromApiString(c.field, value ?? null), currency.value)
const keptReason = (c: ProposedField) => (c.source === 'NAV' ? t('invoice.reExtract.keptNAV') : t('invoice.reExtract.keptOWNER'))
const names = (fields: string[]) => fields.map(fieldLabel).join(', ')
const closed = computed(() => !!outcome.value || !!proposal.value?.acceptedAt)
const busy = computed(() => accept.pending.value || run.pending.value)
</script>

<template>
  <section class="panel panel-pad stack reextract" aria-labelledby="reextract-title">
    <div class="row-between">
      <h2 id="reextract-title" tabindex="-1">{{ t('invoice.reExtract.title') }}</h2>
      <button type="button" class="btn btn-sm btn-ghost btn-icon" :aria-label="t('invoice.reExtract.close')" @click="emit('close')">
        <X :size="18" aria-hidden="true" />
      </button>
    </div>

    <p v-if="!invoice.documentId" class="small secondary">{{ t('invoice.reExtract.noDocument') }}</p>
    <form v-else class="stack-sm" @submit.prevent="run.run()">
      <p class="small secondary">{{ t('invoice.reExtract.help') }}</p>
      <div class="field">
        <label :for="hintId">{{ t('invoice.reExtract.hint') }}</label>
        <textarea :id="hintId" v-model="hint" class="textarea" rows="2" :placeholder="t('invoice.reExtract.hintPlaceholder')"></textarea>
      </div>
      <div>
        <button type="submit" class="btn" :disabled="busy">
          <RotateCw :size="16" :class="{ spin: run.pending.value }" aria-hidden="true" />
          {{ run.pending.value ? t('invoice.reExtract.running') : t('invoice.reExtract.submit') }}
        </button>
      </div>
      <p v-if="run.error.value" class="field-error" role="alert">{{ run.error.value }}</p>
    </form>

    <div v-if="proposal" class="stack-sm">
      <h3 ref="resultHeading" tabindex="-1">{{ t('invoice.reExtract.resultTitle') }}</h3>
      <p v-if="!proposal.changes.length" class="small secondary" role="status">{{ t('invoice.reExtract.noChanges') }}</p>
      <template v-else>
        <p v-if="!closed" class="small secondary">{{ t('invoice.reExtract.acceptHelp') }}</p>
        <div class="table-wrap">
          <table class="diff">
            <thead>
              <tr>
                <th v-if="!closed" scope="col">{{ t('invoice.reExtract.take') }}</th>
                <th scope="col">{{ t('invoice.reExtract.field') }}</th>
                <th scope="col">{{ t('invoice.reExtract.current') }}</th>
                <th scope="col">{{ t('invoice.reExtract.proposed') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="c in proposal.changes" :key="c.field" :class="{ off: !closed && !ticked.has(c.field) }">
                <td v-if="!closed" class="tick">
                  <input
                    type="checkbox"
                    :checked="ticked.has(c.field)"
                    :disabled="busy"
                    :aria-label="t('invoice.reExtract.takeField', { field: fieldLabel(c.field) })"
                    @change="toggle(c.field, ($event.target as HTMLInputElement).checked)"
                  />
                </td>
                <th scope="row">
                  {{ fieldLabel(c.field) }}
                  <span v-if="c.kept" class="xs muted kept">{{ t('invoice.reExtract.kept', { source: keptReason(c) }) }}</span>
                </th>
                <td class="was num">{{ show(c, c.current) }}</td>
                <td class="now num">{{ show(c, c.proposed) }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="!closed" class="stack-sm">
          <p v-if="dirty" class="notice notice-warning small">{{ t('invoice.reExtract.saveFirst') }}</p>
          <div class="row">
            <button type="button" class="btn" :disabled="busy || dirty" @click="acceptTicked">
              <ListChecks :size="16" aria-hidden="true" />
              {{ accept.pending.value ? t('invoice.reExtract.accepting') : t('invoice.reExtract.acceptSelected', { count: ticked.size }) }}
            </button>
            <button type="button" class="btn btn-primary" :disabled="busy || dirty" @click="accept.run()">
              <CheckCheck :size="16" aria-hidden="true" />
              {{ t('invoice.reExtract.acceptAll') }}
            </button>
          </div>
          <p v-if="tickError" class="field-error" role="alert">{{ tickError }}</p>
          <p v-if="accept.error.value" class="field-error" role="alert">{{ accept.error.value }}</p>
          <ReloadLatest v-if="accept.stale.value" @reload="emit('reload')" />
        </div>
      </template>

      <div v-if="outcome" ref="outcomeEl" class="notice notice-success small stack-sm" role="status" tabindex="-1">
        <p>{{ outcome.taken.length ? t('invoice.reExtract.done', { taken: names(outcome.taken) }) : t('invoice.reExtract.doneNone') }}</p>
        <p v-if="outcome.skipped.length">{{ t('invoice.reExtract.skipped', { skipped: names(outcome.skipped) }) }}</p>
      </div>
      <p v-else-if="proposal.acceptedAt" class="small secondary">{{ t('invoice.reExtract.alreadyAccepted') }}</p>
    </div>
  </section>
</template>

<style scoped>
.reextract {
  border-color: color-mix(in srgb, var(--accent) 40%, var(--line));
}

.diff th[scope='row'] {
  font-weight: 500;
}

.kept {
  display: block;
  font-weight: 400;
}

.tick {
  width: 1%;
}

.tick input {
  width: 1.25rem;
  height: 1.25rem;
}

.was {
  color: var(--ink-3);
}

.now {
  font-weight: 600;
}

.off .now {
  font-weight: 400;
  color: var(--ink-2);
}
</style>
