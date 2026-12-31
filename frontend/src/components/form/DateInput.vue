<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, useId, watch } from 'vue'
import { CalendarDays, ChevronLeft, ChevronRight } from '@lucide/vue'
import { locale, t } from '@/i18n'
import { placePopover } from '@/lib/popover'
import { datePattern, formatDateInput, isIsoDate, maskDateInput, monthGrid, parseDateInput, shiftDate } from '@/lib/date-input'
import { formatDateInSentence } from '@/lib/format'

/**
 * A date shown the way the app writes days ("27 December 2026") and, while it has focus, typed in
 * the language's year-first form ("2026-12-27", "2026. 12. 27.") so day and month cannot be swapped;
 * with a small calendar. The model is ISO or empty; while the text is not a real date the model holds
 * the text as typed, so the form's check reports it rather than keeping the previous date.
 */
const props = defineProps<{
  id: string
  modelValue: string
  invalid?: boolean
  describedby?: string
  /** The day the calendar opens on when the field is empty. */
  today?: string
}>()
const emit = defineEmits<{ 'update:modelValue': [value: string] }>()

const text = ref(formatDateInput(props.modelValue, locale.value))
watch([() => props.modelValue, locale], ([value, lang]) => {
  // Only a change from outside (loading, discarding, NAV's value) or a language switch rewrites the text.
  if (isIsoDate(value)) {
    if (parseDateInput(text.value) !== value) text.value = formatDateInput(value, lang)
  } else if (value.trim() !== text.value.trim()) {
    text.value = value
  }
})

function onInput(event: Event) {
  const input = event.target as HTMLInputElement
  const atEnd = input.selectionStart === input.value.length
  const grew = input.value.length > text.value.length
  // Only digits and separators are shaped as they are typed: a day in words stays as typed, so the form can say how to write it.
  const numeric = /^[\d\s./-]*$/.test(input.value)
  text.value = atEnd && grew && numeric ? maskDateInput(input.value, locale.value) : input.value
  if (text.value !== input.value) input.value = text.value
  const trimmed = text.value.trim()
  emit('update:modelValue', trimmed === '' ? '' : (parseDateInput(trimmed) ?? trimmed))
}

const focused = ref(false)
const shown = computed(() => {
  const iso = parseDateInput(text.value)
  return focused.value || !iso ? text.value : formatDateInSentence(iso)
})

function onFocus() {
  focused.value = true
}

function onBlur() {
  focused.value = false
  const iso = parseDateInput(text.value)
  if (iso) text.value = formatDateInput(iso, locale.value)
}

// ---- calendar ------------------------------------------------------------------------------------
const open = ref(false)
const root = ref<HTMLElement>()
const toggle = ref<HTMLButtonElement>()
const grid = ref<HTMLElement>()
const dialogId = useId()
const titleId = useId()
const focusDay = ref('')
const upward = ref(false)
const shift = ref(0)

const todayIso = computed(() => props.today ?? new Date().toISOString().slice(0, 10))
const page = computed(() => {
  const [y, m] = focusDay.value.split('-').map(Number)
  return { year: y ?? 2000, month: m ?? 1 }
})
const days = computed(() => monthGrid(page.value.year, page.value.month))
const monthTitle = computed(() =>
  new Intl.DateTimeFormat(locale.value === 'hu' ? 'hu-HU' : 'en-GB', { year: 'numeric', month: 'long', timeZone: 'UTC' }).format(
    Date.UTC(page.value.year, page.value.month - 1, 1),
  ),
)
const weekdays = computed(() => {
  const f = new Intl.DateTimeFormat(locale.value === 'hu' ? 'hu-HU' : 'en-GB', { weekday: 'narrow', timeZone: 'UTC' })
  // 2024-01-01 was a Monday.
  return Array.from({ length: 7 }, (_, i) => f.format(Date.UTC(2024, 0, 1 + i)))
})
const dayLabel = (iso: string) => new Intl.DateTimeFormat(locale.value === 'hu' ? 'hu-HU' : 'en-GB', { dateStyle: 'full', timeZone: 'UTC' }).format(new Date(`${iso}T00:00:00Z`))

async function show() {
  focusDay.value = isIsoDate(props.modelValue) ? props.modelValue : todayIso.value
  if (root.value) {
    const rem = parseFloat(getComputedStyle(document.documentElement).fontSize)
    const place = placePopover(root.value, { width: 18 * rem, height: 23 * rem }, 'end')
    upward.value = place.upward
    shift.value = place.shift
  }
  open.value = true
  await nextTick()
  focusCurrent()
}

function close(returnFocus = true) {
  open.value = false
  if (returnFocus) toggle.value?.focus()
}

function focusCurrent() {
  grid.value?.querySelector<HTMLButtonElement>(`[data-day="${focusDay.value}"]`)?.focus()
}

function pick(iso: string) {
  text.value = formatDateInput(iso, locale.value)
  emit('update:modelValue', iso)
  close()
}

async function move(by: { days?: number; months?: number }) {
  focusDay.value = shiftDate(focusDay.value, by)
  await nextTick()
  focusCurrent()
}

function onGridKey(event: KeyboardEvent) {
  const weekday = (new Date(`${focusDay.value}T00:00:00Z`).getUTCDay() + 6) % 7
  const moves: Record<string, { days?: number; months?: number }> = {
    ArrowLeft: { days: -1 },
    ArrowRight: { days: 1 },
    ArrowUp: { days: -7 },
    ArrowDown: { days: 7 },
    Home: { days: -weekday },
    End: { days: 6 - weekday },
    PageUp: { months: -1 },
    PageDown: { months: 1 },
  }
  const by = moves[event.key]
  if (by) {
    event.preventDefault()
    void move(by)
  }
}

function onDialogKey(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    close()
  }
}

function onOutside(event: PointerEvent) {
  if (!root.value?.contains(event.target as Node)) close(false)
}

watch(open, (isOpen) => {
  if (isOpen) document.addEventListener('pointerdown', onOutside)
  else document.removeEventListener('pointerdown', onOutside)
})
onBeforeUnmount(() => document.removeEventListener('pointerdown', onOutside))
</script>

<template>
  <div ref="root" class="input affix date-input" :class="{ invalid: props.invalid }">
    <input
      :id="props.id"
      class="affix-field"
      inputmode="numeric"
      autocomplete="off"
      :value="shown"
      :placeholder="datePattern(locale)"
      :aria-invalid="props.invalid || undefined"
      :aria-describedby="props.describedby"
      @input="onInput"
      @focus="onFocus"
      @blur="onBlur"
    />
    <button
      ref="toggle"
      type="button"
      class="affix-button"
      :aria-label="t('form.date.pick')"
      :aria-expanded="open"
      :aria-controls="open ? dialogId : undefined"
      @click="open ? close() : show()"
    >
      <CalendarDays :size="18" aria-hidden="true" />
    </button>

    <div v-if="open" :id="dialogId" class="calendar" :class="{ upward }" :style="{ '--shift': `${shift}px` }" role="dialog" :aria-labelledby="titleId" @keydown="onDialogKey">
      <div class="cal-head">
        <button type="button" class="cal-nav" :aria-label="t('form.date.previousMonth')" @click="move({ months: -1 })">
          <ChevronLeft :size="18" aria-hidden="true" />
        </button>
        <span :id="titleId" class="cal-title" aria-live="polite">{{ monthTitle }}</span>
        <button type="button" class="cal-nav" :aria-label="t('form.date.nextMonth')" @click="move({ months: 1 })">
          <ChevronRight :size="18" aria-hidden="true" />
        </button>
      </div>
      <div ref="grid" class="cal-grid" role="group" :aria-label="t('form.date.calendar')" @keydown="onGridKey">
        <span v-for="(w, i) in weekdays" :key="`w${i}`" class="cal-weekday" aria-hidden="true">{{ w }}</span>
        <button
          v-for="d in days"
          :key="d.iso"
          type="button"
          class="cal-day num"
          :class="{ outside: !d.inMonth, today: d.iso === todayIso }"
          :data-day="d.iso"
          :tabindex="d.iso === focusDay ? 0 : -1"
          :aria-label="dayLabel(d.iso)"
          :aria-pressed="d.iso === props.modelValue"
          :aria-current="d.iso === todayIso ? 'date' : undefined"
          @click="pick(d.iso)"
          @focus="focusDay = d.iso"
        >
          {{ d.day }}
        </button>
      </div>
      <div class="cal-foot">
        <button type="button" class="btn btn-sm btn-ghost" @click="pick(todayIso)">{{ t('form.date.today') }}</button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.date-input {
  position: relative;
  /* A slimmer frame than other inputs, so a Hungarian date ("2026. 11. 30.") fits a half-width field on a wider phone. */
  gap: var(--s-1);
  padding-left: var(--s-2);
}

.affix-field::placeholder {
  color: transparent;
}

.affix-field:focus::placeholder {
  color: var(--ink-3);
}

.calendar {
  position: absolute;
  top: calc(100% + var(--s-1));
  right: 0;
  z-index: 50;
  width: 18rem;
  transform: translateX(var(--shift, 0));
  padding: var(--s-2);
  border: 1px solid var(--line);
  border-radius: var(--r-3);
  background: var(--surface);
  box-shadow: var(--shadow-2);
  color: var(--ink);
  cursor: default;
}

.calendar.upward {
  top: auto;
  bottom: calc(100% + var(--s-1));
}

.cal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--s-1);
}

.cal-title {
  font-weight: 600;
  font-size: var(--t-sm);
  text-transform: capitalize;
}

.cal-nav,
.cal-day {
  display: grid;
  place-items: center;
  border: 0;
  border-radius: var(--r-1);
  background: none;
  color: inherit;
  font: inherit;
  cursor: pointer;
}

.cal-nav {
  width: var(--touch);
  height: var(--touch);
}

.cal-grid {
  display: grid;
  grid-template-columns: repeat(7, 1fr);
  gap: 2px;
}

.cal-weekday {
  padding: var(--s-1) 0;
  font-size: var(--t-xs);
  color: var(--ink-3);
  text-align: center;
  text-transform: uppercase;
}

.cal-day {
  height: 2.25rem;
  font-size: var(--t-sm);
}

.cal-nav:hover,
.cal-day:hover {
  background: var(--surface-2);
}

.cal-day.outside {
  color: var(--ink-3);
}

.cal-day.today {
  box-shadow: inset 0 0 0 1px var(--line-strong);
}

.cal-day[aria-pressed='true'] {
  background: var(--accent);
  color: var(--accent-ink);
  font-weight: 600;
}

.cal-foot {
  display: flex;
  justify-content: flex-end;
  margin-top: var(--s-1);
}
</style>
