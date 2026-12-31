<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { patchAsset } from '@/api/assets'
import type { AssetKind, AssetPatch, AssetView } from '@/api/types'
import ReloadLatest from '@/components/ReloadLatest.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect from '@/components/form/FormSelect.vue'
import MonthInput from '@/components/form/MonthInput.vue'
import { t } from '@/i18n'
import { useAction } from '@/lib/async'
import { toast } from '@/lib/toast'

/** The owner's name, kind and first month of use for an asset; only what changed is sent. */
const props = defineProps<{ asset: AssetView }>()
const emit = defineEmits<{ saved: [asset: AssetView]; cancel: []; reload: [] }>()

const KINDS: AssetKind[] = ['ASSET', 'PROPERTY']
const form = reactive<{ name: string; kind: string; inUseFrom: string }>({ name: props.asset.name, kind: props.asset.kind, inUseFrom: props.asset.inUseFrom })
const kinds = computed(() => KINDS.map((k) => ({ value: k, label: t(`assets.kind.${k}`) })))
const monthError = computed(() => (form.inUseFrom ? null : t('assets.month.invalid')))
/** Shown at the Name field once a save found it empty. */
const nameError = ref<string | undefined>()

onMounted(() => document.getElementById('asset-name')?.focus())

const save = useAction(async () => {
  nameError.value = form.name.trim() ? undefined : t('assets.detail.nameNeeded')
  if (nameError.value) {
    document.getElementById('asset-name')?.focus()
    return
  }
  if (monthError.value) throw new Error(monthError.value)
  const body: AssetPatch = {}
  if (form.name !== props.asset.name) body.name = form.name.trim()
  if (form.kind !== props.asset.kind) body.kind = form.kind as AssetKind
  if (form.inUseFrom !== props.asset.inUseFrom) body.inUseFrom = form.inUseFrom
  if (Object.keys(body).length === 0) {
    toast(t('assets.detail.nothingChanged'), 'info')
    emit('cancel')
    return
  }
  const updated = await patchAsset(props.asset, body)
  toast(t('assets.detail.saved'))
  emit('saved', updated)
})
</script>

<template>
  <form class="panel panel-pad stack" :aria-label="t('assets.detail.edit')" @submit.prevent="save.run()">
    <h2 class="section-title">{{ t('assets.detail.edit') }}</h2>
    <div class="form-grid">
      <FormField id="asset-name" :label="t('assets.detail.name')" size="full" :error="nameError">
        <template #default="f">
          <input
            :id="f.id"
            v-model="form.name"
            class="input"
            :class="{ invalid: f.invalid }"
            autocomplete="off"
            maxlength="200"
            :aria-invalid="f.invalid || undefined"
            :aria-describedby="f.describedby"
          />
        </template>
      </FormField>
      <FormField id="asset-kind" :label="t('assets.detail.kind')" size="half">
        <template #default="f"><FormSelect :id="f.id" v-model="form.kind" :options="kinds" :describedby="f.describedby" /></template>
      </FormField>
      <FormField id="asset-in-use-from" :label="t('assets.detail.inUseFrom')" size="half" :error="save.error.value && monthError ? monthError : undefined">
        <template #default="f"><MonthInput :id="f.id" v-model="form.inUseFrom" :invalid="!!(save.error.value && monthError)" :describedby="f.describedby" /></template>
      </FormField>
    </div>
    <p v-if="save.error.value && !monthError" class="field-error" role="alert">{{ save.error.value }}</p>
    <ReloadLatest v-if="save.stale.value" @reload="emit('reload')" />
    <div class="row">
      <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">
        {{ save.pending.value ? t('assets.detail.saving') : t('assets.detail.save') }}
      </button>
      <button type="button" class="btn btn-sm btn-ghost" @click="emit('cancel')">{{ t('assets.detail.cancel') }}</button>
    </div>
  </form>
</template>
