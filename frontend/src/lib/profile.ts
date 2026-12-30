import { api, unwrap } from '@/api/client'
import type { ProfileVersion, TaxpayerProfile } from '@/api/types'

/** The saved taxpayer profile, or null before the first one is saved (a normal first-run state). */
export async function currentProfile(): Promise<ProfileVersion | null> {
  // 204 with no body until the first save.
  return (await unwrap(api.GET('/api/v1/profile'))) ?? null
}

/** Whether the business ran during any part of [year]: from the profile's start to its end, if it has one. */
export function businessRanIn(profile: Pick<TaxpayerProfile, 'businessStart' | 'businessEnd'>, year: number): boolean {
  const started = Number(profile.businessStart.slice(0, 4)) <= year
  const notYetEnded = !profile.businessEnd || Number(profile.businessEnd.slice(0, 4)) >= year
  return started && notYetEnded
}
