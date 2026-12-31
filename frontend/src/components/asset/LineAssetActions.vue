<script setup lang="ts">
import { computed, nextTick, reactive, ref } from 'vue'
import { Package } from '@lucide/vue'
import { addAssetLine, createAsset } from '@/api/assets'
import type { AssetKind, AssetView, InvoiceLine } from '@/api/types'
import StatusChip from '@/components/StatusChip.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect from '@/components/form/FormSelect.vue'
import MonthInput from '@/components/form/MonthInput.vue'
import { t } from '@/i18n'
import { useAction } from '@/lib/async'
import { formatMonth } from '@/lib/format'
import type { LineLinks } from '@/lib/invoice-form'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

/**
 * A saved invoice line's place in the asset library. A purchase line is in an asset (a chip linking to it), marked
 * "not an asset", or neither: then it can become an asset or join one in use. A sale line names the asset it sells.
 * The actions save at once, so they wait while the invoice form has unsaved changes.
 */
const props = defineProps<{
  invoiceId: string
  /** The saved line; null for a line the owner added and has not saved yet. */
  line: InvoiceLine | null
  purchase: boolean
  /** Prefills the first month of use: the month the invoice delivered, as yyyy-MM. */
  purchaseMonth: string
  assets: AssetView[]
  disabled: boolean
  saveLinks: (links: Partial<LineLinks>) => Promise<void>
}>()
const emit = defineEmits<{ created: [asset: AssetView] }>()

const KINDS: AssetKind[] = ['ASSET', 'PROPERTY']
const NEW = ''
const n = computed(() => props.line?.lineNo ?? 0)
const ids = computed(() => ({ target: `asset-target-${n.value}`, kind: `asset-kind-${n.value}`, name: `asset-name-${n.value}`, month: `asset-month-${n.value}` }))

/** The asset just made of or joined by this line, shown until the reloaded invoice names it. */
const joined = ref<AssetView | null>(null)
const inAsset = computed(() => props.assets.find((a) => a.id === props.line?.assetId) ?? joined.value)
const inUse = computed(() => props.assets.filter((a) => a.status === 'IN_USE'))
const kinds = computed(() => KINDS.map((k) => ({ value: k, label: t(`assets.kind.${k}`) })))
const targets = computed(() => [{ value: NEW, label: t('assets.line.newAsset') }, ...inUse.value.map((a) => ({ value: a.id, label: a.name }))])
const sellable = computed(() => [
  { value: NEW, label: t('assets.line.sellsNone') },
  ...props.assets.filter((a) => a.status === 'IN_USE' || a.id === props.line?.soldAssetId).map((a) => ({ value: a.id, label: a.name })),
])

const formOpen = ref(false)
const formEl = ref<HTMLFormElement | null>(null)
const form = reactive({ target: NEW, kind: 'ASSET', name: '', inUseFrom: '' })
/** An asset in use the line joins: an upgrade, counted from that asset's first month of use. */
const upgradeOf = computed(() => (form.target === NEW ? null : (inUse.value.find((a) => a.id === form.target) ?? null)))
/** Only a blocked action waits for a save: a line already in an asset has none. */
const blocked = computed(() => !!props.line && props.disabled && !(props.purchase && inAsset.value))

async function openForm() {
  Object.assign(form, { target: NEW, kind: 'ASSET', name: props.line?.description ?? '', inUseFrom: props.purchaseMonth })
  create.error.value = null
  formOpen.value = true
  await nextTick()
  // Mid-screen, clear of the invoice page's sticky Save bar at the bottom.
  formEl.value?.scrollIntoView?.({ block: 'center' })
  document.getElementById(ids.value.target)?.focus({ preventScroll: true })
}

const create = useAction(async () => {
  const line = props.line!
  if (form.target !== NEW) {
    const asset = await addAssetLine(form.target, props.invoiceId, line.lineNo)
    toast(t('assets.line.added'))
    joined.value = asset
    formOpen.value = false
    emit('created', asset)
    return
  }
  if (!form.inUseFrom) throw new Error(t('assets.month.invalid'))
  const asset = await createAsset({ invoiceId: props.invoiceId, lineNo: line.lineNo, kind: form.kind as AssetKind, name: form.name, inUseFrom: form.inUseFrom })
  toast(t('assets.line.created'))
  joined.value = asset
  formOpen.value = false
  emit('created', asset)
})

const link = useAction(async (links: Partial<LineLinks>, done: string) => {
  await props.saveLinks(links)
  toast(done)
})

function sells(assetId: string) {
  void link.run({ soldAssetId: assetId || null }, t(assetId ? 'assets.line.sold' : 'assets.line.unsold'))
}
</script>

<template>
  <div class="line-assets stack-sm" role="group" :aria-label="t('assets.line.group', { n })">
    <p v-if="!line" class="xs muted">{{ t('assets.line.savedOnly') }}</p>

    <template v-else-if="purchase">
      <div class="row">
        <RouterLink v-if="inAsset" :to="paths.asset(inAsset.id)" class="asset-chip">
          <StatusChip :label="t('assets.line.chip', { name: inAsset.name })" tone="accent" wrap />
        </RouterLink>
        <template v-else-if="line.notAsset">
          <StatusChip :label="t('assets.line.notAsset')" />
          <button
            type="button"
            class="btn btn-sm btn-ghost"
            :disabled="disabled || link.pending.value"
            :aria-label="t('assets.line.undoLabel', { n })"
            @click="link.run({ notAsset: false }, t('assets.line.unmarked'))"
          >
            {{ t('assets.line.undo') }}
          </button>
        </template>
        <template v-else-if="!formOpen">
          <button type="button" class="btn btn-sm" :disabled="disabled" @click="openForm">
            <Package :size="16" aria-hidden="true" />
            {{ t('assets.line.make') }}
          </button>
          <button type="button" class="btn btn-sm btn-ghost" :disabled="disabled || link.pending.value" @click="link.run({ notAsset: true }, t('assets.line.marked'))">
            {{ t('assets.line.notAsset') }}
          </button>
        </template>
      </div>

      <form
        v-if="formOpen && !inAsset && !line.notAsset"
        ref="formEl"
        class="asset-form stack-sm"
        :aria-label="t(upgradeOf ? 'assets.line.addTitle' : 'assets.line.formTitle', { n })"
        @submit.prevent="create.run()"
      >
        <p class="small strong">{{ t(upgradeOf ? 'assets.line.addTitle' : 'assets.line.formTitle', { n }) }}</p>
        <div class="form-grid">
          <FormField :id="ids.target" :label="t('assets.line.target')" size="full">
            <template #default="f"><FormSelect :id="f.id" v-model="form.target" :options="targets" :describedby="f.describedby" /></template>
          </FormField>
          <template v-if="form.target === NEW">
            <FormField :id="ids.kind" :label="t('assets.line.kind')" size="half">
              <template #default="f"><FormSelect :id="f.id" v-model="form.kind" :options="kinds" :describedby="f.describedby" /></template>
            </FormField>
            <FormField :id="ids.month" :label="t('assets.line.inUseFrom')" size="half">
              <template #default="f"><MonthInput :id="f.id" v-model="form.inUseFrom" :describedby="f.describedby" /></template>
            </FormField>
            <FormField :id="ids.name" :label="t('assets.line.name')" size="full">
              <template #default="f"><input :id="f.id" v-model="form.name" class="input" autocomplete="off" maxlength="200" :aria-describedby="f.describedby" /></template>
            </FormField>
          </template>
        </div>
        <p v-if="upgradeOf" class="small secondary">
          {{ t('assets.line.upgrade', { n, name: upgradeOf.name, month: formatMonth(upgradeOf.inUseFrom) }) }}
        </p>
        <p v-if="create.error.value" class="field-error" role="alert">{{ create.error.value }}</p>
        <div class="row">
          <button type="submit" class="btn btn-primary btn-sm" :disabled="disabled || create.pending.value">
            {{ create.pending.value ? t('assets.line.creating') : form.target === NEW ? t('assets.line.create') : t('assets.line.add') }}
          </button>
          <button type="button" class="btn btn-sm btn-ghost" @click="formOpen = false">{{ t('assets.line.cancel') }}</button>
        </div>
      </form>
    </template>

    <FormField v-else :id="`asset-sold-${n}`" :label="t('assets.line.sells')" size="half">
      <template #default="f">
        <FormSelect
          :id="f.id"
          :model-value="line.soldAssetId ?? NEW"
          :options="sellable"
          :describedby="f.describedby"
          :disabled="disabled || link.pending.value"
          @update:model-value="sells"
        />
      </template>
    </FormField>

    <p v-if="blocked" class="xs muted">{{ t('assets.line.saveFirst') }}</p>
    <p v-if="link.error.value" class="field-error" role="alert">{{ link.error.value }}</p>
  </div>
</template>

<style scoped>
.asset-chip {
  text-decoration: none;
}

.asset-form {
  padding: var(--s-3);
  border: 1px solid var(--line);
  border-radius: var(--r-2);
}
</style>
