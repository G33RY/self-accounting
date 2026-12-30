import { describe, expect, it } from 'vitest'
import { en, hu } from './messages'

/** Every string under a catalog branch, with its path. */
function leaves(node: unknown, path: string): [string, string][] {
  if (typeof node === 'string') return [[path, node]]
  if (node && typeof node === 'object') return Object.entries(node).flatMap(([k, v]) => leaves(v, `${path}.${k}`))
  return []
}

/** The Hungarian texts of NAV submission: its panel, states, documents, jobs and issues. */
const NAV_SUBMISSION_TEXTS = [
  ...leaves(hu.filings.nav, 'filings.nav'),
  ...leaves(hu.labels.navState, 'labels.navState'),
  ...leaves(hu.labels.navDocument, 'labels.navDocument'),
  ...leaves({ prepare: hu.labels.jobName['eafa-prepare'], status: hu.labels.jobName['eafa-status'] }, 'labels.jobName'),
  ...Object.entries(hu.issues)
    .filter(([code]) => code.startsWith('EAFA_'))
    .flatMap(([code, text]) => leaves(text, `issues.${code}`)),
]

/** "Beadás" and its verb forms (beadva, add be, beadod …), and the spelling "áfabevallás". */
const OLD_WORDING = /bead|be van adva|\b(ad|add|adod|adom|adja|adta|adták|adhatod|adható) be\b|áfabevallás/i

describe('Hungarian NAV submission wording', () => {
  it('says Beküldés, never Beadás, and spells ÁFA-bevallás as the page title does', () => {
    const offending = NAV_SUBMISSION_TEXTS.filter(([, text]) => OLD_WORDING.test(text)).map(([path, text]) => `${path}: ${text}`)

    expect(offending).toEqual([])
    // Vowel harmony: "beküldött" takes -nek, never -nak.
    expect(NAV_SUBMISSION_TEXTS.filter(([, text]) => /küldöttnak/.test(text))).toEqual([])
    expect(hu.labels.navDocument.VAT_DECLARATION).toBe('ÁFA-bevallás')
    expect(hu.filings.nav.title).toBe('Beküldés a NAV-nak')
  })

  it('a failed NAV check says to correct the cause and let the app make a new version, not to approve again', () => {
    expect(en.issues.EAFA_ABORTED.action).toBe(
      'Correct what NAV names; the app then makes a new version of the return for you to approve and sends it to NAV for checking. Or file this return by hand with the guide.',
    )
    expect(hu.issues.EAFA_ABORTED.action).toBe(
      'Javítsd, amit a NAV megnevez; az app ezután új verziót készít a bevallásból, amelyet jóváhagysz, és elküldi a NAV-nak ellenőrzésre. Vagy küldd be kézzel az útmutatóval.',
    )
  })
})
