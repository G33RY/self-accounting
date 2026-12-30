import type { Catalog } from '../catalog'

/** The fixed lists the forms choose from (`GET /api/v1/reference`): group headings and hints. */
export const en = {
  countryGroup: {
    HOME: 'Hungary',
    EU: 'EU member states',
    OTHER: 'Other countries',
  },
  currencyGroup: {
    COMMON: 'Most used',
    MNB: 'Quoted by MNB',
    OTHER: 'Other currencies',
  },
  noMnbRate: 'MNB publishes no rate: you will enter the rate',
  noVatRate: 'No rate on the line',
  noVatRateHint: 'Exempt, reverse charge or out of scope',
  capital: 'Capital',
  county: '{county} county',
}

export const hu: Catalog<typeof en> = {
  countryGroup: {
    HOME: 'Magyarország',
    EU: 'EU-tagállamok',
    OTHER: 'További országok',
  },
  currencyGroup: {
    COMMON: 'Leggyakoribbak',
    MNB: 'MNB által jegyzett',
    OTHER: 'További pénznemek',
  },
  noMnbRate: 'Az MNB nem jegyzi: az árfolyamot neked kell megadnod',
  noVatRate: 'A tételen nincs adómérték',
  noVatRateHint: 'Mentes, fordított adózású vagy tárgyi hatályon kívüli',
  capital: 'Főváros',
  county: '{county} vármegye',
}
