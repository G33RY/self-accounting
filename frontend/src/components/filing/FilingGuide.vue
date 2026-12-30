<script setup lang="ts">
import { computed, useId } from 'vue'
import { Calculator, Download, Landmark, PenLine } from '@lucide/vue'
import type { FilingGuide, GuideRow } from '@/api/types'
import CopyField from '@/components/CopyField.vue'
import IssueList from '@/components/IssueList.vue'
import { t } from '@/i18n'
import { useAction } from '@/lib/async'
import { downloadFile } from '@/lib/download'
import { formatDecimal, formatHuf, formatNumberHuf, serverText } from '@/lib/format'
import { paths } from '@/lib/paths'

/**
 * How to file a return by hand: where, the steps, and every value to type with its place on the
 * form. Used for an approved filing and for the yearly SZJA figures, which have no filing.
 */
const props = defineProps<{
  guide: FilingGuide
  /** The downloaded ÁNYK XML's name; the server's own name is not readable through fetchBlob. */
  xmlFileName?: string
}>()

const uid = useId()

type Prefill = NonNullable<GuideRow['prefill']>
const PREFILL_ICON = { FROM_ONLINE_SZAMLA: Landmark, BY_HAND: PenLine, COMPUTED: Calculator } as const

// The XML is fetched through the guarded client, so only an address on this origin's API is used.
const xmlUrl = computed(() => {
  const url = props.guide.xml.url
  return props.guide.xml.available && url?.startsWith('/api/') ? url : null
})
// "No field-id table" is the server's reason for every form other than the VAT return.
const xmlUnavailable = computed(() => {
  const reason = props.guide.xml.reason
  const onlyForVat = !reason || reason.key === 'guide.xml.noFieldIds'
  return [reason ? serverText(reason.message) : null, onlyForVat ? t('filings.guide.xmlOnlyVat') : null].filter(Boolean).join(' ')
})

function reference(row: GuideRow): string {
  const parts = [row.sheet, row.row ? t('filings.guide.rowRef', { row: row.row }) : null, row.column ? t('filings.guide.columnRef', { column: row.column }) : null]
  const text = parts.filter(Boolean).join(' · ')
  return text || t('filings.guide.noRef')
}

function display(row: GuideRow): string {
  const n = Number(row.value)
  if (row.unit === 'TEXT' || row.value.trim() === '' || !Number.isFinite(n)) return row.value
  if (row.unit === 'HUF') return Number.isInteger(n) ? formatHuf(n) : formatDecimal(n)
  return `${Number.isInteger(n) ? formatNumberHuf(n) : formatDecimal(n)}\u00a0${t('common.units.thousandHuf')}`
}

function prefillText(prefill: Prefill): string {
  return t(`filings.guide.prefill.${prefill}`)
}

const download = useAction(async () => {
  if (!xmlUrl.value) return
  await downloadFile(xmlUrl.value, props.xmlFileName ?? `${props.guide.form}.xml`)
})
</script>

<template>
  <div class="guide stack-lg">
    <div class="stack-sm">
      <p>
        <strong>{{ t('filings.guide.where') }}</strong> {{ serverText(guide.surface.message) }}
      </p>
      <template v-if="guide.steps.length">
        <h3 :id="`${uid}-steps`" class="sub">{{ t('filings.guide.stepsTitle') }}</h3>
        <ol class="steps" :aria-labelledby="`${uid}-steps`">
          <li v-for="(step, i) in guide.steps" :key="`${step.key}-${i}`">{{ serverText(step.message) }}</li>
        </ol>
      </template>
    </div>

    <section v-if="guide.issues.length" :aria-labelledby="`${uid}-issues`" class="stack-sm">
      <h3 :id="`${uid}-issues`" class="sub">{{ t('filings.guide.issuesTitle') }}</h3>
      <IssueList :issues="guide.issues" />
    </section>

    <section :aria-labelledby="`${uid}-xml`" class="stack-sm" data-guide-xml>
      <h3 :id="`${uid}-xml`" class="sub">{{ t('filings.guide.xmlTitle') }}</h3>
      <div v-if="xmlUrl">
        <button type="button" class="btn btn-primary" :disabled="download.pending.value" data-xml-download @click="download.run()">
          <Download :size="18" aria-hidden="true" />
          {{ download.pending.value ? t('filings.guide.xmlDownloading') : t('filings.guide.xmlDownload') }}
        </button>
      </div>
      <div v-else class="notice notice-info">
        <p>{{ xmlUnavailable }}</p>
      </div>
      <p v-if="download.error.value" class="field-error" role="alert">{{ download.error.value }}</p>
    </section>

    <p v-if="guide.sections.length" class="small secondary">{{ t('filings.guide.copyHint') }}</p>

    <section v-for="(section, si) in guide.sections" :key="`${section.title.key}-${si}`" :aria-labelledby="`${uid}-s${si}`" class="stack-sm">
      <h3 :id="`${uid}-s${si}`" class="sub">{{ serverText(section.title.message) }}</h3>
      <div class="table-wrap">
        <table class="table guide-table" :aria-labelledby="`${uid}-s${si}`">
          <thead>
            <tr>
              <th scope="col" class="ref-col">{{ t('filings.guide.location') }}</th>
              <th scope="col">{{ t('filings.guide.value') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(row, ri) in section.rows" :key="`${row.sheet}-${row.row}-${row.column}-${ri}`" data-guide-row>
              <th scope="row" class="mono small ref" :class="{ muted: !row.sheet && !row.row }">{{ reference(row) }}</th>
              <td class="value-cell">
                <CopyField :label="serverText(row.label.message)" :value="row.value" :display="display(row)" />
                <p v-if="row.prefill" class="prefill xs" :class="`prefill-${row.prefill}`" data-prefill>
                  <component :is="PREFILL_ICON[row.prefill]" :size="14" aria-hidden="true" />
                  <span>{{ prefillText(row.prefill) }}</span>
                </p>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section v-if="guide.invoicesNotInOnlineSzamla.length" :aria-labelledby="`${uid}-missing`" class="stack-sm" data-guide-missing>
      <h3 :id="`${uid}-missing`" class="sub">{{ t('filings.guide.missingTitle') }}</h3>
      <p class="notice notice-warning">{{ t('filings.guide.missingBody') }}</p>
      <ul class="missing">
        <li v-for="inv in guide.invoicesNotInOnlineSzamla" :key="inv.id">
          <RouterLink :to="paths.invoice(inv.id)">
            {{ inv.invoiceNumber ? t('common.invoiceRef', { number: inv.invoiceNumber }) : t('common.invoiceRefId') }}</RouterLink
          ><span v-if="inv.partnerName" class="muted"> · {{ inv.partnerName }}</span>
        </li>
      </ul>
    </section>

    <section v-if="guide.notes.length" :aria-labelledby="`${uid}-notes`" class="stack-sm">
      <h3 :id="`${uid}-notes`" class="sub">{{ t('filings.guide.notesTitle') }}</h3>
      <ul class="notes small secondary">
        <li v-for="(note, i) in guide.notes" :key="`${note.key}-${i}`">{{ serverText(note.message) }}</li>
      </ul>
    </section>
  </div>
</template>

<style scoped>
.sub {
  font-size: var(--t-sm);
  color: var(--ink-2);
}

.steps {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
  padding-left: var(--s-5);
}

.ref-col {
  width: 34%;
}

.ref {
  color: var(--ink-2);
  overflow-wrap: anywhere;
}

.value-cell :deep(.copy) {
  padding: 0;
}

/* A long Hungarian word in a label (társadalombiztosítási) breaks rather than push the copy button off screen. */
.value-cell :deep(.copy-label) {
  overflow-wrap: anywhere;
}

/*
 * A phone: the location and the value side by side leave the value too little room, and the copy
 * button was cut off at the right edge. The location stacks above its value instead.
 */
@media (max-width: 30rem) {
  .guide-table,
  .guide-table tbody,
  .guide-table tr,
  .guide-table th,
  .guide-table td {
    display: block;
  }

  .guide-table thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }

  .guide-table tr {
    padding: var(--s-2) 0;
    border-bottom: 1px solid var(--line);
  }

  .guide-table tr > * {
    padding: 0;
    border: 0;
  }
}

.prefill {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  margin-top: var(--s-1);
  color: var(--ink-3);
}

.prefill-FROM_ONLINE_SZAMLA {
  color: var(--warning-soft-ink);
}

.missing,
.notes {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  padding-left: var(--s-5);
}

.missing a {
  font-weight: 600;
}
</style>
