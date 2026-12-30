import { describe, expect, it } from 'vitest'
import { en } from './messages'

/** Every string under a catalog branch, with its path. */
function leaves(node: unknown, path: string): [string, string][] {
  if (typeof node === 'string') return [[path, node]]
  if (node && typeof node === 'object') return Object.entries(node).flatMap(([k, v]) => leaves(v, path ? `${path}.${k}` : k))
  return []
}

/**
 * The owner's official mailbox at the state (Ügyfélkapu tárhely), where NAV and other offices send
 * documents: English calls it "your Ügyfélkapu storage" and gives the Hungarian word in brackets,
 * never the bare Hungarian word or another name.
 */
const UNTRANSLATED = /tárhely|storage space|your storage\b/i
const NAMED = /Ügyfélkapu storage \(tárhely\)/g

describe('English names for the tárhely', () => {
  it('says "your Ügyfélkapu storage (tárhely)", never the bare Hungarian word', () => {
    const offending = leaves(en, '')
      .filter(([, text]) => UNTRANSLATED.test(text.replace(NAMED, '')))
      .map(([path, text]) => `${path}: ${text}`)

    expect(offending).toEqual([])
    expect(en.filings.detail.submission.submissionRefHint).toBe('NAV sends it to your Ügyfélkapu storage (tárhely) after you submit.')
    expect(en.issues.NAV_NOTICE.title).toBe('A notice from NAV arrived in your Ügyfélkapu storage (tárhely).')
  })
})
