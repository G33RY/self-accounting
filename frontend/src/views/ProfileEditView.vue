<script setup lang="ts">
import ReloadLatest from '@/components/ReloadLatest.vue'
import { ifMatch } from '@/api/etag'
import { computed, nextTick, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Plus, Trash2 } from '@lucide/vue'
import { api, ApiError, unwrap } from '@/api/client'
import AsyncState from '@/components/AsyncState.vue'
import InfoTip from '@/components/InfoTip.vue'
import PageHeader from '@/components/PageHeader.vue'
import AmountInput from '@/components/form/AmountInput.vue'
import DateInput from '@/components/form/DateInput.vue'
import FormCombobox from '@/components/form/FormCombobox.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect, { type SelectOption } from '@/components/form/FormSelect.vue'
import { locale, t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { incomeTaxRegime, insuranceStatus, vatFrequency, vatStatus } from '@/lib/labels'
import { paths } from '@/lib/paths'
import { blankValue, fromForm, PERIOD_KEYS, toForm, type ActivityForm, type FormErrors, type MunicipalityForm, type PeriodForm, type PeriodKey, type ProfileForm } from '@/lib/profile-form'
import { currentProfile } from '@/lib/profile'
import { activityOptions, costRatioOptions, settlementOptions } from '@/lib/reference'
import { toast } from '@/lib/toast'

const router = useRouter()
const form = ref<ProfileForm>(toForm(null))
const reason = ref('')
const errors = ref<FormErrors>({})
const serverError = ref<string | null>(null)
const summary = ref<HTMLElement>()

const current = useResource(async () => {
  const p = await currentProfile()
  // No profile yet: the empty form is the starting point.
  form.value = toForm(p?.profile ?? null)
  return p
})

/** The lists the activity and municipality fields choose from. */
const lists = useResource(async () => {
  const [reference, activityCodes, settlements] = await Promise.all([
    unwrap(api.GET('/api/v1/reference')),
    unwrap(api.GET('/api/v1/reference/activity-codes')),
    unwrap(api.GET('/api/v1/reference/settlements')),
  ])
  return { reference, activityCodes, settlements }
})
const loading = computed(() => current.loading.value || lists.loading.value)
const loadError = computed(() => current.error.value ?? lists.error.value)
function reloadAll() {
  if (current.error.value || current.data.value === undefined) void current.reload()
  if (lists.error.value || !lists.data.value) void lists.reload()
}

const activities = computed(() => (lists.data.value ? activityOptions(lists.data.value.activityCodes.items, locale.value) : []))
const knownActivities = computed(() => new Set(lists.data.value?.activityCodes.items.map((a) => a.code)))
/** A saved code from an older edition stays as it is, with a warning; it does not block the save. */
const unlistedActivity = (code: string) => !!code && !knownActivities.value.has(code)
const settlements = computed(() => (lists.data.value ? settlementOptions(lists.data.value.settlements.items) : []))

const costOptions = (p: PeriodForm<unknown>, a: ActivityForm) => costRatioOptions(lists.data.value?.reference.costRatios ?? [], p.start, a.costPercent, locale.value)
function costPlaceholder(p: PeriodForm<unknown>, a: ActivityForm): string {
  if (!p.start) return t('profile.edit.costRatioNeedsStart')
  return costOptions(p, a).length ? t('profile.edit.choose') : t('profile.edit.costRatioNoYear', { year: p.start.slice(0, 4) })
}

/** One choice sets the municipality's name and its KSH code together. */
function setMunicipality(m: MunicipalityForm, kshCode: string) {
  m.kshCode = kshCode
  m.name = lists.data.value?.settlements.items.find((s) => s.kshCode === kshCode)?.name ?? ''
}
const savedMunicipality = (m: MunicipalityForm) => (code: string) => `${m.name} (KSH ${code})`

const toOptions = (labels: Record<string, string>): SelectOption[] => Object.entries(labels).map(([value, label]) => ({ value, label }))
const choices = computed<Partial<Record<PeriodKey, SelectOption[]>>>(() => ({
  insurance: toOptions(insuranceStatus),
  vatStatus: toOptions(vatStatus),
  vatFrequency: toOptions(vatFrequency),
  incomeTaxRegime: toOptions(incomeTaxRegime),
}))
/** Booleans go through FormSelect as strings. */
const yesNo = computed<SelectOption[]>(() => [
  { value: 'true', label: t('common.yes') },
  { value: 'false', label: t('common.no') },
])
const education = computed<SelectOption[]>(() => [
  { value: 'false', label: t('profile.edit.educationAny') },
  { value: 'true', label: t('profile.edit.educationSecondary') },
])

const titleOf = (key: PeriodKey) => t(`profile.fields.${key}.title`)
const hintOf = (key: PeriodKey) => t(`profile.fields.${key}.hint`)
const moreAbout = (label: string) => t('common.moreInfo', { label })

/**
 * An end date is rare (most periods still apply), so its field shows only when it has a value or the
 * owner asked for it. Keyed by the period object, so removing a period does not move the flag.
 */
const endShown = reactive(new WeakSet<object>())
const businessEndShown = ref(false)
const hasEnd = (p: PeriodForm<unknown>) => !!p.end || endShown.has(p)

function showEnd(p: PeriodForm<unknown>, id: string) {
  endShown.add(p)
  void nextTick(() => document.getElementById(id)?.focus())
}

function showBusinessEnd() {
  businessEndShown.value = true
  void nextTick(() => document.getElementById('businessEnd')?.focus())
}

function addPeriod(key: PeriodKey) {
  const list = form.value[key] as PeriodForm<unknown>[]
  // A new period needs the current one closed first, so its end field is what comes next.
  for (const p of list) if (!p.end) endShown.add(p)
  list.push({ start: '', end: '', value: structuredClone(blankValue(key)) })
  void nextTick(() => document.getElementById(`${key}.${list.length - 1}.start`)?.focus())
}

function removePeriod(key: PeriodKey, i: number) {
  ;(form.value[key] as PeriodForm<unknown>[]).splice(i, 1)
}

function addActivity(list: ActivityForm[], id: string) {
  list.push({ teaor: '', costPercent: '', needsSecondaryQualification: false })
  void nextTick(() => document.getElementById(`${id}.${list.length - 1}.teaor`)?.focus())
}

const errorList = computed(() => Object.entries(errors.value))

const save = useAction(async () => {
  serverError.value = null
  const { profile, errors: errs } = fromForm(form.value)
  const allErrors = { ...errs }
  if (!reason.value.trim()) allErrors.reason = t('profile.errors.reason')
  errors.value = allErrors
  if (!profile || allErrors.reason) {
    await nextTick()
    summary.value?.focus()
    return
  }
  try {
    // The first save has no version to name; later ones are based on the profile the form was filled from.
    const base = current.data.value
    await unwrap(api.PUT('/api/v1/profile', { params: { header: base ? ifMatch(base.version) : {} }, body: { profile, reason: reason.value.trim() } }))
  } catch (e) {
    if (e instanceof ApiError && e.status === 400) {
      serverError.value = e.message
      await nextTick()
      summary.value?.focus()
      return
    }
    throw e
  }
  toast(t('profile.edit.saved'))
  await router.push(paths.settings)
})

const labelFor = (key: string) => {
  const [attr] = key.split('.')
  const periodKey = PERIOD_KEYS.find((k) => k === attr)
  return periodKey ? titleOf(periodKey) : key === 'reason' ? t('profile.edit.reasonLabel') : t('profile.edit.business')
}
</script>

<template>
  <div>
    <PageHeader :title="t('profile.edit.title')" :back="paths.settings" :back-label="t('common.nav.settings')" />

    <AsyncState :loading="loading" :error="loadError" :has-data="current.data.value !== undefined && !!lists.data.value" :skeleton-rows="6" @retry="reloadAll">
      <form class="stack" novalidate @submit.prevent="save.run()">
        <div v-if="errorList.length || serverError || save.error.value" ref="summary" tabindex="-1" class="notice notice-danger summary" role="alert">
          <div class="stack-sm">
            <p><strong>{{ t('profile.edit.cannotSave') }}</strong></p>
            <p v-if="serverError">{{ serverError }}</p>
            <p v-if="save.error.value">{{ save.error.value }}</p>
            <div v-if="save.stale.value"><ReloadLatest @reload="current.reload" /></div>
            <ul v-if="errorList.length">
              <li v-for="[key, msg] in errorList" :key="key">
                <a :href="`#${key}`">{{ labelFor(key) }}: {{ msg }}</a>
              </li>
            </ul>
          </div>
        </div>

        <section class="panel panel-pad stack" aria-labelledby="biz-title">
          <h2 id="biz-title">{{ t('profile.edit.business') }}</h2>
          <div class="form-grid">
            <FormField id="businessStart" :label="t('profile.edit.start')" size="short" :error="errors.businessStart">
              <template #default="f">
                <DateInput :id="f.id" v-model="form.businessStart" :invalid="f.invalid" :describedby="f.describedby" />
              </template>
              <template v-if="!form.businessEnd && !businessEndShown" #after>
                <button type="button" class="link-action" @click="showBusinessEnd">
                  <Plus :size="14" aria-hidden="true" />{{ t('profile.edit.addEnd') }}
                </button>
              </template>
            </FormField>
            <FormField v-if="form.businessEnd || businessEndShown" id="businessEnd" :label="t('profile.edit.end')" size="short" :error="errors.businessEnd">
              <template #default="f">
                <DateInput :id="f.id" v-model="form.businessEnd" :invalid="f.invalid" :describedby="f.describedby" />
              </template>
            </FormField>
          </div>
        </section>

        <section v-for="key in PERIOD_KEYS" :key="key" class="panel panel-pad stack" :aria-labelledby="`${key}-title`">
          <div class="section-head">
            <h2 :id="`${key}-title`">{{ titleOf(key) }}</h2>
            <InfoTip :text="hintOf(key)" :label="moreAbout(titleOf(key))" />
            <button type="button" class="btn btn-sm btn-ghost push" @click="addPeriod(key)">
              <Plus :size="16" aria-hidden="true" />
              {{ t('profile.edit.addPeriod') }}
            </button>
          </div>
          <p v-if="(form[key] as unknown[]).length === 0" class="notice notice-warning">{{ t('profile.edit.noPeriods') }}</p>

          <fieldset v-for="(p, i) in form[key] as PeriodForm<any>[]" :key="i" class="period">
            <legend :class="(form[key] as unknown[]).length > 1 ? 'period-legend' : 'sr-only'">{{ t('profile.edit.period', { n: i + 1 }) }}</legend>
            <div class="form-grid">
              <FormField :id="`${key}.${i}.start`" :label="t('profile.edit.start')" size="short" :error="errors[`${key}.${i}.start`]">
                <template #default="f">
                  <DateInput :id="f.id" v-model="p.start" :invalid="f.invalid" :describedby="f.describedby" />
                </template>
              </FormField>
              <FormField v-if="hasEnd(p)" :id="`${key}.${i}.end`" :label="t('profile.edit.end')" size="short" :error="errors[`${key}.${i}.end`]">
                <template #default="f">
                  <DateInput :id="f.id" v-model="p.end" :invalid="f.invalid" :describedby="f.describedby" />
                </template>
              </FormField>

              <FormField v-if="choices[key]" :id="`${key}.${i}.value`" :label="titleOf(key)" :size="hasEnd(p) ? 'third' : 'half'" :error="errors[`${key}.${i}.value`]">
                <template #default="f">
                  <FormSelect :id="f.id" v-model="p.value" :options="choices[key]!" :placeholder="t('profile.edit.choose')" :invalid="f.invalid" :describedby="f.describedby" />
                </template>
              </FormField>

              <FormField v-else-if="key === 'hasEuVatNumber'" :id="`${key}.${i}.value`" :label="titleOf(key)" :size="hasEnd(p) ? 'third' : 'half'">
                <template #default="f">
                  <FormSelect :id="f.id" :model-value="String(p.value)" :options="yesNo" :describedby="f.describedby" @update:model-value="p.value = $event === 'true'" />
                </template>
              </FormField>
            </div>

            <div v-if="key === 'localBusinessTax'" class="form-grid">
              <FormField :id="`${key}.${i}.name`" :label="t('profile.edit.municipality')" size="half" :error="errors[`${key}.${i}.name`]">
                <template #default="f">
                  <FormCombobox
                    :id="f.id"
                    :model-value="p.value.kshCode"
                    :options="settlements"
                    :label-for="savedMunicipality(p.value)"
                    :placeholder="t('profile.edit.choose')"
                    :invalid="f.invalid"
                    :describedby="f.describedby"
                    @update:model-value="setMunicipality(p.value, $event)"
                  />
                </template>
              </FormField>
              <FormField :id="`${key}.${i}.rate`" :label="t('profile.edit.hipaRate')" size="short" :error="errors[`${key}.${i}.rate`]">
                <template #default="f">
                  <AmountInput :id="f.id" v-model="p.value.hipaPercent" suffix="%" :invalid="f.invalid" :describedby="f.describedby" />
                </template>
              </FormField>
            </div>
            <div v-if="key === 'activities'" class="activities">
              <p v-if="errors[`${key}.${i}.value`]" :id="`${key}.${i}.value`" class="field-error" tabindex="-1">{{ errors[`${key}.${i}.value`] }}</p>
              <div v-for="(a, j) in p.value as ActivityForm[]" :key="j" class="activity-row activity">
                <div class="form-grid">
                  <FormField
                    :id="`${key}.${i}.${j}.teaor`"
                    :label="t('profile.edit.teaor')"
                    size="full"
                    :error="errors[`${key}.${i}.${j}.teaor`]"
                    :describedby="unlistedActivity(a.teaor) ? `${key}.${i}.${j}.teaor-unlisted` : undefined"
                  >
                    <template #default="f">
                      <FormCombobox :id="f.id" v-model="a.teaor" :options="activities" :placeholder="t('profile.edit.choose')" :invalid="f.invalid" :describedby="f.describedby" />
                    </template>
                    <template v-if="unlistedActivity(a.teaor)" #after>
                      <p :id="`${key}.${i}.${j}.teaor-unlisted`" class="unlisted">
                        {{ t('profile.edit.teaorUnlisted', { code: a.teaor, edition: lists.data.value?.activityCodes.edition ?? '' }) }}
                      </p>
                    </template>
                  </FormField>
                  <FormField :id="`${key}.${i}.${j}.cost`" :label="t('profile.edit.costRatio')" size="short" :error="errors[`${key}.${i}.${j}.cost`]">
                    <template #default="f">
                      <FormSelect :id="f.id" v-model="a.costPercent" :options="costOptions(p, a)" :placeholder="costPlaceholder(p, a)" :invalid="f.invalid" :describedby="f.describedby" />
                    </template>
                  </FormField>
                  <FormField :id="`${key}.${i}.${j}.edu`" :label="t('profile.edit.education')" size="third">
                    <template #badge>
                      <InfoTip :text="t('profile.edit.educationInfo')" :label="moreAbout(t('profile.edit.education'))" />
                    </template>
                    <template #default="f">
                      <FormSelect
                        :id="f.id"
                        :model-value="String(a.needsSecondaryQualification)"
                        :options="education"
                        :describedby="f.describedby"
                        @update:model-value="a.needsSecondaryQualification = $event === 'true'"
                      />
                    </template>
                  </FormField>
                </div>
                <button type="button" class="btn btn-sm btn-ghost btn-icon row-action" :aria-label="t('profile.edit.removeActivity', { n: Number(j) + 1 })" :title="t('profile.edit.removeActivity', { n: Number(j) + 1 })" @click="(p.value as ActivityForm[]).splice(j, 1)">
                  <Trash2 :size="16" aria-hidden="true" />
                </button>
              </div>
              <div>
                <button type="button" class="btn btn-sm btn-ghost" @click="addActivity(p.value, `${key}.${i}`)">
                  <Plus :size="14" aria-hidden="true" />
                  {{ t('profile.edit.addActivity') }}
                </button>
              </div>
            </div>
            <div class="field-actions">
              <button v-if="!hasEnd(p)" type="button" class="link-action" @click="showEnd(p, `${key}.${i}.end`)">
                <Plus :size="14" aria-hidden="true" />{{ t('profile.edit.addEnd') }}
              </button>
              <button type="button" class="link-action remove" :aria-label="t('profile.edit.removePeriod', { n: i + 1 })" @click="removePeriod(key, i)">
                <Trash2 :size="14" aria-hidden="true" />{{ t('common.remove') }}
              </button>
            </div>
          </fieldset>
        </section>

        <section class="panel panel-pad stack" :aria-label="t('common.save')">
          <div class="form-grid">
            <FormField id="reason" :label="t('profile.edit.reasonLabel')" size="full" :error="errors.reason">
              <template #badge>
                <InfoTip :text="t('profile.edit.versionInfo')" :label="moreAbout(t('profile.edit.reasonLabel'))" />
              </template>
              <template #default="f">
                <input :id="f.id" v-model="reason" class="input" required autocomplete="off" :aria-invalid="f.invalid || undefined" :aria-describedby="f.describedby" />
              </template>
            </FormField>
          </div>
          <div class="row">
            <button type="submit" class="btn btn-primary" :disabled="save.pending.value">{{ save.pending.value ? t('profile.edit.saving') : t('common.save') }}</button>
            <RouterLink :to="paths.settings" class="btn btn-ghost">{{ t('common.cancel') }}</RouterLink>
          </div>
        </section>
      </form>
    </AsyncState>
  </div>
</template>

<style scoped>
.unlisted {
  font-size: var(--t-xs);
  color: var(--warning-soft-ink);
}

.summary:focus {
  outline: 2px solid var(--danger);
  outline-offset: 2px;
}

.summary ul {
  padding-left: var(--s-4);
}

.summary li {
  list-style: disc;
}

.summary a {
  color: inherit;
}

.section-head {
  display: flex;
  align-items: center;
  gap: var(--s-1);
  min-height: var(--touch);
}

.push {
  margin-left: auto;
  white-space: nowrap;
}

.period {
  display: flex;
  flex-direction: column;
  gap: var(--s-3);
}

.period + .period {
  padding-top: var(--s-4);
  border-top: 1px solid var(--line);
}

.period-legend {
  float: left;
  width: 100%;
  margin-bottom: var(--s-1);
  color: var(--ink-2);
  font-size: var(--t-sm);
  font-weight: 600;
}

/* An activity's fields on the left, its remove button level with the inputs on the right. */
.activity-row {
  display: flex;
  align-items: flex-start;
  gap: var(--s-2);
}

.activity-row > .form-grid {
  flex: 1;
  min-width: 0;
}

.row-action {
  flex-shrink: 0;
  /* The height of a FormField label row plus its gap, so the button sits level with the inputs. */
  margin-top: calc(1.375rem + var(--s-1));
  min-height: var(--touch);
}

.activities {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
}

.activity {
  padding: var(--s-3);
  border-radius: var(--r-2);
  background: var(--surface-2);
}

.field-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 0 var(--s-3);
}

/* Small text buttons under a field: present, but quieter than the inputs. */
.link-action {
  display: inline-flex;
  align-items: center;
  align-self: flex-start;
  gap: var(--s-1);
  min-height: 2rem;
  padding: 0;
  border: 0;
  background: none;
  color: var(--accent);
  font-size: var(--t-sm);
  font-weight: 500;
  cursor: pointer;
}

.link-action:hover {
  text-decoration: underline;
}

.link-action.remove {
  color: var(--ink-3);
}

.link-action.remove:hover {
  color: var(--danger);
}
</style>
