import type { Catalog } from '../catalog'

/** The Questions page (QuestionsView). Question texts and options come from the backend. */
export const en = {
  emptyTitle: 'No open questions',
  emptyBody: 'Doubts about invoices or bank items show up here and on Telegram.',
  saved: 'Answer saved: {answer}',
  noOptions: 'No answers to choose from; open the item.',
  answeredTitle: 'Answered earlier',
  answeredEmpty: 'No answered questions yet.',
  answer: 'Answer:',
  via: {
    WEB: 'on the web',
    TELEGRAM: 'on Telegram',
  },
  /** After "Revenue (I will link it to an invoice)": whether the credit pays a sale, as the returns count it. */
  revenue: {
    pays: 'Saved as revenue. It pays invoice {invoices}. | Saved as revenue. It pays invoices {invoices}.',
    openInvoice: 'Open invoice {number}',
    notLinked: 'Saved as revenue. It is not linked to an invoice yet. Choose its invoice on the Bank page, under “{field}”.',
    link: 'Link it to an invoice',
    unknown: 'Saved as revenue. Whether it pays an invoice shows on the Bank page.',
    openRow: 'Open it on the Bank page',
  },
}

export const hu: Catalog<typeof en> = {
  emptyTitle: 'Nincs nyitott kérdés',
  emptyBody: 'A számlákkal és banki tételekkel kapcsolatos kérdések itt és Telegramon jelennek meg.',
  saved: 'Válasz elmentve: {answer}',
  noOptions: 'Nincs választható válasz; nyisd meg a tételt.',
  answeredTitle: 'Korábban megválaszolt',
  answeredEmpty: 'Még nincs megválaszolt kérdés.',
  answer: 'Válasz:',
  via: {
    WEB: 'weben',
    TELEGRAM: 'Telegramon',
  },
  revenue: {
    pays: 'Bevételként mentve. A(z) {invoices} számlát fizeti. | Bevételként mentve. A(z) {invoices} számlákat fizeti.',
    openInvoice: 'A(z) {number} számla megnyitása',
    notLinked: 'Bevételként mentve. Még nincs számlához kötve. A Bank oldalon válaszd ki a számláját a „{field}” mezőben.',
    link: 'Számlához kötés',
    unknown: 'Bevételként mentve. Hogy melyik számlát fizeti, a Bank oldalon látod.',
    openRow: 'Megnyitás a Bank oldalon',
  },
}
