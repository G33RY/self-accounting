import type { Catalog } from '../catalog'

/** The shared form controls (date field, calendar, searchable list, "more details"). */
export const en = {
  date: {
    pick: 'Choose a date',
    calendar: 'Calendar',
    previousMonth: 'Previous month',
    nextMonth: 'Next month',
    today: 'Today',
    clear: 'Clear',
  },
  combobox: {
    clear: 'Clear',
    noMatch: 'No matches',
    results: '{count} result | {count} results',
    loading: 'Loading…',
    loadFailed: 'Could not load the list. Type again to retry.',
    useTyped: 'Use “{value}”',
    narrow: 'Showing {shown} of {count}: type to narrow the list.',
  },
  moreDetails: 'More details',
  fewerDetails: 'Fewer details',
}

export const hu: Catalog<typeof en> = {
  date: {
    pick: 'Dátum választása',
    calendar: 'Naptár',
    previousMonth: 'Előző hónap',
    nextMonth: 'Következő hónap',
    today: 'Ma',
    clear: 'Törlés',
  },
  combobox: {
    clear: 'Törlés',
    noMatch: 'Nincs találat',
    results: '{count} találat',
    loading: 'Betöltés…',
    loadFailed: 'Nem sikerült betölteni a listát. Módosítsd a keresést az újrapróbáláshoz.',
    useTyped: '„{value}” használata',
    narrow: '{count} elemből {shown} látszik: gépelj a szűkítéshez.',
  },
  moreDetails: 'További adatok',
  fewerDetails: 'Kevesebb adat',
}
