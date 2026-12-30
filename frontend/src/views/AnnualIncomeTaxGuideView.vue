<script setup lang="ts">
import { computed, watch } from 'vue'
import { ChevronLeft, ChevronRight } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import AsyncState from '@/components/AsyncState.vue'
import PageHeader from '@/components/PageHeader.vue'
import FilingGuide from '@/components/filing/FilingGuide.vue'
import { t } from '@/i18n'
import { useResource } from '@/lib/async'
import { todayIso } from '@/lib/format'
import { paths } from '@/lib/paths'
import { businessRanIn, currentProfile } from '@/lib/profile'

const props = defineProps<{ year: number }>()

const guide = useResource(() => unwrap(api.GET('/api/v1/filings/annual-income-tax/{year}/guide', { params: { path: { year: props.year } } })))

watch(
  () => props.year,
  () => {
    // Another year's figures must not stay on screen under this year's title, even if the load fails.
    guide.data.value = undefined
    void guide.reload()
  },
)

const profile = useResource(currentProfile)

// The current year's figures are still moving but useful to watch; later years have none, and
// neither have the years the business did not run in.
const currentYear = Number(todayIso().slice(0, 4))
const ranIn = (year: number) => !!profile.data.value && businessRanIn(profile.data.value.profile, year)
const hasPrevious = computed(() => ranIn(props.year - 1))
const hasNext = computed(() => props.year < currentYear && ranIn(props.year + 1))
const form = computed(() => guide.data.value?.form)
</script>

<template>
  <div>
    <PageHeader :title="t('filings.annual.title', { year })" :back="paths.filings" :back-label="t('common.nav.filings')">
      {{ form ? t('filings.annual.introWithForm', { form }) : t('filings.annual.intro') }}
    </PageHeader>

    <nav v-if="hasPrevious || hasNext" class="years row" :aria-label="t('filings.annual.yearNav')">
      <RouterLink v-if="hasPrevious" :to="paths.annualIncomeTaxGuide(year - 1)" class="btn btn-sm" data-year-prev>
        <ChevronLeft :size="16" aria-hidden="true" />
        {{ t('filings.annual.previousYear', { year: year - 1 }) }}
      </RouterLink>
      <RouterLink v-if="hasNext" :to="paths.annualIncomeTaxGuide(year + 1)" class="btn btn-sm" data-year-next>
        {{ t('filings.annual.nextYear', { year: year + 1 }) }}
        <ChevronRight :size="16" aria-hidden="true" />
      </RouterLink>
    </nav>

    <section class="panel panel-pad stack" aria-labelledby="annual-figures-title">
      <h2 id="annual-figures-title">{{ t('filings.annual.figuresTitle') }}</h2>
      <AsyncState :loading="guide.loading.value" :error="guide.error.value" :has-data="!!guide.data.value" :skeleton-rows="4" @retry="guide.reload">
        <FilingGuide v-if="guide.data.value" :guide="guide.data.value" />
      </AsyncState>
    </section>
  </div>
</template>

<style scoped>
.years {
  gap: var(--s-2);
  margin-bottom: var(--s-4);
}
</style>
