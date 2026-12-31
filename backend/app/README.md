# app

The Spring Boot application: database, REST API, schedulers, Telegram bot, e-mail intake, document
storage. Tax rules and engines live in `:core` (classification, VAT, átalány, HIPA, matching, the
obligation calendar, signals, reconciliation, self-revision); the app feeds them from the database
and acts on their results. NAV Online Számla access comes from `:nav` through the `InvoiceSource`
port. The design contract is [`docs/app-terv.md`](../../docs/app-terv.md).

## Modules

Each top-level package under `hu.gergoimre.selfaccounting.app` is a Spring Modulith module
(docs/spring-platform-adoption.md §2.1). Inside it, `api/` holds what other modules may call and
the types they pass, `events/` its domain events, `web/` its controllers and `internal/` everything
else. `<Name>Module.kt` lists the modules (and their `api` / `events`) it may use. `platform` is the
shared, open module (ids, JSON, texts, configuration, security, the web shell, jobs, event delivery)
and uses no module. Where a lower module needs an upper one, it owns a port in its `api` that the
upper module implements:

| Port | Owner | Implemented by |
| --- | --- | --- |
| `OperationalAlerts` | platform | inbox (`AlertService`) |
| `OwnerLanguageStore` | platform | settings (`SettingsRepository`) |
| `OwnerTextSerializers` | platform | invoice (`InvoiceCheckJson`) |
| `NotificationChannel` | inbox | telegram |
| `InvoiceImpactAssessor` | invoice | filing (`InvoiceCorrections`) |
| `MatchingPayments` | invoice | bank |
| `PaidInvoices` | invoice | bank |
| `PartnerReferences` | partner | invoice, bank (how many rows link a partner) |
| `PartnerInvoiceFigures` | partner | invoice |
| `PartnerPaymentFigures` | partner | bank |
| `TaxpayerRegister` | partner | nav (`NavTaxpayerRegister`, NAV `queryTaxpayer`) |
| `ForeignCurrencyDates` | fx | invoice, bank |
| `InvoicesFromDocuments` | document | invoice |
| `SubmittedFilings` | profile | filing |
| `AssetLines`, `AssetLinkWriter` | asset | invoice (`InvoiceAssetLines`, `InvoiceAssetLinks`) |
| `AssetDeductions` | asset | filing (`AssetVat`) |
| `NavSyncStatus`, `MnbFetchStatus` | nav, fx | their own internal repositories (read by operations) |

Queries are jOOQ, only in a module's `internal/*Repository` classes (and in `platform`); a module
never reads another module's tables, it calls that module's `api` or a port above. `ArchitectureTest`
forbids `JdbcClient`, jOOQ outside repositories and controllers that call repositories.

`ModularityTest` verifies the layout and writes the module diagrams and canvases to
`build/spring-modulith-docs`. Each module that publishes or listens to events has an
`@ApplicationModuleTest` (`*ModuleTest`, base `ModuleTest`) that starts it with only its dependencies.

## Build and run

```sh
cd backend
./gradlew build               # every module: compile, detekt, unit + integration tests (needs Docker)
java -jar app/build/libs/app.jar
```

The owner's spring-platform library (`hu.gergoimre.platform`) comes from Maven Central like every
other dependency; its one version is `platform` in `gradle/libs.versions.toml` (the library's
`platform-bom`). To build against a library version that is not on Central (yet), publish it with the
library's `./gradlew publishToMavenLocal`, set `platform` to that version and add
`-PplatformRepository=mavenLocal`, which takes the library's group from `~/.m2` only. The Docker
image is never built that way.

Build configuration lives in the convention plugins under `backend/build-logic/`
(`app.kotlin-conventions`, `app.spring-conventions`, `app.quality-conventions`); BOMs are imported
with Gradle's `platform()`. The Gradle daemon runs on JDK 21 (`gradle/gradle-daemon-jvm.properties`,
for detekt), the code on the JDK 25 toolchain.

Checks in `./gradlew build`:

- Formatting: spotless with ktlint (`ktlint_official`); `./gradlew spotlessApply` fixes it. Write
  invisible characters (byte-order mark, no-break space) as escapes such as `"\uFEFF"`: a literal
  one can be lost in an edit without any diff showing it.
- detekt (`config/detekt/detekt.yml`), type-resolved per source set (`detektMain`, `detektTest`,
  `detektTestFixtures`), with no baseline and no `@Suppress`: every finding fails the build. It
  forbids reading the system clock and `Thread.sleep` outside tests.
- `ArchitectureTest` (ArchUnit) forbids the same clock calls in the bytecode of all three modules;
  `GateAlignmentTest` keeps its list equal to detekt's.
- Golden files (`src/test/resources/golden/`): results captured before the spring-platform
  migration; `-PgoldenUpdate=true` rewrites them (only for an intended, explained change).

- jOOQ codegen: the build migrates the `codegen` Postgres of `backend/compose.yaml` (start it with
  `docker compose up -d codegen`; port `CODEGEN_PG_PORT`, default 5433) with the platform's schemas
  and the app's migrations, and generates the jOOQ classes into `app/build/generated-src/jooq`
  (package `hu.gergoimre.selfaccounting.app.platform.generated.jooq`, never committed). It runs only
  when a migration or the platform version changed, so other builds need no database. The Docker
  build starts its own (`deploy/with-codegen-db.sh`).

Integration tests start Postgres with Testcontainers. They need a Docker daemon; with colima and no
`DOCKER_HOST` set, the test task uses `~/.colima/default/docker.sock` on its own.

Local development uses the `local` profile: documents on disk, the platform's local edge instead of
Cloudflare Access, a local Postgres from `backend/compose.yaml` (which also has the `codegen`
database on port 5433). The local edge checks the same token shape as Access, signed with a key it
makes at each start: `GET /api/v1/dev/token?email=` (only in this profile, default
`owner@localhost`) hands one out, and the frontend's Vite proxy adds it to every request (and
fetches a new one once a restarted backend refuses the old one).

```sh
docker compose up -d db
SPRING_PROFILES_ACTIVE=local java -jar app/build/libs/app.jar
```

The schema comes from `src/main/resources/db/migration`: a timestamped baseline, one migration per
module (`V202612271000__audit.sql` …), after `V202612270900__roles.sql`, which grants the runtime
login its rights. The database has production's two roles (`deploy/db-init/10-roles.sh`):
`app_owner` owns the schema and runs the migrations, `app_rw` is the running app's login and can
only read and write rows. In production the app only validates the schema: a migration that is not
applied stops the start, and the deploy migrates first with `--app.migrate-only=true` as
`app_owner` (`docs/deploy.md`). The `local` profile and the tests migrate at start
(`app.migrate-at-boot`), Flyway logged in as `app_owner` and the app as `app_rw`. A local volume
made before the roles existed needs `docker compose down -v` once.

## Configuration

Every setting comes from an environment variable. A blank secret switches its feature off rather
than failing the start (no Telegram token: no messages and no poller; no Anthropic key: uploaded
documents wait for manual entry; NAV not configured: NAV sync reports itself skipped).

| Variable | Default | Meaning |
| --- | --- | --- |
| `SERVER_PORT` | `8080` | HTTP port. |
| `DB_URL` | `jdbc:postgresql://localhost:5432/konyveles` | JDBC URL of the Postgres database. |
| `DB_USER` | `konyveles` | Database user. |
| `DB_PASSWORD` | empty (`app_rw` in `local`) | Database password. |
| `STORAGE_KIND` | `r2` (`local` in `local`) | Where documents are stored: `r2` or `local`. |
| `LOCAL_STORAGE_DIR` | `./local-data/documents` | Directory for `local` storage. |
| `R2_ENDPOINT` | — | S3 endpoint of the R2 account, `https://<account>.r2.cloudflarestorage.com`. |
| `R2_BUCKET` | — | The R2 bucket, `accounting`. It is shared with the e-mail Worker (`intake/`); the app writes only under `documents/`. |
| `R2_ACCESS_KEY_ID` | — | R2 API token access key. |
| `R2_SECRET_ACCESS_KEY` | — | R2 API token secret. |
| `ACCESS_TEAM_DOMAIN` | — | Cloudflare Access team domain, `<team>.cloudflareaccess.com`. Required: the app does not start without it. |
| `ACCESS_AUD` | — | Application audience (AUD) tag of the Access application. Required. |
| `ACCESS_SERVICE_CLIENT_ID` | — | Client ID of the service token the e-mail Worker uses; the migrate run makes it the only service client, allowed only `/api/v1/intake/email`. Required: the app does not start until the migrate run has provisioned it. |
| `TELEGRAM_BOT_TOKEN` | — | Bot token. |
| `TELEGRAM_CHAT_ID` | — | The owner's chat; updates from any other chat are ignored. |
| `ANTHROPIC_API_KEY` | — | Key for reading invoices and the accountant's returns (model `claude-sonnet-5-5`). |
| `NAV_BASE_URL` | — | NAV Online Számla API base URL (test or production). |
| `NAV_LOGIN` | — | Technical user login. |
| `NAV_PASSWORD` | — | Technical user password. |
| `NAV_SIGN_KEY` | — | Technical user signing key. |
| `NAV_EXCHANGE_KEY` | — | Technical user exchange key. |
| `NAV_TAX_NUMBER` | — | The taxpayer's own tax number (its first eight digits tell sales from purchases). Set, it wins over the Settings page (shown there read-only); empty, the owner enters it in Settings › Your tax number, which needs no restart and sorts the open invoices again. NAV access needs it here, with the other NAV credentials. |
| `NAV_SOFTWARE_ID` | — | The `softwareId` every NAV request carries: 18 characters `[0-9A-Z-]`, by NAV's convention `HU`, the developer's 8-digit tax number and a suffix of your own (e.g. `HU12345676-ABC0001`). Whoever runs the app is its developer for NAV. Required once the NAV credentials are set: the start-up stops without it. |
| `NAV_SOFTWARE_DEV_TAX_NUMBER` | — | The developer's tax number in the same block (usually the eight digits in `NAV_SOFTWARE_ID`). Required with it. |
| `NAV_REQUEST_ID_PREFIX` | empty | Up to 10 characters of `[+a-zA-Z0-9_]` that start every NAV `requestId` (the rest is random, 30 characters in all), so your requests are easy to find in NAV's logs. Empty: fully random. |
| `EAFA_BASE_URL` | empty | eÁFA M2M up to `/analyticsService/v2` (`https://api-test.eafa.nav.gov.hu/analyticsService/v2` or `https://api.eafa.nav.gov.hu/analyticsService/v2`). Set, together with the NAV credentials above, it turns NAV submission of the VAT return and its A60 on; it uses the same technical user, tax number and software block (docs/deploy.md lists the rights). Empty: off, and returns are filed by hand. |
| `OWN_EU_VAT_NUMBER` | empty | The owner's közösségi adószám (`HU12345678`), if they have one; the invoice classifier uses it to recognise the owner on EU invoices. |
| `OWN_ACCOUNT_NAMES` | empty | Comma-separated names the bank prints on transfers between the owner's own accounts, besides the seeded account names. |
| `OUT_OF_SCOPE_REVENUE_RATE` | `UNDECIDED` | Rate for foreign-currency revenue with no Hungarian VAT base (EU B2B, non-EU services): `VAT_CONVERSION_RATE`, `CREDIT_DATE_MNB_RATE`, or `UNDECIDED`, which blocks such revenue until the owner decides (open legal question). |
| `NAV_SENDER_DOMAINS` | `nav.gov.hu` | Sender domains of NAV notices (critical alert). |
| `GOV_SENDER_DOMAINS` | `gov.hu` | Sender domains of other state notices (warning alert, no document). Subdomains match. |
| `OWNER_TAX_ID` | — | The owner's adóazonosító jel, used as the közlemény of tax payments. |
| `OWNER_DECISIONS_FILE` | empty | Path of the owner's decisions file ([Owner decisions seed](#owner-decisions-seed)). Empty loads none. |
| `BANK_ACCOUNTS_FILE` | empty | Path of the bank account list, a JSON file in the format of [`deploy/bank-accounts.example.json`](../../deploy/bank-accounts.example.json): each account's `code`, `bank` (`Revolut` or `BinX`), `name`, `currency`, optional `iban`, and `statements` (`MONTHLY` or `QUARTERLY`). Set, it is the account list; empty keeps the built-in `revolut-pro-huf` (monthly). The app and the migrate run stop on a list that breaks a rule, or that would drop an account with imports or change its bank or currency, naming the file, the account's code and the field. An account without imports that leaves the list is removed. |
| `MANAGED_FROM` | empty | The switchover date, an ISO date on the first day of a month (e.g. `2027-04-01`). Periods ending before it are the accountant's (shadow, compared); from it the app files. Set, it wins over the Settings page; empty leaves it to Settings. A value that is not a month start stops the start-up. See [Periods before the app](#periods-before-the-app). |
| `APP_STATIC_DIR` | empty | Directory of the built frontend. Empty serves no frontend. |
| `APP_PUBLIC_URL` | `http://localhost:8080` | Public URL: links in Telegram messages and the origin the CSRF check accepts. |
| `APP_CURSOR_KEY` | — (a fixed key in the `local` profile) | Signs the cursors of paged lists: 32+ random bytes in base64 (`openssl rand -base64 32`). Required; the app does not start without it. |
| `APP_PREVIOUS_CURSOR_KEY` | empty | The key before a rotation, so cursors already handed out stay readable. |

Fixed settings that are not secrets live in `src/main/resources/application.yaml` under `app.*`
(MNB currencies, the seeded bank accounts). The owner's own settings (the language, the accountant's
last row 86) are not environment variables: they are set in the app (`PUT /api/v1/settings`).

## Language

Every owner-facing text is a catalog code with parameters, rendered from
`src/main/resources/messages_en.properties` and `messages_hu.properties`. English is the default;
Hungarian is the other supported language.

- **API.** Responses carry each text as `{code|key, params, message}`, with `message` rendered in the
  request's `Accept-Language` (anything other than Hungarian gets English). Errors are RFC 9457
  problem details written by platform-web, with `code`, `params`, `traceId`, `timestamp` and
  `detail` in that language. Each module's fixed errors are its `api/<Module>Error` enum, whose codes
  are catalog keys; platform-web's own codes (`request.*`, `web.etag.*`, `paging.*`) are in the
  catalogs too, and `CatalogProblemLocalizer` renders every `detail`. A parameter whose name ends in
  `Ids` (`invoiceIds`) is sent as a JSON array of ids; every other parameter is a string. Every id
  is a UUID (UUIDv7 for new rows, so ids sort in creation order); user texts never show one.
- **Telegram and reminders.** Written in the owner's setting `language` (`GET, PUT /api/v1/settings`,
  `{"language":"en"|"hu"}`), English until set.
- **Stored data stays as it is.** Codes, enum names, NAV contents and the database keep their values;
  a stored text is kept as `{key, params, english}` and rendered when read. Texts stored before the
  catalog (V4) have an empty key and show their English.
- **Deep links** in messages: `/documents/invoice/{id}`, `/filings/{id}`, `/alerts`.
- `CatalogTest` fails when the two files' keys differ, a placeholder differs between them, or code
  uses a key the catalog lacks.

## Document storage

Every stored file has a write-once, content-addressed key. In R2 every object of the app is under
the fixed `documents/` prefix (set in `R2DocumentStorage`, not configurable), the only prefix of the
shared bucket with the 8-year lock:

| What | Object key |
| --- | --- |
| Uploaded or mailed document | `documents/<yyyy>/<MM>/<sha256>` (month received) |
| NAV invoice XML | `documents/nav-xml/<yyyy>/<MM>/<sha256>` (month of issue) |
| Bank statement CSV | `documents/statements/<yyyy>/<MM>/<sha256>` |
| Filing receipt PDF (attached on mark-submitted) | `documents/filing-receipts/<yyyy>/<MM>/<sha256>` |
| The accountant's return or NAV receipt (shadow phase) | `documents/accountant-returns/<yyyy>/<MM>/<sha256>` |

The database stores the key without the prefix. `local` storage uses the same keys under
`LOCAL_STORAGE_DIR`.

A document whose stored original is gone is a retention incident: downloading it answers 404
`error.document.fileMissing` (naming the key) instead of a 500, and one CRITICAL alert
`DOCUMENT_FILE_MISSING` per document names the document and its key. The daily `storage-integrity`
job checks that each document's object still exists, at most 500 documents a run, continuing where
the last run stopped and starting over after the last one, so it finds a gap before anyone opens
the file.

## What the app does with the core engines

- **Invoices.** NAV invoices (and confirmed uploads) are linked to a partner ([Partners](#partners))
  and classified by core's `InvoiceClassifier` with the partners' decisions. A case only the owner
  can decide becomes one `SUPPLIER_VAT_TREATMENT` question per linked partner and direction, core's
  suggestion as the first option; the answer is stored on the partner and open invoices are
  reclassified. A storno or modification (NAV `MODIFY`, `STORNO`) is linked to its original
  (`InvoiceChains`, by the original's number and the issuer). A purchase storno that reverses its
  original exactly is confirmed without review (`storno-review`); any other storno or modification,
  and one whose original is not in the app yet, waits for review and holds its VAT return. The
  storno's VAT correction (Áfa tv. 153/C. § (1) a)) goes in the period it reached the owner: in the
  original's own period it nets the original's lines, later the deducted VAT is added back on row 31.
  A chain whose gross amounts sum to zero owes nothing: it leaves the unpaid list and the paid-sales
  check unless a payment was matched to it, and a supplier's refund of a purchase storno is that
  storno's payment, categorised as a business expense, never revenue.
- **Supply date.** Every invoice's VAT period follows its supply date (teljesítés), set by core's
  `SupplyDates`. A Hungarian issuer's invoice and the owner's own keep the date printed, else the
  issue date (Áfa tv. 169. § g)). A foreign supplier's invoice, where the owner owes the VAT
  (140. § a), and 60. § does not apply, 60. § (5)), follows what it bills (`billingKind`): a one-off
  supply its completion date (55. § (1), 56. §; an EU supplier's issue date when none is printed,
  VAT Directive Art. 226 (7)); a period (`billingPeriodStart`–`billingPeriodEnd`) the last day,
  the issue date or the due date capped at 60 days after the period (58. § (1), (1a)); with no
  period for the invoice, lines that all bill one period make it the invoice's period, and lines
  billing different periods give the whole invoice the supply date printed on it, else its issue
  date (`LINE_PERIODS_PRINTED`, `LINE_PERIODS_ISSUE_DATE`: the owner's decision, as the app keeps one
  supply date per invoice); a
  prepayment, or a payment (`paidDate`) before the supply date, the payment day (59. §). When the
  invoice prints no payment day, it is the booking day of the bank row that pays it (field source
  `BANK`, audited as `INVOICE_PAID_DATE_FROM_BANK`); it follows the link when a match appears,
  moves or goes, and a day printed, from NAV or set by the owner always stands. The payment day
  never stands in for a period's missing due date: 58. § (1a) takes the due date agreed, not the day
  paid (NAV's guide on periodic settlement, V.3). The issue date stands in for it only when the owner
  said the supplier's invoices fall due on issue (the partner's `DUE_ON_ISSUE` decision, e.g. a
  card charged on the invoice): core takes the decision as an input (`SupplyTerms.dueOnIssue`), so
  the invoice's due-date field stays empty, and a due date printed or entered by the owner wins.
  `supplyDate.dueOnIssue` says when it decided, and the invoice page names the setting with a link
  to the partner. Setting or clearing it sorts the supply dates again: the VAT returns are
  recomputed, the `SUPPLY_DATE_MISSING` alert follows and the forint amounts are converted again.
  A date the owner sets on the lines wins. The rate day follows 80. § (1) (periodic: issue date; advance:
  payment day). What cannot be determined (unknown billing kind, a period without its days or due
  date, a non-EU one-off supply without a date, a period over 12 months, which 58. § (3) a) splits
  at each 31 December) is the blocking `SUPPLY_DATE_UNKNOWN` issue in every VAT return whose month
  one of the invoice's dates touches; it is never guessed. `GET /api/v1/invoices/{id}` shows the
  date and its rule as `supplyDate`, and while it is unknown what it waits for (`missing`: core's
  `SupplyDateGap`), which the invoice page asks the owner as one question beside its field. An
  undetermined one is also a `SUPPLY_DATE_UNKNOWN` WARNING check on the field to fill in, so the
  page's problems list it.
- **Bank.** Rows are classified by core's `BankTransactionClassifier` (tax payments by the NAV
  account, own transfers, fees, payers on our invoices). Unknown incoming money becomes one
  `BANK_CATEGORY` question per payer; the answer is remembered.
- **Invoice payments.** One bank row pays at most one invoice, and an invoice is paid by one row
  (`InvoicePaymentAssignment`): exactly the gross amount in the invoice's currency, booked from a
  month before the issue date to 30 days after the due date, the pair booked closest to the issue
  date first; the owner's own link stands. The invoice shows it as a `BANK_PAYMENT_MATCHES_GROSS`
  finding. A purchase's payment is also recorded on its bank row (a business expense linked to the
  invoice, no decision asked) at every bank classification and every refresh of the returns.
- **Revenue.** Credits are matched to outbound invoices and recognised with MNB rates
  (`PaymentMatcher`, `RevenueRecognizer`); an unreviewed credit blocks the quarter. One rule
  (`FilingInputs.countsAsRevenue`) decides which credit may be revenue and pay a sale: one whose
  category is revenue or not recognised and about which no question (such as "Is it revenue?") waits
  for the owner. Until answered such a credit counts nowhere (the Overview, the reserve, the cap
  alerts, the reconciliation and every return read revenue through `FilingInputs.revenue`); the
  Overview shows it apart as `year.awaitingAnswer` (how many, and how much as booked). Money the owner
  received in cash for a sale is revenue too (Szja tv. 9. § (2) a): received): the owner records it on
  the invoice's page (`POST /api/v1/invoices/{id}/cash-payments`, audited as
  `INVOICE_CASH_PAYMENT_RECORDED` / `_REMOVED`), and core counts it exactly as a matched credit, on its
  day, net of VAT, pro rata over the items, with the same rate rule. The matcher takes cash and the
  credits the owner linked into its timeline (bank rows before cash on the same day), so bank and cash
  together never pay more than the invoice: a later credit finds nothing open, and cash beyond what
  was open counts only up to the invoice with a blocking `CASH_PAYMENT_EXCEEDS_INVOICE`. The same
  coverage drives the partner figures and the reconciliation. One rule decides what is unpaid
  (`InvoicePayment.of`: the gross amount less what bank rows and cash pay), fed by one source
  (`InvoicePayments`, in the filing module: for a sale what revenue counts, for a purchase or a
  cancelled sale the bank rows linked to it), so the invoice list's `payment`, the bank's invoice
  picker, the unpaid filter and the invoice's `cashPayments` say the same. A sale with a paid
  date nobody took from the bank, no cash recorded and part still unpaid asks on its page (and on the
  Overview, `paidWithoutBankCredit`) whether it was paid in cash; only the owner's answer records it.
  Recording or removing cash recomputes the returns at once, so an approved or filed one gets a
  self-revision proposal (`filingImpact`).
- **MNB rates on demand.** Before a computation converts anything, the rates that stored
  foreign-currency invoices (issue and delivery date, line tax points) and bank rows (booking date)
  need but the table lacks are fetched from MNB at once (`FxRateService.fillMissing`: one request per
  month, at most 24 months back, under the MNB client's timeout; a date MNB did not answer is asked
  again after an hour). On start the same fill runs in the background from the earliest such date, as
  the `mnb-rates-backfill` job. `FX_RATE_MISSING` is left only when MNB fails or has no rate.
- **MNB base rate.** The self-check surcharge (Art. 212. § (1)) uses the central bank base rate in
  force on each day. The rule book's confirmed history (`SelfCheckSurchargeRules`) is the floor; the
  `mnb-base-rate` job extends it with MNB's base-rate service (`alapkamat.asmx`, every rate since the
  floor begins; MNB dates each rate by the day it takes effect). An answer that
  agrees with every confirmed day and leaves no gap is stored (`base_rate`) and makes the rate known
  up to the day of the check (`BaseRateService`). Any other answer is not used: the history stays as
  it was, a `MNB_BASE_RATE_REJECTED` alert says which day disagrees or is missing, and a self-check
  needing a later day stays blocked with `EAFA_SURCHARGE_RATE_UNKNOWN`. MNB not answering fails the
  run, which is retried like the other MNB jobs. Settings › System shows the current rate, since when
  it is in force and the last check, with Run now.
- **Invoices in forints.** An invoice's stored forint amounts (lines, net, VAT, gross) are what its
  VAT return counts, through the one rule in core (`FxConverter.vatForints`): forints printed on a
  line win, else the MNB rate of the Áfa tv. 80. § (1) day the supply-date rule sets (a periodic
  supply converts at its issue date). A forint invoice's are its amounts; the header is the lines'
  sum. The rate typed on an invoice (`fxRate`) is kept for reference but converts nothing, as in the
  returns. While the supply date is undetermined or MNB's rate is not stored the amounts stay empty,
  never a guess (`InvoiceForints`). A correction, a new reading or NAV's data converts the invoice
  again at once; stored MNB rates (`MnbRatesStored`) and every start request `invoice-forints`,
  which converts every invoice not cancelled again and writes the ones that changed.
- **Tax payments.** Tax debits are matched to the payment lines of approved or submitted filings
  (`NavPaymentMatcher`); a filing whose every line is matched is marked paid, with the bank
  transaction ids in `filing_payment_match`. A different amount, a late payment or a payment
  matching nothing is a warning. `mark-paid` stays the manual fallback.
- **Obligations.** Core's `ObligationCalendar` with done-tracking: filing-backed obligations are
  done when submitted and paid; the A60 when its VAT return is submitted, or when that return needs
  no A60 (the calendar offers no by-hand mark for these, blocked or not); the monthly statement upload when every `MONTHLY` account's imports
  cover the month; the quarterly statement upload (`QUIET_ACCOUNT_CHECK`) when every `QUARTERLY`
  account's imports cover the quarter, when no account is quarterly, or when the BinX question the
  app asked before for that quarter was answered NO; the year-change task when its question is
  answered; the rest by hand (`POST /api/v1/obligations/done`). An import covers the period its
  export names (BinX) up to the day before it was imported; a Revolut statement covers the months
  from its first booking to the last one that ended before it was imported.
- **Signals.** Core's signals (deadlines 7/3/1/0 days and overdue, átalány cap, tax-free part,
  VAT exemption limit, VAT frequency, reserve, missing statements, uncategorised items, supply dates
  missing) become alerts, once per dedupe key. WARNING and CRITICAL alerts also go to Telegram; INFO
  stays on the web. The uncategorised items are what holds a return back until the owner decides:
  incoming money of unknown kind and invoices (not cancelled) whose VAT treatment is undecided. An
  invoice whose supply date cannot be determined is not among them: it waits for an answer, not a
  category, and has an alert of its own (`SUPPLY_DATE_MISSING`, from `InvoiceService.supplyDateWaits`)
  with one line per invoice saying what is missing; each line links to the invoice's page, where the
  question under "Supply date" takes the answer. A period's missing due date also names the
  per-supplier setting that would settle it (the partner's `DUE_ON_ISSUE` decision). An alert about a single invoice links to it.
- **Alerts that follow a state.** The reserve, the uncategorised items, the supply dates missing
  and a shadow return's differences are states that last and change, not events. `AlertService.follow` is the one rule
  for them: at most one alert is open per state; it is reworded in place while the change is no
  news (the same dedupe key, such as the same quarter's reserve, or fewer items waiting) and nobody
  is told again; news (a new quarter, no fewer items, a changed set of differences, a higher
  severity) closes it and raises a new alert, on Telegram as any other; it closes when the state is
  gone. An alert the owner acknowledged keeps its situation quiet until that changes; one the app
  closed frees its dedupe key, so the same situation can alert again. Core marks these signals
  `Signal.current` and decides what is news (`Signal.isNewsAgainst`).
- **Reserve.** What to set aside is worked out once, by `filing::api.TaxReserveService` over core's
  `TaxReserves`: the returns not paid yet (every kind), the open VAT period's invoices so far, the
  running quarter's SZJA advance, TB and szocho, and the HIPA accrued this year less the advance
  paid. Returns exist only for ended periods, so nothing is counted twice. The Overview's "To set
  aside" and the reserve alert both show it; the daily `signals` run brings the open alert to the
  day's figure. The banded HIPA base is a fixed amount per revenue band (Htv. 39/A. § (2)), pro-rated
  by the liable days (39/A. § (3)), so a small revenue still sets aside the band's tax by days: the
  Overview's HIPA row explains it (`reserve.localBusinessTaxBasis`, from core), and in the first year
  also names the general method (Htv. 39. §) the owner can still choose in the return.
- **HIPA.** One yearly return (banded method) after the year ends. The advance paid must be
  recorded (`PUT /api/v1/filings/hipa-advance/{year}`), except in the first year; until then the
  return is blocked.
- **Self-revision.** When a submitted VAT or contributions return recomputes differently, core's
  `SelfRevision` diff decides; the alert shows the difference. For an eÁFA self-check the surcharge
  is computed at upload, for the day of submission, by the rule book's rule
  (`SelfCheckSurchargeRules`). Its day count comes from NAV's guides, not the statute, so the rule
  marks it provisional; a day after the last known central bank base rate blocks the self-check
  (`EAFA_SURCHARGE_RATE_UNKNOWN`).
- **Approval.** A filing built on provisional rule values needs the typed confirmation on the web;
  in Telegram the "Jóváhagyom" button sends a second button, "Előzetes adatokkal is jóváhagyom",
  valid for 10 minutes and once. The audit log records the path (`NONE`, `TYPED`,
  `TELEGRAM_SECOND_BUTTON`).
- **E-mail from the state.** Mail from `nav.gov.hu` is a critical "NAV értesítés" alert; mail from
  any other `gov.hu` sender is a warning "Állami értesítés érkezett". Neither stores a document.

## Invoice review and corrections

- **Provenance.** Each field of an invoice records who set it: `CLAUDE` (read from the document),
  `NAV` (Online Számla) or `OWNER`. Claude's and NAV's readings are kept as received, with Claude's
  confidence per field. `GET /api/v1/invoices/{id}` returns `provenance`, keyed by field name and per
  line `lines[<0-based index>].vatRate|netAmount|vatAmount|grossAmount`: `{value, source,
  confidence (only while Claude's value stands), originalValue, navValue}`.
- **Printed tax numbers** (`PrintedTaxIds`). Each number Claude reads is placed by its shape:
  `12345678-1-42`, 11 or 8 digits is the adószám; a country prefix with a VAT body (`HU12345678`,
  `IE9876543WX`, `DE123456789`) is the EU VAT number; both are kept when both are printed, on the
  supplier and the customer side alike. Anything else stays in the tax-number field and is not checked
  as Hungarian. The owner is recognised (`OwnNumbers`) by the adószám, its törzsszám, `HU` + törzsszám
  or `OWN_EU_VAT_NUMBER`, in either field: that sets sale or purchase and the "addressed to the owner"
  check. A supplier with only a `HU` EU VAT number dedupes with NAV's copy by its törzsszám.
- **Checks** (`InvoiceChecks`, run on every read and change): net + VAT = gross, lines add up to the
  header, line VAT = rate × net (one forint, or 0.01 of another currency, of rounding), Hungarian
  adószám format and check digit, EU VAT number format (offline, no VIES call), dates not in the
  future and the due date not before issue, ISO currency and its decimals, the owner on the right side
  of the invoice, Claude's unreadable and low-confidence (< 80%) fields, and differences from NAV.
  `checks` holds the failed ones (`BLOCKING` or `WARNING`), `findings` the rest (`INFO`: NAV's value
  was used; `PASSED`: a bank payment of the gross amount).
- **NAV cross-check.** When NAV reports an invoice the app has read from a document, NAV's values
  win for the amounts, dates, currency, rate, tax numbers and lines (each is an `INFO` finding where
  Claude read otherwise); another field that differs is a warning. The invoice becomes
  `NAV_VERIFIED`.
- **Confirm.** `POST /api/v1/invoices/{id}/confirm` with `{override, reason}` is refused (409
  `error.invoice.blockingChecks`) while a blocking check fails, unless `override` is true with a
  `reason` (400 `error.invoice.overrideNeedsReason` without one). The override and the checks it
  overrode are in the audit log.
- **One-tap review.** After a read, Telegram gets the invoice's data with a "correct" button and an
  edit link; when a check fails, the problems and only the edit link.
- **Billing.** Claude also reads what an invoice bills (`billingKind`: `ONE_OFF`, `PERIODIC`,
  `PREPAYMENT`), the billed period and the payment day, when the document shows them; the owner can
  correct them like any field (audited). A period printed only on the lines is read when every line
  bills the same one, and a billed calendar month is its first and last day. Each line's own period
  is read too (`linePeriods`: description, amount, first and last day as printed; none where the
  line prints none). A purchase whose supply date waits for
  something its document may print (what it bills, the period, a due date, a payment day or a supply
  day) is read once more by the `billing-backfill` job, once per version of that reading (the
  `BILLING_HINT` its proposals are found by: changing it reads the waiting invoices once again). It
  takes only those fields nobody has set, a payment day from the bank giving way to one printed. An
  invoice whose reading cannot tell, or whose document is not a type Claude reads (HEIC, XML), stays
  blocked and its page asks the owner. The job asks for another run only after one that read
  something, so it always ends. A purchase still waiting for a period that neither it nor its lines
  have (a reading from before line periods were read) is read once for its lines' periods
  (`LINE_PERIODS_HINT`), unless the owner confirmed, typed in or changed it.
- **Re-extract.** `POST /api/v1/invoices/{id}/re-extract` with an optional `{hint}` (≤ 500 characters)
  reads the document again and returns a proposal of the differing fields (`lines` is one combined
  field); nothing changes until `POST .../proposals/{pid}/accept`, in full or for named `fields`.
  Accepting in full never takes a field the owner typed or NAV reported (`kept: true`).
- **Corrections after use.** Saving, confirming or accepting recomputes the returns at once and the
  response says what happened (`filingImpact`): a draft or a return awaiting approval gets a new
  version (`RECOMPUTED`); an **approved**, submitted or paid return keeps its version and gets a
  self-revision proposal with a CRITICAL alert (`SELF_REVISION_NEEDED`). Changing a value NAV
  reported needs a `reason` and raises a WARNING alert.
- **Verification.** `AI_UNVERIFIED` (only Claude read it), `NAV_VERIFIED`, `OWNER_VERIFIED`
  (confirmed), `MANUAL` (typed in). `GET /api/v1/invoices?verification=` filters by it; the dashboard
  has one count, `invoicesToCheck` (AI-read and unconfirmed, or needing review, each invoice once), and
  `invoicesToCheckAiRead` (how many of them AI read). A return built on an AI_UNVERIFIED invoice is
  blocked with an `INVOICE_NOT_REVIEWED` issue; `GET /api/v1/filings/{id}` lists its
  `inputInvoices` and `unverifiedInvoiceIds`. Every Monday Telegram lists AI_UNVERIFIED invoices
  older than three days.
- **Business use.** Every invoice is business use: the app never asks about private use.
- **One issue per code.** A filing's issues and the dashboard's year and estimate issues are merged by
  code (`IssueAggregation`): repeats become one issue with `count`, the invoices concerned
  (`invoiceIds`) and the first one's text. Codes with their own wording for many use the key
  `<code>.many` (`INVOICE_NOT_REVIEWED`, `INVOICE_NO_LINES`, `INVOICE_UNCLASSIFIED`,
  `CREDIT_UNREVIEWED`, `FX_RATE_MISSING`); any other repeat reads "… (and N more like it)" (`REPEATED`).

## NAV submission (eÁFA M2M)

On only when `EAFA_BASE_URL` is set; offered for VAT returns of the app's own periods (not `EXTERNAL`).
The full design, the coding of each case and NAV's sources are in `docs/eafa-m2m.md`.

- **Checking, automatic, files nothing.** Approving a VAT return opens one `eafa_submission` row per
  document (VAT return, and the A60 when it has lines) and requests `eafa-prepare`: version query,
  upload, partitions, finalize. `eafa-status` (every 5 minutes) follows NAV's check until `READY`
  (NAV `FINISHED`) or `ABORTED`. Before upload the analytics summed per return row must equal the
  approved rows, and the A60 the approved A60 lines; a difference, an uncovered case or a missing
  header field is `BLOCKED` with the issues, and nothing is uploaded. A checked return lapses at NAV
  after 30 days: a warning 5 days before, then `EXPIRED`. A return with a capital asset row (35, 75
  or 77) is not sent through eÁFA (`EAFA_CAPITAL_ASSET_ADJUSTMENT`): it is filed with the ÁNYK file.
- **Submitting, only on the owner's command.** `POST /api/v1/filings/{id}/nav-submission/submit` with
  `{"confirm":"SUBMIT"}`, `If-Match` and an idempotency key (authority `accounting:filing:nav-submit`,
  owner only), or Telegram's "Submit to NAV…" button, which only sends the summary with a single-use
  "Yes, submit …" button valid for 10 minutes. One command files the VAT return, then the A60. The
  command is recorded and the rows moved `READY → SUBMITTING` before NAV is called, so a second
  press files nothing. An unanswered submit is `SUBMIT_UNCONFIRMED`; status queries settle it and it
  is never submitted again by the app. `EafaSubmitCommands` is the only class that can file;
  `EafaArchitectureTest` holds that no job, listener or runner reaches it.
- **Skipping.** `…/nav-submission/skip` (also a Telegram button) stops it at any time before NAV
  files; the return stays approved with its guide and ÁNYK XML. `…/unskip` undoes it unless the
  return was marked submitted by hand. `…/recheck` prepares a blocked, failed, lapsed or given-up
  document afresh. `…/nav-correction` takes the bar code of NAV's letter for a NAV-requested correction.
- **What the page reads.** `GET /api/v1/filings/{id}/nav-submission`: each document's state, NAV's
  messages with their invoices, the sent XML and NAV's receipt (BEVFELD) as documents, and what the
  owner can do next.

## Filing by hand

Without NAV submission (or after skipping it) an approved return
gets a guide, `GET /api/v1/filings/{id}/guide`: where to file (eÁFA, ONYA, e-SZJA), the steps, and every
value to type with its sheet, row and column where NAV's documents identify them. The values are read
from the approved version's stored result, so the guide always matches the return.

| Return | Where | Rows in the guide | Importable file |
| --- | --- | --- | --- |
| VAT (2665) | eÁFA, or ÁNYK | Every row with its column; whether eÁFA pre-fills it from Online Számla, it is typed by hand (services bought abroad: rows 18, 27, 67), or computed. Invoices not in Online Számla are listed to add as "Egyéb". | ÁNYK XML, `GET /api/v1/filings/{id}/anyk-xml` |
| A60 | ÁNYK | One value per partner and sheet | none |
| Contributions (2658) | ONYA | NY row 22, EV-01..03 rows 1, 2, 5, 35, 36, 38 (column c) | none |
| HIPA (26HIPAK) | ONYA | By name (the main sheet has no row texts) | none |
| Annual SZJA (`GET /api/v1/filings/annual-income-tax/{year}/guide`) | e-SZJA | By name (the year's form is not yet published) | none |

The ÁNYK XML exists only where NAV publishes the field ids: the 2665's `2665_mezoazonositok.xlsx`.
The mapping (`Form2665`) was built against template `NAV_2665_2_0.tem.enyk` v2.0 (2026-08-26),
which the rule book names for 2026 (`TaxYearRules.anykTemplates`). When the rule book names another
version, the export is refused with the blocking issue `ANYK_TEMPLATE_CHANGED` until the field ids
are compared again; a year without a template (2027: only a draft 2765 exists) gets no XML. A
self-revision gets no XML either (it needs the original amounts and the surcharge sheet). The XML
follows "NAV nyomtatványok xml szerkezete": no `abev` block, so ÁNYK checks it on load.
The annual SZJA guide of a year the rule book does not have has no form (`form` is null) and no
figures, only the blocking `RULES_MISSING` issue every other return of that year gets, and a step
saying the figures appear once the year's rule book is added.
`AnykXmlWriterTest` compares it with a golden file.

After filing, `POST /api/v1/filings/{id}/mark-submitted` takes the érkeztetési szám (`submissionRef`,
required, ≤ 64 characters) as JSON, or as multipart with an optional `receipt` PDF, which is stored as
a document (`filing.receipt_document_id`).

## Periods before the app

`managedFrom`, the switchover date (a month's first day), is the first period the app files. It comes
from `MANAGED_FROM` on the server when that is set (`GET /api/v1/settings` shows `managedFromSource:
ENV`, and a `PUT` with another date is 409 `error.settings.managedFromFromEnv`); otherwise from the
Settings page (`SETTINGS`); `NONE` while neither is set. Production sets `MANAGED_FROM=2027-04-01`: the
accountant files January–March 2027 (VAT January, February, March; 2658 Q1), the app files from the
April 2027 VAT return (due 20 May) and the 2027 Q2 2658. There is no separate shadow switch: a later
`MANAGED_FROM` is a longer shadow phase, and a far-future date keeps the app in shadow mode
indefinitely. A changed `MANAGED_FROM` is applied at start-up (audited as `env:MANAGED_FROM`, then a
`filings-refresh` run is requested with that cause) exactly like a Settings change.

A return whose period **ends** before the date (VAT month or quarter, 2658 quarter, HIPA year,
annual SZJA return) was filed by the accountant; a period running across the date (the year's HIPA
and annual SZJA return) is the app's. The accountant's return is stored as an `EXTERNAL` filing
("Filed by the accountant"), a shadow for comparison that is never approved, paid or announced, and
its calendar obligation is done (`obligation.done.external`), so it is never overdue. Only the
accountant's returns are: the VAT return, the A60, the 2658, the annual SZJA return and the HIPA return. The
owner's chores (bank statement upload, the quiet-account check, the year-change checklist), payments
(HIPA advance, chamber fee) and decisions stay open; the alanyi mentesség declaration is done by the
profile when the VAT status stays standard (`obligation.done.stayingInVatSystem`). A task from before
the change is replaced and its alerts are closed; a version the owner already approved or filed in
the app is kept. Moving the date earlier turns those periods into tasks again.

Until a date is set the app prepares no returns, and one CRITICAL alert (`MANAGED_FROM_MISSING`)
points to Settings. The first managed VAT return's row 82 is row 86 of the accountant's last return
before the date (with `2027-04-01`, the accountant's March 2027 return): the owner enters it as
`openingVatCarryForward` (thousand forints), or records the accountant's figures for that return (below), which
fills it while it is empty; until then that return is blocked (`CARRY_FORWARD_UNKNOWN.external`).
Moving the date forgets it.

### Shadow phase

The shadow phase compares the accountant's returns of the take-over's tax year, from 1 January of
the year of the accountant's last period up to the day before `managedFrom` (with `2027-04-01`: VAT January–March
2027 and the 2027 Q1 2658), with the app's `EXTERNAL` shadow of the same period:

- **The accountant's figures** (`filing_accountant_figures`, one row per return and period, kept across shadow
  versions). Typed: `PUT /api/v1/filings/{id}/accountant-figures`. Read: `POST
  /api/v1/filings/{id}/accountant-figures/document` stores the accountant's return, ÁNYK PDF or NAV receipt as a
  document and Claude reads the key figures (`AI_UNVERIFIED`, like invoices); a reading of another
  form or period records nothing and keeps its problems; a receipt only adds the érkeztetési szám. A
  `PUT` is the owner's (`OWNER_ENTERED`), also to confirm a reading. Keys: VAT `<row>.base` /
  `<row>.tax` in thousand forints (every row the app's '65 fills in, and always 84, 85, 86; an empty
  row is 0); 2658 `TB` and `SZOCHO` in forints (the quarter's totals; `SZJA` may be added); HIPA
  `tax`. The accountant's row 86, once recorded, is the next shadow's row 82, so each period is compared on its
  own.
- **The bank** (no owner input): the shadow's payable per tax against the tax debit core's payment
  matcher attributes to the period, among the debits not matched to an app filing and only within 20
  days of the deadline (wider, monthly VAT periods overlap and nothing could be attributed).

Each return is `MATCH`, `DIFFERENCE` (the differing figures or payments, with amounts),
`NOT_RECORDED` (nothing differs, but a needed figure is missing) or `CANNOT_COMPUTE` (the shadow has
a blocking problem). A difference is one WARNING alert `SHADOW_DIFFERENCE` (Telegram) listing the
figures: either the app or the accountant is wrong, and the owner asks the accountant. It is never an approval
task; a changed set of differences replaces it and it closes when the figures agree (an alert that
follows a state, see Signals). The dashboard's `shadowPhase` counts them while the shadow
phase is current: until the deadline of the first return the app files has passed.

## Partners

A partner is one legal entity the owner trades with (the `partner` module). It holds identifiers
(Hungarian tax number, VAT group number, EU VAT number, foreign tax number, names), each with where
and when it was first and last seen, an address history, and the owner's decisions, one row per
field (`VAT_TREATMENT_INBOUND`, `VAT_TREATMENT_OUTBOUND`, `SUPPLY_KIND`, `DEDUCTIBLE_SHARE`,
`BANK_CATEGORY`, `REVENUE_IN_FULL`, `DUE_ON_ISSUE`), each with who set it and when. `DUE_ON_ISSUE`
(only `true`; clearing it removes it) is the owner's statement that the supplier's invoices fall
due on their issue date, because the owner pays when one is issued: see [Supply date](#what-the-app-does-with-the-core-engines).
Each change is in the audit log as the fields' values before → after, in words; giving a field the
value it already has changes nothing and is not logged.

- **Linking.** An invoice's partner side (the supplier of a purchase, the customer of a sale) is
  resolved on arrival and after every change: by a strong identifier it prints (`IDENTIFIER`),
  else by its name when exactly one partner has that name (`NAME`), else a new partner is made; a
  name several partners share links nobody and shows the `PARTNER_AMBIGUOUS` finding. The owner can
  choose another partner in the invoice PATCH (`partner: {partnerId, reason}`): a reason is required
  when the printed tax number is another partner's, and `PARTNER_LINK_DIFFERS` then stays as an
  info finding; `partnerId: null` hands the link back. The invoice keeps what it printed: renaming
  a partner never rewrites it. A bank row links through the invoice it pays (`INVOICE`), else its
  counterparty name (`NAME`), or the owner's choice (`OWNER`, bank PATCH `partnerId`). A card
  payment's counterparty is its merchant, as the description prints it; it links to the one partner
  holding the longest of its leading words (four letters at least) as a name or known-as name, so
  "Examplehost.com" finds "Examplehost GmbH". That partner's decisions then apply to the row. A bank
  row never makes a partner.
- **Unconfirmed readings.** A partner made from a document reading nobody confirmed is `provisional`
  and is deleted again once nothing refers to it (a misread name corrected before confirming).
- **Duplicates.** A new partner whose name equals another's, with different identifiers, raises
  one `PARTNER_MERGE` question per pair, asked once; a pair answered "different" is not asked
  again. Partners are never merged automatically. A merge (`POST /partners/{id}/merge`) moves the
  absorbed partner's identifiers, addresses, decisions and links to the survivor and keeps it as a
  tombstone (`mergedInto`); a decision both hold differently needs the owner's `keep` choice. A
  wrong merge is undone by splitting invoices and identifiers off into a new partner.
- **NAV lookup.** A partner that gains a Hungarian tax number is looked up once with NAV
  `queryTaxpayer` (`partner-taxpayer-lookup`, each partner retried on its own row); the register's
  name and headquarters address are kept with their source, and an invalid number is shown. With
  NAV not configured the waiting lookup reads `NAV_NOT_SET_UP` (never stored) and is made once NAV
  is set up. A lookup NAV refuses or that fails stays `PENDING` and is tried again; the run counts it
  as failed, not looked up, and ends `FAILED`. NAV refusing for the technical user's missing right
  (`FORBIDDEN`) keeps one `NAV_TAXPAYER_LOOKUP_FORBIDDEN` alert open, however many partners it
  refused, until a lookup succeeds. A lookup that used up its attempts is `GAVE_UP` and is never
  tried again on its own: the owner presses "Look up again" on the partner's page
  (`POST /partners/{id}/taxpayer-lookup`), which puts it back to `PENDING` with fresh attempts due
  at once, so the next sweep makes it; the audit log records who asked
  (`PARTNER_TAXPAYER_LOOKUP_REQUESTED`). Any other state is `409 error.partner.lookupNotGivenUp`.
- **Figures.** `GET /partners/{id}/analytics` counts invoices by their issue date and measures
  lateness from the due date; amounts without a forint value (no exchange rate yet) are left out and
  counted, never taken as zero. The same holds for the list's year-to-date figures
  (`salesUnconverted`, `purchasesUnconverted`) and `GET /partners/top`, which ranks by the known
  forint amounts only and answers `{partners, unconverted}`.
- **From the supplier memory.** At the first start of this version, `supplier_memory` is converted
  once into partners (`PartnerMemoryConversionRun`): rows of one tax number and its printed name
  that agree become one partner, rows whose decisions differ stay separate partners, an alias
  becomes another name of its target's partner. The old table is not read afterwards.

## Asset library

The asset library (the `asset` module; "Eszköznyilvántartás" in Hungarian) is the VAT register of
capital assets: what each asset is made of, the VAT it deducted, and until when a change in its use
can still adjust that VAT (Áfa tv. 135–136. §). It holds no serial number, warranty or location: only
what the VAT return needs.

- **An asset** has a name (1–200 characters), a kind, the month it was first put to use and, once
  disposed of, the day. `PROPERTY` is adjustable for 240 months from that month (NAV Adózási kérdés
  2023/8); `ASSET` for 60 months, a length for which no official source was found.
- **Its lines.** A purchase invoice line becomes an asset (`POST /assets` with the line), or joins one
  as an upgrade (`POST /assets/{id}/lines`). The link lives on the invoice line (`asset_id`), so it is
  carried through every invoice edit and NAV re-read like the line's other fields; each link change
  moves the invoice's version on, so a page opened before gets `409` instead of wiping it. A line can
  instead be marked `notAsset`. A sale line names the asset it sells (`soldAssetId`): the asset is
  then `SOLD`, derived from that live link and never stored; the sale invoice being cancelled makes
  it `IN_USE` again. The invoice page sets these two marks with
  `PUT /invoices/{id}/lines/{lineNo}/asset-mark` (`If-Match`; body `soldAssetId`, `notAsset`, a field
  left out is cleared), which changes only that line: the invoice's classification and other lines
  stay as they are. A mark that changes nothing writes nothing; an unknown line is `404`
  `LINE_NOT_FOUND`, a mark against the rules `400` naming the line.
- **Deducted VAT** comes from the filing module (`AssetDeductions`): in forints, or unknown with its
  reason (the invoice not reviewed yet, or another blocking issue), never 0. A line of a cancelled or
  reversed invoice counts for nothing (`LINE_CANCELLED`).
- **Lost links.** A NAV re-read whose lines no longer hold a linked line records it in
  `asset_lost_link`; `ASSET_LINK_LOST` blocks the return until the owner links the right line or
  dismisses it on the asset's page.
- **Deleting** is for an asset entered by mistake: its lines are unlinked through the invoice change
  path. Once a sale names it or its sale question was answered it is `409`.
- **The VAT return.** Row 77 (of row 76) holds the base and deducted VAT of the period's lines that
  are in an asset. A purchase storno of a later period goes to row 31; one in the same period takes
  row 77 line by line, else `ASSET_CHAIN_UNMAPPED` blocks. A goods purchase line in no asset and not
  marked `notAsset` gives the non-blocking `ASSET_UNDECIDED_GOODS` ("line 77 may be incomplete").
- **Questions the owner answers.** Selling an asset inside its adjustment period, and leaving the VAT
  scheme, block the return with `CAPITAL_ASSET_ADJUSTMENT_UNANSWERED` until answered: no adjustment,
  VAT to pay back (row 35, base and tax) or a further deduction (row 75, tax). The app never works the
  amount out. A sale answer is kept per asset and sale invoice. Each answer stores a hash of what its
  question showed; when the question changes (an asset created, edited or relinked), it is asked
  again, with the old answer shown.
- **Not built (known limits):** one asset per sale line; an upgrade line shares its asset's
  first month of use; disposing of an asset asks no VAT question; row 35 does not take the base of
  non-taxable sales.

Permissions are `accounting:asset:read` and `accounting:asset:write`. Every change is in the audit
log under an action of its own, on both sides: the asset's history (`ASSET_CREATED`, `ASSET_CHANGED`
with its fields before → after, `ASSET_DISPOSED`, `ASSET_DISPOSAL_TAKEN_BACK`, `ASSET_LINE_ADDED`,
`ASSET_LINE_REMOVED`, `ASSET_SOLD`, `ASSET_SALE_UNLINKED`, `ASSET_LOST_LINK_DISMISSED`,
`ASSET_DELETED`) and the invoice's (`INVOICE_LINE_IN_ASSET`, `INVOICE_LINE_OUT_OF_ASSET`,
`INVOICE_LINE_SELLS_ASSET`, `INVOICE_LINE_SALE_UNLINKED`, `INVOICE_LINE_NOT_ASSET`,
`INVOICE_LINE_NOT_ASSET_UNDONE`), each naming the line and the asset. An invoice entry keeps the
asset's name, so its history still names an asset deleted since. A correction compares each asset's
lines as line numbers, so renumbering lines writes nothing. A change that changes nothing writes
nothing and recalculates no return.

## Owner decisions seed

The owner's recorded decisions (suppliers' VAT treatment and supply kind, bank counterparties'
categories, cashback as revenue in full) are a JSON file outside the repository that
`OWNER_DECISIONS_FILE` names; [`deploy/owner-decisions.example.json`](../../deploy/owner-decisions.example.json)
shows the format with fictional suppliers. The app ships no decisions: without the setting the
`owner-decisions-seed` start-up job has nothing to do, and a configured file that is missing or
malformed fails the job (alerted; the next start tries again). The file is loaded on start, once per
`version`, into the partners' decisions field by field: a field the owner later set in the app is
never overwritten, and the entry's other fields are still written. The switchover date is
not in the seed (`MANAGED_FROM`). A forint credit of a partner marked `revenueInFull` is
explained by itself (its whole amount is revenue); another currency waits for the owner. A supplier
entry with `"dueOnIssue": true` records that the supplier's invoices fall due on their issue date
(the `DUE_ON_ISSUE` decision, written as `"true"` and decided by `seed:owner-decisions v<version>`, see
[Supply date](#what-the-app-does-with-the-core-engines)); `false` or no key records nothing, and the
seed never clears a decision the owner set in the app.

## Security

platform-security (docs/spring-platform-adoption.md §4.2) does all of it; the app supplies who holds
which permission. Every request under `/api` must carry a Cloudflare Access JWT in
`Cf-Access-Jwt-Assertion`, checked against the team's keys, the issuer and `ACCESS_AUD`, so reaching
the app around the tunnel gives no access. The only path open without one is `GET /api/v1/health`.
Everything outside `/api` (the frontend) goes through `SpaSecurityConfiguration`: the same token,
frame denial, HSTS and a report-only Content-Security-Policy. It is the one owner of the frontend's
response headers, as platform-security's API chain is of the API's (`default-src 'none'`). The
browser posts each violation of the frontend's policy to `POST /api/v1/csp-reports` (`report-uri`,
`application/csp-report`) with the page's own Access cookie and no Idempotency-Key; the operations
module logs it as one WARN line (`CspViolationReports`): at most 16 KiB a report (413
`error.cspReport.tooLarge` over it), each value cut to 200 characters without its query string, and
at most 20 lines a minute, then one line counting the rest. Once a deploy shows no violation the
policy can be made enforcing.

| Caller | Identified by | Role | May call |
| --- | --- | --- | --- |
| Owner | any person Access lets in (an `email` claim) | `owner` | every endpoint except intake |
| E-mail Worker | service token, `common_name` = `ACCESS_SERVICE_CLIENT_ID` | `intake-edge` | `POST /api/v1/intake/email` |
| Any other service token | another `common_name` | — | nothing (401) |
| Telegram buttons | the configured chat | `owner`, recorded as `telegram:<chatId>` | the approval actions |

Who counts as the owner is decided by the Access policy (`docs/deploy.md`): the app gives every
admitted person the owner's role (`JdbcPrincipalDirectory`) and records them by e-mail. Without a
token it is 401, with a token but not the permission 403, both as problems with a `code`.

**Permissions.** Each module declares its own in `<module>/api/<Module>Permission.kt`
(`accounting:<area>:<verb>`), and every handler names one with `@HasAuthority`, checked by
`ArchitectureTest`; platform-security refuses to start on an authority no module declares.
`R__seed_roles.sql` gives `owner` every permission except `accounting:intake:submit` and
`intake-edge` only that one. The service client is in `service_clients`, written by the migrate run
only (`ServiceClients`); the running app can read it but not change it.

State-changing browser requests must be same-origin (`Sec-Fetch-Site`, or without it `Origin`;
CORS allows only `APP_PUBLIC_URL`), because Access attaches the JWT to cross-site form posts too.

## API

OpenAPI: `GET /api/openapi.json`; Swagger UI: `/api/docs`. Any other GET without a file extension
outside `/api` returns the frontend's `index.html`.

Every POST needs an `Idempotency-Key` header (`@RequiresIdempotencyKey`, enforced by
`ArchitectureTest`): without one it is `400 request.idempotency_key_required`, and a key over 255
characters `400 request.idempotency_key_too_long`. The same caller's same key again replays the first
answer without running the handler (24 h), the same key with another method, path, query or body is
`422 request.idempotency_payload_mismatch`, and while the first is still running `409
request.idempotency_in_progress`; a 5xx frees the key. A keyed body that is not multipart is read in
full first, so it may be at most 21 MB (`platform.web.idempotency.max-body-size`, just above the
e-mail intake's 20 MiB), else `413 request.idempotency_payload_too_large`. The frontend sends one key per user intent
and retries with it; the e-mail Worker sends its intake key.

**Conditional writes (ETag, `IfMatch`).** Invoices, bank transactions, filings, the HIPA advance, the
accountant's figures, the profile and the settings carry a `version` (`rowVersion` on a filing,
`accountantFiguresVersion` on a shadow comparison). Their GET sends it as `ETag: "<version>"`, and
every write to them needs it back as `If-Match`: without one `428 web.etag.if_match_required`, with
an old one `409 web.etag.version_mismatch`; of two writes based on the same version one wins and the
other gets the 409. Every change, background ones included, increments the version, so a page holds
stale data exactly when its write is refused. The first profile save has no version and sends none.
A controller takes an `IfMatch` parameter; the service checks it and updates `where version =
expected` in one transaction (`platform/web/IfMatch.kt`).

**Paged lists.** `GET` of invoices, bank transactions, documents, alerts, the audit log and job runs
take `cursor` and `size` (default 50, at most 200) and answer `{items, nextCursor}`; `nextCursor` is
null on the last page. The cursor is signed with `APP_CURSOR_KEY` and carries the list's filters: a
tampered cursor, or one reused with other filters, is `400 paging.invalid_cursor`
(`platform/web/Pages.kt`).

| Endpoint | Purpose |
| --- | --- |
| `GET /api/v1/health` | Public: `{"status":"UP"}` (200) or `{"status":"DOWN"}` (503), never cached, nothing else. |
| `GET /api/v1/operations/health` | The owner's details: status, database, last NAV sync and MNB fetch, the MNB base rate (`baseRate`: rate, since, last check), the Telegram poller, jobs that gave up or missed a run, undelivered events. A stopped poller or a failed job is shown here; it does not turn the status DOWN. |
| `GET /api/v1/dashboard` | Upcoming obligations, open questions, alerts, review counts, year-to-date revenue, reserve. |
| `GET /api/v1/obligations?from&to` | Core calendar obligations with their key, done state and reason, and filing. |
| `POST /api/v1/obligations/done \| undone` | Mark an obligation done by hand (`{"key","reason"}`) or undo it. |
| `GET, PUT /api/v1/profile`, `GET /api/v1/profile/history` | Taxpayer profile (each save is a new version; `ProfileChanged` requests `filings-refresh`). |
| `POST /api/v1/documents`, `GET /api/v1/documents[/{id}[/file]]` | Upload (multipart `files`), list, download. |
| `POST /api/v1/intake/email` | Raw RFC 822 message from the e-mail Worker (headers `X-Envelope-From`, `X-Envelope-To`, `X-Intake-Key`, and the same key as `Idempotency-Key`). The mail is stored first, then processed; the answer is `202 {mailId, status, result}` even when processing failed, since the `intake-retry` sweep tries again. The same key (or, without one, the same bytes) is the same mail. |
| `GET /api/v1/invoices?status&verification&from&to&partnerId&direction&unpaid&q`, `GET, PATCH /api/v1/invoices/{id}` | Invoices (`InvoiceDetail`: the invoice with `provenance`, `checks`, `findings`, its `partner` and how it was linked, and after a change `filingImpact`). `unpaid` leaves out cancelled invoices and those paid in full (`payment.status` `PAID`); each row's `payment` says what bank rows (`byBank`) and cash (`inCash`) cover and what is still `unpaid`; `q` searches the number and the printed names. |
| `POST /api/v1/invoices/{id}/confirm` | Confirm the data (`{override, reason}`). |
| `POST /api/v1/invoices/{id}/cash-payments`, `POST .../cash-payments/{paymentId}/remove` | Record money received in cash for a sale (`{date, amount, beforeIssueConfirmed}`, at most `cashPayments.open`, else `400 error.invoice.cashAboveOpen`; a day after today `400 error.invoice.cashDateFuture`; a day before the issue date `409 error.invoice.cashBeforeIssue` unless the owner confirmed it as an advance payment), or remove it; both need `If-Match` and answer the invoice with its `filingImpact`. |
| `POST /api/v1/invoices/{id}/re-extract`, `GET /api/v1/invoices/{id}/proposals/{pid}`, `POST .../proposals/{pid}/accept` | Read the document again (`{hint}`), see the proposal, accept it (`{fields}`). |
| `GET, PUT /api/v1/settings` | The owner's language, `managedFrom` with its `managedFromSource` (`ENV` is read-only), and `openingVatCarryForward` (null in a PUT leaves a value as it is). |
| `GET /api/v1/bank-accounts`, `POST /api/v1/bank-imports?accountId`, `GET /api/v1/bank-imports` | Statement CSV import: a Revolut statement CSV or a BinX "Tranzakció export", read by the account's bank. |
| `GET /api/v1/bank-transactions?partnerId`, `PATCH /api/v1/bank-transactions/{id}` | Transactions, their category and their partner (`partnerLink`; `partnerId` in the PATCH, null for automatic). |
| `GET /api/v1/partners?q&role&kind`, `GET /api/v1/partners/top?year&direction&limit`, `POST /api/v1/partners` | Partners (paged), the year's top suppliers by gross and customers by net (`{partners, unconverted}`: invoices without a forint amount yet are left out and counted), a new partner. |
| `GET, PATCH /api/v1/partners/{id}` | A partner with its identifiers, address history, decisions and open merge questions; the owner's name, kind, country, address and note. |
| `POST /api/v1/partners/{id}/identifiers`, `POST .../identifiers/{identifierId}/remove` | Add or remove an identifier. |
| `POST /api/v1/partners/{id}/taxpayer-lookup` | Look the tax number up at NAV again after the lookup gave up (`GAVE_UP` only, else `409 error.partner.lookupNotGivenUp`); the `partner-taxpayer-lookup` sweep makes it within a minute. Answers the partner, its lookup `PENDING`. |
| `PUT /api/v1/partners/{id}/decisions` | Set or clear decisions (`{decisions: {FIELD: value or null}}`); open invoices and bank rows are sorted again by `invoices-reclassify` and `bank-reclassify`. Answers the partner. |
| `POST /api/v1/partners/{id}/merge`, `POST /api/v1/partners/{id}/split` | Merge another partner in (`{absorbedId, absorbedVersion, keep}`); split one off (`{displayName, invoiceIds, identifierIds}`, `201`). |
| `GET /api/v1/partners/{id}/analytics?from&to&granularity` | The partner's figures over at most five years. |
| `GET /api/v1/fx-rates`, `POST /api/v1/fx-rates/backfill` | MNB rates (missing ones are also fetched on demand); the backfill starts the `mnb-rates-backfill` job (`202 {runId}`). |
| `GET /api/v1/filings`, `GET /api/v1/filings/{id}[/versions]`, `POST /api/v1/filings/refresh` | Filings; the refresh starts the `filings-refresh` job (`202 {runId}`). |
| `POST /api/v1/filings/{id}/approve \| mark-submitted \| mark-result \| mark-paid` | Filing lifecycle; `mark-submitted` needs `submissionRef`. |
| `GET /api/v1/filings/{id}/guide`, `GET /api/v1/filings/{id}/anyk-xml`, `GET /api/v1/filings/annual-income-tax/{year}/guide` | Filing by hand. |
| `GET /api/v1/filings/{id}/payment-matches`, `POST /api/v1/filings/match-payments` | Bank debits matched to a filing's payment lines; start the `tax-payment-matching` job now (`202 {runId}`). |
| `GET, PUT /api/v1/filings/hipa-advance/{year}` | The HIPA advance paid for a year (`{"amountHuf"}`). |
| `GET /api/v1/filings/{id}/capital-asset-adjustments` | The return's capital asset questions, each with its answer, a changed question's previous answer and the answer's version. |
| `PUT /api/v1/filings/capital-asset-adjustments/{exitDate}`, `PUT .../sales/{assetId}/{saleInvoiceId}` | Answer leaving the VAT scheme or selling an asset (`{adjustment, baseHuf, taxHuf}`), with `If-Match`; the returns are worked out again. |
| `GET /api/v1/assets`, `POST /api/v1/assets` | The asset library; a new asset from a purchase line (`{invoiceId, lineNo, name, kind, inUseFrom}`). |
| `GET, PATCH, DELETE /api/v1/assets/{id}`, `GET .../history` | An asset; the owner's name, kind, first month of use or disposal (`If-Match`); deleting one entered by mistake; its audit trail. |
| `POST /api/v1/assets/{id}/lines`, `DELETE .../lines/{invoiceId}/{lineNo}`, `DELETE .../lost-links/{invoiceId}` | Add or take off a purchase line; dismiss a lost link. |
| `GET /api/v1/filings/shadow`, `GET /api/v1/filings/{id}/shadow` | The shadow phase and each accountant's return compared with the app's. |
| `GET, PUT /api/v1/filings/{id}/accountant-figures`, `POST /api/v1/filings/{id}/accountant-figures/document` | What the accountant filed: typed (`{figures, submissionRef}`), or the accountant's return read by Claude (multipart `file`). |
| `GET /api/v1/questions`, `POST /api/v1/questions/{id}/answer` | Questions to the owner. |
| `GET /api/v1/alerts`, `POST /api/v1/alerts/{id}/ack` | Alerts. |
| `GET /api/v1/audit-log` | Audit trail, in words: each entry's `actorLabel`, `actionLabel`, `subjectLabel` and `detailLines` (texts, `{key, params, message}`), beside the stored `action` and `details`. |
| `GET /api/v1/jobs`, `POST /api/v1/jobs/{name}/run`, `GET /api/v1/job-runs`, `GET /api/v1/job-runs/{id}` | Every job with its state (`IDLE`, `RUNNING`, `RETRY_PENDING`, `GAVE_UP`), last outcome, next fire, next attempt and any open missed run; start one now (also one that gave up); the run journal. |
| `POST /api/v1/sync/nav` | Start the `nav-sync` job now (`202 {runId}`). |
| `GET /api/v1/reference` | The fixed lists the forms choose from, as codes: currencies (every ISO 4217 code the currency check accepts: HUF, EUR, USD, then the other MNB-quoted ones in `app.mnb.currencies` order, then the rest by code; each with its decimals and `mnbQuoted`), countries (HU, the other EU member states with Greece as `GR`, then every other ISO 3166-1 code), the VAT rates (every rule-book year's `TaxYearRules.vatRates`: 27, 18 and 5 %, no rate, another typed rate) with their legal source, the cost ratios of every rule-book year (`TaxYearRules.costRatios`), the VAT treatments per direction (`UNSUPPORTED` last), the exchange-rate sources (`MNB`, `INVOICE`) and where the two long lists are. |
| `GET /api/v1/reference/activity-codes` | The TEÁOR'25 classes (4 digits, without the dot) with Hungarian and English names, bundled from KSH's structure files (`resources/reference/teaor25.tsv`, its source in the header). |
| `GET /api/v1/reference/settlements` | The Hungarian settlements with their KSH codes and counties, Budapest as one entry (13578), bundled from the KSH Helységnévtár as of 2026-01-01 (`resources/reference/settlements-2026-01-01.tsv`). |

Partner reads need `accounting:partner:read` and changes `accounting:partner:write`; the owner's role has both.

**Audit log.** `audit.record` takes an `AuditAction`, whose name is the stored `action` and whose
words are `audit.action.<name>`. The log never shows an id: the module that owns a subject type
implements `audit::api.AuditSubjects` and names it (an invoice by its number and partner, a bank row
by its date, amount and party, a return by its kind, period and version), and ids in the details are
named the same way. Each detail is one line, `audit.detail.<key>`, with codes in words
(`audit.value.*`, `tax.*`, `vatTreatment.*`), forint amounts as money and changes as before → after;
internal ids and hashes (`proposalId`, `navTransactionId`, `sha256`) are left out. A subject that no
longer exists reads `audit.subject.gone`.

The reference lists change only with a release, so each answer carries an ETag of its content with
`Cache-Control: private, no-cache`: the browser asks again with `If-None-Match` and gets `304`. They
need `accounting:reference:read`, which the owner's role has. An invoice PATCH with an `fxRateSource`
outside the list is `400 error.invoice.badFxRateSource`; a stored value outside it still reads.

A started job answers `202 {"runId": …}`; follow it with `GET /api/v1/job-runs/{id}`. While the job runs, a
second start is `409 jobs.already_running`.

## Background jobs (Europe/Budapest)

All background work is a `ScheduledJob` bean in the module that owns it, run by `platform/jobs`
(docs/spring-platform-adoption.md §5): one `@Scheduled` tick (`app.jobs.tick`, 15 s) finds the due
jobs and `JobRunner` claims each in `scheduled_job` (so a job never runs twice at once, whoever
started it), runs it on Boot's task executor under its timeout and records the run in `job_run`
(outcome `SUCCEEDED`, `IDLE`, `FAILED`, `TIMED_OUT`, `ABANDONED` or `MISSED`). An idle sweep leaves no
row. A finished run records what it did as a catalog text (`job.result.*` with its counts as
parameters), which `GET /api/v1/job-runs` sends as `summary` (`{key, params, message}`) and Settings ›
Scheduled jobs shows; a run journalled by an older version, as program output, reads
`job.result.unrecorded` instead. A job that did part of its work and failed the rest throws
`JobRunFailed` with that text: the run is `FAILED` like any other, and shows the text in place of the
program error.

- **Retry.** A failed run is retried by its policy (exponential, capped: `RetryPolicy`); after the last
  attempt the job is `GAVE_UP` with one `JOB_FAILED` alert, until its next fire or a manual run. Every
  policy can be overridden as `app.retry.<name>.max-attempts | first-delay | max-delay`.
- **Missed runs.** A cron fire found more than `app.jobs.missed-grace` (10 min) late is recorded
  `MISSED` and alerted (`JOB_MISSED`); it is run once late (`CATCH_UP`) if it is within the job's
  catch-up window (24 h unless the table says otherwise). A job seen for the first time fires nothing old.
- **Stuck and crashed runs.** A claim lasts twice the timeout. Past it, a run this process still
  executes raises `JOB_STUCK` and keeps the claim; one that died with a previous process is
  `ABANDONED` at the next start and counts as a failed attempt.
- **Work items** (documents to read, mails to process, Telegram messages to send) carry `attempts`,
  `next_attempt_at` and `last_error` on their own rows; a sweep claims due rows with `skip locked` and
  retries them by their policy.

`app.scheduling.enabled=false` turns the tick and the Telegram poller off (tests, and the migrate-only run).

| When | Job | Retry |
| --- | --- | --- |
| on start | `owner-decisions-seed`: the owner's recorded decisions. | next start |
| on start | `partner-link-backfill`: invoices without a resolved partner, 200 a run; requests another run while some remain. | next start |
| on start | `bank-partner-backfill`: bank rows without a resolved partner, and rows imported before the reader named card merchants (which get their merchant and are linked again, then `bank-reclassify`), 500 a run; requests another run while some remain. | next start |
| on start | `nav-invoice-remap`: NAV invoices stored before the mapper read storno, modification and VAT-split data mapped again from their stored XML, 100 a run; requests another run while some remain. Lines the owner edited are kept; one alert (`NAV_INVOICES_REMAPPED`) per run names what changed, was kept or had no XML (`NAV_XML_MISSING`, blocking). | next start |
| on start | `nav-lines-repair`: invoices read from a document whose stored lines are not NAV's (merged with NAV before NAV's lines replaced the reading's) get NAV's lines from their stored NAV XML through the same rule as a NAV report (`NavLines`); lines the owner typed stay. Audited (`INVOICE_LINES_FROM_NAV`); a repaired invoice is not selected again. One alert (`NAV_LINES_REPAIR`) follows the invoices whose XML is gone or unreadable. | next start |
| on request | `storno-review`: purchase stornos confirmed when they reverse their original exactly, and sent back to review when they no longer do; requested when an invoice of a chain is stored, edited or classified again. | none: the next request runs it |
| on start, and on request | `invoice-forints`: every invoice not cancelled converted to forints again (VAT rule); requested when MNB rates are stored, and when a partner's `DUE_ON_ISSUE` decision changes. | next request |
| on request | `invoices-reclassify`, `bank-reclassify`: open invoices and bank rows sorted again after a partner's decisions changed, or a merge or split. | none: the next request runs it |
| every minute | `partner-taxpayer-lookup`: new Hungarian tax numbers at NAV `queryTaxpayer`. Each partner: 5 attempts from 5 min, at most 6 h apart, then `GAVE_UP` until the owner asks again. A run with a failed lookup is `FAILED`. | per partner |
| 04:45 daily | `event-publications-prune`: completed event publications older than 30 days. | 3 × from 5 min |
| 05:30 daily | `storage-integrity`: up to 500 documents' stored objects still exist. | 3 × from 10 min |
| 06:00 daily | `nav-sync`: NAV invoice sync (35-day windows, outbound and inbound), resuming where it stopped. Any NAV error fails the run. NAV refusing for the technical user's missing right (`FORBIDDEN`) also keeps one `NAV_INVOICE_QUERY_FORBIDDEN` alert open, which names the right to give ("Számlák lekérdezése"), until a sync fetches again. | 3 × from 5 min |
| 06:15 daily | `mnb-base-rate`: the MNB base rate for the self-check surcharge (see *MNB base rate*); an answer that contradicts the rule book or leaves a gap is not used and raises `MNB_BASE_RATE_REJECTED`, with no retry. | 3 × from 10 min |
| 07:00 daily, and on request | `filings-refresh`: recompute filings (VAT, contributions, HIPA), then the shadow comparison. | 3 × from 2 min |
| 07:15 daily | `tax-payment-matching`: match tax debits to filings, then the shadow comparison. | 3 × from 2 min |
| 08:00 daily, and on request | `signals`: alerts (deadlines 7, 3, 1, 0 days before and once when overdue; thresholds; reserve; missing statements; uncategorised items; supply dates missing). | 3 × from 5 min |
| 07:30 on the 5th | `monthly-reconciliation` of the year up to the previous month's end; each failed check is a warning. Caught up for 5 days. | 3 × from 10 min |
| 12:30 working days | `mnb-rates`: MNB exchange rates (idle on a public holiday); requests `mnb-rates-backfill` when stored items lack a rate. | 3 × from 10 min |
| on request | `mnb-rates-backfill`: the missing rates back to the earliest one needed (at start, and from the API). | 3 × from 10 min |
| 09:00, 1st–3rd of the month | `statement-upload-reminder`: upload last month's statement of each `MONTHLY` account. | 3 × from 5 min |
| 09:00, 1st–5th of January, April, July, October | `quarterly-statement-reminder`: upload last quarter's export of each `QUARTERLY` account (BinX) until its imports cover the quarter. It replaced `binx-question`; the questions it left open were closed. | 3 × from 5 min |
| 09:00 Mondays | `unverified-invoices-reminder`: invoices only Claude has read, older than three days. Caught up for 6 days. | 3 × from 5 min |
| 09:00 daily in January | `year-change-checklist`: items needing action are warnings, blocked ones critical; one question closes it. | 3 × from 5 min |
| every minute | `extraction`: read due documents with Claude. Each document: `app.anthropic.max-attempts` attempts from 2 min, at most 1 h apart; then a manual draft, status `EXTRACTION_FAILED` and an `EXTRACTION_FAILED` alert. | per document |
| at start when needed, and on request | `billing-backfill`: foreign purchases without a billing kind, each read once more for what it bills (20 a run; more requests another run). A failed reading is tried again (3 × from 10 min, then at the next start). | 3 × from 10 min |
| on request only | `item-lines-reread` (`POST /api/v1/jobs/item-lines-reread/run`): purchases with a document, no NAV data, the AI's lines and no classification by hand, each read once more item by item (20 a run; more requests another run). The items replace the lines only when they match the printed VAT summary; otherwise `ITEM_LINES_REREAD_DISAGREES` names the invoice. Never started by itself: every reading is a paid call. | 3 × from 10 min |
| every minute | `intake-retry`: mails whose processing failed. Each mail: 5 attempts from 1 min, at most 1 h apart, then `INTAKE_FAILED`; a mail that cannot be parsed fails at once. | per mail |
| every minute | `notification-retry`: Telegram messages not delivered. Each: 5 attempts from 1 min, at most 30 min apart, then `FAILED` (the web inbox still shows it). | per message |
| every 5 minutes | `event-publications-resubmit`: event deliveries that failed or were cut off, older than 5 minutes; alerts after an hour. | next run |

The Telegram poller is the one long-lived thread (§5.6): each update is handled and its offset stored
in one transaction, a failing poll backs off by the `telegram-poll` policy (1 s doubling to 1 min,
unlimited), and 15 minutes of failures raise `TELEGRAM_POLL_FAILING`.

## Events between modules

A module tells the others about a change with a domain event (docs/spring-platform-adoption.md §2.3),
published through `platform/events/DomainEvents` inside the change's transaction (publishing outside
one is refused). Spring Modulith's registry stores one row per listener in `event_publication` in that
transaction, and an `@ApplicationModuleListener` runs after the commit, in its own transaction. A
rolled-back change delivers nothing.

- A listener that throws leaves its publication `FAILED`. `event-publications-resubmit` (every 5 min)
  delivers publications older than 5 minutes again; at start the serving app delivers everything the
  previous process left. One still undelivered after an hour raises `EVENT_UNDELIVERED` (once per
  listener and day). Completed publications move to `event_publication_archive`, which
  `event-publications-prune` (04:45 daily) keeps for 30 days.
- Listeners are cheap: a heavy follow-up is a job request, so ten saves in a minute coalesce into one run.

| Event | Published by | Heard by |
| --- | --- | --- |
| `QuestionAnswered` | inbox, when an answer is stored | bank (category), invoice (supplier VAT treatment), partner (same partner?), extraction (not-an-invoice); signals: requests `signals` after a category answer |
| `ProfileChanged` | profile, on every saved version | filing: requests `filings-refresh` |
| `SettingsChanged` | settings: managed-from (Settings page or `MANAGED_FROM` at start), opening carry-forward | filing: requests `filings-refresh` |
| `BankTransactionsImported` | bank, when a statement added rows | filing: requests `tax-payment-matching`; signals: requests `signals` |
| `BankTransactionCategorised` | bank, when the owner sets a row's category by hand | signals: requests `signals` for incoming money |
| `InvoicePaymentDaysChanged` | bank, when the payment days it gave invoices moved their supply dates | filing: requests `filings-refresh` |
| `InvoiceClassificationChanged` | invoice, when sorting an invoice again changed its status or what it waits for | signals: requests `signals` |
| `NavInvoicesRemapped` | invoice, when `nav-invoice-remap` changed invoices | filing: requests `filings-refresh` |
| `PartnerDecisionsChanged` | partner, when the owner or the seed changes a decision (only the fields whose value changed) | invoice: requests `invoices-reclassify`; bank: requests `bank-reclassify`; when `DUE_ON_ISSUE` changed (supply dates move): invoice requests `invoice-forints`, filing `filings-refresh`, signals `signals` |
| `PartnersMerged` | partner, after a merge | invoice and bank: point their links at the survivor, then request the reclassify jobs |
| `PartnerSplitOff` | partner, after a split | invoice: moves the chosen invoices to the new partner, then requests `invoices-reclassify` |
| `MnbRatesStored` | fx, when an MNB fetch stored rates | invoice: requests `invoice-forints` |

Invoice edits still recompute the returns in the request, so the answer shows their effect.

## Time, logs and actuator

- **One clock.** spring-platform's `Clock` bean is the only source of "now", in
  `platform.clock.zone` (`Europe/Budapest`, in `application.yaml`). Every "today", period and
  deadline, and the cron schedules above, are Budapest wall-clock times. Code receives the `Clock`
  by injection; reading the system clock anywhere else fails the build (detekt and ArchUnit).
  Integration tests replace it with a `MutableClock` that `IntegrationTest` resets to `TODAY`
  before each test; a test may move it.
- **Logs** are one JSON object per line on the console (ECS, `logging.structured.format.console`),
  plain text in the `local` profile. A line written inside a request or an observation carries
  `traceId` and `spanId`: the OpenTelemetry tracing bridge runs without an exporter, so no span
  leaves the process. Metrics carry the tag `environment` (`platform.environment`: `production`,
  `local` in `local`).
- **Actuator** listens on port 8081 bound to 127.0.0.1, inside the container only (never
  published). It exposes `health` alone, without details, plus its `liveness` and `readiness`
  groups, and needs no token (the container's healthcheck uses readiness):
  `docker exec <container> curl -s http://127.0.0.1:8081/actuator/health/readiness`. The app's
  own port does not serve actuator.

## Ports

`InvoiceSource` (`invoice/api/InvoiceSource.kt`) is the one port left: `NavInvoiceSource` over
`:nav`'s `OnlineSzamlaClient` when the NAV credentials (`NAV_BASE_URL` … `NAV_TAX_NUMBER`) are set, else
`DisabledInvoiceSource` (the sync job records a skipped run). Credentials without `NAV_SOFTWARE_ID` and
`NAV_SOFTWARE_DEV_TAX_NUMBER` stop the start-up.

## Not yet wired

- Core's `statementContinuity` reconciliation check: a Revolut CSV does not say which period the
  owner exported, and guessing it from the first and last row would report quiet days as gaps. (A
  BinX export does name its period, stored on the import.)
- NAV M2M filing (phase 2; it must be off by default). Returns are filed by hand with the guide.
- A forced exit from the VAT exemption (AAM) before the app was used is unknown to the year-change
  checklist; only exits the app saw (its own `VAT_EXEMPTION_LIMIT_EXCEEDED` alert) count.
