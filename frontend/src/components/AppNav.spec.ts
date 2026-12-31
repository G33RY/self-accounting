import { mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
// The route meta's typing (`section`) that AppNav reads.
import type {} from '@/router'

vi.mock('vue-router', () => ({ useRoute: () => ({ meta: { section: 'dashboard' } }) }))

const { default: AppNav } = await import('./AppNav.vue')
const { default: MoreView } = await import('@/views/MoreView.vue')

const stubs = { RouterLink: RouterLinkStub, LanguageSwitch: true }
/** Where the links inside [selector] lead. */
const targets = (w: VueWrapper, selector: string) =>
  w
    .findAllComponents(RouterLinkStub)
    .filter((l) => w.find(selector).element.contains(l.element))
    .map((l) => l.props().to)

describe('the phone navigation', () => {
  it('reaches Partners in one tap from the bottom bar, with four sections and More', () => {
    const w = mount(AppNav, { global: { stubs } })
    expect(targets(w, '.tabbar')).toEqual(['/', '/questions', '/documents', '/partners', '/more'])
  })

  it('lists every section the bottom bar leaves out on the More page, tax returns first', () => {
    const w = mount(MoreView, { global: { stubs } })
    expect(targets(w, 'nav')).toEqual(['/filings', '/assets', '/bank', '/calendar', '/alerts', '/settings'])
  })
})

describe('the sidebar', () => {
  it('lists the Asset library right after Partners', () => {
    const w = mount(AppNav, { global: { stubs } })
    const sidebar = targets(w, '.sidebar')
    expect(sidebar.slice(sidebar.indexOf('/partners'), sidebar.indexOf('/partners') + 2)).toEqual(['/partners', '/assets'])
    expect(w.find('.sidebar').text()).toContain('Asset library')
  })
})
