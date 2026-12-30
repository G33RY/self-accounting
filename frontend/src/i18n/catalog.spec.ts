import { describe, expect, it } from 'vitest'
import { en, hu } from './messages'

type Tree = { [key: string]: string | Tree }

function leaves(tree: Tree, prefix = ''): Map<string, string> {
  const out = new Map<string, string>()
  for (const [key, value] of Object.entries(tree)) {
    const path = prefix ? `${prefix}.${key}` : key
    if (typeof value === 'string') out.set(path, value)
    else for (const [k, v] of leaves(value, path)) out.set(k, v)
  }
  return out
}

const placeholders = (message: string) => [...message.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort()

describe('the catalogs', () => {
  const english = leaves(en)
  const hungarian = leaves(hu)

  it('have the same keys in English and Hungarian', () => {
    expect([...hungarian.keys()].sort()).toEqual([...english.keys()].sort())
  })

  it('use the same placeholders in both languages', () => {
    // The caller passes both `quarter` (Q3) and `roman` (III.); each language picks its own.
    const differByDesign = new Set(['common.time.quarter'])
    const mismatched = [...english].filter(([key, text]) => {
      if (differByDesign.has(key)) return false
      const other = hungarian.get(key)
      // Plural forms may drop {count} in a form like "one file"; compare the union across forms.
      return other !== undefined && JSON.stringify([...new Set(placeholders(text))].filter((p) => p !== 'count')) !== JSON.stringify([...new Set(placeholders(other))].filter((p) => p !== 'count'))
    })
    expect(mismatched.map(([key]) => key)).toEqual([])
  })

  it('name no code or server setting (such as MANAGED_FROM) in what the owner reads', () => {
    const coded = [...english, ...hungarian].filter(([, text]) => /\b[A-Z][A-Z0-9]*_[A-Z0-9_]+\b/.test(text))
    expect(coded.map(([key]) => key)).toEqual([])
  })

  it('have no empty messages and no unescaped @ (vue-i18n would read it as a link)', () => {
    const bad = [...english, ...hungarian].filter(([, text]) => !text.trim() || /@(?!'\})/.test(text.replace(/\{'@'\}/g, '')))
    expect(bad.map(([key]) => key)).toEqual([])
  })

  it('cite laws the English way in English (VAT Act § 127), never the Hungarian way (Áfa tv. 127. §)', () => {
    const hungarianCitation = /\d\.\s*§|Áfa tv|Szja tv|Htv\.|\bArt\. §/
    expect([...english].filter(([, text]) => hungarianCitation.test(text)).map(([key]) => key)).toEqual([])
  })

  it('say how to supply a payment reference missing from the server settings: add it there and restart the app', () => {
    expect(english.get('filings.detail.payment.referenceMissing')).toMatch(/add it there and restart the app\.$/)
    expect(hungarian.get('filings.detail.payment.referenceMissing')).toMatch(/add meg ott, és indítsd újra az alkalmazást\.$/)
  })

  it('call an alert jelzés in Hungarian, as the alerts page does, never riasztás', () => {
    expect([...hungarian].filter(([, text]) => /riasztás/i.test(text)).map(([key]) => key)).toEqual([])
  })

  it('name a Hungarian tax in English in English (local business tax (HIPA)), the abbreviation only in brackets', () => {
    // Where a table has little room it shows the abbreviation, with the full name as its hint (lib/shadow.ts figureHint).
    const tableAbbreviations = /^labels\.taxTypeShort\./
    const bare = /\b(SZJA|TB|szocho|HIPA)\b/
    const withoutBrackets = (text: string) => text.replace(/\([^()]*\)/g, '').replace(/e-SZJA/g, '')
    const wrong = [...english].filter(([key, text]) => !tableAbbreviations.test(key) && bare.test(withoutBrackets(text)))
    expect(wrong.map(([key]) => key)).toEqual([])
  })
})
