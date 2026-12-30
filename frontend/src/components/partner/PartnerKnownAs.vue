<script setup lang="ts">
import { computed, ref, useId } from 'vue'
import { Trash2 } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { IdentifierKind, PartnerDetail, PartnerIdentifierView } from '@/api/types'
import ReloadLatest from '@/components/ReloadLatest.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect from '@/components/form/FormSelect.vue'
import PartnerActionError from '@/components/partner/PartnerActionError.vue'
import { t } from '@/i18n'
import { useAction } from '@/lib/async'
import { formatShortDate } from '@/lib/format'
import { toast } from '@/lib/toast'

/** The names and identifiers a partner is known by, with first and last seen, and its earlier addresses (design §9.2). */
const props = defineProps<{ partner: PartnerDetail }>()
const emit = defineEmits<{ saved: [partner: PartnerDetail]; reload: [] }>()

const KINDS: IdentifierKind[] = ['HU_TAX', 'EU_VAT', 'HU_VAT_GROUP', 'FOREIGN_TAX', 'NAME']
const kinds = computed(() => KINDS.map((k) => ({ value: k, label: t(`partners.identifierKind.${k}`) })))
const kind = ref<string>('HU_TAX')
const value = ref('')
const valueError = ref<string | null>(null)
/** Said next to the form when the server already had the name or number (it stays typed). */
const alreadyKnown = ref<string | null>(null)
const ids = { kind: useId(), value: useId() }

function seen(i: PartnerIdentifierView): string {
  const parts = [t(`partners.source.${i.origin}`)]
  if (i.firstSeen) parts.push(t('partners.knownAs.firstSeen', { date: formatShortDate(i.firstSeen) }))
  if (i.lastSeen && i.lastSeen !== i.firstSeen) parts.push(t('partners.knownAs.lastSeen', { date: formatShortDate(i.lastSeen) }))
  return parts.join(' · ')
}

const add = useAction(async () => {
  valueError.value = value.value.trim() ? null : t('partners.knownAs.valueNeeded')
  if (valueError.value) {
    document.getElementById(ids.value)?.focus()
    return
  }
  alreadyKnown.value = null
  const typed = value.value.trim()
  const updated = await unwrap(
    api.POST('/api/v1/partners/{id}/identifiers', {
      params: { path: { id: props.partner.id }, header: ifMatch(props.partner.version) },
      body: { kind: kind.value as IdentifierKind, value: typed },
    }),
  )
  // The server matches names and numbers in their normalised form, so an equal one adds no row.
  const before = new Set(props.partner.identifiers.map((i) => i.id))
  if (updated.identifiers.some((i) => !before.has(i.id))) {
    value.value = ''
    toast(t('partners.knownAs.added'))
  } else {
    alreadyKnown.value = t('partners.knownAs.alreadyKnown', { value: typed })
  }
  emit('saved', updated)
})

const remove = useAction(async (identifier: PartnerIdentifierView) => {
  if (!window.confirm(t('partners.knownAs.removeConfirm', { value: identifier.value }))) return
  const identifierId = identifier.id
  const updated = await unwrap(
    api.POST('/api/v1/partners/{id}/identifiers/{identifierId}/remove', {
      params: { path: { id: props.partner.id, identifierId }, header: ifMatch(props.partner.version) },
    }),
  )
  toast(t('partners.knownAs.removed'))
  emit('saved', updated)
})

const address = (a: PartnerDetail['addressHistory'][number]['address']) => [a.postalCode, a.city, a.street, a.countryCode].filter(Boolean).join(', ')
</script>

<template>
  <div class="stack">
    <ul class="rows panel">
      <li v-for="i in props.partner.identifiers" :key="i.id" class="ident">
        <div class="row-main">
          <div class="row-title" :class="{ mono: i.kind !== 'NAME' }">{{ i.value }}</div>
          <div class="row-meta">{{ t(`partners.identifierKind.${i.kind}`) }} · {{ seen(i) }}</div>
        </div>
        <button
          type="button"
          class="btn btn-icon btn-ghost btn-sm"
          :aria-label="t('partners.knownAs.remove', { value: i.value })"
          :title="t('partners.knownAs.remove', { value: i.value })"
          :disabled="remove.pending.value"
          @click="remove.run(i)"
        >
          <Trash2 :size="16" aria-hidden="true" />
        </button>
      </li>
    </ul>
    <p v-if="remove.error.value" class="field-error" role="alert">{{ remove.error.value }}</p>

    <form class="stack-sm" @submit.prevent="add.run()">
      <h3 class="small strong">{{ t('partners.knownAs.add') }}</h3>
      <div class="form-grid">
        <FormField :id="ids.kind" :label="t('partners.knownAs.kind')" size="half">
          <template #default="f"><FormSelect :id="f.id" v-model="kind" :options="kinds" :describedby="f.describedby" /></template>
        </FormField>
        <FormField :id="ids.value" :label="t('partners.knownAs.value')" size="half" :error="valueError ?? undefined">
          <template #default="f">
            <input :id="f.id" v-model="value" class="input" :class="{ mono: kind !== 'NAME' }" autocomplete="off" :aria-describedby="f.describedby" :aria-invalid="f.invalid" />
          </template>
        </FormField>
      </div>
      <PartnerActionError v-if="add.error.value" :error="add.error.value" :failure="add.failure.value" />
      <p v-if="alreadyKnown" class="notice notice-info small" role="status">{{ alreadyKnown }}</p>
      <ReloadLatest v-if="add.stale.value || remove.stale.value" @reload="emit('reload')" />
      <div class="row">
        <button type="submit" class="btn btn-sm" :disabled="add.pending.value">{{ add.pending.value ? t('partners.knownAs.adding') : t('partners.knownAs.add') }}</button>
      </div>
    </form>

    <section v-if="props.partner.addressHistory.length > 1" class="stack-sm">
      <h3 class="small strong">{{ t('partners.knownAs.history') }}</h3>
      <ul class="small history">
        <li v-for="(a, i) in props.partner.addressHistory" :key="i">
          {{ address(a.address) }}
          <span class="muted"> · {{ t(`partners.source.${a.source}`) }}<template v-if="a.asOf">, {{ formatShortDate(a.asOf) }}</template></span>
        </li>
      </ul>
    </section>
  </div>
</template>

<style scoped>
.ident {
  display: flex;
  align-items: center;
  gap: var(--s-3);
  padding: var(--s-3) var(--s-4);
}

.history {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  margin: 0;
  padding-left: var(--s-4);
}
</style>
