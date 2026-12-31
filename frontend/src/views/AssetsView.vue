<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { Package } from '@lucide/vue'
import { listAssets } from '@/api/assets'
import type { AssetStatus, AssetView } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import { t } from '@/i18n'
import { useResource } from '@/lib/async'
import { formatMonth } from '@/lib/format'
import { paths } from '@/lib/paths'
import { statusTone } from '@/lib/assets'

const STATUSES: AssetStatus[] = ['IN_USE', 'SOLD', 'DISPOSED']

const route = useRoute()
/** The filter lives in the address, so back and a reload keep it. */
const status = computed<AssetStatus | undefined>(() => STATUSES.find((s) => s === route.query.status))

const assets = useResource(listAssets)
const shown = computed<AssetView[]>(() => (assets.data.value ?? []).filter((a) => !status.value || a.status === status.value))

const filters = computed(() => [{ value: undefined, label: t('assets.all') }, ...STATUSES.map((s) => ({ value: s, label: t(`assets.status.${s}`) }))])
</script>

<template>
  <div class="stack">
    <PageHeader :title="t('assets.title')" />
    <p class="small secondary intro">{{ t('assets.intro') }}</p>

    <nav v-if="assets.data.value?.length" class="segmented" :aria-label="t('assets.filter')">
      <RouterLink
        v-for="f in filters"
        :key="f.label"
        :to="{ query: { ...route.query, status: f.value } }"
        replace
        class="seg"
        :class="{ on: status === f.value }"
        :aria-current="status === f.value ? 'page' : undefined"
      >
        {{ f.label }}
      </RouterLink>
    </nav>

    <AsyncState
      :loading="assets.loading.value"
      :error="assets.error.value"
      :has-data="!!assets.data.value"
      :empty="shown.length === 0"
      :skeleton-rows="4"
      @retry="assets.reload"
    >
      <template #empty>
        <div class="panel">
          <EmptyState v-if="assets.data.value?.length" :title="t('assets.noMatchTitle')" :icon="Package">{{ t('assets.noMatchBody') }}</EmptyState>
          <EmptyState v-else :title="t('assets.emptyTitle')" :icon="Package">
            <span class="stack-sm empty-body">
              <span>{{ t('assets.emptyBody') }}</span>
              <RouterLink :to="paths.documents" class="btn btn-sm">{{ t('assets.openDocuments') }}</RouterLink>
            </span>
          </EmptyState>
        </div>
      </template>
      <ul class="panel rows">
        <li v-for="a in shown" :key="a.id">
          <RouterLink :to="paths.asset(a.id)" class="row-link">
            <div class="row-main">
              <div class="row-title">{{ a.name }}</div>
              <div class="row-meta">{{ t(`assets.kind.${a.kind}`) }} · {{ t('assets.inUseFrom', { month: formatMonth(a.inUseFrom) }) }}</div>
              <div class="badges">
                <StatusChip :label="t(`assets.status.${a.status}`)" :tone="statusTone(a.status)" />
                <StatusChip v-if="a.lostLinks.length" :label="t('assets.lostLink')" tone="danger" />
                <StatusChip v-else-if="a.noLivePurchaseLine" :label="t('assets.noLiveLine')" tone="warning" />
              </div>
            </div>
            <div class="row-end end-stack">
              <template v-if="a.deductedVatHuf">
                <Money :value="a.deductedVatHuf" class="strong" />
                <span class="xs muted">{{ t('assets.deducted') }}</span>
              </template>
              <span v-else class="small secondary">{{ t('assets.vatUnknown') }}</span>
            </div>
          </RouterLink>
        </li>
      </ul>
    </AsyncState>
  </div>
</template>

<style scoped>
.intro {
  max-width: 60ch;
  margin: 0;
}

.empty-body {
  display: flex;
  flex-direction: column;
  align-items: center;
}

.badges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-1);
  margin-top: var(--s-1);
}

.end-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--s-1);
}
</style>
