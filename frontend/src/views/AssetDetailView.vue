<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { assetHistory, deleteAsset, dismissLostLink, getAsset, patchAsset, removeAssetLine } from '@/api/assets'
import type { AssetView } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReloadLatest from '@/components/ReloadLatest.vue'
import StatusChip from '@/components/StatusChip.vue'
import AssetEditForm from '@/components/asset/AssetEditForm.vue'
import DateInput from '@/components/form/DateInput.vue'
import FormField from '@/components/form/FormField.vue'
import { locale, t } from '@/i18n'
import { statusTone, unknownVatText } from '@/lib/assets'
import { useAction, useResource } from '@/lib/async'
import { datePattern, isIsoDate } from '@/lib/date-input'
import { formatDate, formatDateTime, formatMonth, serverText } from '@/lib/format'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

/** One asset of the library: what it is made of, its VAT, its sale, and what the owner can do with it. */
const props = defineProps<{ id: string }>()
const router = useRouter()

const asset = useResource(() => getAsset(props.id))
const current = computed(() => asset.data.value)
const history = useResource(() => assetHistory(props.id))
const entries = computed(() => (history.data.value ?? []).slice().sort((a, b) => b.at.localeCompare(a.at)))

/** Which form is open; at most one at a time. */
const mode = ref<'edit' | 'dispose' | 'delete' | null>(null)
const disposedOn = ref('')
/** What is wrong with the typed disposal day, shown at the field. */
const disposedOnError = ref<string | null>(null)
/** The purchase line ("invoiceId-lineNo") whose taking off waits for the owner's yes. */
const takingOff = ref<string | null>(null)

function shown(updated: AssetView) {
  asset.data.value = updated
  mode.value = null
  void history.reload()
}

function disposalDayProblem(): string | null {
  if (!disposedOn.value) return t('assets.detail.disposedOnNeeded')
  return isIsoDate(disposedOn.value) ? null : t('assets.detail.disposedOnInvalid', { pattern: datePattern(locale.value) })
}

const dispose = useAction(async () => {
  disposedOnError.value = disposalDayProblem()
  if (disposedOnError.value) {
    document.getElementById('asset-disposed-on')?.focus()
    return
  }
  shown(await patchAsset(asset.data.value!, { disposed: true, disposedOn: disposedOn.value }))
  toast(t('assets.detail.disposedSaved'))
})
const undoDisposal = useAction(async () => {
  shown(await patchAsset(asset.data.value!, { disposed: false }))
  toast(t('assets.detail.undoneDisposal'))
})
const remove = useAction(async () => {
  await deleteAsset(props.id)
  toast(t('assets.detail.deleted'))
  // Back must not lead to the asset that is gone.
  await router.replace(paths.assets)
})
const takeOff = useAction(async (invoiceId: string, lineNo: number) => {
  shown(await removeAssetLine(props.id, invoiceId, lineNo))
  takingOff.value = null
  toast(t('assets.detail.takenOff'))
})
const dismiss = useAction(async (invoiceId: string) => {
  shown(await dismissLostLink(props.id, invoiceId))
  toast(t('assets.detail.dismissed'))
})

function open(next: 'edit' | 'dispose' | 'delete') {
  mode.value = mode.value === next ? null : next
  remove.error.value = null
  dispose.error.value = null
  disposedOnError.value = null
}
</script>

<template>
  <div class="stack">
    <PageHeader :title="asset.data.value?.name ?? t('common.routes.asset')" :back="paths.assets" :back-label="t('assets.detail.back')">
      <template v-if="asset.data.value" #actions>
        <div class="row" role="group" :aria-label="t('assets.detail.actions')">
          <button type="button" class="btn btn-sm" :aria-expanded="mode === 'edit'" @click="open('edit')">{{ t('assets.detail.edit') }}</button>
          <button v-if="asset.data.value.status === 'IN_USE'" type="button" class="btn btn-sm" :aria-expanded="mode === 'dispose'" @click="open('dispose')">
            {{ t('assets.detail.dispose') }}
          </button>
          <button
            v-else-if="asset.data.value.status === 'DISPOSED'"
            type="button"
            class="btn btn-sm"
            :disabled="undoDisposal.pending.value"
            @click="undoDisposal.run()"
          >
            {{ t('assets.detail.undoDisposal') }}
          </button>
          <button type="button" class="btn btn-sm btn-ghost" :aria-expanded="mode === 'delete'" @click="open('delete')">{{ t('assets.detail.delete') }}</button>
        </div>
      </template>
    </PageHeader>

    <AsyncState :loading="asset.loading.value" :error="asset.error.value" :has-data="!!asset.data.value" @retry="asset.reload">
      <div v-if="current" class="stack">
          <p v-if="undoDisposal.error.value" class="field-error" role="alert">{{ undoDisposal.error.value }}</p>
          <ReloadLatest v-if="undoDisposal.stale.value" @reload="asset.reload" />

          <section v-if="mode === 'delete'" class="notice notice-danger stack-sm" role="alertdialog" :aria-label="t('assets.detail.delete')">
            <p>{{ t('assets.detail.deleteAsk') }}</p>
            <p v-if="remove.error.value" class="field-error" role="alert">{{ remove.error.value }}</p>
            <div class="row">
              <button type="button" class="btn btn-sm btn-danger" :disabled="remove.pending.value" @click="remove.run()">{{ t('assets.detail.deleteYes') }}</button>
              <button type="button" class="btn btn-sm btn-ghost" @click="mode = null">{{ t('assets.detail.deleteNo') }}</button>
            </div>
          </section>

          <AssetEditForm v-if="mode === 'edit'" :asset="current" @saved="shown" @cancel="mode = null" @reload="asset.reload" />

          <form v-if="mode === 'dispose'" class="panel panel-pad stack" :aria-label="t('assets.detail.dispose')" @submit.prevent="dispose.run()">
            <h2 class="section-title">{{ t('assets.detail.dispose') }}</h2>
            <p class="small secondary">{{ t('assets.detail.disposeHint') }}</p>
            <div class="form-grid">
              <FormField id="asset-disposed-on" :label="t('assets.detail.disposedOn')" size="short" :error="disposedOnError ?? undefined">
                <template #default="f"><DateInput :id="f.id" v-model="disposedOn" :invalid="f.invalid" :describedby="f.describedby" /></template>
              </FormField>
            </div>
            <p v-if="dispose.error.value" class="field-error" role="alert">{{ dispose.error.value }}</p>
            <ReloadLatest v-if="dispose.stale.value" @reload="asset.reload" />
            <div class="row">
              <button type="submit" class="btn btn-primary btn-sm" :disabled="dispose.pending.value">{{ t('assets.detail.saveDisposal') }}</button>
              <button type="button" class="btn btn-sm btn-ghost" @click="mode = null">{{ t('assets.detail.cancel') }}</button>
            </div>
          </form>

          <section v-for="lost in current.lostLinks" :key="lost.invoiceId" class="notice notice-danger stack-sm" role="status">
            <p><strong>{{ t('assets.detail.lostTitle') }}</strong></p>
            <p>{{ t('assets.detail.lostBody', { number: lost.invoiceNumber ?? '—' }) }}</p>
            <div class="row">
              <RouterLink :to="paths.invoice(lost.invoiceId)" class="btn btn-sm">{{ t('assets.detail.openInvoice') }}</RouterLink>
              <button type="button" class="btn btn-sm btn-ghost" :disabled="dismiss.pending.value" @click="dismiss.run(lost.invoiceId)">{{ t('assets.detail.dismiss') }}</button>
            </div>
            <p v-if="dismiss.error.value" class="field-error" role="alert">{{ dismiss.error.value }}</p>
          </section>
          <p v-if="current.noLivePurchaseLine" class="notice notice-warning small" role="status">{{ t('assets.detail.noLiveLine') }}</p>

          <section class="panel panel-pad stack-sm">
            <h2 class="section-title">{{ t('assets.detail.facts') }}</h2>
            <dl class="kv small">
              <dt>{{ t('assets.detail.status') }}</dt>
              <dd><StatusChip :label="t(`assets.status.${current.status}`)" :tone="statusTone(current.status)" /></dd>
              <dt>{{ t('assets.detail.kind') }}</dt>
              <dd>{{ t(`assets.kind.${current.kind}`) }}</dd>
              <dt>{{ t('assets.detail.inUseFrom') }}</dt>
              <dd>{{ formatMonth(current.inUseFrom) }}</dd>
              <dt>{{ t('assets.detail.adjustableUntil') }}</dt>
              <dd>
                {{ formatMonth(current.adjustmentPeriodEnd) }}
                <span class="xs muted note">{{ t(`assets.detail.period${current.kind}`) }}</span>
              </dd>
              <template v-if="current.disposedOn">
                <dt>{{ t('assets.detail.disposedOn') }}</dt>
                <dd>{{ formatDate(current.disposedOn) }}</dd>
              </template>
              <dt>{{ t('assets.detail.deducted') }}</dt>
              <dd>
                <Money v-if="current.deductedVatHuf" :value="current.deductedVatHuf" class="strong" />
                <span v-else class="secondary">{{ unknownVatText(current.deductedVatUnknown ?? '') }}</span>
              </dd>
              <template v-if="current.sale">
                <dt>{{ t('assets.detail.sale') }}</dt>
                <dd>
                  {{ formatDate(current.sale.issueDate) }} ·
                  <RouterLink :to="paths.invoice(current.sale.invoiceId)">{{ current.sale.invoiceNumber ?? t('assets.detail.openInvoice') }}</RouterLink>
                  <span class="line-no">· {{ t('assets.detail.line', { n: current.sale.lineNo }) }}</span>
                  <span v-if="current.sale.partnerName" class="xs muted note">{{ current.sale.partnerName }}</span>
                </dd>
              </template>
            </dl>
          </section>

          <section class="panel panel-pad stack-sm">
            <h2 class="section-title">{{ t('assets.detail.purchases') }}</h2>
            <p class="small secondary">{{ t('assets.detail.purchasesIntro') }}</p>
            <ul class="rows">
              <li v-for="p in current.purchases" :key="`${p.invoiceId}-${p.lineNo}`" class="purchase">
                <div class="row-main">
                  <div class="row-title">
                    <RouterLink :to="paths.invoice(p.invoiceId)">{{ p.invoiceNumber ?? t('assets.detail.openInvoice') }}</RouterLink>
                    <span class="secondary line-no"> · {{ t('assets.detail.line', { n: p.lineNo }) }}</span>
                  </div>
                  <div class="row-meta">{{ [p.description, p.partnerName, formatDate(p.issueDate)].filter(Boolean).join(' · ') }}</div>
                </div>
                <div class="row-end end-stack">
                  <Money v-if="p.deductedVatHuf" :value="p.deductedVatHuf" />
                  <span v-else class="small secondary">{{ unknownVatText(p.deductedVatUnknown ?? '') }}</span>
                  <button
                    type="button"
                    class="btn btn-sm btn-ghost"
                    :aria-expanded="takingOff === `${p.invoiceId}-${p.lineNo}`"
                    :aria-label="t('assets.detail.takeOffLabel', { n: p.lineNo, number: p.invoiceNumber ?? '—' })"
                    @click="takingOff = takingOff === `${p.invoiceId}-${p.lineNo}` ? null : `${p.invoiceId}-${p.lineNo}`"
                  >
                    {{ t('assets.detail.takeOff') }}
                  </button>
                </div>
                <div
                  v-if="takingOff === `${p.invoiceId}-${p.lineNo}`"
                  class="notice notice-warning stack-sm take-off"
                  role="alertdialog"
                  :aria-label="t('assets.detail.takeOffLabel', { n: p.lineNo, number: p.invoiceNumber ?? '—' })"
                >
                  <p class="small">{{ t('assets.detail.takeOffAsk', { n: p.lineNo, number: p.invoiceNumber ?? '—' }) }}</p>
                  <div class="row">
                    <button type="button" class="btn btn-sm btn-danger" :disabled="takeOff.pending.value" @click="takeOff.run(p.invoiceId, p.lineNo)">
                      {{ t('assets.detail.takeOffYes') }}
                    </button>
                    <button type="button" class="btn btn-sm btn-ghost" @click="takingOff = null">{{ t('assets.detail.takeOffNo') }}</button>
                  </div>
                </div>
              </li>
            </ul>
            <p v-if="takeOff.error.value" class="field-error" role="alert">{{ takeOff.error.value }}</p>
            <ReloadLatest v-if="takeOff.stale.value" @reload="asset.reload" />
          </section>

          <section class="panel panel-pad stack-sm" data-history>
            <h2 class="section-title">{{ t('assets.detail.history') }}</h2>
            <AsyncState :loading="history.loading.value" :error="history.error.value" :has-data="!!history.data.value" :empty="!entries.length" @retry="history.reload">
              <ol class="history">
                <li v-for="e in entries" :key="e.id">
                  <p class="row-between">
                    <strong>{{ serverText(e.actionLabel.message) }}</strong>
                    <span class="xs muted">{{ t('assets.detail.by', { actor: serverText(e.actorLabel.message), time: formatDateTime(e.at) }) }}</span>
                  </p>
                  <ul v-if="e.detailLines.length" class="small details">
                    <li v-for="(line, i) in e.detailLines" :key="i">{{ serverText(line.text.message) }}</li>
                  </ul>
                </li>
              </ol>
              <template #empty>
                <p class="small secondary">{{ t('assets.detail.historyEmpty') }}</p>
              </template>
            </AsyncState>
          </section>
      </div>
    </AsyncState>
  </div>
</template>

<style scoped>
/* "line 1" never splits over two lines on a phone. */
.line-no {
  white-space: nowrap;
}

.note {
  display: block;
}

.end-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--s-1);
}

.purchase {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-3);
  justify-content: space-between;
  padding: var(--s-3) 0;
}

.take-off {
  flex-basis: 100%;
}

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

.details {
  margin: var(--s-1) 0 0;
  padding-left: var(--s-4);
}
</style>
