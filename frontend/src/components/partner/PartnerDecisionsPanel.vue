<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { BankCategory, DecisionField, PartnerDetail, VatTreatment } from '@/api/types'
import ReloadLatest from '@/components/ReloadLatest.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect, { type SelectOption } from '@/components/form/FormSelect.vue'
import { t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { formatDate } from '@/lib/format'
import { bankCategory, vatTreatment } from '@/lib/labels'
import { toast } from '@/lib/toast'

/**
 * The owner's decisions about a partner (design §9.2), each with who set it and when. Saving sends the
 * changed fields only (a cleared one as null); open invoices and bank rows are sorted again on the server.
 */
const props = defineProps<{ partner: PartnerDetail }>()
const emit = defineEmits<{ saved: [partner: PartnerDetail]; reload: [] }>()

/** The decisions chosen from a list or typed; DUE_ON_ISSUE is a tick box of its own, set or not decided. */
type ListedField = Exclude<DecisionField, 'DUE_ON_ISSUE'>
const FIELDS: ListedField[] = ['VAT_TREATMENT_INBOUND', 'VAT_TREATMENT_OUTBOUND', 'SUPPLY_KIND', 'DEDUCTIBLE_SHARE', 'BANK_CATEGORY', 'REVENUE_IN_FULL']
const SUPPLY_KINDS = ['SERVICE', 'GOODS', 'UNKNOWN'] as const

const reference = useResource(() => unwrap(api.GET('/api/v1/reference')))

/** The value as the form holds it: enum names as they are, the deductible share as a percentage. */
function toForm(field: DecisionField, value: string | undefined): string {
  if (value === undefined) return ''
  if (field === 'DEDUCTIBLE_SHARE') return String(Math.round(Number(value) * 10000) / 100)
  return value
}

function fromForm(field: DecisionField, text: string): string | null {
  const value = text.trim()
  if (!value) return null
  if (field === 'DEDUCTIBLE_SHARE') return String(Number(value.replace(',', '.')) / 100)
  return value
}

const stored = computed(() => Object.fromEntries(props.partner.decisions.map((d) => [d.field, d])))
const form = reactive<Record<ListedField, string>>({} as Record<ListedField, string>)
/** The owner's statement that this supplier's invoices fall due on their issue date: set (`true`) or not decided, never `false`. */
const dueOnIssue = ref(false)
function reset() {
  for (const f of FIELDS) form[f] = toForm(f, stored.value[f]?.value)
  dueOnIssue.value = stored.value.DUE_ON_ISSUE?.value === 'true'
}
watch(() => props.partner, reset, { immediate: true })

const notSet = computed<SelectOption>(() => ({ value: '', label: t('partners.decisions.notSet') }))
const options = computed<Record<Exclude<ListedField, 'DEDUCTIBLE_SHARE'>, SelectOption[]>>(() => {
  const treatments = (direction: 'INBOUND' | 'OUTBOUND') =>
    (reference.data.value?.vatTreatments[direction] ?? []).map((k: VatTreatment) => ({ value: k, label: vatTreatment[k].label, hint: vatTreatment[k].hint }))
  return {
    VAT_TREATMENT_INBOUND: [notSet.value, ...treatments('INBOUND')],
    VAT_TREATMENT_OUTBOUND: [notSet.value, ...treatments('OUTBOUND')],
    SUPPLY_KIND: [notSet.value, ...SUPPLY_KINDS.map((k) => ({ value: k, label: t(`partners.supplyKind.${k}`) }))],
    BANK_CATEGORY: [
      notSet.value,
      ...(Object.keys(bankCategory) as BankCategory[]).filter((c) => c !== 'UNKNOWN').map((c) => ({ value: c, label: bankCategory[c] })),
    ],
    REVENUE_IN_FULL: [notSet.value, { value: 'true', label: t('partners.revenueInFull.true') }, { value: 'false', label: t('partners.revenueInFull.false') }],
  }
})

function decidedBy(field: DecisionField): string | null {
  const d = stored.value[field]
  if (!d) return null
  const who = d.decidedBy.startsWith('seed') ? t('partners.decisions.seed') : t('partners.decisions.you')
  return t('partners.decisions.decidedBy', { who, date: formatDate(d.decidedAt.slice(0, 10)) })
}

const percentInvalid = computed(() => {
  const v = form.DEDUCTIBLE_SHARE.trim()
  if (!v) return false
  const n = Number(v.replace(',', '.'))
  return !Number.isFinite(n) || n < 0 || n > 100
})

const save = useAction(async () => {
  if (percentInvalid.value) {
    document.getElementById('decision-DEDUCTIBLE_SHARE')?.focus()
    throw new Error(t('partners.decisions.percentInvalid'))
  }
  const changes: Partial<Record<DecisionField, string | null>> = {}
  for (const f of FIELDS) {
    const value = fromForm(f, form[f])
    const before = stored.value[f]?.value ?? null
    const same = f === 'DEDUCTIBLE_SHARE' && value !== null && before !== null ? Number(value) === Number(before) : value === before
    if (!same) changes[f] = value
  }
  if (dueOnIssue.value !== (stored.value.DUE_ON_ISSUE?.value === 'true')) changes.DUE_ON_ISSUE = dueOnIssue.value ? 'true' : null
  if (!Object.keys(changes).length) {
    toast(t('partners.decisions.nothing'))
    return
  }
  const updated = await unwrap(
    api.PUT('/api/v1/partners/{id}/decisions', {
      params: { path: { id: props.partner.id }, header: ifMatch(props.partner.version) },
      body: { decisions: changes },
    }),
  )
  toast(t('partners.decisions.saved'))
  emit('saved', updated)
})
</script>

<template>
  <form class="stack" @submit.prevent="save.run()">
    <p class="small secondary">{{ t('partners.decisions.intro') }}</p>
    <div class="form-grid">
      <template v-for="field in FIELDS" :key="field">
        <FormField
          v-if="field === 'DEDUCTIBLE_SHARE'"
          :id="`decision-${field}`"
          :label="t('partners.decisions.deductiblePercent')"
          :hint="decidedBy(field) ?? undefined"
          :error="percentInvalid ? t('partners.decisions.percentInvalid') : undefined"
          size="half"
        >
          <template #default="f">
            <input :id="f.id" v-model="form[field]" class="input" inputmode="decimal" autocomplete="off" :aria-describedby="f.describedby" :aria-invalid="f.invalid" />
          </template>
        </FormField>
        <FormField v-else :id="`decision-${field}`" :label="t(`partners.decisionField.${field}`)" :hint="decidedBy(field) ?? undefined" size="half">
          <template #default="f">
            <FormSelect :id="f.id" v-model="form[field]" :options="options[field]" :describedby="f.describedby" />
          </template>
        </FormField>
      </template>
    </div>
    <div class="stack-sm">
      <label class="checkbox" for="decision-DUE_ON_ISSUE">
        <input id="decision-DUE_ON_ISSUE" v-model="dueOnIssue" type="checkbox" aria-describedby="decision-DUE_ON_ISSUE-hint" />
        {{ t('partners.decisions.dueOnIssue.label') }}
      </label>
      <p id="decision-DUE_ON_ISSUE-hint" class="hint">
        {{ t('partners.decisions.dueOnIssue.help') }}
        <template v-if="decidedBy('DUE_ON_ISSUE')"> {{ decidedBy('DUE_ON_ISSUE') }}</template>
      </p>
    </div>
    <p v-if="save.error.value" class="field-error" role="alert">{{ save.error.value }}</p>
    <ReloadLatest v-if="save.stale.value" @reload="emit('reload')" />
    <div class="row">
      <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">{{ save.pending.value ? t('partners.decisions.saving') : t('partners.decisions.save') }}</button>
    </div>
  </form>
</template>
