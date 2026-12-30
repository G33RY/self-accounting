<script setup lang="ts">
import { computed, onMounted, ref, useId, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { DecisionField, PartnerDetail } from '@/api/types'
import ReloadLatest from '@/components/ReloadLatest.vue'
import FormField from '@/components/form/FormField.vue'
import PartnerPick from '@/components/partner/PartnerPick.vue'
import { t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { partnerName } from '@/lib/partners'
import { toast } from '@/lib/toast'

/**
 * Merges another partner into this one (design §4.6, §9.2): the owner picks it, sees what this partner
 * gets, and chooses whose value stays for every decision both hold differently; Merge is enabled only then.
 */
const props = defineProps<{ partner: PartnerDetail }>()
const emit = defineEmits<{ merged: [partner: PartnerDetail]; cancel: []; reload: [] }>()

type Side = 'SURVIVOR' | 'ABSORBED'
const otherId = ref('')
const otherLabel = ref<string>()
const keep = ref<Partial<Record<DecisionField, Side>>>({})
const ids = { pick: useId(), err: useId() }

onMounted(() => document.getElementById(ids.pick)?.focus())

const other = useResource(
  () => (otherId.value ? unwrap(api.GET('/api/v1/partners/{id}', { params: { path: { id: otherId.value } } })) : Promise.resolve(undefined)),
  { immediate: false },
)
watch(otherId, () => {
  keep.value = {}
  void other.reload()
})

const self = computed(() => otherId.value === props.partner.id)

/** The decisions both partners hold with different values: the app never chooses between them. */
const conflicts = computed(() => {
  const theirs = other.data.value?.decisions ?? []
  return props.partner.decisions
    .map((mine) => ({ mine, theirs: theirs.find((d) => d.field === mine.field) }))
    .filter((c): c is { mine: (typeof c)['mine']; theirs: NonNullable<(typeof c)['theirs']> } => !!c.theirs && c.theirs.value !== c.mine.value)
})
const allChosen = computed(() => conflicts.value.every((c) => keep.value[c.mine.field]))

const confirmLabel = computed(() =>
  other.data.value && !self.value
    ? t('partners.merge.confirmNamed', { absorbed: partnerName(other.data.value), survivor: partnerName(props.partner) })
    : t('partners.merge.confirm'),
)

const decisionValue = (field: DecisionField, value: string) => (field === 'DEDUCTIBLE_SHARE' ? `${Math.round(Number(value) * 10000) / 100} %` : value)

const merge = useAction(async () => {
  const absorbed = other.data.value
  if (!absorbed) throw new Error(t('partners.merge.pickFirst'))
  if (self.value) throw new Error(t('partners.merge.self'))
  if (!allChosen.value) throw new Error(t('partners.merge.chooseAll'))
  const merged = await unwrap(
    api.POST('/api/v1/partners/{id}/merge', {
      params: { path: { id: props.partner.id }, header: ifMatch(props.partner.version) },
      body: { absorbedId: absorbed.id, absorbedVersion: absorbed.version, keep: keep.value },
    }),
  )
  toast(t('partners.merge.merged'))
  emit('merged', merged)
})
</script>

<template>
  <form class="panel panel-pad stack" :aria-label="t('partners.merge.title', { name: partnerName(props.partner) })" @submit.prevent="merge.run()">
    <h2 class="section-title">{{ t('partners.merge.title', { name: partnerName(props.partner) }) }}</h2>
    <div class="form-grid">
      <FormField :id="ids.pick" :label="t('partners.merge.pick')" size="full" :error="self ? t('partners.merge.self') : undefined">
        <template #default="f">
          <PartnerPick :id="f.id" v-model="otherId" :selected-label="otherLabel" :describedby="f.describedby" :invalid="f.invalid" @select="(o) => (otherLabel = o.label)" />
        </template>
      </FormField>
    </div>

    <p v-if="other.error.value" class="field-error" role="alert">{{ other.error.value }}</p>
    <div v-if="other.data.value && !self" class="stack-sm">
      <h3 class="small strong">{{ t('partners.merge.preview', { name: partnerName(props.partner) }) }}</h3>
      <p class="small" data-merge-summary>{{ t('partners.merge.summary', { absorbed: partnerName(other.data.value), survivor: partnerName(props.partner) }) }}</p>
      <div class="compare">
        <div v-for="p in [props.partner, other.data.value]" :key="p.id" class="side stack-sm">
          <div class="strong">{{ partnerName(p) }}</div>
          <div class="xs muted">{{ t('partners.merge.identifiers') }}</div>
          <ul class="small idents">
            <li v-for="i in p.identifiers" :key="i.id" :class="{ mono: i.kind !== 'NAME' }">{{ i.value }}</li>
          </ul>
        </div>
      </div>
      <fieldset v-if="conflicts.length" class="stack-sm conflicts">
        <legend class="small">{{ t('partners.merge.conflicts') }}</legend>
        <div v-for="c in conflicts" :key="c.mine.field" class="stack-sm" role="radiogroup" :aria-label="t(`partners.decisionField.${c.mine.field}`)">
          <div class="small strong">{{ t(`partners.decisionField.${c.mine.field}`) }}</div>
          <label class="checkbox small">
            <input v-model="keep[c.mine.field]" type="radio" value="SURVIVOR" :name="`keep-${c.mine.field}`" />
            {{ t('partners.merge.keepFrom', { value: decisionValue(c.mine.field, c.mine.value), name: partnerName(props.partner) }) }}
          </label>
          <label class="checkbox small">
            <input v-model="keep[c.mine.field]" type="radio" value="ABSORBED" :name="`keep-${c.mine.field}`" />
            {{ t('partners.merge.keepFrom', { value: decisionValue(c.theirs.field, c.theirs.value), name: partnerName(other.data.value) }) }}
          </label>
        </div>
      </fieldset>
      <p class="xs muted">{{ t('partners.merge.irreversible') }}</p>
    </div>

    <p v-if="merge.error.value" :id="ids.err" class="field-error" role="alert">{{ merge.error.value }}</p>
    <ReloadLatest v-if="merge.stale.value" @reload="emit('reload')" />
    <div class="row">
      <button type="submit" class="btn btn-primary btn-sm" :disabled="merge.pending.value || !other.data.value || self || !allChosen">
        {{ merge.pending.value ? t('partners.merge.merging') : confirmLabel }}
      </button>
      <button type="button" class="btn btn-sm btn-ghost" @click="emit('cancel')">{{ t('common.cancel') }}</button>
    </div>
  </form>
</template>

<style scoped>
.compare {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(14rem, 1fr));
  gap: var(--s-3);
}

.side {
  padding: var(--s-3);
  border: 1px solid var(--line);
  border-radius: var(--r-2);
}

.idents {
  margin: 0;
  padding-left: var(--s-4);
  overflow-wrap: anywhere;
}

.conflicts {
  margin: 0;
  padding: var(--s-3);
  border: 1px solid var(--line);
  border-radius: var(--r-2);
}
</style>
