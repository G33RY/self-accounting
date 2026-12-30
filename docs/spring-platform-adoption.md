# Adopting spring-platform 0.10.0 and the backend foundation

Plan for rebuilding `backend/` (modules `core`, `nav`, `app`) on the owner's spring-platform
library and the conventions of `kotlin-backend-foundation.md`. It covers:

- every cross-cutting concern: errors, authentication and authorisation, idempotency, ETags,
  cursor paging, the clock, observability, library schemas;
- `Money` across the whole tax engine;
- a Spring Modulith module layout, with reliable events between modules through the JDBC event
  publication registry;
- jOOQ for all SQL;
- background work on Spring scheduling: one scheduler, journalled and alerting jobs, and retry
  state kept in the database;
- UUID keys on a clean, squashed schema.

**durable-tasks is not used.** The owner will publish spring-platform but not durable-tasks.
This deliberately deviates from foundation §08 (see §5).

**The app has never been deployed and there is no production database**, so the schema, the
HTTP paths and the id types may change freely.

**Written against:**

| Input | Revision |
|---|---|
| self-accounting `main` | `ea83947` |
| spring-platform `main` | `b36bf58` (v0.9.0 published) |
| spring-platform upgrade worktree | `~/Projects/Personal/spring-platform-wt/upgrade`, commit `a4fe2f2` (0.10.0 baseline: Boot 4.2.1, Kotlin 2.5.0, Java 25), with Money work uncommitted |

**Since then: spring-platform 1.0.0.** The app now uses 1.0.0, whose group and packages are
`hu.gergoimre.platform` (read `com.g33ry.platform` below as that) and which is published to Maven
Central. The GitHub Packages repository, its `gpr.*` credentials and the Docker build secrets of §1
and §8 are gone; the build needs no credentials (`backend/app/README.md`, `docs/deploy.md`).

**Not yet available: the refreshed foundation guide.** `kotlin-backend-foundation.md` in the
spring-platform worktree **was still the Boot 3.5.16 / platform 0.3.0 version**, so this plan maps
it forward to Boot 4.2 / Jackson 3 / 0.10.0. Every place where that mapping is a judgment call is
marked *(mapped forward)*. Re-check them against the refreshed guide when it lands. The guide's
durable-tasks parts (§08, the task wiring in §02–§05, the event-publication jobs in §07) are
replaced by §5 of this plan.

**Library changes the owner has committed to for 0.10.0** (the §9 items and all Money items):

- L1: localised `detail`;
- L2: `ErrorResponse` exceptions;
- S1: same-origin check;
- S2: `platform.security.api.path-patterns` and `public-paths`;
- S3: CORS problem body;
- W1: 428 on a missing `If-Match`;
- W2: purge of expired idempotency keys;
- W3: UTF-8 problem bodies;
- O1: `platform.clock.zone`;
- F1: the Flyway baseline doc fix;
- P1: the POM fix;
- the foundation doc refresh;
- M1–M14.

**This plan contains no app-side workaround for any of them.** Where a step depends on one, the
step says "needs 0.10.0" and its tests check the library behaviour, so a missing or different
library fix fails the step instead of being silently patched in the app.

---

## 0. Decisions (answered by the owner)

| # | Decision | Answer | Where it lands |
|---|---|---|---|
| D1 | `/api/health` | **Public**, through S2 `public-paths`, returning status only. Docker and deploy may use actuator readiness on the management port. | §4.2, §4.8 |
| D2 | Owner identity | **Trust Access alone.** Every human Access lets through is the owner; there is no email allow-list. The intake service token is a separate principal limited to the intake endpoint. | §4.2 |
| D3 | Health permission for the service token | Moot (D1) | — |
| D4 | Null fields | **Kept** (`ALWAYS` inclusion) | §4.9 |
| D5 | List shape | **`{ items, nextCursor }`** | §4.5 |
| D6 | Missing `If-Match` | **428** (W1) | §4.4 |
| D7 | Clock zone | **O1** `platform.clock.zone: Europe/Budapest` | §4.6 |
| D8 | Money edge cases that would change results | **Keep today's exact behaviour**, review later | §6.2 |
| D9 | Modulith, jOOQ, UUID keys | **Include now** | §2, §3 |
| D11 | Amounts over HTTP | **DTOs carry `Money`**, serialised by the platform's `MoneyJacksonModule` as `{"amount":"10.00","currency":"EUR"}`; the frontend formats string amounts with its shared formatter and sends strings. Persisted and hashed JSON keeps plain numbers (§6.5). | §6.4, §7.1 |
| D12 | Statutory rounding | **Only `roundedTo` / `roundedToStep` with an explicit mode**; a detekt rule forbids `scaledToCurrency` in `core` | §6.1 |
| D10 | Background work | **No durable-tasks.** Spring scheduling through one scheduler configuration; idempotent, time-limited, journalled jobs that alert on failures and missed runs; state-driven retries with one shared retry policy; the Modulith JDBC event publication registry for cross-module reactions; no `@Async` or hand-rolled threads except the justified ones | §5 |

**Points this plan raised, answered by the owner:**

- **Q1.** The manual triggers of long jobs (NAV sync, filing refresh, payment matching, FX
  backfill) **answer `202` and run as job runs** (§5.5). Re-extraction stays synchronous.
- **Q2.** The HTTP paths **move to `/api/v1/...`** (frontend client, the Worker's target in
  `edge/shared`, docs, `openapi.json`); `/api/v1/health` stays public (§7).

---

## 1. Versions, compatibility and build

### 1.1 Why 0.9.0 was not enough (short)

On the app's Boot 4.2.1 / Kotlin 2.5.0 / Testcontainers 2.x, platform 0.9.0 resolved, compiled
and booted in a throwaway build. That worked only because Gradle silently replaced the library's
published constraints (Boot BOM 4.1.1 → 4.2.1, `kotlin-stdlib` 2.3.21 → 2.5.0). The library's
own tests never ran on that combination, its testFixtures were built against Testcontainers 1.x,
and the 0.9.0 POM of `platform-security` lacks a `nimbus-jose-jwt` version (P1).

0.10.0 moves the library onto the app's baseline.

### 1.2 Build layout (foundation §01–§02, *mapped forward*)

- **`build-logic/`** with the foundation's three convention plugins
  (`app.kotlin-conventions`, `app.spring-conventions`, `app.quality-conventions`). They replace the
  per-module configuration in `backend/build.gradle.kts` and `app/build.gradle.kts`.
- **Replace the `io.spring.dependency-management` plugin with Gradle's native `platform(...)` BOM
  imports** (Boot, Modulith BOM). The owner's durable-tasks build records (in its AGENTS.md) that
  the plugin leaks BOM constraints into Gradle's detached configurations and breaks Kotlin's
  incremental-compilation classpath. The app runs that plugin today.
- **Version catalog entries:**
  - `platform = "0.10.0"`: `platform-core` (used by `core`, `nav` and `app`), `platform-web`,
    `platform-security`, `platform-observability`, and the testFixtures of observability
    (`MutableClock`) and security (`PlatformSecurityArchRules`);
  - Spring Modulith: the line matching Boot 4.2, to be pinned by the refreshed foundation
    *(mapped forward: the guide pins 1.4 for Boot 3.5; Boot 4 needs the 2.x line)*. Modules
    `spring-modulith-starter-core`, `-starter-jdbc` (event publication registry) and
    `-starter-test`;
  - jOOQ and the `org.jooq.jooq-codegen-gradle` plugin, at the version Boot 4.2 manages;
  - Flyway `flyway-commandline` for codegen;
  - detekt, ArchUnit.
- **Quality gates in `./gradlew build`:**
  - detekt with the foundation's `ForbiddenMethodCall` list: the clock list, `Thread.sleep`, and
    for this app `Money.scaledToCurrency` (§6.1);
  - ArchUnit `ArchitectureTest`, with the scheduling and threading rules of §5.1 replacing the
    foundation's `noSpringScheduling`;
  - `ModularityTest` (Modulith verify plus `Documenter`);
  - `GateAlignmentTest` (the detekt and ArchUnit clock lists are identical);
  - `SecurityCoverageTest`.

  detekt's embedded Kotlin frontend needs a JDK 21 Gradle daemon
  (`gradle/gradle-daemon-jvm.properties`). The project still compiles on the JDK 25 toolchain.
  **Check that the detekt version the refreshed foundation pins parses Kotlin 2.5.** The owner's
  durable-tasks build documents false positives already on 2.4.
- **jOOQ codegen** follows foundation §02:
  - a `codegen` Postgres from `compose.yaml` on port 5433 (`codegenPgPort` is already set in
    `~/.gradle/gradle.properties`);
  - `resetCodegenDb` and `applyCodegenMigrations` apply, in order, the platform-web,
    platform-security and app migrations, each with its own history table and
    `-baselineVersion=0` (the foundation's durable-tasks pair is dropped from `schemaOwners`);
  - `jooqCodegen` writes to `build/generated-src/jooq`, never committed.

  The Docker build therefore needs a codegen database (§8).
- **Repositories:** the GitHub Packages repository is scoped to `com.g33ry.platform`. Credentials
  are `providers.gradleProperty("gpr.user").orElse(providers.environmentVariable("GPR_USER"))`, and
  the same for the token. The token is a classic PAT with `read:packages` only. Until 0.10.0 is
  published, steps that need it use `mavenLocal()` with the same group filter, never committed
  (§10 marks those steps).
- **`core` stays framework-free:** `implementation(platform-core)` only. That brings
  `kotlin-stdlib` and `jackson-annotations` 2.21, and Jackson 3 still uses those annotations.

---

## 2. Target architecture: Spring Modulith modules

### 2.1 Layout (foundation §01, §06)

Every application module is a direct subpackage of `hu.gergoimre.selfaccounting.app`, with:

- `package-info.kt`: `@ApplicationModule(allowedDependencies = [...])`;
- `api/`: an interface, its DTOs and `<Module>Error`;
- `<Module>Permission.kt`;
- `web/`: controllers and request/response DTOs;
- `internal/`: services, jOOQ repositories, `ScheduledJob`s and event listeners;
- `events/`.

`platform` is the shared module (`@Modulithic(sharedModules = ["platform"])`).

| Module | Takes over today's packages | Depends on (`:: api` / `:: events`) |
|---|---|---|
| `platform` (shared) | `common` (Ids, JSON, the `CatalogError` type), `i18n` (`Catalog`, `Messages`, the L1 `ProblemDetailLocalizer` implementation), `config`, `security` (directory, permissions config, SPA chain, dev token), `web` (SPA resources, `CursorCodec` config), `jobs` (the one scheduler configuration, the dispatcher, `JobRunner`, `RetryPolicy`, the `scheduled_job` state and `job_run` journal, §5), the event-publication maintenance jobs | — |
| `audit` | `common/AuditLog` | — (called synchronously inside the caller's transaction) |
| `inbox` | `inbox` (alerts, questions, notifications) | `audit` |
| `telegram` | `telegram`: the poller (§5.6), the update handler, the client. It implements `inbox::api.NotificationChannel`. | `inbox`, `invoice`, `filing` |
| `document` | `document`, `storage`, `StorageIntegrity` | `inbox`, `audit` |
| `intake` | `intake` | `document`, `inbox` |
| `extraction` | `extraction`, plus `ReExtractionController` | `document`, `invoice`, `inbox`; events of `document` |
| `invoice` | `invoice`, `ports/InvoiceSource`, and the invoice labels now in `i18n` | `document`, `fx`, `inbox`, `audit` |
| `nav` | `nav` (Online Számla, eÁFA sync) | `invoice`, `profile`, `inbox` |
| `fx` | `fx` | `inbox` |
| `bank` | `bank` | `invoice`, `document`, `inbox`, `audit` |
| `profile` | `profile` | `audit` |
| `settings` | `settings` (incl. `ManagedFrom`) | `audit` |
| `filing` | `filing` (calculator, versions, payments, manual guides, ÁNYK, accountant figures, shadow comparisons). It implements `invoice::api.InvoiceImpactAssessor`. | `invoice`, `bank`, `fx`, `profile`, `settings`, `document`, `inbox`, `audit`; events of `invoice`, `bank`, `profile`, `settings` |
| `calendar` | `calendar` (obligations) | `filing`; events of `filing` |
| `reconcile` | `reconcile` | `bank`, `filing`, `invoice`, `profile`, `inbox` |
| `signals` | `signals`, plus `jobs/Reminders` | `bank`, `calendar`, `filing`, `invoice`, `profile`, `inbox` |
| `dashboard` | `dashboard` (read-only aggregation) | every module it shows |
| `operations` | `health` details; the read and trigger endpoints for jobs (`/jobs`, `/job-runs`, §5.4) | `inbox` |
| `seed` | `seed` (owner decisions) | `invoice`, `bank` |

The `jobs` package dissolves (§5). Each job moves into the module that owns its work, and the
generic machinery moves into `platform/jobs`.

### 2.2 Cycles that exist today and how each is broken

The package dependency graph of `app` (derived from imports) has these cycles. Modulith's
`verify()` rejects all of them.

| Cycle today | Resolution (foundation §07: "move the shared piece down, or replace one direction with an event") |
|---|---|
| `invoice` ↔ `filing` | `invoice::api` defines `InvoiceImpactAssessor`, which computes the `FilingImpact` list shown after an invoice edit, and `filing` implements it. Recalculation after an invoice change is an event: `InvoiceChanged` / `InvoiceConfirmed` → a `filing` listener requests a `filings-refresh` run (§2.3, §5). |
| `invoice` ↔ `extraction` | `extraction` → `invoice` only. The re-extract endpoint moves into `extraction/web`. Proposals are created through `invoice::api`. |
| `invoice`, `filing`, `inbox` ↔ `telegram` | Domain modules raise notifications only through `inbox::api` (text plus generic actions). `inbox` delivers through its own port `NotificationChannel`, which `telegram` implements. Button presses come back from `telegram` through `filing::api` and `invoice::api`, so `telegram` sits on top. |
| `filing` ↔ `profile`, `settings`, `calendar` | `ProfileChanged` and `SettingsChanged` events request a `filings-refresh` run. `calendar` reads `filing::api`. The deadline rules `filing` takes from `calendar` move down into `core` (they are law, not app state). |
| `jobs` ↔ `bank`, `filing`, `fx`, `settings`, … | `jobs` disappears. Every job is a `ScheduledJob` bean in its own module; the shared `platform/jobs` finds them by type and depends on no module (§5). |
| `i18n` ↔ `invoice`, `common` ↔ `i18n` | Shared text infrastructure goes into `platform`, invoice-specific labels into `invoice`. |
| `ports` ↔ `invoice` | `InvoiceSource` moves into `invoice::api`. |
| `app_state` key/value table, used by 9 packages | Dissolved: each module owns its state (Telegram offset → `telegram`; NAV and MNB last-run times → `nav`/`fx`; carry-forward and HIPA advance → `filing`; the owner-decisions seed version → `seed`). **As built (step 4b):** one-row tables through `common/SingleRowTable`: `settings` (owner language, managed-from, the opening VAT carry-forward in forints, which the settings page sets), `telegram_state`, `nav_sync_state`, `mnb_fetch_state`, `storage_check_state` (document) and `owner_decisions_seed_state`; the HIPA advance is `hipa_advance_paid` (filing), one row per year. |

`ModularityTest` proves the result, and `Documenter` writes the module diagram into the build.

### 2.3 Events (foundation §07)

**Mechanics:**

- Events are immutable `data class`es in `<module>/events/`, implementing `platform-core`'s
  `DomainEvent` (`eventId` from `Ids.newId(clock)`, `occurredAt` from the clock, `version`).
- They are published from `@Transactional` services after the state change, with
  `ApplicationEventPublisher`, the only publishing API (`QuestionService` already uses it).
- **Reliability comes from the Modulith JDBC event publication registry**
  (`spring-modulith-starter-jdbc`):
  - every publication to every listener is written in the publisher's transaction;
  - it is marked complete only when the listener returns;
  - a listener that throws leaves its publication incomplete.
- Incomplete publications are delivered again in two ways:
  - **after a restart**: `spring.modulith.events.republish-outstanding-events-on-restart: true`;
  - **while running**: the `event-publications-resubmit` job (`Every(5m)`, §5.3) resubmits
    publications older than 5 minutes. This replaces the foundation's durable-tasks
    `ResubmitIncompletePublicationsJob`.
- `completion-mode: archive`. The `event-publications-prune` job (daily) deletes archived
  publications older than 30 days, replacing `ColdStoreArchivedPublicationsJob`. An incomplete
  publication older than one hour raises an `EVENT_UNDELIVERED` alert (deduplicated per listener
  and day), so a listener that keeps failing is seen, not silently retried forever.
- Listeners use `@ApplicationModuleListener`: after commit, asynchronously, in their own
  transaction. This is the one sanctioned `@Async` use (§5.1).
- **Listener rule:** a listener is idempotent and cheap. It either updates its own module's state
  or **requests a job run** (`JobRequests.request(job, cause)`, §5.2), never both, and never does
  outbound work (Claude, NAV, MNB, Telegram) itself. Requests coalesce: ten invoice edits in a
  minute cause one filings refresh.
- Use it **wherever a module reacts to another**: no module calls another module's service to
  trigger a follow-up.

| Event (publisher) | Listeners |
|---|---|
| `DocumentReceived(documentId)` (document) | extraction → marks the document due for extraction (`next_attempt_at = now`, §5.4) |
| `InvoiceChanged(invoiceId, periods)`, `InvoiceConfirmed` (invoice) | filing → request `filings-refresh` (replaces `InvoiceCorrections`' direct `runner.run`); signals |
| `BankTransactionsImported(importId)` (bank) | filing → request `tax-payment-matching`; reconcile |
| `ProfileChanged`, `SettingsChanged` (profile, settings) | filing → request `filings-refresh` (replaces `ManagedFromStartup` too: the settings module publishes `SettingsChanged` when the configured `managedFrom` differs from the stored one) |
| `FilingApproved`, `FilingSubmitted`, `FilingPaid` (filing) | calendar, signals, inbox notifications |
| `QuestionAnswered(questionId, …)` (inbox) | Replaces today's synchronous `@EventListener`s in `BankTransactionService:256`, `ExtractionService:115` and `InvoiceService:534` |
| `FxRatesUpdated(currencies, dates)` (fx) | invoice → fill missing HUF values |
| `IntakeMailAccepted(mailId)` (intake) | document → nothing; intake creates documents through `document::api` and `DocumentReceived` follows |

The exact set is confirmed while breaking the cycles in step 7.

---

## 3. Persistence: clean schema, UUID keys, jOOQ

### 3.1 Squash into a clean baseline

Nothing is deployed, so `V1__schema.sql` … `V8__filing_external.sql` and the Kotlin
`db/migration/V3__Rekey_supplier_memory.kt` are **replaced** by a foundation-style baseline,
numbered `V<yyyyMMddHHmm>__<snake_case>.sql`:

| Migration | Content |
|---|---|
| `…__service_clients.sql` | `service_clients`, `service_client_roles` (foundation §04) |
| `…__grants.sql` | the `app_rw` runtime role and its grants (foundation §04) |
| `…__event_publication.sql` | every `schema-postgresql*.sql` from `spring-modulith-events-jdbc` (the live and archive tables; `spring.modulith.events.jdbc.schema-initialization.enabled` stays off) |
| `…__jobs.sql` | `scheduled_job` and `job_run` (§5.2) |
| `…__<module>.sql` | one per module of §2.1, in dependency order: `audit`, `inbox`, `document`, `intake`, `invoice`, `fx`, `bank`, `profile`, `settings`, `filing`, `calendar`, `nav`, `telegram`, `operations`, `seed` |
| `R__seed_roles.sql` | roles `owner` and `intake-edge` and their `role_permissions` (§4.2) |

Every table gets:

- `id uuid primary key`, a UUIDv7 from `Ids.newId(clock)` (`app/common/Ids.kt` until step 7 moves
  it to `platform`). The library has no UUIDv7 generator; this one keeps a 12-bit counter
  (RFC 9562 §6.2 method 1), so ids sort in creation order even under a stopped test clock;
- `created_at timestamptz not null`, `updated_at timestamptz not null`, written from the clock, not
  `default now()`, so tests control them;
- `version bigint not null default 0` wherever §4.4 or optimistic locking needs it. **As built
  (step 4):** the columns arrive with the ETags in step 9, where they are first read.

More rules:

- **Natural keys from outside stay unique, so a re-import adds no row.** **As built (step 4):**
  NAV invoices (`dedupe_key`) and bank transactions (`(bank_account_id, dedupe_key)`, core's
  fingerprint) keep a UUIDv7 primary key and collide on that unique key (`on conflict (…) do
  nothing`). A deterministic primary key would lose creation order, which lists, payment matching
  and the golden dumps read through `order by id`. Rows nothing reads in creation order use
  `deterministicId` of their natural key: `fx_rate` (`currency/date/MNB`), `obligation_done`,
  `filing_accountant_figures` (`kind/period_start`) and `profile_version` (its version number).
  The intake mail (step 6) follows the same rule.
- **Typed ids:** `@JvmInline value class InvoiceId(override val value: UUID) : Identifier`, and so
  on. `platform-core`'s `Identifier` fits now that keys are UUIDs, so library gap I1 is moot.
- **Keyset indexes** for the paged lists of §4.5.
- **Money columns** stay unconstrained `numeric` + `currency char(3)`. This is a documented
  deviation from the foundation's `numeric(19,4)`: conversions carry more than 4 decimals, and
  the law rounds only final figures (§6.3).
- **`app_state` is split** into module-owned tables or columns (§2.2; as built in step 4b).
- **Retry state columns** (§5.4) on every table whose rows are retried work: `document`
  (extraction), `intake_mail`, `notification`. Each gets `attempts int not null default 0`,
  `next_attempt_at timestamptz` (null = nothing due) and `last_error text`, plus a partial index
  `on (next_attempt_at) where next_attempt_at is not null`. The row's own status enum carries the
  terminal failure value. Today's `document.extraction_attempts` and `notification.attempts`
  fold into this shape.
- **Library tables are not app migrations:** `idempotency_keys`, `roles`, `role_permissions`,
  `user_roles`. Each library migrates its own (§3.3).

### 3.2 jOOQ everywhere

- `JdbcClient` is used in **26 files today, and 23 of them are services with inline SQL**, not
  repositories.
- Every query moves into `<module>/internal/*Repository.kt` written against the generated jOOQ
  classes. Domain types use `Instant`; `OffsetDateTime` conversion happens only at the repository
  boundary, per foundation §04.
- A `Money` read/write helper for jOOQ records (`record.money(AMOUNT, CURRENCY)`,
  `record.huf(NET_HUF)`) goes in `platform`. The library's new `ResultSet.getMoney` / `setMoney`
  (`MoneyJdbc.kt`, M12) covers plain JDBC only.
- ArchUnit rules:
  - no `JdbcClient`, `JdbcTemplate` or `NamedParameterJdbcTemplate` in `app` main;
  - `org.jooq..` only from classes named `*Repository` in `..internal..`;
  - controllers never depend on repositories.
- The keyset paging repositories follow the foundation's `AccountRepository.list(cursor, size)`.

### 3.3 Flyway, roles and migrate-as-job (foundation §04, §03)

- Two database roles. `app_owner` owns the schema and runs migrations. `app_rw` is the runtime
  login, with DML only and read-only access to the history table.
- The deploy runs `java -jar app.jar --spring.main.web-application-type=none --app.migrate-only=true …`
  as `app_owner`, with every schema owner set to `migrate`:
  - Flyway;
  - `platform.web.schema.management`, `platform.security.schema.management`.

  The scheduler is off in that mode. The app then boots as `app_rw` with every owner set to `validate`.
- `spring.flyway.baseline-on-migrate: true`, with the baseline version below every app version.
  - **Probed on 0.9.0:** with the app's old `V1`-numbered migrations and the default baseline
    version 1, the baseline silently skipped `V1__schema.sql` on a fresh database.
  - With timestamped versions, the foundation's `baseline-version: 1` is safe. With `F1` the docs
    say why.
  - A history-assertion IT stays as a guard: every app migration is applied as `SQL`, and one
    known table from the first module migration exists.
- The `local` and `test` profiles migrate at boot as `app_owner` (foundation `application-local.yml`).
- **As built (step 4c):** the roles come from `deploy/db-init/10-roles.sh`, which the Postgres
  image runs when a volume is first created; production, `backend/compose.yaml` and the tests use
  it. The first migration, `V202612270900__roles.sql`, grants `app_rw` DML on every table
  `app_owner` creates and read access to the history. `app.migrate-only` runs Flyway, the bank
  account upsert and the owner-decisions seed, then exits; `@ServingOnly` beans (scheduler,
  start-up jobs) are absent and the Telegram poller stays idle. The security filter chain is
  servlet-only, as the run has no web server. Otherwise the app validates (`FlywayMigrationStrategy`),
  except with `app.migrate-at-boot` (the `dev` profile and the tests). `update.sh` runs the
  compose `migrate` service before it starts a release. `DeploySequenceIT` runs that sequence on
  fresh databases. The platform's own schema owners join when steps 9 and 10 adopt them.

---

## 4. Platform mapping (no app-side workarounds)

### 4.1 Errors

| App today | 0.10.0 | Plan |
|---|---|---|
| `OwnerFacingException(Text)` subclasses → `ErrorHandler` with catalog key `code`, `params`, and a `detail` localised from `Accept-Language` | `PlatformException(errorType, message, properties)` rendered by `FrameworkExceptionHandler` with `code`, `traceId`, `timestamp`, `properties` flattened in; **L1** localises `detail` through a `ProblemDetailLocalizer` bean | Each module gets an `api/<Module>Error` enum per foundation §06 for its fixed errors. The catalog-key style becomes those enums' codes: the codes are the existing catalog keys, so the frontend and Telegram keep matching on them. Parameters go in `properties["params"]`. `platform` implements `ProblemDetailLocalizer` with `Messages` (Hungarian and English catalog). `common/Errors.kt` and `ErrorHandler` are deleted. |
| `MaxUploadSizeExceededException` → 413 with a localised `limitBytes` | Platform 413, localised through L1 | Nothing app-side |
| `spring.mvc.problemdetails.enabled=true`, `server.error.include-message=always` | **Probed on 0.9.0:** Spring's own problem-details handler shadowed the platform's for framework exceptions (malformed JSON without `code`). `include-message` defeats the platform's catch-all. | Remove `include-message`. Set `mvc.problemdetails.enabled` exactly as the refreshed foundation does (the 3.5-era guide says `true`). The step 9 tests decide: malformed JSON must return `400 request.malformed` with `code`. If not, it's a library defect to report, not something to work around. |
| Unknown route / wrong method / wrong media type | **L2** (probed on 0.9.0: 500 `internal`) | Tests only: 404, 405 and 415, each with a `code` |

### 4.2 Authentication and authorisation

**Today:**

- The app validates `Cf-Access-Jwt-Assertion` itself.
- An `email` claim means `OWNER`. A `common_name` equal to `ACCESS_SERVICE_CLIENT_ID` means
  `ROLE_SERVICE`, which reaches `/api/intake/**` only. Any other `common_name` gets 403.
- `/api/health` is permitAll and shows details only with a JWT.
- The `dev` profile permits everything.
- `SameOriginFilter` guards against CSRF.
- Telegram long-polls `getUpdates` with the bot token and obeys only `TELEGRAM_CHAT_ID`. There is
  no webhook, so there is no HTTP surface to protect (G7 is out of scope).

| Concern | 0.10.0 | Plan |
|---|---|---|
| Access JWT | `platform.security.edge: cloudflare`, `access.team-domain`, `access.aud-tag` | `ACCESS_TEAM_DOMAIN` is already the full `<team>.cloudflareaccess.com` (`deploy/make-env.sh`), which is the form the platform needs. Delete `SecurityConfig` and the custom `aud` validator. |
| Principals (**D2**) | `PrincipalDirectory`; `null` → 401 | `platform/security/JdbcPrincipalDirectory` (foundation §05), adapted. **`findHumanByEmail(email)` returns the owner principal for any email** (subject = the email, permissions = role `owner`'s rows in `role_permissions`), because Access is the gate. `findServiceClient(clientId)` reads `service_clients` / `service_client_roles`; only the `accounting-edge` client exists, with role `intake-edge`. The migrate job upserts that row from `ACCESS_SERVICE_CLIENT_ID`; it runs as `app_owner`, and a migration file cannot hold an environment value. Boot fails if no enabled service client matches the configured id. An unknown client id gets 401 (today 403). |
| Risk of D2 | — | The whole authorisation of the owner now rests on the Access application policy: owner email only, plus the service token. `docs/deploy.md` must state this, and the policy review joins the deploy checklist. The audit log records the Access email as the actor, so another identity let in by a policy mistake would show up there. |
| Permissions | `@HasAuthority`, `PermissionSet`, `PermissionRegistry` | One `<Module>Permission` enum per module, prefix `accounting` (catalogue below). `R__seed_roles.sql` seeds roles `owner` (everything except `intake:submit`) and `intake-edge` (`intake:submit` only). `PlatformSecurityArchRules` forbids raw `@PreAuthorize`. |
| Telegram actions | Not HTTP | The Telegram update handler acts as a synthetic `AppPrincipal("telegram:<chatId>", SERVICE, <owner permissions>)` and calls the same `api` methods. The audit log shows one actor format. |
| `/api/health` (**D1**) | **S2** `platform.security.api.public-paths` | `public-paths: [/api/v1/health]`. Response rules in §4.8. |
| SPA from `APP_STATIC_DIR` | **S2** `platform.security.api.path-patterns` | `path-patterns: [/api/**]`, so the platform's API chain (`default-src 'none'`, default-deny) no longer matches the SPA (probed on 0.9.0: `/` → 401, then `default-src 'none'` with a token). The app adds a `/**` chain in `platform/security`, ordered after the API chain, with the SPA's CSP (§7.1). In production it is authenticated with the platform's `EdgeJwtCustomizer`, as today (Access adds the header to every request). In `local` it permits everything, because vite serves the SPA there. It is a **catch-all**, so no path is ever left without a chain. |
| CSRF (`SameOriginFilter`) | **S1** | `SameOriginFilter` is **deleted once S1 passes the app's acceptance tests below.** If it does not, the gap is reported to the library; the filter is not kept. |
| Management port | Actuator chain with `permitted-endpoints` | `management.server.port: 8081`, bound to loopback and not published. `permitted-endpoints: [health]`, reachable only from the host, through `docker exec` or a loopback port mapping. The job operator surface is the owner's `/api/v1/jobs` (§5.5), not actuator. No prometheus until something scrapes it. |
| Dev without Access | `local` edge, `LocalTokenMinter`, `local`/`test` profiles only | Rename the `dev` profile to `local` (foundation `application-local.yml`). `platform/security/DevTokenController` sits at **`/api/v1/dev/token`** and is in `public-paths` in `application-local.yml` only. With S2 it needs no extra chain; the foundation's `DevTokenChain` at `HIGHEST_PRECEDENCE` is not needed. `frontend/vite.config.ts` fetches a token there at start-up and adds `Authorization: Bearer …` to its `/api` proxy. |

**S1 acceptance tests.** These are the semantics of today's `SameOriginFilter`, which S1 must
reproduce:

1. Only unsafe methods are checked. `GET`, `HEAD` and `OPTIONS` always pass.
2. If `Sec-Fetch-Site` is present, only `same-origin` and `none` pass. **`same-site` is refused**:
   a sibling subdomain of the app's domain must not post.
3. Otherwise, if `Origin` is present, it must equal the **configured** public origin, compared on
   lowercase scheme, host and port. It cannot be derived from `Host`, because behind Cloudflare
   Tunnel the request's `Host` is not trustworthy for this.
4. With neither header, the request passes: the email Worker, curl, the update script. They
   carry no ambient Access cookie.
5. The check covers **every** chain, including public paths and the app's SPA chain.
6. A refusal is 403 with a ProblemDetail `code` (S3 style), not the probed plain text
   `Invalid CORS request`.

**Permission catalogue (`accounting:<area>:<verb>`):**

| Authority | Endpoints | owner | intake-edge |
|---|---|---|---|
| `invoice:read` / `invoice:write` | invoice reads; `PATCH`, `confirm`, `proposals/accept` | ✓ | |
| `extraction:run` | `re-extract` | ✓ | |
| `document:read` / `document:upload` | documents; upload | ✓ | |
| `bank:read` / `bank:import` / `bank:write` | accounts, transactions, imports | ✓ | |
| `filing:read` / `filing:write` / `filing:approve` / `filing:submit` | filings; refresh, match-payments, accountant figures, HIPA advance; approve; mark-submitted, mark-result, mark-paid | ✓ | |
| `profile:*`, `settings:*`, `inbox:*`, `dashboard:read`, `obligation:write`, `audit:read`, `fx:read` / `fx:write`, `nav:sync`, `operations:read` / `operations:run` | the rest (`operations:run`: `POST /api/v1/jobs/{name}/run`) | ✓ | |
| `intake:submit` | `POST /api/v1/intake/email` | | ✓ |

### 4.3 Idempotency

0.10.0 behaviour, **probed on 0.9.0**:

- A request without a key → `400 request.idempotency_key_required`.
- The same key → the stored response is replayed and the handler does not run, multipart included.
- The same key with another payload → `422`.
- A concurrent duplicate → `409 request.idempotency_in_progress`.
- A 5xx releases the key.
- The scope is (key, subject, `Class#method`), with a TTL of 24h.

**W2** purges expired keys, so the app has no purge job; the foundation's `IdempotencyPurgeJob` is
dropped too (*mapped forward*).

`@RequiresIdempotencyKey` goes on **every POST**:

- upload, bank import, intake;
- approve, mark-submitted (JSON and multipart), mark-result, mark-paid;
- confirm, accept proposal, re-extract;
- answer, done/undone, ack;
- accountant-figures document;
- sync/nav, filings/refresh, match-payments, fx backfill.

Domain dedupe stays where it is a rule rather than a retry guard:

- a document's content hash ("the same PDF twice");
- bank fingerprints, now also deterministic primary keys;
- intake mail identity (deterministic primary key);
- the single-use Telegram confirmation. A Telegram double tap is not HTTP: the confirmation is
  consumed in one conditional update, so the second tap changes nothing (§5.6). The second tap
  answers "already approved" rather than "expired".

A third layer protects background work: a manual job trigger replayed past the key's TTL finds the
job already claimed or already done (jobs are idempotent, §5.2), and an intake mail replayed by the
Worker hits its deterministic primary key.

### 4.4 ETag / If-Match (**D6**, W1)

All responses use `ETag = version`.

- A stale `If-Match` → `409 web.etag.version_mismatch` (probed).
- A missing `If-Match` → **428** (W1, tested).
- Repositories update with `where id = :id and version = :expected` and increment `version`, so a
  lost race is also a 409.

| Resource | Version |
|---|---|
| Invoice (`PATCH`, `confirm`, `proposals/accept`) | `invoice.version` |
| Bank transaction `PATCH` | `bank_transaction.version` |
| Profile `PUT` | id of the newest `profile_version` row (append-only; no column) |
| Settings `PUT` | `settings.version` (a real table after `app_state` is split) |
| Filing mutations (`approve`, `mark-*`, accountant figures, HIPA advance) | `filing.version`, on top of the state machine |

### 4.5 Cursor paging (**D5**)

- `CursorCodec` bean in `platform/web/PagingConfiguration.kt`, keyed by `app.paging.cursor-key`
  (`APP_CURSOR_KEY`, 32 random bytes, base64, rotatable through previous keys).
- Response type `PageResponse<T>(items, nextCursor)` from foundation §06. Filters are part of the
  cursor payload, so a cursor reused with other filters → `400 paging.invalid_cursor` (probed for
  tampering).

| List | Order | Index |
|---|---|---|
| invoices | `issue_date desc nulls last, id desc` (`issue_date` is nullable on drafts; the cursor records "in the null tail") | same |
| documents | `received_at desc, id desc` | same |
| bank-transactions | `booked_at desc, id desc` | same |
| alerts | `created_at desc, id desc` | same |
| audit-log, job-runs | `id desc` (UUIDv7 is time-ordered) | primary key |

### 4.6 Clock (**D7**, O1)

- `platform.clock.zone: Europe/Budapest`. The app's `Clock.system(Europe/Budapest)` bean in
  `App.kt` is deleted. The platform's `Clock` bean is the one clock for the code, the job
  dispatcher and the cron calculations (§5.2), so cron times are Budapest wall-clock times
  without a separate `zone` setting.
- Every `LocalDate.now(clock)` stays a Budapest date. A UTC clock would move tax dates across
  midnight.
- Tests use `MutableClock` with `fixedAt(TODAY.toInstant(), BUDAPEST)` and `advance(...)`.
- detekt plus ArchUnit enforce the rule, with `GateAlignmentTest`.

### 4.7 Identifiers, events

- `Identifier`: §3.1.
- `deterministicId`: §3.1.
- `DomainEvent`: §2.3.

### 4.8 Health (**D1**) and observability

- `GET /api/v1/health` is public (S2) and **status-only**:
  - `200 {"status":"UP"}` or `503 {"status":"DOWN"}`, from actuator's aggregate `HealthEndpoint`,
    so the health logic has one owner;
  - no details, no problems, no versions or build info in body or headers;
  - `Cache-Control: no-store`;
  - never a ProblemDetail: an exception while checking → 503 with the same body.

  Access still fronts the hostname, so "public" means "no app-level authentication". The tunnel
  path still requires Access unless the owner adds a bypass, which this response makes safe.
- **Details for the owner** (database, Telegram poll, last NAV sync, last MNB fetch, jobs that
  gave up or missed a run, undelivered events) move to `GET /api/v1/operations/health` with
  `operations:read`.
  - Custom `HealthIndicator`s:
    - `telegramPolling` checks that the poller's last successful poll is recent while it runs;
    - `jobs` reports jobs in `GAVE_UP`, open `MISSED` runs and incomplete event publications
      older than one hour.

    Both report details and never turn the aggregate `DOWN`: a failed NAV sync must not make the
    container unhealthy and restart it.
  - The database indicator comes from actuator.
- **Docker** healthcheck → `http://127.0.0.1:8081/actuator/health/readiness` inside the container.
  `deploy/update.sh` can now expect `200` from `/api/v1/health` on the loopback port; today it
  expects `401`.
- **Observability** (`platform-observability`):
  - `platform.environment`;
  - the MDC request-context filter;
  - `logging.structured.format.console: ecs`;
  - `@Observed` on the NAV, MNB and Claude clients; `JobRunner` opens one observation per run
    (`job.run`, tagged with the job name and outcome), so every job has duration and outcome
    metrics through actuator;
  - a tracing bridge so `traceId` is filled. Probed on 0.9.0, it was `null` without one. The
    foundation sets `management.otlp.tracing.endpoint`. There is no collector here, so either
    run the bridge without an exporter (IDs in logs and problem bodies only) or set
    `management.tracing.enabled: false`. Recommended: no exporter.

### 4.9 Jackson (**D4**)

- `spring.jackson.default-property-inclusion: always`. This deviates from the foundation's
  `non_null`, on purpose: `openapi.json` has 241 optional properties across 74 schemas whose
  `null`s the frontend reads.
- The platform's other two settings (ISO dates, ignore unknown properties) already match Boot's
  defaults.
- Test: the regenerated `openapi.json` differs from the committed one only by the intended
  changes in §7.1.

---

## 5. Background work: Spring scheduling, state-driven retries, reliable events (**D10**)

### 5.0 Deliberate deviation from foundation §08

Foundation §08 puts all background work into durable-tasks. Its ArchUnit rule
`noSpringScheduling` forbids `org.springframework.scheduling`. **This app does not use
durable-tasks** (D10), so it deviates on purpose:

- Spring scheduling replaces it, confined to `platform/jobs`. There is one `@EnableScheduling`
  configuration with a single `@Scheduled` method, the dispatcher tick (§5.2).
- The ArchUnit rule becomes: `@Scheduled`, `@EnableScheduling`, `TaskScheduler` and
  `CronExpression` only in `..platform.jobs..`.

What durable-tasks would have provided, and where this plan gets it instead:

| durable-tasks provides | Here |
|---|---|
| A persisted row per recurring job | One `scheduled_job` row per job: last fire time, claim, retry state (§5.2) |
| No overlapping runs, across nodes | A claim by conditional update on `scheduled_job`. There is one node today; the claim still holds during a deploy overlap. |
| Lease and healer for crashed runs | `claimed_until`. An expired claim is journalled `ABANDONED` and counts as a failed attempt. |
| `RetryPolicy`, `DEAD`, operator resume | The shared `RetryPolicy` (§5.4) with a persisted `next_attempt_at`. The terminal state `GAVE_UP` raises an alert; the owner reruns the job from the dashboard. |
| Enqueue in the caller's transaction, dedup by deterministic id | Work-item rows with retry columns, written in the caller's transaction, with deterministic primary keys (§3.1) |
| Event-publication maintenance jobs | `ScheduledJob`s in `platform` (§2.3) |
| `MutableClock` + `advanceClockAndSweep` in tests | `MutableClock` + `JobDispatcher.tick()` (§10 step 6) |
| Actuator operator endpoint | `/api/v1/jobs`, `/api/v1/job-runs` and the dashboard (§5.5) |

There is no per-item task queue. A unit of retried work is a row with retry columns, swept by its
module's sweep job (§5.4).

### 5.1 Threads: what may run outside a request

App code has:

- no `@Async` and no `@EnableAsync`;
- no `Thread`, `Thread.ofVirtual`, `Executors.*` or own `ExecutorService`;
- no `Thread.sleep` (detekt).

The only exceptions, each enforced by an ArchUnit rule naming the one allowed place:

| Exception | Why it is justified | Allowed in |
|---|---|---|
| Boot's own scheduler and task executor. With `spring.threads.virtual.enabled: true` these are `SimpleAsyncTaskScheduler` / `SimpleAsyncTaskExecutor` on virtual threads. | They run the tick, each dispatched job run, and a job body under its timeout. This is framework infrastructure, not a hand-rolled thread. | `platform.jobs` |
| Spring Modulith's `@ApplicationModuleListener`, which is asynchronous through `@EnableAsync` on Boot's `applicationTaskExecutor` | Delivery after commit, in the listener's own transaction, so a slow or failing listener never fails the publisher. The publication registry makes it durable (§2.3). App code never writes `@Async` itself. | `@EnableAsync` only in `platform/jobs/AsyncConfiguration` |
| **`telegram/internal/TelegramPoller`**: one virtual thread under `SmartLifecycle`. It exists today as `TelegramBot`. | Telegram long polling keeps `getUpdates` open for up to 25 s, in a loop. As a scheduled job it would occupy a scheduler slot permanently and add up to one tick of latency to every button press. The loop owns its lifecycle and stops on `stop()` (§5.6). | `Thread.ofVirtual` only in that class |

**Removed:**

- `FxStartup`'s own thread; it becomes a requested job;
- `JobRunner`'s private `Executors.newVirtualThreadPerTaskExecutor()`; Boot's executor is used
  instead;
- every `Thread.sleep`: `JobRunner`'s backoff loop and the poller's backoff.

`ClaudeDocuments`' tool-attempt loop stays. It is a protocol retry inside one call, with no
sleep and no thread.

### 5.2 Jobs

**Shape** (`platform/jobs/api`):

```kotlin
interface ScheduledJob {
    val name: String            // stable: the journal and the frontend's jobName labels key on it
    val schedule: Schedule      // Cron("0 0 6 * * *") | Every(Duration) | OnRequest
    val timeout: Duration
    val retry: RetryPolicy      // RetryPolicy.NONE for sweeps; their items retry on their own (§5.4)
    val catchUp: Duration       // how late a missed cron fire may still run; default 24h
    fun run(context: JobContext): JobOutcome   // Done(summary) | Idle (nothing to do)
}
```

Each module declares its jobs as beans in `<module>/internal/`. `platform/jobs` finds them by
type and depends on no module.

**One scheduler configuration.** `platform/jobs/SchedulingConfiguration` has `@EnableScheduling`
and is conditional on `app.scheduling.enabled`, which is off in tests and in the migrate-only
mode. It has a single method:

```kotlin
@Scheduled(fixedDelayString = "\${app.jobs.tick:15s}")
fun tick() = dispatcher.tick()
```

`JobDispatcher.tick()` reads `clock.instant()` and checks each job:

1. **Due by schedule.**
   - `Cron`: the next fire time after `last_fire_at` is ≤ now. It is computed with Spring's
     `CronExpression` over `ZonedDateTime.ofInstant(last_fire_at, clock.zone)`, so the zone is
     Budapest through O1, with DST handled by `CronExpression`.
   - `Every`: the last start + the interval ≤ now.
2. **Due by retry:** `next_attempt_at` ≤ now.
3. **Requested:** `requested_at` is set, by an event listener, a startup check or a domain
   endpoint.

A due job is claimed and run on Boot's scheduler executor, so a 20-minute NAV sync never delays
the others. The tick itself only reads and claims.

**Missed runs.** A cron fire time is missed if it is older than `app.jobs.missed-grace` (10 min)
when the dispatcher finds it due, because the app was down or the previous run still held the
claim. The dispatcher then:

- writes a `job_run` row with outcome `MISSED` and `scheduled_for` = that fire time;
- raises `JOB_MISSED` (WARNING, deduplicated per job and fire time);
- runs the job once, late (trigger `CATCH_UP`), if the fire time is within the job's `catchUp`.
  Older misses are only recorded and alerted.

Only the latest missed fire is caught up. Jobs are idempotent and work from state (NAV sync
resumes from its synced-until date), so one late run covers several missed ones.

A job seen for the first time (no `scheduled_job` row) starts with `last_fire_at = now`. A fresh
install therefore does not fire January's year-change checklist.

**`JobRunner`: claim, timeout, journal, retry.**

- **Claim:** `update scheduled_job set state = 'RUNNING', claimed_until = :now + 2 × timeout,
  run_id = :run where name = :job and state <> 'RUNNING'`. Exactly one row is updated, or none.
  - It replaces the in-memory `running` set and `NavSyncService`'s `ReentrantLock`.
  - Scheduled, catch-up, retry, requested and manual runs of one job can never overlap.
  - A manual trigger that finds the job claimed gets `409 jobs.already_running`.
- **Journal:** one `job_run` row per run, with:
  - `id`, `job`;
  - `trigger`: `SCHEDULED`, `CATCH_UP`, `RETRY`, `REQUESTED`, `MANUAL` or `STARTUP`;
  - `scheduled_for`, `attempt`, `started_at`, `finished_at`;
  - `outcome`: `RUNNING`, `SUCCEEDED`, `IDLE`, `FAILED`, `TIMED_OUT`, `ABANDONED` or `MISSED`;
  - `summary`, `error`, `next_attempt_at`.

  A sweep that found nothing writes no row. This is today's rule, so there is no row every
  minute. It updates `scheduled_job.last_checked_at` instead, so the dashboard can show that the
  sweep is alive.
- **Timeout:** the body runs on Boot's task executor, and `JobRunner` waits with
  `future.get(timeout)`. On timeout it cancels with an interrupt, records `TIMED_OUT`, and counts
  it as a failure for the retry policy.
  - Interruption is cooperative, so every external client also has its own timeout (code
    standard rule 5), and job transactions run `SET LOCAL statement_timeout`.
  - The claim is released only when the body has really returned, so a body that ignores the
    interrupt cannot overlap its own retry.
  - A body still running at `claimed_until` raises `JOB_STUCK`.
- **Crash recovery:** at boot and on every tick, a `RUNNING` claim past `claimed_until` is
  journalled `ABANDONED` and counts as a failed attempt.
- **Failure:** the job's `RetryPolicy` decides.
  - `RetryAt(t)`: `next_attempt_at = t`, on both `scheduled_job` and the run row, so the dashboard
    can show "retry at 06:10".
  - `GiveUp`: state `GAVE_UP`, with one `JOB_FAILED` alert per job and day, as today.

  The next scheduled fire or a manual run clears `GAVE_UP` and resets the attempt count.
- **Success:** the attempt count is reset and `last_success_at` is written. That replaces
  `JobRunner.lastSuccess`.
- **Idempotency:** every job must be safe to run twice and after a partial run. This is
  `JobRunner`'s existing KDoc rule, now checked per job: the §5.3 table says how each job meets
  it.

**Requests** (`platform/jobs/api/JobRequests`):

- `request(job, cause)` sets `requested_at` and appends the cause. Requests coalesce. Listeners
  and startup checks use it.
- `start(job, trigger)` claims the job and starts it now, and returns the run id. Manual
  endpoints use it.

### 5.3 Mapping

Cron strings are today's, unchanged. Job names are today's where a job exists, so the frontend's
`jobName` labels keep working. Retry policies are written as max attempts / first delay / max
delay.

| Today | Job (module) | Schedule | Timeout | Retry | Why it is idempotent |
|---|---|---|---|---|---|
| `storageIntegrity` 05:30 | `storage-integrity` (document) | `Cron("0 30 5 * * *")` | 10 min | 3 / 10 min / 1 h | Read-only check of a bounded batch; the keyset position is kept in the job's state |
| `navSync` 06:00, `POST /sync/nav` | `nav-sync` (nav) | `Cron("0 0 6 * * *")` + manual | 20 min | 3 / 5 min / 1 h | Progress saved per 35-day window (`synced_until`, 10-day overlap); imports collide on deterministic ids |
| `mnbRates` 12:30 Mon–Fri, working days | `mnb-rates` (fx) | `Cron("0 30 12 * * MON-FRI")`; the working-day check inside `run` returns `Idle` | 2 min | 3 / 10 min / 1 h | Upsert per currency and date |
| `FxStartup` (own thread), `POST /fx-rates/backfill` | `mnb-rates-backfill` (fx) | `OnRequest`: requested on `ApplicationReadyEvent` when rates are missing, by the endpoint, and by `mnb-rates` while gaps remain | 10 min | 3 / 10 min / 1 h (today: 1 attempt) | Same upsert |
| `refreshFilings` 07:00 (+ shadow check), `POST /filings/refresh`, `InvoiceCorrections`, `ManagedFromStartup` | `filings-refresh` (filing) | `Cron("0 0 7 * * *")`, requested by the §2.3 events, + manual. The causes go into the summary. The `managed-from-env` journal name is retired; it becomes a cause. | 10 min | 3 / 2 min / 30 min | Recalculates drafts only; approved filings are immutable |
| `matchTaxPayments` 07:15, `POST /filings/match-payments` | `tax-payment-matching` (filing) | `Cron("0 15 7 * * *")` + `BankTransactionsImported` + manual | 5 min | 3 / 2 min / 30 min | A match is unique per filing and transaction |
| `dailySignals` 08:00 | `signals` (signals) | `Cron("0 0 8 * * *")` | 5 min | 3 / 5 min / 1 h | Alert dedupe keys |
| `monthlyReconciliation` 07:30 on the 5th | `monthly-reconciliation` (reconcile) | `Cron("0 30 7 5 * *")`, catch-up 5 days | 10 min | 3 / 10 min / 2 h | The month's result is replaced |
| `statementUpload` (1st–3rd), `quarterlyStatementUpload` (1st–5th of quarter months; was `binx`), `unverifiedInvoices` (Mon), `yearChange` (Jan), all 09:00 | Same names (signals) | Their crons; catch-up up to the end of the reminder's window | 2 min | 3 / 5 min / 1 h | Notification dedupe keys per day or period |
| `extract` every 2 min, polling `extraction_attempts` | `extraction` sweep (extraction) | `Every(1 min)` | 15 min per sweep | `NONE`; per document (§5.4) | Document retry columns; the draft is keyed by the document id |
| `retryNotifications` every 10 min | `notification-retry` sweep (inbox) | `Every(1 min)` | 2 min | `NONE`; per notification | `SENT` is set by a conditional update |
| None (intake is synchronous today; only the Worker retries) | `intake-retry` sweep (intake) | `Every(1 min)` | 5 min | `NONE`; per mail | Deterministic mail id; documents dedupe on the content hash |
| The foundation's durable-tasks event jobs | `event-publications-resubmit`, `event-publications-prune` (platform) | `Every(5 min)`; `Cron("0 0 3 * * *")` | 2 min | `NONE`; 3 / 10 min / 1 h | Modulith's own API |
| `OwnerDecisionsSeed` on `ApplicationReadyEvent` | `owner-decisions-seed` (seed): run once at start-up through `JobRunner` (trigger `STARTUP`), so it is journalled and time-limited | `OnRequest` | 1 min | `NONE`: a failure alerts, and the next boot retries | Each seed version is applied once (the version is stored) |
| `BankAccounts.seed` on `ApplicationReadyEvent` | Not a job: moves into the migrate-only mode as reference data from configuration | — | — | — | Upsert |
| `TelegramBot` poll thread | Stays a thread (§5.6) | — | — | Backoff from the shared `RetryPolicy` | Stored offset |

### 5.4 Retries: one shared `RetryPolicy`, state in the database

`platform/jobs/api/RetryPolicy.kt` is the single retry type, used for jobs, work items and the
Telegram backoff:

```kotlin
data class RetryPolicy(val maxAttempts: Int, val firstDelay: Duration, val maxDelay: Duration) {
    /** After [attemptsMade] failed attempts: retry at firstDelay × 2^(attemptsMade − 1), capped at maxDelay, or give up. */
    fun afterFailure(attemptsMade: Int, failedAt: Instant): RetryDecision
    companion object { val NONE = RetryPolicy(1, Duration.ZERO, Duration.ZERO) }
}
sealed interface RetryDecision {
    data class RetryAt(val at: Instant) : RetryDecision
    data object GiveUp : RetryDecision
}
```

- No jitter: one node, one owner.
- Policies come from configuration, not code: `app.retry.<name>.{max-attempts,first-delay,max-delay}`,
  bound in one `@ConfigurationProperties` map with the defaults of §5.3. `extraction` keeps
  `app.anthropic.max-attempts` as its maximum.
- **Work items share one jOOQ helper**, `platform/jobs/RetryColumns`, over the §3.1 columns:
  - `due(table, now, batch)` selects
    `where next_attempt_at <= :now order by next_attempt_at limit :batch for update skip locked`;
  - `recordFailure(row, policy, error)` sets `attempts + 1`, `last_error`, and `next_attempt_at`
    or the terminal status;
  - `recordSuccess(row)` clears `next_attempt_at`.

  The three sweeps use it; there are no per-feature copies.

| Work item | Becomes due | On failure | Terminal state and alert |
|---|---|---|---|
| `document` (extraction) | The `DocumentReceived` listener sets `next_attempt_at = now` | Policy `extraction` (max `app.anthropic.max-attempts`, 2 min, 1 h) | On the last attempt: the manual draft (today `ExtractionService.kt:108-109`), status `EXTRACTION_FAILED`, alert `EXTRACTION_FAILED` |
| `intake_mail` | The endpoint stores the mail with `next_attempt_at = now`, commits, then processes it at once in the same request. On failure the row is left due for the sweep. | Policy `intake` (5, 1 min, 1 h). A `MailParseException` is terminal at once: the same bytes parse the same way. | `FAILED`, alert `INTAKE_FAILED` with the sender and subject |
| `notification` | Created `PENDING` with `next_attempt_at = now`, sent once after commit; the sweep retries | Policy `notification` (5, 1 min, 30 min) | `FAILED`. Shown in the web inbox only, since Telegram is the channel that failed. |
| NAV sync, MNB rates, MNB backfill and every scheduled job | Run level, through `scheduled_job` (§5.2) | The job's policy | `GAVE_UP`, alert `JOB_FAILED` |

Backoff is now persisted and time-based. Today's in-process `Thread.sleep` (10 s, then 20 s) is
gone, and a pending retry survives a restart.

### 5.5 Manual triggers and the dashboard's data sources (Q1)

- **Domain endpoints** (`/sync/nav`, `/filings/refresh`, `/filings/match-payments`,
  `/fx-rates/backfill`) call `JobRequests.start`. `POST /api/v1/jobs/{name}/run`
  (`operations:run`) does the same for any job, including one in `GAVE_UP`.
  - Recommended (Q1): answer `202 { runId }`; the UI follows `GET /api/v1/job-runs/{id}`.
  - `409 jobs.already_running` if the job is claimed.
  - Re-extraction stays synchronous: it is one document, bounded by the Claude timeout, and is a
    request rather than a job.
- **`GET /api/v1/jobs`** returns one entry per job:
  - name and schedule;
  - state: `IDLE`, `RUNNING`, `RETRY_PENDING` or `GAVE_UP`;
  - last outcome, last success, last check (for sweeps);
  - next fire time, next attempt time, open missed run.

  The dashboard's data-source panel reads this. Today it groups the latest of 60 runs on the
  client (`DashboardView.vue:127`). A failed, missed or retry-pending NAV sync or MNB fetch then
  shows next to the data it feeds.
- **`GET /api/v1/job-runs`** is the paged journal (§4.5) for the settings page. The journal is
  never pruned: it is a few rows a day, and it is the owner's history.

### 5.6 Telegram poller

- It stays a `SmartLifecycle` with one virtual thread (justified in §5.1), active only when
  Telegram is enabled.
- **Loop:** `getUpdates(offset, timeout = 25 s)`. Each update is handled, and the new offset
  stored (`telegram_state.offset`), in one transaction, so a crash re-delivers at most the update
  in progress. Handling is idempotent:
  - a confirmation is consumed by a conditional update, so a double tap changes nothing;
  - an answer is keyed by its question.
- **Failure:** the backoff delay comes from the shared `RetryPolicy` (`telegram-poll`: unlimited
  attempts, 1 s first, 1 min max). It waits on a stop latch (`CountDownLatch.await(delay)`), not
  `Thread.sleep`, so `stop()` returns at once.
- **Visibility:** it writes `last_poll_at` for the health indicator. Polls failing for 15 minutes
  raise `TELEGRAM_POLL_FAILING`, deduplicated per day.
- Actions run as the synthetic Telegram principal (§4.2).

---

## 6. Money: full adoption of `com.g33ry.platform.core.money.Money`

The owner decided there is no "keep the app's own" option:

- every amount is `Money`;
- conversions go through an explicit `ExchangeRate`;
- legal rounding goes through explicit rounding calls;
- `core/money/Money.kt` (`toForint`, `toThousandForint`, `sum`, `max`, `ZERO`, `sumMoney`, `bd`)
  is deleted.

### 6.1 The model

**What is landing in 0.10.0.** Read from the upgrade worktree, uncommitted:

- `roundedTo(scale, rounding)`;
- `roundedToStep(step, rounding)`: `divide(step, 0, rounding) × step`, and the result never has
  a negative scale, so M1 is done;
- `div(BigDecimal|Int, scale, rounding)`, which raises `money.division_by_zero`;
- `ratioTo(other, scale, rounding)`;
- `convert(ExchangeRate)`: `amount × rate`, no rounding, a currency-mismatch check;
- `ExchangeRate(from, to, rate, unit = 1)`: the released 0.10.0 **has a `unit`** and divides by it
  with `movePointLeft` (the upgrade worktree had none). The app still passes the exact per-unit rate
  with `unit = 1`, so every converted value keeps the scale the `DECIMAL64` code produced;
- `Iterable<Money>.sum(currency)`;
- `isZero`, `isPositive`, `isNegative`, `abs()`;
- `CurrencyCode.ofOrNull`;
- `MoneyJdbc` (`getMoney`, `getMoneyOrNull`, `setMoney`).

The remaining M items are named below as proposed. Use the final names from the 0.10.0 release.

**How the app uses it:**

- **HUF amounts.** Engine quantities that are HUF by law are `Money` in `HUF`, and engine entry
  points call `requireCurrency(HUF)` (M10). These include:
  - VAT return rows and A60 lines;
  - átalány income, limits, SZJA, TB and SZOCHO;
  - HIPA;
  - self-revision;
  - payable and paid amounts;
  - signal thresholds;
  - `TaxYearRules` amounts.
- **Not money; stays `BigDecimal`:** rates and ratios (`vatRate`, `costRatio`, `hipaRate`,
  `deductibleShare`, the `TaxYearRules` contribution and tax rates), `confidence`, the
  self-revision daily percent, signal ratios.
- **Currency:** `CurrencyCode`. Unknown codes from extraction or NAV go through `ofOrNull` into the
  existing blocking invoice check and never throw.
- **Exchange rates:** `ExchangeRate` replaces `core/fx/FxRate.toHuf` / `perUnit` and
  `InvoiceService.hufOf`.
  - For MNB rates quoted per `unit`, the app builds
    `ExchangeRate(c, HUF, rate.divide(BigDecimal(unit)))`, an **exact** division (`unit` is 1 or
    100). A non-terminating unit would throw, which is the right failure.
  - The value equals today's `DECIMAL64` `perUnit`.
  - Landed in step 3 as the existing `core/fx/FxRate(currency: CurrencyCode, date, rate, unit)`
    rather than a new `AppliedRate`: it already is the applied rate with its date, and
    `RateLookup.Found(rate: FxRate, …)` carries the source and basis. `FxRate.toExchangeRate()`
    gives the library rate and `toHuf(Money)` converts through it.
- **No implicit rounding anywhere.** **`Money.scaledToCurrency()` and `scaledToCurrencyOrSelf()` are
  banned in `core`** by detekt (`config/detekt/core.yml`, kept equal to the shared list plus these
  two by `GateAlignmentTest`): HUF has 2 ISO digits and the default is `HALF_EVEN` (M13). Statutory
  rounding goes through `core/money/Forint.kt`: `toWholeForint()` (`roundedTo(0, HALF_UP)`) and
  `toWholeThousandForint()` (`roundedToStep(1000, HALF_UP)`, still in forints).
- **VAT return figures** (rows, `payable`, `carryForward`, the carried-forward claim and the
  self-revision deltas) are `Money` in forints, whole thousands. The thousands figure exists only at
  the form boundary (`amountInUnitsOf(Forint.THOUSAND)`: ÁNYK XML, the 2665 guide, messages, the
  stored filing snapshot).
- **Drafts.** An extraction or NAV draft can have an amount but no currency yet. It stays a
  `DraftAmount(amount, currency: String?)` until the currency is known.

### 6.2 Every place that rounds or converts, and how it maps

Line numbers are from `main` @ `ea83947`. **Rule for this table:** the mapped call produces the
identical value, verified by the step-0 golden values. Questionable behaviour is preserved and
flagged for D8 (review later), never fixed silently.

**Legal rounding helpers (`core/money/Money.kt`)**

| Site | Today | Maps to |
|---|---|---|
| `Money.kt:16` `toForint` | `setScale(0, HALF_UP)` | `roundedTo(0, HALF_UP)` |
| `Money.kt:19-20` `toThousandForint` | `divide(1000, 0, HALF_UP)`, a number **in thousands** | `roundedToStep(1000, HALF_UP)`. The value stays in forints; the thousands figure is made only at the form boundary with `amountInUnitsOf(1000)` (M2). |

**Tax engine (`core`)**

| Site | Today | Maps to |
|---|---|---|
| `vat/VatEngine.kt:214`, `reconcile/Reconciliation.kt:143` | `toThousandForint(sum(netHuf))` | `.sum(HUF).roundedToStep(1000, HALF_UP)` |
| `vat/VatEngine.kt:251` | `toThousandForint(base)`, `toThousandForint(tax)` | `VatReturnRow(code, base: Money, tax: Money)`, each `roundedToStep(1000, HALF_UP)` |
| `atalany/AtalanyEngine.kt:106`, `:116`, `:189-190` | `toForint(…)` | `roundedTo(0, HALF_UP)` |
| `atalany/AtalanyEngine.kt:123`, `:218` | `(x × days).divide(n, 0, HALF_UP)` | `x.times(days).div(n, 0, HALF_UP)`; `minOf` works because `Money` is `Comparable` |
| `atalany/AtalanyEngine.kt:130` | `divide(1 − costRatio, 0, DOWN)` | `div(ONE − costRatio, 0, DOWN)` |
| `atalany/AtalanyEngine.kt:222-226` `split` | `divide(parts, 0, DOWN)`, remainder to the **last** share | `split(parts, 0, remainder = LAST)` (M6) |
| `hipa/HipaEngine.kt:126` | `divide(liableDays, 2, HALF_UP)` | `div(liableDays, 2, HALF_UP)` |
| `hipa/HipaEngine.kt:154` | `toForint((base × days).divide(yearLength, 10, HALF_UP))` | `.div(yearLength, 10, HALF_UP).roundedTo(0, HALF_UP)` (double rounding preserved) |
| `hipa/HipaEngine.kt:155` | `toForint(base × hipaRate)` | `times(rate).roundedTo(0, HALF_UP)` |
| `rules/TaxYearRules.kt:117` | `minimumWage × 12 ÷ 2, 0, HALF_UP` | `times(12).div(2, 0, HALF_UP)` |
| `yearchange/VatFrequencyRules.kt:29` | `divide(registeredDays, 0, HALF_UP)` | `div(registeredDays, 0, HALF_UP)` |
| `revision/SelfRevision.kt:212` | `ratePercent.divide(365, 3, DOWN)` (a rate) | Unchanged `BigDecimal` |
| `revision/SelfRevision.kt:213` | `(taxIncrease × dailyPercent).movePointLeft(2)` | `taxIncrease.times(dailyPercent.movePointLeft(2))` (exact, same value) |
| `revision/SelfRevision.kt:218` | `toForint(total)` | `roundedTo(0, HALF_UP)` |
| `revision/SelfRevision.kt:253` | `signum()`, `toPlainString` | `isPositive`; text from `amount.toPlainString()` |
| `signals/Signals.kt:77`, `:191` | `divide(cap, 4, DOWN)` | `ratioTo(cap, 4, DOWN)` |
| `signals/Signals.kt:83`, `:207` | `ratio.movePointRight(2).setScale(0, DOWN)` | Unchanged (ratio) |
| `signals/Signals.kt:141` | `divide(yearLength, 0, DOWN)` | `div(yearLength, 0, DOWN)` |
| `signals/Signals.kt:294` | `divide(elapsed, 0, HALF_UP)` | `div(elapsed, 0, HALF_UP)` |
| `signals/Signals.kt:296` | `max(0, toForint((tax × elapsed).divide(liable, 2, HALF_UP)) − paid)` | `maxOf(zero(HUF), tax.times(elapsed).div(liable, 2, HALF_UP).roundedTo(0, HALF_UP) − paid)`. **D8:** double rounding preserved. |
| `matching/RevenueRecognizer.kt:105` | `allocation × itemNet ÷ gross`, `DECIMAL64` | `allocation.times(itemNet.ratioTo(gross, DECIMAL64))` (M4, `MathContext` form) |
| `matching/RevenueRecognizer.kt:161-162`, `classify/VatLines.kt:93` | `toForint(…)` (message params) | `roundedTo(0, HALF_UP)` |
| `matching/RevenueRecognizer.kt:214` | `distinctBy(stripTrailingZeros)` on ratios | Unchanged |
| `bank/BankTransaction.kt:30` fingerprint | `amount.toPlainString()`, `balance?.toPlainString()`, **scale-sensitive** | `money.amount.toPlainString()` of the **same `BigDecimal` as parsed**, never normalised. The fingerprint is now also the deterministic primary key (§3.1), so a change would silently duplicate transactions. Golden-tested. |
| `Text.kt:67` | `BigDecimal → toPlainString()` | Add a `Money` branch with the same output (`amount.toPlainString()`) |

**Conversions**

| Site | Today | Maps to |
|---|---|---|
| `fx/MnbRateSeries.kt:12-20` `FxRate` | `perUnit = rate ÷ unit (DECIMAL64)`; `toHuf = a × perUnit` | `AppliedRate(ExchangeRate(c, HUF, rate ÷ unit exact), date, MNB, basis)`; `m.convert(rate)` |
| `fx/MnbRateSeries.kt:49` | `distinctBy(perUnit.stripTrailingZeros())` | `ExchangeRate` equality (by value) |
| `fx/FxRules.kt:38-40` `FxRateDifference` | `toHuf` twice, then subtract | `m.convert(vatRate) − m.convert(creditRate)` |
| `classify/VatLines.kt:79-80`, `:94` | `toHuf`, `perUnit` | `convert`, `rate.rate` |
| `matching/RevenueRecognizer.kt:134-187` `toHuf` | HUF passes through, else `toHuf` | `if (currency == HUF) share else share.convert(chosen.rate)` |
| `app/invoice/InvoiceService.kt:567-571` `hufOf` (+ `:133`, `:220`, `:357-359`, `:450-452`, `fillHuf :574-577`) | `HUF → amount; rate → amount × fxRate` (unrounded) | `convert(ExchangeRate(currency, HUF, fxRate))`; no rate → still "unknown" (`null`) |
| NAV-printed HUF amounts and `exchangeRate` (`nav/onlineszamla/NavInvoice.kt`) | Taken as printed | `Money(…, HUF)`; `AppliedRate(source = INVOICE)` |

**App (non-engine)**

| Site | Today | Maps to |
|---|---|---|
| `invoice/InvoiceChecks.kt:100-101` | `(rate × net).setScale(2, HALF_UP)` for **every** currency | `net.times(rate).roundedTo(2, HALF_UP)`. **D8:** preserved, review later. |
| `invoice/InvoiceChecks.kt:152` | `stripTrailingZeros().scale() > digits` | `hasMoreDecimalsThanCurrency()` (M11) |
| `invoice/InvoiceChecks.kt:185`, `extraction/ExtractionService.kt:134` | Percent moves | Unchanged (not money) |
| `settings/ManagedFrom.kt:50-55` opening VAT carry-forward (whole thousand HUF) | Validated and stored as text in `app_state` | API field unchanged (thousands). Internally `Money.ofUnits(thousands, 1000, HUF)` (M2), stored in forints in `settings` (§2.2). No data migration is needed (fresh schema). |
| `filing/FilingService.kt:448` HIPA advance | `toPlainString` into `app_state` | `Money(HUF)` in a `filing` table column |
| `filing/FilingCalculator.kt:231` | `amount.negate().toPlainString()` + currency | `(-m).amount.toPlainString()` + `m.currency.code` |
| `filing/manual/AnykXmlWriter.kt:33-34` ÁNYK XML | `row.base/tax.toPlainString()` (thousands) | `amountInUnitsOf(1000).toPlainString()` (M2: throws unless an exact multiple) |
| `filing/manual/FilingGuides.kt:140-156` | thousands | Same as above |
| `filing/manual/FilingGuides.kt:205-216`, `:256` | HUF `toPlainString` | `amountExact(0).toPlainString()` (M3) |
| `i18n/Messages.kt:147`, `invoice/Provenance.kt:77` | `stripTrailingZeros().toPlainString()` | Add a `Money` branch with the same output |
| `nav/common/NavDecimal.kt:10` `navNormalized` | Scale normalisation for comparisons | Kept while parsing NAV XML; comparisons on `Money` are scale-insensitive |

**Sums, `ZERO`, `max`:** 89 call sites across `core` and `app`
(`grep -rnE "Money\.(sum|ZERO|max)|sumMoney"`) → `sum(currency)`, `Money.zero(HUF)`, `maxOf`. The
currency comes from context: HUF in every engine, the invoice currency in
`classify/InvoiceFacts.kt` and `PaymentMatcher`.

### 6.3 Database columns

- Unconstrained `numeric` plus `currency char(3)` where the currency varies:
  - invoice and line amounts: the currency is nullable while a draft;
  - bank `amount`, `fee`, `balance`.
- HUF-only columns carry `_huf` in the name and no currency column (`*_huf`,
  `explained_net_huf`, `payable_huf`, `paid_huf` — today `paid_amount`, renamed in the fresh
  schema — payment-match `amount_huf` / `difference_huf`).
- Rates and ratios stay plain `numeric`.
- `fx_rate` keeps the published `rate` and `unit` (the record of what MNB published).
- jOOQ mapping helpers are in §3.2.

### 6.4 HTTP / `openapi.json`

- **Owner decision D11:** DTOs carry `Money` directly; the platform's `MoneyJacksonModule` writes
  `{"amount":"10.00","currency":"EUR"}`. This supersedes the earlier "never serialise `Money`"
  proposal (M14). `frontend/openapi.json` and `src/api/schema.d.ts` are regenerated with it; the
  frontend formats the string amounts with the shared formatter, and its inputs send strings.
- Until the app's own types become `Money` (step 8), the API keeps today's `number` fields; step 3
  changed no DTO.
- Renames from §6.3 show in DTOs (`paidAmount` → `paidHuf`, listed in §7.1).
- Behaviour changes:
  - an unknown currency in `InvoicePatch` → `400 money.unknown_currency`;
  - `roundedToStep` output serialises plainly (`123000`), which is guaranteed by the landed
    implementation (scale ≥ 0).

### 6.5 Persisted JSON and hashes

`FilingRepository.kt:26-29` stores `json.write(c.result)`, the engine's own types.
`FilingCalculator.kt:278-279` hashes `json.write(...)` (`inputsHash`, `resultHash`), and approval
compares the hash (`error.filing.changedMeanwhile`).

**There are no stored filings** (never deployed), so there is no legacy JSON to read back.
Persisted JSON is still decoupled from engine types, because a filing is a legal record whose
stored shape must not change whenever the engine does:

- `filing/FilingSnapshot.kt` (landed in step 3; `filing/internal/` after step 7) mirrors today's
  JSON: amounts as plain numbers, HUF implied, VAT return rows and balances in thousand forints as
  filed, computed figures in Jackson's order. Each snapshot has `of(engine)` and `toEngine()`;
- the stored result and both hashes are computed over the snapshots, and every read of a stored
  result goes through them (`AppGoldenIT` pins the bytes and hashes).

The same applies to the other JSON columns that hold amounts:

- `filing.payments`, `filing.provisional_inputs`;
- invoice `claude_values`, `nav_values`, `extraction`;
- `invoice_proposal.values`;
- `audit_log.details`.

Golden tests are in §10 step 0.

### 6.6 Money items still to land in 0.10.0 (owner committed; names as proposed)

| # | Proposal | Call sites |
|---|---|---|
| M2 | `Money.amountInUnitsOf(step): BigDecimal` (exact, throws if not a multiple); `Money.ofUnits(units, step, currency)` | ÁNYK, 2665 guide, carry-forward |
| M3 | `Money.amountExact(scale): BigDecimal` (`UNNECESSARY`) | 2658 guide |
| M4 | `ratioTo(other, MathContext)` | `RevenueRecognizer.kt:105` |
| M5 | `div(divisor, MathContext)` | Intermediate precision divisions, if any remain after M4 |
| M6 | `split(parts, scale, remainder = FIRST\|LAST\|SPREAD)`; the shares sum exactly | `AtalanyEngine.kt:222-226` |
| M7 | Landed: `ExchangeRate` has a `unit`; the app passes the exact per-unit rate with `unit = 1` | §6.1; no gap |
| M9 | Sign helpers (landed: `isZero`, `isPositive`, `isNegative`, `abs`; `signum` if wanted) | `SelfRevision.kt:253`, `ManagedFrom.kt:50` |
| M10 | `requireCurrency(expected)` | Engine entry points |
| M11 | `hasMoreDecimalsThanCurrency()` | `InvoiceChecks.kt:152` |
| M13 | Docs: `scaledToCurrency` is not statutory rounding; consider removing its default | Ban in §6.1 |
| M14 | Superseded by D11: DTOs carry `Money` through `MoneyJacksonModule` | §6.4 |

---

## 7. Impact outside the backend

### 7.1 Frontend (`frontend/`)

1. **UUID ids.**
   - Route patterns `'/filings/:id(\\d+)'`, `'/documents/invoice/:id(\\d+)'` and
     `'/documents/file/:id(\\d+)'` (`router.ts:42`, `:58`, `:65`) take a UUID pattern.
   - The Hungarian legacy redirects (`router.ts:83-87`) can be deleted: nothing was ever deployed.
   - 52 id-like properties in `openapi.json` become `string` (`format: uuid`), so regenerate
     `src/api/schema.d.ts`.
   - About 109 sites in `src` use `Number(...)` or numeric id types (`grep -rnE
     "Number\(|parseInt|[iI]d: number"`).
   - Telegram URL buttons and deep links carry UUIDs.
2. **`/api/v1`** (Q2): the base path in `src/api/client.ts`, `lib/upload.ts` and the service
   worker share target (`src/sw.ts`). The vite proxy prefix `/api` is unaffected.
3. **Errors.**
   - `detail` stays human-readable through L1.
   - Branch on `code` instead of status where messages differ today (`client.ts` 404, 409, 413).
   - **Reload only on 401 or an opaque redirect** (`client.ts:43`), not on 403 (`auth.forbidden`
     means a missing permission, not an expired Access session).
4. **Idempotency-Key.**
   - A `mutate()` helper sets `crypto.randomUUID()` once per user intent and reuses it on retry,
     on every POST in §4.3. The share target creates one key per shared batch.
   - `409 request.idempotency_in_progress` → retry. `422` → report a bug.
5. **If-Match.** Keep the ETag from `GET` for invoices, bank transactions, profile, settings and
   filings, and send it on writes. On `409 web.etag.version_mismatch`, offer "reload and re-apply".
   A `428` means a programming error.
6. **Paged lists:** six lists get the `{ items, nextCursor }` envelope with "load more". Anything
   that assumed "all alerts" pages until `nextCursor` is `null`.
7. **Manual job triggers (Q1):** NAV sync, refresh, payment matching and FX backfill answer
   `202 { runId }`. The UI follows `/api/v1/job-runs/{id}` and shows `409 jobs.already_running`
   as "already running". Re-extract stays synchronous.
8. **Jobs and health:**
   - The dashboard's data-source panel reads `/api/v1/jobs` instead of grouping
     `/job-runs?limit=60` on the client (`DashboardView.vue:127`). It shows the state, last
     success, next run, a pending retry ("retry at …") and missed runs.
   - The settings page pages the journal (`SettingsView.vue:35`).
   - `jobStatus` labels gain `IDLE`, `TIMED_OUT`, `ABANDONED` and `MISSED`, plus the job states.
     `jobName` labels gain `intake-retry`, `owner-decisions-seed` and the two
     `event-publications-*` jobs, and drop `managed-from-env`.
   - The details come from `/api/v1/operations/health`. `/api/v1/health` is status only.
9. **SPA CSP.** The app's SPA chain needs a CSP the build satisfies:
   - check the built `index.html` for inline scripts and styles;
   - the service worker and manifest;
   - `blob:` for PDF previews;
   - `connect-src 'self'`.

   Ship it report-only first; `SpaIT` asserts the header.
10. **Dev:** the vite proxy adds the bearer token from `/api/v1/dev/token` (§4.2).
11. **No change:** nulls (D4), amount fields (§6.4). The one field rename, if adopted, is
    `Filing.paidAmount` → `paidHuf`.

### 7.2 Email-intake Worker (`edge/email-intake`, `edge/shared/src/intake.ts`)

- **URL:** `${baseUrl}/api/v1/intake/email`.
- **Header:** `Idempotency-Key: <intakeKey>` next to `X-Intake-Key`. Same value, already stable
  across retries.
- **New intake contract:** the endpoint stores the raw mail (row id
  `deterministicId("intake.mail", intakeKey)`) with `next_attempt_at = now`, commits, tries to
  process it at once, and answers **`202`** either way. A processing failure is retried by the
  `intake-retry` sweep under the `intake` policy and ends in `INTAKE_FAILED` with an alert (§5.4),
  so a processing bug no longer turns into Worker re-deliveries. The Worker treats any 2xx as
  delivered, so this needs no Worker change. There are three dedupe layers: the HTTP key (24h),
  the deterministic mail id (forever) and the document hash.
- **Auth: unchanged.** `CF-Access-Client-Id`/`-Secret` → Access → `common_name` →
  `service_clients` → `intake:submit` only. An unknown token now gets 401 instead of 403; the
  Worker treats every non-2xx the same (left pending, retried).
- **Release together:** the backend has never run, so there is no ordering constraint with a live
  app. The Worker change must still be deployed **before the backend's first deployment**. Any
  mails already pending in R2 are delivered once the app is up.
- **Tests** (`edge/email-intake/test`): path, header present and equal across retries, `202`
  counts as delivered.
- `edge/watchdog` has no sources in the repo, so there is nothing to change.

---

## 8. Docker build: credentials and jOOQ codegen

**Credentials** (BuildKit secrets, never `ARG` or `ENV`, never in a layer, in history, or in the
Gradle cache mount):

```dockerfile
RUN --mount=type=cache,id=accounting-gradle,target=/gradle-home \
    --mount=type=secret,id=gpr_user,env=GPR_USER,required=true \
    --mount=type=secret,id=gpr_token,env=GPR_TOKEN,required=true \
    ./gradlew $GRADLE_FLAGS :app:bootJar \
 && cp app/build/libs/app.jar /app.jar
```

```bash
# ship.sh: read without echoing, never under `set -x`
GPR_USER=$(sed -n 's/^gpr\.user=//p' "$HOME/.gradle/gradle.properties")
GPR_TOKEN=$(sed -n 's/^gpr\.token=//p' "$HOME/.gradle/gradle.properties")
[[ -n $GPR_USER && -n $GPR_TOKEN ]] || die "gpr.user / gpr.token missing from ~/.gradle/gradle.properties"
export GPR_USER GPR_TOKEN
docker buildx build --platform linux/amd64 --file deploy/Dockerfile \
	--secret id=gpr_user,env=GPR_USER --secret id=gpr_token,env=GPR_TOKEN \
	--build-arg "FRONTEND=$FRONTEND" --tag "$image" --load .
# fail the ship if the token is anywhere in the image (quiet; never prints it)
! docker history --no-trunc "$image" | grep -qF "$GPR_TOKEN"
! docker save "$image" | grep -aqF "$GPR_TOKEN"
```

**jOOQ codegen needs a Postgres during `bootJar`.** BuildKit cannot attach a database service to
a build. Options:

- **A (recommended):**
  - The backend builder stage installs PostgreSQL 17 from the PGDG apt repository, as a cached
    layer, so the codegen database matches the runtime major version.
  - The `bootJar` `RUN` step does `initdb` into a tmpfs, `pg_ctl start` on port 5433, runs
    Gradle with `CODEGEN_PG_PORT=5433`, then `pg_ctl stop`, all within the one `RUN`.
  - The build stays self-contained and reproducible.
  - The builder also needs the JDK 21 daemon toolchain (§1.2): use foojay toolchain
    auto-provisioning, or install it next to the 25 JDK.
- **B:** `ship.sh` builds the jar on the Mac, where compose provides the codegen database, and the
  Dockerfile only copies it. This is simpler and removes the token from Docker entirely, but the
  image is no longer built from source alone.

`docs/deploy.md` gains the GitHub Packages token, with its expiry alongside the Access token's.

---

## 9. Foundation conformance after this plan

| Foundation convention | Status after this plan |
|---|---|
| Library types imported, never redeclared | Done (§4–§6) |
| Clock rule (detekt + ArchUnit + `GateAlignmentTest`) | Done; zone through O1 |
| `@HasAuthority` everywhere; permission enums; `SecurityCoverageTest` | Done (§4.2) |
| `@RequiresIdempotencyKey` on creating POSTs | Done, on every POST (§4.3) |
| Modulith `api` / `internal` / `events`, `ModularityTest` | Done (§2) |
| SQL only in internal repositories through jOOQ | Done (§3.2) |
| durable-tasks for all background work | **Deliberate deviation** (D10): Spring scheduling confined to `platform/jobs`, persisted job state and journal, state-driven retries, the Modulith registry for events (§5.0) |
| UUIDv7 keys, `created_at` / `updated_at` / `version` | Done (§3.1) |
| Keyset paging with indexes; `PageResponse` | Done (§4.5) |
| Migrate as a job; `app_owner` / `app_rw` | Done (§3.3) |
| `/api/v1` paths | Done if Q2 is accepted |
| Build-logic convention plugins, `platform()` BOMs, detekt | Done (§1.2) |
| **Deliberate deviations** | `numeric` without `(19,4)` (§6.3); `default-property-inclusion: always` (D4); the human principal comes from Access alone (D2) instead of `user_roles`; `mvc.problemdetails.enabled` set per the refreshed guide and verified by test (§4.1) |
| CI workflow (foundation §10) | Out of scope: there is no CI for this repo; the gates run locally through `./gradlew build` |

---

## 10. Migration sequence

Each step is one or more PRs. Every PR leaves `./gradlew build` green, and the `pnpm` checks too
where the frontend changes.

**Needs** column: **P** = spring-platform 0.10.0 in `mavenLocal` or published. No step needs
durable-tasks. Steps 1, 6 and 7 follow the refreshed foundation guide if it has landed, and this
plan's *mapped forward* choices otherwise.

**Order rationale:**

- Jobs (step 6) come before the Modulith layout (step 7) because listeners need
  `JobRequests` to request runs.
- Both come after the schema (step 4) and codegen (step 5), so `platform/jobs` is written once,
  in jOOQ, on the final tables.

| # | Step | Needs | Tests must prove |
|---|---|---|---|
| **0** | **Golden capture on current `main`, before any change.** Tests and fixtures only, no production code. Fixture inputs come from the existing test builders (`TestInvoices`, `TestProfiles`, intake `TestMails`, bank import fixtures, NAV XML fixtures) at the fixed clock. Captured outputs:<br>(a) **engine results**: VAT 65 + A60, átalány quarters and year (2658), HIPA, self-revision, signals, revenue recognition, reconciliation, VAT-frequency and tax-year derived values, as JSON with `toPlainString` amounts;<br>(b) **filings**: result JSON, `inputsHash`, `resultHash`, per kind;<br>(c) **ÁNYK XML** bytes and FilingGuides rows;<br>(d) bank fingerprints;<br>(e) NAV-mapped invoices;<br>(f) intake parse results;<br>(g) MNB conversion values.<br>Each artefact is stored twice: **raw**, and **canonical** (ids replaced by ordinal placeholders), because ids change in step 4. Stored under `backend/app/src/test/resources/golden/` and `backend/core/src/test/resources/golden/`. | — | The fixtures reproduce on `main` twice in a row (deterministic). |
| **1** | **Build skeleton.** `build-logic` conventions; `platform()` BOMs instead of dependency-management; catalog; GitHub Packages repositories with credentials; Docker BuildKit secrets (§8, codegen not yet); detekt + ArchUnit clock rules + `GateAlignmentTest`; `compose.yaml` with `db` and `codegen`. No owner-library dependency yet. | — | Build green on the Mac and in Docker. The image history and `docker save` contain no token. A build without credentials fails with a clear message. Golden tests still green. |
| **2** | **Clock and observability.** `platform-core` and `platform-observability`, actuator; `platform.clock.zone`; delete the app clock bean; `MutableClock` in the test base; management port on loopback; structured logs; tracing bridge (no exporter). | P | 2026-12-31T23:30Z is 2027-01-01 for `LocalDate.now(clock)`. A planted `Instant.now()` fails detekt and ArchUnit. The management port answers `UP`. Golden tests green. |
| **3** | **Money in `core` and `nav`** (§6.2, engine and NAV rows): `CurrencyCode`, `AppliedRate`, bottom-up `fx` → `classify` → `vat`, `atalany`, `hipa`, `signals`, `revision`, `matching`, `reconcile`, `yearchange`; delete `core/money/Money.kt`; detekt ban on `scaledToCurrency`. `app` adapts at its boundary (`toEngine` / `fromEngine`) without changing its own types yet. | P | **Raw** golden (a), (b), (c), (e), (g) identical, **including `resultHash`** (no ids changed yet). Boundary tables per rounding call (±0.5, ±499.5, ±500, negative returns). Currency mismatch throws at engine entry. `split` sums exactly. Unknown NAV currency → blocking check. |
| **4** | **Clean schema with UUID keys** (§3.1, §3.3). Replace V1–V8 and the Kotlin V3 with the timestamped baseline per target module; dissolve `app_state`; `app_owner` / `app_rw`; the migrate-only mode with the service-client and bank-account upserts. Code: `Long` → typed UUID ids throughout `app` (still `JdbcClient` SQL, mechanically adapted). Telegram callback data (`a:<uuid>`, max 55 bytes, under Telegram's 64). Frontend: route patterns, `schema.d.ts`, numeric-id sites. | P | Every existing IT green against the new schema. **Canonical** golden (a)–(g) identical; raw hashes may now differ, and only through ids. A history-assertion IT passes. Re-importing the same bank file or NAV invoice adds no rows (unique natural keys, §3.1). The app user cannot `CREATE` or `DROP`; the app boots with `validate`; a pending migration stops the boot.<br>**As built:** three commits. 4a: UUID keys, typed ids, the per-module timestamped baseline; the app's database dumps are checked canonical-only (`Golden.verifyCanonical`), since UUIDv7 ids carry random bits, and their raw files are gone; user texts no longer show ids. 4b: `app_state` dissolved. 4c: roles, migrate-only, validate at boot (`DatabaseRolesIT`, `DeploySequenceIT`, and `deploy/test/update-test.sh` for the compose `migrate` run). Tables are added by the step that first uses them: `scheduled_job` and the retry columns (6), `event_publication` (7), `version` columns (9), `service_clients` (10). |
| **5** | **jOOQ codegen in the build and in Docker** (§1.2, §8 option A). Codegen applies the platform-web, platform-security and app migrations. | P | `jooqCodegen` runs in `./gradlew build` and inside `docker buildx`; generated sources are not committed.<br>**As built:** the codegen database is reset with Flyway's `clean` instead of `psql` (no Postgres client needed on the host). The reset and migrate tasks declare inputs (migrations, the codegen classpath with the platform jars) and run only when those or the generated sources changed, so a build with nothing to regenerate needs no database. The jOOQ plugin is loaded in a root `build.gradle.kts` (`apply false`) so the Kotlin plugin is loaded once. To-many implicit join paths are off (`filing.revises_filing_id` is a self-reference). Docker: PostgreSQL **18** (production runs `postgres:18`; the plan's 17 predates that) from PGDG, `deploy/with-codegen-db.sh` around the Gradle step, and codegen in its own Gradle run because jOOQ's classes and the in-process Kotlin compiler do not fit the bounded metaspace together. Verified with `docker buildx` against a mavenLocal copy of the platform (no GitHub Packages token on the build machine). |
| **6** | **Jobs and retries** (§5), in today's packages; step 7 moves them. Contents:<br>• `platform/jobs`: `ScheduledJob`, `JobDispatcher`, `JobRunner`, `JobRequests`, `RetryPolicy`, `RetryColumns`, the single `@Scheduled` tick, jOOQ on `scheduled_job` / `job_run`;<br>• every row of §5.3 as a `ScheduledJob`;<br>• the extraction, notification and new intake sweeps on the retry columns;<br>• intake stores, then processes, and answers `202`;<br>• the Telegram poller with stored offsets and policy backoff;<br>• manual endpoints through `JobRequests.start` (Q1);<br>• `/jobs` and the journal fields for the dashboard (§5.5), with frontend items 7–8 of §7.1.<br>Deletes `ScheduledJobs`, the old `JobRunner`, `FxStartup`'s thread, `ManagedFromStartup`, `NavSyncService`'s lock and every `Thread.sleep`. | P | All tests drive time with `MutableClock` and call `JobDispatcher.tick()`; none waits for a cron.<br>**(a) Schedule:** at 05:59:59 Budapest a tick runs no `nav-sync`. At 06:00:01 it runs exactly one `SCHEDULED` run with `scheduled_for` 06:00, and a second tick runs nothing. Every cron's fires match a table for a normal day and both 2027 Budapest DST days. `mnb-rates` on a Hungarian public holiday ends `IDLE`.<br>**(b) Missed runs:** with `last_fire_at` yesterday 06:00 and the clock at 09:00, a tick writes one `MISSED` row, one `JOB_MISSED` alert and one `CATCH_UP` run. A reconciliation missed 6 days ago is recorded and alerted but not run. A job seen for the first time does not run.<br>**(c) Retry:** a forced failure records `FAILED` with `next_attempt_at` = +5 min. A tick at +4:59 does nothing; at +5:00 it runs a `RETRY` with attempt 2. After the last attempt the job is `GAVE_UP` with exactly one `JOB_FAILED` alert. The next scheduled fire or a manual run resets it.<br>**(d) Timeout:** a body that outlives its timeout is `TIMED_OUT` and sees the interrupt. A body that ignores the interrupt keeps the claim, so no retry overlaps it, and it raises `JOB_STUCK` at `claimed_until`.<br>**(e) Overlap:** two concurrent starts give one claim; a manual start during a run gets `409 jobs.already_running`.<br>**(f) Crash:** a `RUNNING` claim past `claimed_until` at boot becomes `ABANDONED` and counts as an attempt.<br>**(g) `RetryPolicy` unit table:** delays 1×, 2×, 4× capped at the maximum; give-up at the maximum attempt count.<br>**(h) Work items:**<br>– extraction: a stub that always fails gets N attempts at the policy times, then the manual draft, `EXTRACTION_FAILED` and an alert, and is never picked again;<br>– two parallel sweeps never take the same row (`skip locked`);<br>– intake: `202` even when processing fails; the sweep retries; a parse error is terminal at once with `INTAKE_FAILED`; the same mail twice is one row;<br>– notifications retry, then end `FAILED`.<br>All of these survive an app restart between attempts.<br>**(i) Telegram:** a poll failure backs off per the policy; `stop()` returns within 1 s during backoff; an update re-delivered after a crash between handling and the offset commit approves once.<br>**(j) Architecture:** detekt bans `Thread.sleep`. ArchUnit allows scheduling only in `platform.jobs`, no `@Async` / `@EnableAsync` outside `AsyncConfiguration`, `Thread.ofVirtual` only in `TelegramPoller`, and no `Executors`.<br>**(k)** The jobs endpoint shows `RETRY_PENDING`, `GAVE_UP` and an open `MISSED`. Golden tests green.<br>**As built:** `platform/jobs` holds the model (`ScheduledJob`, `Job`, `StartupJob`, `Schedule`, `RetryPolicy` with `RetryPolicy.DAILY_JOB`), `JobDispatcher`, `JobRunner`, `JobRequests`, `RetryColumnsRepository`, `SchedulingConfiguration` and `StartupJobs`. A claim lasts twice the job's timeout; the runner releases it only once the body has returned, so a body that ignores its interrupt keeps it (`JOB_STUCK`). An idle sweep deletes its journal row. Run ids are UUIDv7 from the monotonic `Ids.newId`, so the journal orders correctly under a fixed test clock. `managed-from-env` is gone: a changed `MANAGED_FROM` requests `filings-refresh` with its cause; the owner-decisions seed is a `StartupJob`. Intake stores mails in `intake_mail` (`V202612271014__intake.sql`) under the Worker's `X-Intake-Key` (step 9 renames it `Idempotency-Key`). `POST /sync/nav` first checks that NAV is connected and a profile exists and answers 409 with that reason, so the owner never gets a run that only records a skip. The Telegram poller's update handling moved to `TelegramUpdateHandler`. Tests: `JobsIT` (a–f, k) uses its own test jobs and parks the app's jobs (last fire far ahead) so only they become due; (a) runs a 06:00 test job rather than `nav-sync` itself, and the cron table covers every real job on 2027-01-12 and both DST days. `RetryPolicyTest` (g), `ExtractionIT`, `EmailIntakeIT`, `TelegramIT` (h, i), `TelegramPollerBackoffTest` (i), `ArchitectureTest` (j). (h) "survives a restart": every sweep reads only the rows' retry columns and keeps nothing in memory between attempts; no test restarts the context between attempts. |
| **7** | **Modulith layout and reliable events** (§2): move packages into modules with `api` / `web` / `internal` / `events`; break the §2.2 cycles. The JDBC event publication registry (its `event_publication` table added in this step), `@ApplicationModuleListener`, `AsyncConfiguration`, and the `event-publications-resubmit` / `-prune` jobs. Events replace the three `QuestionAnswered` `@EventListener`s and every "refresh after change" call; listeners request job runs (§2.3). One PR per cycle is fine, with `ModularityTest` added in the last one. | — | `ModularityTest.verify()` green; `Documenter` output written. `@ApplicationModuleTest` per module that publishes or listens (`scenario.stimulate … andWaitForEventOfType`).<br>**Reliability:**<br>– a listener that throws leaves its publication incomplete;<br>– after `MutableClock` +5 min and a tick, `event-publications-resubmit` delivers it, and the effect happens once;<br>– after a restart it is republished;<br>– a publication still incomplete after one hour raises `EVENT_UNDELIVERED`;<br>– a publisher whose transaction rolls back delivers nothing.<br>**Coalescing:** ten `InvoiceChanged` events in a minute → one `filings-refresh` run, with all causes in its summary.<br>Canonical golden green.<br>**As built (7a, reliable events):** Modulith 2.2 JDBC registry with `completion-mode: archive` (`event_publication` and `event_publication_archive` from Flyway `V202612271015`, schema initialisation off). Events go out through `platform/events/DomainEvents`, which refuses to publish outside a transaction. `EventPublications` marks publications older than the age `FAILED` and resubmits them (the `IncompleteEventPublications` API is deprecated in 2.2). The restart republish is `StartupJobs` calling `resubmitOutstanding()`, only when `app.scheduling.enabled`, instead of Modulith's `republish-outstanding-events-on-restart`, which would also fire in the migrate-only run and in tests. No own `AsyncConfiguration`: Modulith's `AsyncEnablingConfiguration` enables async listeners on Boot's executor. Events: a slim `QuestionAnswered` (ids, kind, subject, answer, actor), `ProfileChanged`, `SettingsChanged` (Settings page and `MANAGED_FROM` at start) and `BankTransactionsImported`. `filing/FilingTriggers` turns the last three into `filings-refresh` / `tax-payment-matching` requests. **Deviations:** invoice edits keep their synchronous recompute, so the owner still sees the effect in the answer, and there is no `InvoiceChanged`. The coalescing test therefore uses ten profile saves. `DocumentReceived`, `FxRatesUpdated` and `IntakeMailAccepted` are not added, because no current behaviour reacts to them. Tests: `EventPublicationsIT` (reliability and coalescing), and `IntegrationTest.settle()` lets listeners and the jobs they request finish.<br>**As built (7b, cycles):** `common`, `i18n`, `config`, `security` and `web` moved into `platform`; `AuditLog` into `audit`; `storage` into `document`; `ports/InvoiceSource` into `invoice`. `platform` uses no module: `OwnerLanguageStore` (implemented by `SettingsRepository`), `OwnerTextSerializers` (invoice's `InvoiceCheckJson`) and `OperationalAlerts` (`AlertService`). `inbox` owns `Button`, the generic `ButtonAction` (`<action>:<uuid>[:<argument>]`, the formats already sent kept) and `NotificationChannel` (implemented by telegram). Each module names its own button actions (`FilingButtons`, `InvoiceButtons`, the question answer). invoice → filing: `InvoiceImpactAssessor` (implemented by `InvoiceCorrections`). invoice → bank: `MatchingPayments` (implemented by `BankMatchingPayments`). filing → calendar: `FilingDeadlines` over core's `ObligationCalendar`. `Document.invoiceId` and `FilingImpact.filingId` are plain UUIDs across the boundary.<br>**As built (7c, layout):** every module has `api` / `events` / `web` / `internal`, declared by a `<Name>Module.kt` with `@ApplicationModule(allowedDependencies)`. `api` and `events` are named interfaces through a `@PackageInfo` type (Kotlin has no `package-info` class). `platform` is `OPEN` and shared (`@Modulithic(sharedModules)`). `health` and the jobs controller form `operations`; `jobs/Reminders` moved into `signals`. `ModularityTest` verifies the layout and runs `Documenter`. Seven `@ApplicationModuleTest`s cover the publishers (profile, settings, inbox, bank) and listeners (bank, filing, invoice, extraction), on `ModuleTest` with the shared Postgres. Test settings moved to `application-test.yaml` (`test` profile). **Deviation:** services and repositories other modules call (e.g. `InvoiceService`, `InvoiceRepository`, `FilingRepository`) are published as classes in `api`, not as interfaces with internal implementations. No second implementation or test double needs an interface, so extracting one would be abstraction without a need. `Permission.kt` and `<Module>Error` per module are not added, because no permissions exist before step 10 and errors keep the shared `CatalogError` types. |
| **8** | **jOOQ repositories + app-side Money**, one PR per module, lowest modules first (`audit`, `inbox`, `document`, `fx`, `profile`, `settings`, `invoice`, `bank`, `nav`, `filing`, `calendar`, `reconcile`, `signals`, `telegram`, `operations`, `dashboard`, `seed`): every `JdbcClient` query becomes jOOQ in `internal/*Repository`; amounts become `Money` with the §3.2 helpers; `hufOf` → `convert`; `FilingSnapshot` (§6.5); ÁNYK and guides through M2 / M3. The last PR adds the ArchUnit "no `JdbcClient`, jOOQ only in repositories" rules. | P | Per module, that module's ITs. At the end: **canonical** golden (b), (c), (d) byte-identical (snapshot JSON, canonical hash, ÁNYK XML, fingerprints); `openapi.json` amount properties unchanged; ArchUnit rules green.<br>**As built:** one prep commit, then one helper branch per module group (invoice + extraction, filing, bank, inbox + audit, document + fx + profile, signals + calendar + intake + operations), merged one by one. `ArchitectureTest` gained the three rules of §3.2 with a temporary list of unmigrated files that each module emptied; it is gone. The api classes that held queries were renamed so the queries could move into `internal/*Repository` (`InvoiceRepository` → `Invoices`, `FilingRepository` → `Filings`, `SupplierMemoryRepository` → `SupplierMemories`; the state tables are internal repositories behind `NavSyncStatus` / `MnbFetchStatus`). No module queries another module's tables: the queries that did became api methods of the owner (bank statements, alert keys, question answers) or ports the owner implements (`ForeignCurrencyDates`, `InvoicesFromDocuments`, `SubmittedFilings`); `telegram_confirmation` moved to filing's migration, its only user. `OffsetDateTime` values read through jOOQ are returned in UTC (`inUtc()`), as the JDBC driver gave them. Money: `hufOf` converts through `ExchangeRate`; a non-positive rate or an unknown currency code now leaves the HUF amount unknown (blocked by the invoice checks) instead of computing `amount × rate`. The carry-forward uses `Money.ofUnits` / `amountInUnitsOf`. `FilingSnapshot`, ÁNYK and the guides already went through M2/M3 in step 3. **Deviation:** the app's own amount types that the API returns (invoices, bank rows, filings, payment matches, dashboard) become `Money` in step 9, together with `platform-web`'s `MoneyJacksonModule` (D11); turning them into `Money` here would have serialised them as beans, and adding `platform-web` brings step 9's error handler and idempotency filter. So `openapi.json` amounts are unchanged after step 8, as this row requires. |
| **9** | **platform-web: errors, Jackson, idempotency, ETags, paging, `/api/v1`** (§4.1, §4.3–§4.5, §4.9). `ProblemDetailLocalizer`; module error enums; delete `Errors.kt`; nulls kept; keys on every POST; `If-Match`; envelopes; base path (Q2). Frontend items 2–6 of §7.1. Worker §7.2 (path and header; the intake `202` already landed in step 6). | P | Every error code renders with a Hungarian `detail` for `Accept-Language: hu` (L1); 404, 405 and 415 with `code` (L2); malformed JSON gives `request.malformed`; 500 hides its message; UTF-8 problem bodies (W3). Idempotency for upload, approve, mark-submitted (multipart), bank import and intake (`202`): no key → 400; the same key → one effect and the same response; another payload → 422; after a 5xx, the key re-runs. ETag: stale → 409, missing → **428** (W1), fresh → 200 and the version incremented; two concurrent PATCHes → one wins. Paging: disjoint pages covering everything; tampered or reused-with-other-filters → 400; key rotation. `openapi.json` diff equals §7.1 exactly.<br>**As built (9a, errors and idempotency):** platform-web's problem details with the module error catalogs; `platform/common/AppException.kt` stays as the one exception type the catalogs throw (renamed from `Errors.kt`, not deleted). Nulls stay in the JSON: `JsonConfig.platformJacksonCustomizer` replaces the library's `NON_NULL` customizer by bean name. On a fresh database Flyway writes a `BASELINE` row at version 1, because the platform's tables exist first; `V202612271016__platform_grants.sql` grants `app_rw` on them. **Library finding:** platform-web 0.10.0 registers `idempotencyKeyFilter` even without a web server, where it needs `RequestMappingHandlerMapping`; the migrate-only run passes `--platform.web.idempotency.enabled=false`. **(9b)** `/api/v1` everywhere, health included; `/api/openapi.json` and `/api/docs` unchanged. The Worker calls `/api/v1/intake/email` and sends its intake key as both `X-Intake-Key` and `Idempotency-Key` (§7.2). **(9c, Money in the API, D11):** forint fields are `Money`, in requests too; a non-HUF value is 400 `error.amount.notHuf` (params `field`, `currency`), a JSON number in a `Money` 400 `request.malformed`. `Money.forintAmount()` in core `Forint.kt` is the one checked way to write a forint column. **Deviation:** an invoice's own-currency amounts are exact decimal text (`@JsonFormat(shape = STRING)`, documented as `string`/`decimal` by `JsonConfig.decimalTextSchema`) beside its one `currency` field, not the `DraftAmount` of §6.1: a currency per amount could disagree with the invoice's after a currency patch. Form figures stay numbers (the opening carry-forward in thousands, shadow differences, `Filing.payments`, `result`). `Filing.paidAmount` → `paidHuf`. **(9d, ETags, D6):** `platform/web/IfMatch.kt`: a controller takes an `IfMatch`; the service, in one transaction, reads the row, checks the version and updates `where version = expected`, 0 rows → 409; every change, background ones included, increments the version. Guarded: invoice PATCH, confirm and proposal accept (`version`; an unconditional save with no change keeps it; Telegram's confirm stays unconditional); bank transaction PATCH (no single GET: the ETag is the list row's `version`); filing approve, mark-submitted (JSON and multipart), mark-result, mark-paid (`rowVersion`); the HIPA advance, now its own resource `GET, PUT /api/v1/filings/hipa-advance/{year}` (`hipa_advance_paid.version`; an absent year is version 0); the accountant's figures (`ShadowComparison.accountantFiguresVersion`; attaching a document stays unconditional but increments it); the profile (`profile_version.version`; the first save needs no `If-Match`, documented optional); the settings (one locked row; a PUT is now all-or-nothing). The invoice duplicate-number check no longer counts the invoice's own row, which made a lost race a 400 `error.invoice.duplicate`. Tests: `InvoiceETagIT`, `BankTransactionsIT`, `FilingETagIT`, `HipaIT`, `ShadowIT`, `ProfileIT`, `SettingsETagIT` (stale 409, missing 428, fresh 200 and +1, two concurrent writes one winner, a background change moves the ETag) through one `concurrently()` test helper. **(9e, paging, D5):** `platform/web/Pages.kt`: signed cursors (`APP_CURSOR_KEY`, `APP_PREVIOUS_CURSOR_KEY` for rotation; `deploy/make-env.sh` generates and keeps it) that carry the filters; `size` default 50, max 200. Paged: invoices (order now `issue_date desc nulls last, id desc`), bank transactions (`booked_at desc, id desc`), documents (`received_at desc, id desc`), alerts (`created_at desc, id desc`), audit log and job runs (`id desc`); `limit` and the unpaged lists are gone, except the dashboard's and Telegram's alert list. Tests: `PagesTest` (tamper, other filters, rotation), `DocumentListIT`, `InboxListsIT`, `JobRunListIT` and the list tests of each slice. **Frontend (§7.1 items 2–6):** `api/etag.ts` sends each write's version; a 409 `web.etag.version_mismatch` says to load the latest version and `ReloadLatest` offers it (`useAction().stale`); `api/paging.ts` `allPages` (capped, an error rather than a cut list) where a screen sorts, counts or filters on the client (invoice lists and pickers, bank transactions, alerts, the inbox badge, an invoice's history), `usePagedList` with `LoadMore` for documents, job runs and the audit log. Built as one shared slice and four helper branches (filing, bank, invoice, profile/settings/lists), merged one by one. |
| **10** | **platform-security** (§4.2, §4.8): cloudflare edge, `JdbcPrincipalDirectory` (D2), permissions + `R__seed_roles.sql`, `@HasAuthority` everywhere, S2 `path-patterns` + `public-paths`, the SPA catch-all chain with its CSP, S1 (delete `SameOriginFilter`), the `local` edge + dev token, public status-only health + owner details endpoint, Docker healthcheck on readiness, `update.sh` expecting 200. | P | **(a)** No token → 401 on every endpoint (parameterised over the handler mappings; `SecurityCoverageTest`) except `/api/v1/health`. **(b)** The intake token → 2xx on `POST /api/v1/intake/email` only, 403 elsewhere. **(c)** The owner → 403 on intake. **(d)** Any Access human email → owner (D2, by design). **(e)** An unknown client id → 401; a wrong `aud` or issuer → 401. **(f)** S1 acceptance tests 1–6 (§4.2). **(g)** `/api/v1/health` without a token: exactly `{"status":"UP"}` or `{"status":"DOWN"}`, status 200/503, no other members, `no-store`, and no details even with a token. **(h)** The SPA gets its CSP; `/api` gets `default-src 'none'`; a path outside both patterns is still covered by the catch-all chain. **(i)** Every handler has exactly one `@HasAuthority`, and every authority is in an enum (ArchUnit + `PermissionRegistry`). **(j)** Telegram actions are audited as `telegram:<chatId>`.<br>**As built:** platform-security 0.10.0 with `edge: cloudflare` (`ACCESS_TEAM_DOMAIN`, `ACCESS_AUD`, no defaults, so a missing value stops the start), `api.path-patterns: /api/**`, `public-paths: /api/v1/health`, `management.permitted-endpoints: health`. Permissions: each module's `api` has a `<Module>Permission` enum, a `<Module>Authorities` constant object for `@HasAuthority` and a `PermissionSet` bean (27 authorities `accounting:<area>:<verb>`); every handler but the public health and the local dev token has exactly one `@HasAuthority`. `R__seed_roles.sql`: `owner` holds every authority except `accounting:intake:submit`, `intake-edge` only that one. `V202612281000__service_clients.sql`: `service_clients` / `service_client_roles`, read-only for `app_rw`; the migrate run (`ServiceClients`, inside `DatabaseMigration`'s Flyway strategy, as `app_owner`) makes `ACCESS_SERVICE_CLIENT_ID` the only client, with `intake-edge`, and `ServiceClientCheck` stops a serving start without it. `JdbcPrincipalDirectory`: every human Access admits is the owner (D2), a service client only if it is in the table; `DatabaseMigration` also overrides the library's schema initializer (migrate as owner, validate when serving). `SpaSecurityConfiguration` (package `edge`) is the catch-all chain for everything outside `/api`: the same token, `X-Frame-Options: DENY`, HSTS, the library's same-origin filter and a report-only CSP (`script-src 'self'`; the inline theme script moved to `frontend/public/theme-boot.js`). S1 is the library's `SameOriginFilter` with `cors.allowed-origins: ${APP_PUBLIC_URL}`; the app's own filter and `SecurityConfig` are gone. `local` profile (renamed from `dev`): the local edge and `GET /api/v1/dev/token`, which Vite's `dev-token.ts` plugin adds to every proxied request. Actors: `Actor.current()` is the principal's subject; Telegram runs each update as the owner `telegram:<chatId>` (`ActingAs`). Health (§4.8): actuator's aggregate (the database plus the `telegramPolling` and `jobs` indicators, which report but never go DOWN) decides `GET /api/v1/health` → exactly `{"status":"UP"|"DOWN"}`, 200/503, `no-store`; the details moved to `GET /api/v1/operations/health` (`operations:read`), which the Settings page shows. **Behaviour change:** a stopped Telegram poller no longer turns health DOWN. Deploy: the container healthcheck is actuator readiness on 8081; `update.sh` expects 200. Tests: `SecurityIT` (a)–(e), (h); `SameOriginIT` (f); `HealthIT` / `HealthDownIT` (g); `ArchitectureTest` (i, with the library's `noRawPreAuthorize` and `jwtStaysAtTheEdge`); `RoleSeedIT`; `TelegramIT` (j). Golden files changed only in the recorded actor (`dev (no Access)` → the test owner's e-mail). **Library findings (fixed in spring-platform 0.10.1, not yet released):** without `Sec-Fetch-Site` the same-origin filter compares `Origin` with the request's `Host`, not the configured origin (S1 test 3 checks only what the library does); `PlatformSecurityAutoConfiguration` needs Spring MVC, so the migrate-only run excludes it (`--spring.autoconfigure.exclude`), as `DeploySequenceIT` does.<br>**As built (detekt to zero):** every `detekt-baseline-*.xml` is deleted and the convention plugin has no baseline; core, nav and app pass with zero findings and no `@Suppress`. Long services were split into internal collaborators behind the same api (shadow comparisons, invoices, signals, dashboard, reconciliation, the year-change checklist); a failing item's boundary is `platform/common/isolatingFailure`. **Behaviour change:** NAV calls make one attempt (`NavHttpTransport` no longer sleeps and retries in-call); a transient NAV error fails the call and the `nav-sync` job retries by its `RetryPolicy` (minutes, not seconds), which NAV's 60 requests/s limit and the idempotent re-import allow. Found on the way: `ScheduledJobRepository.ensure` raced on the primary key when two callers saw a new job at once (`JobsIT` failed intermittently); fixed with `ON CONFLICT DO NOTHING` on every key and `ScheduledJobRepositoryIT`. |
| **11** | **Deploy**: compose with `app_owner` / `app_rw` credentials and the migrate-only container before the app; `update.sh` runs migrate, then the app, then checks health 200; `docs/deploy.md` (Access policy is the owner gate, GitHub token, operator surface over loopback); `backend/app/README.md` (modules, jobs, endpoints, security table). | — | A dry run on a scratch host or a local compose: migrate job then app boot; `validate` refuses a skipped migrate; healthcheck turns healthy; `update.sh` rollback still works. |

**Full gate** after the last PR: `./gradlew build` (detekt, ArchUnit, Modulith, all ITs, golden),
`pnpm` checks in `frontend/` and `edge/`, and a Docker build with the token check.

### Risks

| Risk | Step | Mitigation |
|---|---|---|
| Rounding drift in a statutory figure | 3, 7 | Golden values captured before any change (step 0); raw-hash equality in step 3; boundary tables; D8 items preserved |
| Hash or JSON drift once ids change | 4–7 | Canonical (id-free) golden artefacts; `FilingSnapshot` decouples the stored shape |
| A tax date moves across midnight | 2 | O1 zone + midnight test |
| A library fix lands differently than planned (S1, S2, L1, W1) | 9, 10 | Each step's tests encode the expected behaviour and fail the step; report to the library instead of patching the app |
| D2 widens trust to the Access policy | 10 | Deploy-doc checklist; audit actor = email; the service token stays least-privilege |
| Without durable-tasks, a run is lost, runs twice or overlaps | 6 | Persisted `scheduled_job` state and claim; missed-run detection with catch-up; `ABANDONED` recovery; idempotent jobs; step 6 tests (b)–(f) |
| Event listeners fail silently | 7 | Modulith registry with resubmit and restart republish; the `EVENT_UNDELIVERED` alert; step 7 reliability tests |
| A body ignoring its timeout keeps running | 6 | Client and statement timeouts; claim kept until the body returns; `JOB_STUCK` alert |
| Cron semantics drift (DST, working days) | 6 | Tests at both DST transitions in Budapest for each cron; the working-day check kept in the job |
| Async endpoints change the UX (Q1) | 6, 9 | Journal-driven progress in the UI; the owner decides Q1 |
| Big-bang PRs | 4, 8 | Step 4 is mechanical (types and schema); step 8 goes per module; both are guarded by the canonical golden tests |
| detekt cannot parse Kotlin 2.5 | 1 | Use the version the refreshed foundation pins; verify in step 1 |
| Docker codegen database (option A) slows builds | 5 | PostgreSQL install is a cached layer; `initdb` on tmpfs takes seconds |
| Conflicts with the other agent's `feat/app` work in `backend/app` | all | That worktree touches `AppProperties`, `application.yaml`, `SettingsController`, `FilingService`, `ScheduledJobs`, `ObligationService`, `DashboardService`, `ClaudeInvoiceExtractor`, `ManagedFrom` and `OwnerDecisionsSeed`. Land it before step 4, or rebase it onto each step; steps 4, 6 and 7 will conflict most. |

---

## 11. Remaining gaps and ownership

**Library items the owner is implementing for 0.10.0** (no app workaround planned):

- L1, L2;
- S1 (with the §4.2 acceptance tests), S2, S3;
- W1, W2, W3;
- O1;
- F1, P1;
- the foundation refresh;
- M2–M6, M9–M11, M13, M14 (M1, M7, M8, M12 have already landed in the worktree).

The owner excluded I1 (moot with UUID keys) and G7 (no webhook).

**New gaps found in this revision** (owner's call):

| # | Library | Gap | Proposal |
|---|---|---|---|
| FD1 | foundation | The 3.5-era guide sets `default-property-inclusion: non_null` and `mvc.problemdetails.enabled: true`. The first breaks D4-style apps. The second shadowed the platform handler on 0.9.0 (probed). | The refreshed guide should state both settings deliberately and test them |
| FD2 | foundation | The guide's `IdempotencyPurgeJob` and `DevTokenChain` (at `HIGHEST_PRECEDENCE`) are workarounds that W2 and S2 make obsolete | Drop them from the refreshed guide |
| FD3 | foundation | No pattern for "Access is the only identity gate" (D2) vs `user_roles` | Document it as an option of `JdbcPrincipalDirectory` |
| FD4 | foundation | The guide assumes durable-tasks for all background work and the event-publication jobs; it has no variant without it | Optional: document the §5 pattern (one tick, persisted job state, shared `RetryPolicy`, registry jobs) as the no-durable-tasks variant. Otherwise it stays this app's documented deviation. |

**App (this repo):**

- the module layout and events;
- the clean schema, jOOQ repositories, `Ids`, typed ids;
- `JdbcPrincipalDirectory` (D2), permission enums, `R__seed_roles.sql`, the service-client upsert;
- the SPA chain and its CSP;
- the `ProblemDetailLocalizer` implementation;
- `AppliedRate`, `DraftAmount`, `FilingSnapshot`, the jOOQ Money helpers;
- `platform/jobs` (dispatcher, runner, requests, `RetryPolicy`, `RetryColumns`, journal), the
  jobs and sweeps per module, the Telegram poller;
- golden fixtures;
- Docker secrets and codegen;
- frontend and Worker changes;
- `docs/deploy.md` and `backend/app/README.md`.
