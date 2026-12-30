<script setup lang="ts">
import { ifMatch } from '@/api/etag'
import ReloadLatest from '@/components/ReloadLatest.vue'
import { computed, nextTick, onMounted, ref, useId, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import type { BankCategory, BankTransaction, Invoice } from '@/api/types'
import InfoTip from '@/components/InfoTip.vue'
import AmountInput from '@/components/form/AmountInput.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect from '@/components/form/FormSelect.vue'
import InvoicePick from '@/components/bank/InvoicePick.vue'
import StatusChip from '@/components/StatusChip.vue'
import PartnerPick from '@/components/partner/PartnerPick.vue'
import { t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { amountInput, formatMoney, hufMoney, moneyParts, parseAmount, toNumber } from '@/lib/format'
import { linkWarning } from '@/lib/invoiceLink'
import { bankCategory, taxType as taxTypeLabel, type TaxType } from '@/lib/labels'
import { partnerName } from '@/lib/partners'

const props = defineProps<{ tx: BankTransaction; invoices: Invoice[]; /** The page's bank rows: who else pays an invoice. */ rows: BankTransaction[] }>()
const emit = defineEmits<{ saved: [tx: BankTransaction]; cancel: []; /** The row changed since the list read it. */ reload: [] }>()

const credit = computed(() => (toNumber(props.tx.amount) ?? 0) > 0)
const category = ref<BankCategory | ''>(props.tx.category ?? '')
const taxType = ref<TaxType | ''>(props.tx.taxType ?? '')
const invoiceId = ref<string>(props.tx.invoiceId ?? '')
const explainedNetText = ref(amountInput(props.tx.explainedNetHuf))
const explanation = ref(props.tx.explanation ?? '')
const note = ref(props.tx.note ?? '')
const remember = ref(true)
/** The partner the row is with; `''` lets the server work it out (the invoice it pays, else its name). */
const link = props.tx.partnerLink
const partnerId = ref(link?.partnerId ?? '')
/** The chosen partner's name; empty, never its id, while a linked partner loads. */
const partnerLabel = ref<string | undefined>(link ? '' : undefined)
const linked = useResource(async () => (link ? unwrap(api.GET('/api/v1/partners/{id}', { params: { path: { id: link.partnerId } } })) : undefined))
watch(
  () => linked.data.value,
  (p) => {
    if (p && partnerId.value === p.id) partnerLabel.value = partnerName(p)
  },
)
const partnerChanged = computed(() => partnerId.value !== (link?.partnerId ?? ''))
/** Sent only when the owner chose: an automatic link stays automatic, so it follows a later invoice match. */
const chosenPartner = computed(() => {
  if (partnerFromInvoice.value) return null
  return partnerChanged.value || link?.basis === 'OWNER' ? partnerId.value || null : null
})
/** The name the bank prints for the other side: what a remembered category is known by without a partner. */
const rowName = props.tx.counterparty?.trim() || props.tx.description
/** What a ticked box stores: the category for the partner, and for a partner the owner chose, the row's name too (BankPartnerLinks.remember). */
const rememberLabel = computed(() => {
  if (partnerFromInvoice.value) {
    return invoicePartnerName.value ? t('partners.remember', { partner: invoicePartnerName.value }) : t('bank.editor.remember', { name: rowName })
  }
  const partner = partnerLabel.value
  if (!partnerId.value || !partner) return t('bank.editor.remember', { name: rowName })
  return chosenPartner.value && rowName ? t('partners.rememberWithName', { partner, name: rowName }) : t('partners.remember', { partner })
})
/** "HUF" in English, "Ft" in Hungarian, as amounts are shown elsewhere. */
const hufUnit = computed(() => moneyParts(0, 'HUF')?.unit ?? 'HUF')
const ids = {
  category: useId(),
  taxType: useId(),
  invoice: useId(),
  explainedNet: useId(),
  explanation: useId(),
  note: useId(),
  partner: useId(),
  partnerOverride: useId(),
  err: useId(),
}

// The editor opens from a row's button; put the keyboard where the decision is made.
onMounted(() => document.getElementById(ids.category)?.focus())

/**
 * Revenue and cashback are incoming money; expenses, fees and tax payments are outgoing, as the
 * server checks a remembered decision. The row's current category stays choosable either way.
 */
const INCOMING_ONLY: readonly BankCategory[] = ['REVENUE', 'CASHBACK']
const OUTGOING_ONLY: readonly BankCategory[] = ['BUSINESS_EXPENSE', 'BANK_FEE', 'TAX_PAYMENT']
const categories = computed(() =>
  (Object.keys(bankCategory) as BankCategory[])
    .filter(
      (c) =>
        c === props.tx.category ||
        (c !== 'UNKNOWN' && !(credit.value ? OUTGOING_ONLY : INCOMING_ONLY).includes(c)),
    )
    .map((c) => ({ value: c, label: bankCategory[c] })),
)
const taxTypes = computed(() => (Object.keys(taxTypeLabel) as TaxType[]).map((c) => ({ value: c, label: taxTypeLabel[c] })))

/** FormSelect works on strings; the typed refs take the chosen value back at this edge. */
const categoryModel = computed({ get: () => category.value, set: (v: string) => (category.value = v as BankCategory) })
const taxTypeModel = computed({ get: () => taxType.value, set: (v: string) => (taxType.value = v as TaxType) })

/** Revenue is paid by our outbound invoices; a business expense pays an inbound one. */
const invoiceDirection = computed(() => (category.value === 'REVENUE' ? 'OUTBOUND' : category.value === 'BUSINESS_EXPENSE' ? 'INBOUND' : null))
// An invoice of the other direction is not a choice any more; keeping it would send it unseen.
watch(invoiceDirection, () => (invoiceId.value = ''))

const linkedInvoice = computed(() => (invoiceDirection.value && invoiceId.value ? props.invoices.find((i) => i.id === invoiceId.value) : undefined))
/** The partner a linked invoice brings: the row takes it on save (BankPartnerLinks.choose), so nobody has to pick it. */
const invoicePartnerId = computed(() => linkedInvoice.value?.partnerLink?.partnerId)
const invoicePartner = useResource(async () => {
  const id = invoicePartnerId.value
  return id ? unwrap(api.GET('/api/v1/partners/{id}', { params: { path: { id } } })) : undefined
})
watch(invoicePartnerId, () => void invoicePartner.reload())
/** The partner's name; the name the invoice prints until the partner has loaded. */
const invoicePartnerName = computed(() => {
  const loaded = invoicePartner.data.value
  if (loaded && loaded.id === invoicePartnerId.value) return partnerName(loaded)
  const invoice = linkedInvoice.value
  return (invoice?.direction === 'OUTBOUND' ? invoice.customerName : invoice?.supplierName) ?? undefined
})
/**
 * The owner sets another partner than the invoice's on purpose; a saved choice like that opens as
 * it was left. Choosing another invoice gives the row the new invoice's partner again.
 */
const overridingInvoicePartner = ref(
  link?.basis === 'OWNER' && !!props.tx.invoiceId && link.partnerId !== props.invoices.find((i) => i.id === props.tx.invoiceId)?.partnerLink?.partnerId,
)
watch(invoiceId, (id) => {
  overridingInvoicePartner.value = false
  // The row's partner came from the invoice it paid: with another invoice or none, the save works it out again.
  if (link?.basis === 'INVOICE' && !partnerChanged.value && id !== (props.tx.invoiceId ?? '')) {
    partnerId.value = ''
    partnerLabel.value = ''
  }
})
const partnerFromInvoice = computed(() => !!invoicePartnerId.value && !overridingInvoicePartner.value)
function chooseOtherPartner() {
  overridingInvoicePartner.value = true
  partnerId.value = ''
  partnerLabel.value = undefined
  void nextTick(() => document.getElementById(ids.partner)?.focus())
}
function useInvoicePartner() {
  overridingInvoicePartner.value = false
  void nextTick(() => document.getElementById(ids.partnerOverride)?.focus())
}

/** What linking the chosen invoice does to its other payments, said before saving. */
const linkWarningText = computed(() => {
  const invoice = linkedInvoice.value
  const warning = invoice ? linkWarning(invoice, props.tx, props.rows) : null
  if (!warning) return null
  if (warning.kind === 'paid') return t('bank.editor.warning.paid')
  return t('bank.editor.warning.over', { payment: formatMoney(warning.payment, null, 'exact'), unpaid: formatMoney(warning.unpaid, null, 'exact') })
})

/** Revenue no invoice covers (e.g. an advance before the invoice) counts by the owner's explanation. */
const explainable = computed(() => category.value === 'REVENUE' && !invoiceId.value)

const save = useAction(async () => {
  if (!category.value) {
    document.getElementById(ids.category)?.focus()
    throw new Error(t('bank.editor.chooseCategory'))
  }
  if (category.value === 'TAX_PAYMENT' && !taxType.value) {
    document.getElementById(ids.taxType)?.focus()
    throw new Error(t('bank.editor.chooseTaxType'))
  }
  let explainedNet: number | null = null
  let explained: string | null = null
  if (explainable.value) {
    explainedNet = parseAmount(explainedNetText.value)
    explained = explanation.value.trim() || null
    if (Number.isNaN(explainedNet)) throw new Error(t('bank.editor.explainedNetInvalid'))
    if ((explainedNet === null) !== (explained === null)) throw new Error(t('bank.editor.explanationPair'))
  }
  const explainedNetHuf = explainedNet === null ? null : hufMoney(explainedNet)
  const tx = await unwrap(
    api.PATCH('/api/v1/bank-transactions/{id}', {
      params: { path: { id: props.tx.id }, header: ifMatch(props.tx.version) },
      body: {
        category: category.value,
        taxType: category.value === 'TAX_PAYMENT' && taxType.value ? taxType.value : null,
        invoiceId: invoiceDirection.value && invoiceId.value ? invoiceId.value : null,
        explainedNetHuf,
        explanation: explained,
        note: note.value.trim() || null,
        remember: remember.value,
        partnerId: chosenPartner.value,
      },
    }),
  )
  emit('saved', tx)
})
</script>

<template>
  <form class="editor" @submit.prevent="save.run()">
    <div class="form-grid">
      <FormField :id="ids.category" :label="t('bank.editor.category')" size="half" :describedby="save.error.value ? ids.err : undefined">
        <template #default="f">
          <FormSelect
            :id="f.id"
            v-model="categoryModel"
            :options="categories"
            :placeholder="t('bank.choose')"
            :invalid="!!save.error.value && !category"
            :describedby="f.describedby"
          />
        </template>
      </FormField>
      <FormField v-if="category === 'TAX_PAYMENT'" :id="ids.taxType" :label="t('bank.editor.taxType')" size="half" :describedby="save.error.value ? ids.err : undefined">
        <template #default="f">
          <FormSelect
            :id="f.id"
            v-model="taxTypeModel"
            :options="taxTypes"
            :placeholder="t('bank.choose')"
            :invalid="!!save.error.value && !taxType"
            :describedby="f.describedby"
          />
        </template>
      </FormField>
      <FormField v-if="invoiceDirection" :id="ids.invoice" :label="t('bank.editor.linkedInvoice')" size="full">
        <template #default="f">
          <InvoicePick :id="f.id" v-model="invoiceId" :tx="props.tx" :invoices="props.invoices" :direction="invoiceDirection" :describedby="f.describedby" />
        </template>
      </FormField>
      <p v-if="invoiceDirection && linkWarningText" class="notice notice-warning small link-warning" role="status">{{ linkWarningText }}</p>
      <template v-if="explainable">
        <FormField :id="ids.explainedNet" :label="t('bank.editor.explainedNet')" size="short">
          <template #badge>
            <InfoTip :text="t('bank.editor.explainInfo')" :label="t('common.moreInfo', { label: t('bank.editor.explainedNet') })" />
          </template>
          <template #default="f">
            <AmountInput :id="f.id" v-model="explainedNetText" :suffix="hufUnit" :describedby="f.describedby" />
          </template>
        </FormField>
        <FormField :id="ids.explanation" :label="t('bank.editor.explanation')" size="half">
          <template #default="f">
            <input :id="f.id" v-model="explanation" class="input" autocomplete="off" :aria-describedby="f.describedby" />
          </template>
        </FormField>
      </template>
      <div v-if="partnerFromInvoice" class="f-half from-invoice">
        <p class="small">{{ t('bank.editor.partnerFromInvoice', { partner: invoicePartnerName ?? '–' }) }}</p>
        <button :id="ids.partnerOverride" type="button" class="btn btn-sm btn-ghost" @click="chooseOtherPartner">{{ t('bank.editor.otherPartner') }}</button>
      </div>
      <FormField v-else :id="ids.partner" :label="t('partners.pick.label')" size="half" :hint="partnerId ? undefined : t('partners.pick.bankAutomatic')">
        <template v-if="link && !partnerChanged" #badge>
          <StatusChip :label="t(`partners.pick.bankLink.${link.basis}`)" :tone="link.basis === 'OWNER' ? 'accent' : 'neutral'" />
        </template>
        <template #default="f">
          <PartnerPick :id="f.id" v-model="partnerId" :selected-label="partnerLabel" :describedby="f.describedby" @select="(o) => (partnerLabel = o.label)" />
          <button v-if="invoicePartnerId && overridingInvoicePartner" type="button" class="btn btn-sm btn-ghost use-invoice-partner" @click="useInvoicePartner">
            {{ t('bank.editor.invoicePartner', { partner: invoicePartnerName ?? '–' }) }}
          </button>
        </template>
      </FormField>
      <FormField :id="ids.note" :label="t('bank.editor.note')" size="full">
        <template #default="f">
          <input :id="f.id" v-model="note" class="input" autocomplete="off" />
        </template>
      </FormField>
    </div>
    <label class="checkbox small">
      <input v-model="remember" type="checkbox" />
      {{ rememberLabel }}
    </label>
    <p v-if="save.error.value" :id="ids.err" class="field-error" role="alert">{{ save.error.value }}</p>
    <ReloadLatest v-if="save.stale.value" @reload="emit('reload')" />
    <div class="row">
      <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">{{ save.pending.value ? t('common.saving') : t('common.save') }}</button>
      <button type="button" class="btn btn-sm btn-ghost" @click="emit('cancel')">{{ t('common.cancel') }}</button>
    </div>
  </form>
</template>

<style scoped>
.editor {
  display: flex;
  flex-direction: column;
  gap: var(--s-3);
  padding: var(--s-3) var(--s-4) var(--s-4);
  background: var(--surface-2);
}

.from-invoice {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  justify-content: flex-end;
  gap: var(--s-1);
}

.use-invoice-partner {
  align-self: flex-start;
  margin-top: var(--s-1);
  text-align: left;
}
</style>
