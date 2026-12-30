import { mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { inboxCounts } from '@/lib/inbox'
import { paths } from '@/lib/paths'

vi.mock('@/lib/language', () => ({ chooseLanguage: vi.fn() }))

const { default: MoreView } = await import('./MoreView.vue')

afterEach(() => {
  setLocale('en')
  inboxCounts.value = { questions: 0, alerts: 0, criticalAlerts: 0 }
})

function alertsLine() {
  inboxCounts.value = { questions: 0, alerts: 3, criticalAlerts: 2 }
  const w = mount(MoreView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  return w.findAllComponents(RouterLinkStub).find((link) => link.props('to') === paths.alerts)!.find('.row-meta').text()
}

describe('MoreView › Alerts', () => {
  it('counts the alerts and the urgent ones as one sentence, with no space before the comma', () => {
    expect(alertsLine()).toBe('3 unacknowledged alerts, 2 of them urgent')
  })

  it('reads the same way in Hungarian', () => {
    setLocale('hu')
    expect(alertsLine()).toBe('3 nyugtázatlan jelzés, ebből 2 sürgős')
  })
})
