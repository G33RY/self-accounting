import type { Catalog } from '../catalog'

/** The Alerts page (AlertsView). Alert messages come from the backend. */
export const en = {
  includeAcked: 'Show acknowledged',
  emptyTitle: 'No unacknowledged alerts',
  emptyBody: 'Problems and NAV notices show up here and on Telegram.',
  ack: 'Acknowledge',
  acking: 'Acknowledging…',
  acked: 'Alert acknowledged.',
  ackedAt: 'Acknowledged {date}',
}

export const hu: Catalog<typeof en> = {
  includeAcked: 'Nyugtázottak is',
  emptyTitle: 'Nincs nyugtázatlan jelzés',
  emptyBody: 'Az elakadások és a NAV-értesítések itt és Telegramon jelennek meg.',
  ack: 'Nyugtázom',
  acking: 'Nyugtázás…',
  acked: 'Jelzés nyugtázva.',
  ackedAt: 'Nyugtázva {date}',
}
