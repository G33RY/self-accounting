# frontend

The owner's web app (Self-accounting): a Vue 3 + Vite PWA in English and Hungarian, mobile first. The backend jar serves the
built files from `APP_STATIC_DIR` on the same origin as the API (`/api`), behind Cloudflare Access.
There is no login screen: when Access answers 401/403 or redirects to its login page, the app
reloads the page once so Access can sign the owner in again (at most once a minute).

## Commands

```sh
cd frontend
pnpm install
pnpm dev                 # http://localhost:5173, /api proxied to VITE_API_TARGET (default http://localhost:8080)
pnpm check               # typecheck + lint + unit tests + build side by side, the gate before committing
pnpm build               # dist/, point the backend's APP_STATIC_DIR here
pnpm test                # vitest (formatters per language, catalogs, invoice form, review adapter, upload, profile, approval)
pnpm test:e2e            # Playwright smoke test against a running backend, see below
```

## API client

`openapi.json` is a committed snapshot of the backend's OpenAPI document; `src/api/schema.d.ts` is
generated from it with openapi-typescript, and `src/api/client.ts` wraps openapi-fetch. The API
lives under `/api/v1`. Every POST gets an `Idempotency-Key` (one per call; a shared batch derives its
keys from the share), and the client sends it again with the same key after a lost answer or while
the server answers `409 request.idempotency_in_progress`. Errors keep the problem's `code` on
`ApiError`, so a page branches on the code, not the status; only a 401 or Access's login redirect
reloads the page. After an API change, regenerate both in one step, from a running backend or a file:

```sh
pnpm gen:api http://localhost:8080/api/openapi.json   # refresh the snapshot from a running backend
pnpm gen:api path/to/openapi.json                     # from another file
pnpm gen:api                                          # regenerate types from the committed snapshot
```

Then `pnpm typecheck` shows every call that no longer matches.

`src/api/review.ts` is the one place that reads the invoice review contract: per-field provenance
(server paths like `lines[0].netAmount` become the form's `lines.0.netAmount`, string values become
numbers), failed checks and other findings, confirm (`{override, reason}`; a failed check needs a
reason), re-extraction proposals and their acceptance, and the audit log's before → after values.
Verification (`AI_UNVERIFIED`, `NAV_VERIFIED`, `OWNER_VERIFIED`, `MANUAL`) always comes from the
server. A re-extraction proposal is accepted once, which saves the invoice: either the ticked fields
or all of them (values the owner typed and NAV's stay), so it is disabled while the form has unsaved
edits. The invoice list carries no check results, so "needs a fix" there means the source reported
problems (`sourceIssues`).

## Languages

English is the default; Hungarian is chosen in Settings › Appearance or on the More page, kept in
`localStorage` and never guessed from the browser. The choice is also sent to the server
(`PUT /api/v1/settings`), so Telegram messages follow it; a device with no choice of its own starts in
the server's language (`src/lib/language.ts`). `<html lang>` follows the choice. Every UI string
lives in `src/i18n/messages/<area>.ts` as an `en` catalog and a `hu: Catalog<typeof en>` one, so a
key missing from Hungarian fails the typecheck. Components use `t`, `tn` (plurals) and `has` from
`src/i18n`, whose keys are typed: a misspelt key fails the typecheck too (vue-i18n's own `t` is not
used for that reason). A unit test also checks that both catalogs have the same keys and placeholders.

Amounts and dates follow the language: `HUF 36,000` and `20 January 2027` in English (en-GB),
`36 000 Ft` and `2027. január 20.` in Hungarian. Typed amounts are read the same way (a comma is a
thousands separator in English and the decimal mark in Hungarian). API requests send
`Accept-Language`, and the server's texts (`{key, params, message}`) arrive already in that language,
so the app shows their `message` and reloads loaded data when the language changes. Issues still
use the catalog's title and next step for their `code` when it has one, with the server's message
as the detail.

## Addresses

Pages have English paths (`/filings`, `/documents`, `/documents/invoice/:id`, `/documents/file/:id`,
`/questions`, `/partners`, `/partners/:id`, `/assets`, `/assets/:id`, `/bank`, `/calendar`, `/alerts`, `/settings`, `/share`), all built in `src/lib/paths.ts`.
The first version's Hungarian paths (`/bizonylatok/szamla/:id`, `/bevallasok`, …) and query
parameters (`?szures=`, `?nezet=`, `?szamla=`) redirect to the new ones, so old Telegram links keep
working.

## Navigation

Wide screens have a sidebar with every section. A phone has a bottom bar of five: the four sections
the owner opens most on a phone, one tap away (Overview, Questions, Documents, Partners), then More,
which lists the rest (Tax returns first, Asset library, Bank, Calendar, Alerts, Settings) and the language switch.
Tax returns are monthly and reached from the Overview and the notifications' links, so they wait
behind More; a section added later goes to More unless it is used more often on a phone than one
in the bar. `src/components/AppNav.spec.ts` pins both lists.

The invoice review page (`/documents/invoice/:id`, the Telegram deep link) shows the document next to
the form on wide screens and folded above it on phones. PDFs are drawn with pdf.js (loaded on that
page only and left out of the service worker's precache), zoomable with a pinch, Ctrl + wheel or the
buttons.
Fields that are empty and optional wait behind "More details", the exchange-rate group shows only
for a foreign currency, and a line's HUF amounts are read-only: once its amounts or the rate change,
the save leaves them empty for the server to work out again. A source badge appears only on a value
that did not come from the invoice's usual source, or that Claude was unsure about. The action bar is
one sticky row: the main action (Save while edits wait, else confirm) and a More menu; the way past a
failing check ("confirm with a reason") sits in the check card. The bar's Save is the form's submit
button, so Enter in a single-line field saves the same way (not while a save is running, and not while
Confirm is the main action); `e2e/invoice-save.spec.ts` checks it in a real browser, with the API
answered in the test. `/documents?ids=1,2` lists just those
invoices (the Overview's issue lines link there).

## Forms

Every form uses one set of controls in `src/components/form/`: `FormField` (single-line label, badges
after it, hint and error), `FormSelect` (a select-only combobox with a styled list, for short lists),
`FormCombobox` (a searchable list, [below](#choice-lists-and-formcombobox)), `DateInput`
(typed year first so day and month cannot be swapped, `2026-12-27` or `2026. 12. 27.`, with a calendar; the model is
ISO), and `AmountInput` (right-aligned figures with the unit inside). They sit in a `.form-grid`
(`src/styles/base.css`), twelve columns sized by the form's own width: one field per row when narrow,
two, then three. Popovers open upwards rather than under a bar marked `data-bottom-bar`
(`src/lib/popover.ts`). Explanations go in an `InfoTip` instead of a sentence under the field.

### Choice lists and `FormCombobox`

Fixed lists come from the server, which checks against them (`GET /api/v1/reference`, plus
`/reference/activity-codes` and `/reference/settlements`), as codes; `src/lib/reference.ts` turns
them into options named in the UI language (`Intl.DisplayNames` for countries and currencies, the
catalogs for the rest). Short lists (about ten options or fewer) use `FormSelect`: the invoice's
exchange-rate source and line VAT treatment (the server's list for the invoice's direction), the
profile's cost ratio (the rule book's ratios for the period's start year). Longer ones, and anything
searched on the server, use `FormCombobox`: the invoice's countries, currency and line VAT rate, the
profile's TEÁOR class (a saved code the list lacks is shown with a warning and still saves) and HIPA
municipality (one choice fills its name and KSH code).

`FormCombobox` (`src/components/form/FormCombobox.vue`) is the WAI-ARIA editable combobox with list
autocomplete. The model is the option's `value` (a code or an id); the input shows its `label`.

| Prop | Meaning |
| --- | --- |
| `id`, `modelValue` (`v-model`) | The input's id (for `FormField`) and the chosen value; `''` is none. |
| `options: ComboOption[]` | Static mode: the whole list, filtered in the browser. `ComboOption` is `{ value, label, hint?, group?, action? }`; options of one `group` must be next to each other, and the group text is their heading. An `action` ("+ New partner") is a command, not a result: the result count leaves it out and the list still says nothing matches. |
| `load(query, signal) => Promise<ComboOption[]>` | Async mode, instead of `options`: called 200 ms after the last keystroke, and on the first opening with an empty query. The previous call's `signal` is aborted first and an aborted answer is dropped. A rejected promise shows "Could not load the list. Type again to retry."; the next keystroke loads again. |
| `selectedLabel` | Async mode: the label of the chosen value while it is not among the loaded options (e.g. the partner's name on first render). |
| `labelFor(value)` | The text for a value that is not an option: a saved code the list lacks, or a typed custom value. Default: the value itself. |
| `allowCustom` | A typed value that is not listed is accepted: "Use “…”" is offered last, Enter takes it, and leaving the field keeps it. Typed text equal to a listed label or value chooses that option instead. |
| `noMatchText` | What the list says when nothing matches (default "No matches"), e.g. "No partner matches". |
| `placeholder`, `invalid`, `describedby`, `disabled` | As on `FormSelect`. |
| `inputmode`, `enterkeyhint` | The phone keyboard (default `search` / `search`; the VAT rate uses `decimal` / `done`). |

Events: `update:modelValue` with the chosen value (`''` after the clear button), and `select` with the
whole chosen option, for a choice that fills more than one field.

Filtering ignores case and accents (`nemet` finds `Németország`), needs every typed word somewhere in
the label or value, and puts labels starting with the query first within each group. Only
Enter or a click chooses; leaving the field otherwise shows the chosen option again. Arrows and Page
Up/Down move the highlight (`aria-activedescendant`; focus stays in the input), Enter chooses, Escape
closes (and, when already closed, undoes the typing), Tab leaves. A polite live region reads "N
results", the no-match text or the loading state. The list opens on the chosen option, highlighted
and scrolled into view. At most 200 options are rendered (before typing, the 200 around the chosen
option); a note asks to type to narrow the rest. Options are at least 44 px tall, the list opens
upwards over a `data-bottom-bar` and shrinks to the room the on-screen keyboard leaves
(`visualViewport`), and the clear button is named "Clear".

A server search (the partner pick) passes `load`, which calls the list endpoint with the query and
the signal, `selectedLabel` for the current partner, and `noMatchText`.

`PartnerPick` (`src/components/partner/PartnerPick.vue`) is that pick: `FormCombobox` in async mode
over `GET /api/v1/partners?q=` (20 at a time, `src/lib/partners.ts`), each option the partner's name
with its tax number and country as the hint. With `newOption` the list starts with "+ New partner
from this invoice" (an `action`), which emits `create-new` instead of changing the model. On the invoice page it is
the first field of the partner's side (the supplier of a purchase, the customer of a sale), part of
the form: it marks the form unsaved and goes out with Save as `partner: {partnerId, reason}` in the
same PATCH (`src/lib/invoice-partner.ts`); a badge says how the link was made, the printed fields
follow under "As printed on the invoice", and when the server answers
`error.invoice.partnerNeedsReason` (the printed tax number is another partner's) a required reason
field appears. It appears before Save too: when the pick or the printed tax number changes, the page
looks the number up (`GET /api/v1/partners?q=<törzsszám>`) and, when another partner holds it, names
that partner and asks for the reason. In the bank editor a link the server made (from the paid invoice or the name) is
shown but not sent back, so it stays automatic; the owner's own choice is sent as `partnerId`.

## Entering an invoice by hand

Documents › "Enter by hand" (`/documents/by-hand`) takes one file and sends it to
`POST /api/v1/invoices/by-hand`: the server keeps the file without reading it and makes an empty draft
of it, which opens on the invoice page to be filled in. The same file again opens the draft already
made from it, and a reading already under way when the owner chose to enter it by hand adds no
second invoice.

## Partners

`/partners` lists the partners: a debounced server search (`q`), the All / Suppliers / Customers
filter (`role`), both kept in the address; this year's top five suppliers by gross and customers by
net; each row with its tax number, invoice count, last invoice date and year-to-date amount, and
"New" (read from a document nobody confirmed) and "Possible duplicate" chips. "+ Partner" opens a
short create form. `/partners/:id` shows the partner's facts (address with its source and date, the
NAV taxpayer lookup state; when the lookup gave up, "Look up again" puts it back in line and the
state reads pending), Edit, Merge with… (pick, a side-by-side preview, and a choice for every
decision the two hold differently before Merge is enabled) and Split off… (invoices and identifiers
to move to a new partner). Its figures (`PartnerFigures`) follow a period picker (this year, last 12
months, last year, custom); a tile without data shows "—", never 0, and the bar chart has the same
numbers in a visually hidden table. Tabs hold the partner's invoices, bank rows, the names and
identifiers it is known by, and the decisions panel (`PUT /partners/{id}/decisions`, changed fields
only). "This supplier’s invoices are due on their issue date" is a tick box there, with what it means
and changes under it: ticked it sends `DUE_ON_ISSUE: "true"`, unticked `null` (never `false`). When
that setting gave an invoice its due date (`supplyDate.dueOnIssue`), the invoice page's "Supply date"
panel says so, with a link to the partner's page to change it. While a period waits for its due date
(`supplyDate.missing == DUE_DATE`) and the invoice has a partner, that panel also offers "This
supplier’s invoices are always due on their issue date": an inline confirmation says it applies to
every invoice from that supplier, then it reads the partner's version, sets the decision with
`If-Match` and reloads the invoice. It is not offered while the invoice has unsaved changes. A tax number another partner already
has is refused with a link to that partner (`PartnerActionError`, from the problem's `params`).

The yearly HIPA return's page asks for the HIPA advance paid for its year (`GET`, `PUT
/api/v1/filings/hipa-advance/{year}`), which the return waits for; saving it recalculates the returns and opens the
new version. An approved filing shows the manual submission guide (`GET /api/v1/filings/{id}/guide`): the steps,
every value with a copy button and its place on the form, and which rows NAV pre-fills. The VAT
return (2665) also offers the ÁNYK XML when the server can build it; otherwise the server's reason is
shown. Marking a filing submitted needs NAV's érkeztetési szám and can attach the receipt PDF
(multipart). The yearly SZJA guide is at `/filings/annual-income-tax/:year`, linked from Filings for last year;
both offer only years the business ran in (the profile's start and end), so Filings has no guide
until the business's first year has ended.

## Asset library

`/assets` ("Asset library", Hungarian "Eszköznyilvántartás", after Partners in the sidebar) lists the
VAT register of capital assets, with the All / In use / Sold / Disposed of filter kept in the address.
Each row shows the kind, the first month of use, the deducted VAT and the status; an unknown VAT reads
"VAT not known yet", never 0. The empty list says to add the first asset from a purchase invoice
line. `/assets/:id` shows the facts with the month until which the VAT can be adjusted, each purchase
line with its invoice link and VAT (or why it is unknown), the sale, lost links (Dismiss) and the
history in the server's words. Edit, "Mark as disposed of" (or "Take back the disposal") and Delete
(after a confirmation) write with `If-Match`; a line can be removed from the asset, after a
confirmation. All calls are in `src/api/assets.ts`.

On the invoice page each saved line has its asset controls (`LineAssetActions`): a purchase line shows
an "Asset: <name>" chip linking to its asset, or "Make it an asset" (a new asset, its name and month
prefilled from the line and the delivery date, or an upgrade of an asset in use) and "Not an asset";
a sale line has the "Sells asset" picker of the assets in use. They save at once, so they wait while
the form has unsaved changes. "Not an asset" and the sale link save through
`PUT /api/v1/invoices/{id}/lines/{lineNo}/asset-mark` (`markInvoiceLine` in `src/api/review.ts`), which
changes only that line; a page opened before another change gets "Reload the latest". The invoice
`PATCH` still resends every line with its links (`assetId`, `soldAssetId`, `notAsset`): a line edit
that dropped them would clear them. `src/lib/invoice-form.spec.ts` pins that. Removing a line that is
in an asset, or sells one, asks first. The invoice's history shows an asset entry's line and asset,
the asset as a link while it exists.

A VAT return that waits for a capital asset answer (`CAPITAL_ASSET_ADJUSTMENT_UNANSWERED`) shows the
questions (`CapitalAssetPanel`, `GET /api/v1/filings/{id}/capital-asset-adjustments`): the asset sold or
the day the VAT scheme ends, the purchases it may concern, and the answer: no adjustment, VAT to pay
back (row 35, base and tax) or a further deduction (row 75, tax). A question that changed since it was
answered shows the old answer and asks again. Saving recalculates the returns and opens the new
version, as the HIPA advance does.

## The accountant's returns (shadow phase)

Periods before the switchover month (`managedFrom`, Settings → Where the app takes over) are the
accountant's: their filings are `EXTERNAL`, never tasks. When the server sets that month
(`MANAGED_FROM`, `managedFromSource: ENV`), Settings shows it read-only and saves leave it alone.

Until the app's first own return is due, each of the accountant's returns is compared with the app's own figures
(`GET /api/v1/filings/shadow`, `/api/v1/filings/{id}/shadow`). The list puts the result on the accountant's filing's chip
(Match, Difference, Not recorded, Can't compute), the Overview counts them in one card, and the
filing page compares them figure by figure (`src/components/filing/ShadowCompare.vue`, rules in
`src/lib/shadow.ts`): the rows with a figure on either side, differences highlighted, the bank's
payment for each tax in one line. The accountant's figures come from their uploaded return (Claude reads them; they
show as AI-read until the owner checks and saves them) or are typed: VAT rows in thousand forints
(84, 85 and 86 are always needed), 2658 and HIPA in forints.

## Sharing files to the app (Web Share Target)

Installed on a phone (add to the home screen), the app appears in the system share sheet for PDFs,
images and XML. The manifest's `share_target` makes the share sheet POST the files as
`multipart/form-data` to `/share`. The service worker (`src/sw.ts`) answers that POST itself:
it stores the files in IndexedDB and redirects (303) to `/share?id=<batch>`. That page reads the
batch, uploads it to `POST /api/v1/documents` and deletes it once the upload succeeded, so a reload
never uploads twice and a failed upload can be retried from the same page. An app installed before
the rename still posts to `/megosztas`; the service worker accepts that address too.

The service worker never caches `/api/`, and page navigations go to the network first so an
expired Access session can still redirect to the login page.

## End-to-end smoke test

`e2e/smoke.spec.ts` checks that the dashboard loads in English, the language switch works and
is sent to the server (stubbed, so the shared setting stays), a device without a choice starts in the
server's language, old addresses redirect, a PDF uploads and is listed, a filing opens, an approved
one shows how to file it, the annual SZJA guide loads its figures, and the invoice review page edits,
saves and confirms an invoice, also with a reason (against a stubbed invoice, so it does not depend
on Claude having read anything), and on the bank page, at 1440 and 375 px, an invented BinX export
imports through the file field and shows its rows and period, and an import with nothing chosen says
what to choose. Each test chooses its language on the device (`locale` in
`localStorage`, as Settings does), so the server's language setting never decides what a test reads.
It needs a running backend with a taxpayer profile; the filing and guide cases are skipped when the
backend has no filing, no approved filing or no finished business year, and the BinX case when it
has no BinX account (start it with `BANK_ACCOUNTS_FILE` pointing at a copy of
`deploy/bank-accounts.example.json`).
`e2e/layout.spec.ts` checks the layout on 360 and 375 px phones (whole Hungarian dates, a toast
above the bottom bars, legible field hints, the partner page's NAV lookup label inside its card) and
answers the API itself, so it needs no backend:
`pnpm exec playwright test e2e/layout.spec.ts --project=mobile`.
`e2e/filing-page.spec.ts` checks the VAT return page the same way, at 375 and 1440 px in English and
Hungarian: the payment summary first on a phone, the Versions card on one line per text, and the
blocking issues in Hungarian when a device without its own language takes the server's Hungarian
while the page is loading:
`pnpm exec playwright test e2e/filing-page.spec.ts --project=desktop`.
`e2e/dashboard.spec.ts`, `e2e/filings-list.spec.ts` and `e2e/bank-page.spec.ts` check the Overview,
the tax returns list and the bank page on a 375 px phone in both languages, also with the API
answered in the test: Overview rows within three lines, return names and file names broken only
between their parts, a page whose code does not arrive saying so with a retry, the bank filter
above the tab bar, and the bank import's error as the app's error notice:
`pnpm exec playwright test e2e/dashboard.spec.ts e2e/filings-list.spec.ts e2e/bank-page.spec.ts --project=mobile`.

```sh
VITE_API_TARGET=http://localhost:8080 pnpm test:e2e        # starts the Vite dev server itself
E2E_BASE_URL=http://localhost:8080 pnpm test:e2e           # tests the build the jar serves
PW_CHANNEL=chrome pnpm test:e2e                            # use installed Chrome instead of Playwright's Chromium
```

## Icons

`public/favicon.svg` is the source; `node scripts/icons.mjs public/favicon.svg public` renders the
PNG app icons from it (needs Chrome, or `PW_CHANNEL=` for Playwright's Chromium).
