<script setup lang="ts">
import { computed, reactive, ref, useId, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { CapitalAssetAdjustmentKind, CapitalAssetAnswer, CapitalAssetQuestion } from '@/api/types'
import Money from '@/components/Money.vue'
import ReloadLatest from '@/components/ReloadLatest.vue'
import AmountInput from '@/components/form/AmountInput.vue'
import FormField from '@/components/form/FormField.vue'
import { locale, t } from '@/i18n'
import { unknownVatText } from '@/lib/assets'
import { useAction } from '@/lib/async'
import { amountInput, formatDateInSentence, formatHuf, formatMonthInSentence, hufMoney, parseAmount } from '@/lib/format'
import { startJob } from '@/lib/jobs'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

/**
 * One capital asset question of a VAT return: leaving the VAT scheme, or selling an asset inside its adjustment period.
 * The owner answers with no adjustment, VAT to pay back (row 35: base and tax) or a further deduction (row 75: tax);
 * the app never works the amount out. Saving recalculates the returns.
 */
const props = defineProps<{ question: CapitalAssetQuestion }>()
const emit = defineEmits<{ answered: []; reload: [] }>()

const KINDS: CapitalAssetAdjustmentKind[] = ['NONE', 'PAYABLE', 'EXTRA_DEDUCTION']
const id = useId()
const q = computed(() => props.question)
const editing = ref(!q.value.answer)
const form = reactive<{ adjustment: CapitalAssetAdjustmentKind | ''; base: string; tax: string }>({ adjustment: '', base: '', tax: '' })
const errors = reactive<{ adjustment?: string; base?: string; tax?: string }>({})
watch(
  () => form.adjustment,
  () => (errors.adjustment = undefined),
)

/** Changing an answer starts from the one given, so one figure can be corrected without typing the rest again. */
function change() {
  const given = q.value.answer
  Object.assign(form, { adjustment: given?.adjustment ?? '', base: amountInput(given?.baseHuf ?? null), tax: amountInput(given?.taxHuf ?? null) })
  editing.value = true
}

const prompt = computed(() => {
  const asset = q.value.asset
  if (q.value.kind === 'ASSET_SALE' && asset) {
    return t('assets.questions.assetSale', { asset: asset.name, kind: t(`assets.kind.${asset.kind}`), month: formatMonthInSentence(asset.inUseFrom) })
  }
  return t('assets.questions.schemeExit', { date: formatDateInSentence(q.value.schemeExitDate) })
})

function answerText(answer: CapitalAssetAnswer): string {
  const label = t(`assets.questions.${answer.adjustment}`)
  if (answer.adjustment === 'PAYABLE' && answer.baseHuf && answer.taxHuf) {
    return `${label}: ${t('assets.questions.base')} ${formatHuf(answer.baseHuf)}, ${t('assets.questions.tax')} ${formatHuf(answer.taxHuf)}`
  }
  if (answer.adjustment === 'EXTRA_DEDUCTION' && answer.taxHuf) return `${label}: ${formatHuf(answer.taxHuf)}`
  return label
}

/** The asset a purchase line is in; the question's own asset is already named above, so it is "this asset". */
function purchaseAsset(p: CapitalAssetQuestion['purchases'][number]): string {
  if (!p.assetId) return t('assets.questions.inNoAsset')
  return p.assetId === q.value.asset?.id ? t('assets.questions.thisAsset') : (p.assetName ?? t('assets.questions.inNoAsset'))
}

/** A whole forint amount above 0, or the message that says how to fix it. */
function positive(text: string): number | string {
  const value = parseAmount(text, locale.value)
  return value !== null && Number.isInteger(value) && value > 0 ? value : t('assets.questions.amountNeeded')
}

function body(): CapitalAssetAnswer | null {
  errors.adjustment = errors.base = errors.tax = undefined
  if (!form.adjustment) {
    errors.adjustment = t('assets.questions.choose')
    return null
  }
  if (form.adjustment === 'NONE') return { adjustment: 'NONE' }
  const tax = positive(form.tax)
  if (typeof tax === 'string') errors.tax = tax
  if (form.adjustment === 'EXTRA_DEDUCTION') return typeof tax === 'number' ? { adjustment: 'EXTRA_DEDUCTION', taxHuf: hufMoney(tax) } : null
  const base = positive(form.base)
  if (typeof base === 'string') errors.base = base
  return typeof base === 'number' && typeof tax === 'number' ? { adjustment: 'PAYABLE', baseHuf: hufMoney(base), taxHuf: hufMoney(tax) } : null
}

function put(answer: CapitalAssetAnswer) {
  const header = ifMatch(q.value.version)
  const { asset, sale } = q.value
  if (q.value.kind === 'ASSET_SALE' && asset && sale) {
    return unwrap(
      api.PUT('/api/v1/filings/capital-asset-adjustments/sales/{assetId}/{saleInvoiceId}', {
        params: { path: { assetId: asset.id, saleInvoiceId: sale.invoiceId }, header },
        body: answer,
      }),
    )
  }
  return unwrap(api.PUT('/api/v1/filings/capital-asset-adjustments/{exitDate}', { params: { path: { exitDate: q.value.schemeExitDate ?? '' }, header }, body: answer }))
}

const save = useAction(async () => {
  const answer = body()
  if (!answer) {
    document.querySelector<HTMLElement>(`[data-question="${id}"] [aria-invalid="true"]`)?.focus()
    return
  }
  await put(answer)
  await startJob(api.POST('/api/v1/filings/refresh'))
  toast(t('assets.questions.saved'))
  editing.value = false
  emit('answered')
})
</script>

<template>
  <article class="question stack-sm" :data-question="id">
    <p class="strong">{{ prompt }}</p>
    <p v-if="q.sale" class="small">
      <RouterLink :to="paths.invoice(q.sale.invoiceId)">{{ t('assets.questions.saleLine', { number: q.sale.invoiceNumber ?? '—', n: q.sale.lineNo }) }}</RouterLink>
      · {{ formatDateInSentence(q.sale.taxPoint) }}
    </p>

    <div class="stack-sm">
      <p class="small secondary">{{ t('assets.questions.purchases') }}</p>
      <ul v-if="q.purchases.length" class="purchases small">
        <li v-for="p in q.purchases" :key="`${p.invoiceId}-${p.lineNo}`">
          <span>
            <RouterLink :to="paths.invoice(p.invoiceId)">{{ p.invoiceNumber ?? t('assets.detail.openInvoice') }}</RouterLink>
            · {{ t('assets.detail.line', { n: p.lineNo }) }} ·
            <span :class="{ muted: !p.assetName }">{{ purchaseAsset(p) }}</span>
          </span>
          <Money v-if="p.deductedVatHuf" :value="p.deductedVatHuf" />
          <span v-else class="secondary">{{ unknownVatText(p.deductedVatUnknown ?? '') }}</span>
        </li>
      </ul>
      <p v-else class="small muted">{{ t('assets.questions.noPurchases') }}</p>
    </div>

    <p v-if="q.previousAnswer" class="notice notice-warning small" role="status">{{ t('assets.questions.previous', { answer: answerText(q.previousAnswer) }) }}</p>

    <div v-if="q.answer && !editing" class="row-between">
      <p class="small">{{ t('assets.questions.answered', { answer: answerText(q.answer) }) }}</p>
      <button type="button" class="btn btn-sm" @click="change">{{ t('assets.questions.change') }}</button>
    </div>

    <form v-else class="stack-sm" novalidate @submit.prevent="save.run()">
      <fieldset class="stack-sm" :aria-invalid="!!errors.adjustment || undefined" :aria-describedby="errors.adjustment ? `${id}-adjustment-error` : undefined">
        <legend class="small strong">{{ t('assets.questions.answer') }}</legend>
        <label v-for="k in KINDS" :key="k" class="checkbox small">
          <input v-model="form.adjustment" type="radio" :name="`${id}-adjustment`" :value="k" />
          {{ t(`assets.questions.${k}`) }}
        </label>
        <p v-if="errors.adjustment" :id="`${id}-adjustment-error`" class="field-error">{{ errors.adjustment }}</p>
      </fieldset>
      <div v-if="form.adjustment === 'PAYABLE' || form.adjustment === 'EXTRA_DEDUCTION'" class="form-grid">
        <FormField v-if="form.adjustment === 'PAYABLE'" :id="`${id}-base`" :label="t('assets.questions.base')" size="half" :error="errors.base">
          <template #default="f"><AmountInput :id="f.id" v-model="form.base" :suffix="t('assets.questions.unit')" :describedby="f.describedby" :invalid="f.invalid" /></template>
        </FormField>
        <FormField :id="`${id}-tax`" :label="t('assets.questions.tax')" size="half" :error="errors.tax">
          <template #default="f"><AmountInput :id="f.id" v-model="form.tax" :suffix="t('assets.questions.unit')" :describedby="f.describedby" :invalid="f.invalid" /></template>
        </FormField>
      </div>
      <p v-if="save.error.value" class="field-error" role="alert">{{ save.error.value }}</p>
      <ReloadLatest v-if="save.stale.value" @reload="emit('reload')" />
      <div class="row">
        <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">
          {{ save.pending.value ? t('assets.questions.saving') : t('assets.questions.save') }}
        </button>
        <button v-if="q.answer" type="button" class="btn btn-sm btn-ghost" @click="editing = false">{{ t('assets.questions.cancel') }}</button>
      </div>
    </form>
  </article>
</template>

<style scoped>
.question + .question {
  padding-top: var(--s-3);
  border-top: 1px solid var(--line);
}

.purchases {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  padding: 0;
}

.purchases > li {
  display: flex;
  justify-content: space-between;
  gap: var(--s-3);
  list-style: none;
}
</style>
