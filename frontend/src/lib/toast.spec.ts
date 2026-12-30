import { afterEach, describe, expect, it } from 'vitest'
import { toast, toasts } from './toast'

describe('toast', () => {
  afterEach(() => (toasts.value = []))

  it('shows one note at a time: a new one takes the place of the last, so notes never stack over the page', () => {
    toast('Example Payer Zrt: saved')
    toast('Example Cafe: categorised as Private')

    expect(toasts.value.map((t) => t.message)).toEqual(['Example Cafe: categorised as Private'])
  })
})
