import { describe, expect, it } from 'vitest'
import { hu } from './messages'

/** Every string under a catalog branch, with its path. */
function leaves(node: unknown, path: string): [string, string][] {
  if (typeof node === 'string') return [[path, node]]
  if (node && typeof node === 'object') return Object.entries(node).flatMap(([k, v]) => leaves(v, path ? `${path}.${k}` : k))
  return []
}

/** "Beadás" and its verb forms (beadva, beadott, add be, adja be …), and "beküldött" with the wrong suffix. */
const OLD_VERB = /bead|be van adva|küldöttnak|\b(ad|add|adod|adom|adja|adta|adták|adhatod|adható) be\b/i

describe('Hungarian filing verb', () => {
  it('says beküld for filing a return everywhere, never bead, as the NAV submission does', () => {
    const offending = leaves(hu, '')
      .filter(([, text]) => OLD_VERB.test(text))
      .map(([path, text]) => `${path}: ${text}`)

    expect(offending).toEqual([])
    expect(hu.labels.filingState.SUBMITTED).toBe('Beküldve')
    expect(hu.filings.detail.submission.title).toBe('Beküldés')
  })
})
