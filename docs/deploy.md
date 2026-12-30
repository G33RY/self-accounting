# Deploying the accounting app

How the app runs in production, what to create first, and the commands that take it live and keep
it running: first deployment, checks, updates, rollback, backups and secret rotation.

```
browser ──► Cloudflare Access ──► Cloudflare Tunnel ──► host cloudflared ──► 127.0.0.1:8090 ──► app:8080 ──► db (Postgres 18)
                                                                                                 │
mail to <intake address> ─► Email Routing ─► Worker accounting-email-intake ───────────────────┘ (POST /api/v1/intake/email)
                                              └─ cron */15: retries mail left in R2 intake/pending/
```

| Piece | Where | Source |
| --- | --- | --- |
| app, db | your server (Linux, amd64, Docker Engine with the compose plugin), Docker Compose project `accounting` | `deploy/` |
| cloudflared | the same host, systemd `cloudflared.service`, a remote-managed Cloudflare Tunnel | not in this repository |
| accounting-email-intake | Cloudflare Worker | `edge/email-intake` |
| documents, intake mail | R2 bucket `accounting` | [section 1](#1-cloudflare-resources) |

The app image is built on your machine and shipped to the server; **the server never builds**. The
app publishes `127.0.0.1:8090` only (loopback), where the host's cloudflared picks it up; nothing
listens on a public address. The database is on an internal Docker network with no route out; the
app also has an outbound network (NAV, MNB, Anthropic, Telegram, R2).

Placeholders used below:

| Placeholder | Meaning |
| --- | --- |
| `<host>` | ssh destination of the server (`SSH_HOST`) |
| `<app host>` | the app's hostname, e.g. `accounting.example.com` (`APP_PUBLIC_URL` is `https://<app host>`) |
| `<intake address>` | the address invoices are mailed to, e.g. `invoices@example.com` (`INTAKE_ADDRESS`) |
| `<team>` | your Cloudflare Zero Trust team name (`<team>.cloudflareaccess.com`) |
| `<aud>` | the Access application's AUD tag |
| `<tunnel id>` | the Cloudflare Tunnel's id |
| `<token id>` | the Access service token's id |
| `$FALLBACK_FORWARD` | your own mailbox, a verified Email Routing destination |

Keep real values out of the repository: on your machine they live only in
`~/.config/self-accounting/` (below).

## 1. Cloudflare resources

Create these once (dashboard or the `cf` CLI, which lives in `edge/`: `cd edge && pnpm install`,
then `npx cf auth login`):

| Resource | Value |
| --- | --- |
| R2 bucket | `accounting` (the scripts and the Worker use this name) |
| ↳ bucket lock | e.g. `documents-8-years`: prefix `documents/`, 252,460,800 s (8 years: the retention of accounting records) |
| ↳ lifecycle | e.g. `intake-delivered-30-days`: prefix `intake/delivered/`, deleted after 30 days |
| Access application | self-hosted, on `<app host>`; note its AUD tag `<aud>` |
| ↳ policy | the owner: e.g. one-time PIN to your own e-mail address |
| ↳ policy | the service token below (Service Auth) |
| Access service token | `accounting-edge`; store its `client_id` and `client_secret` in `~/.config/self-accounting/cf-service-token.json`. Note its expiry. |
| Tunnel | remote-managed, run by the host's `cloudflared.service` |
| ↳ ingress rule | `<app host> → http://localhost:8090` |
| DNS | `<app host>` CNAME `<tunnel id>.cfargotunnel.com`, proxied (the tunnel's public hostname does this) |
| Email Routing | enabled on the intake address's domain; `$FALLBACK_FORWARD` verified as a destination |

**The owner policy is the owner gate.** The app treats every person Access lets in as the owner,
with all of the owner's permissions (docs/spring-platform-adoption.md D2), and records them by
e-mail. Adding another e-mail or an identity provider to that policy gives that person the owner's
full access. The service token is the opposite: the app knows its client ID
(`ACCESS_SERVICE_CLIENT_ID`), and it may only deliver mail to `/api/v1/intake/email`; any other
service token is refused even when Access let it through.

Settings and secrets on your machine, read by the scripts and never printed (KEY=value files are
read, never sourced; mode 600):

| File | Holds | Used by |
| --- | --- | --- |
| `~/.config/self-accounting/deploy.env` | `SSH_HOST`, `APP_PUBLIC_URL`, `ACCESS_TEAM_DOMAIN`, `ACCESS_AUD`, `MANAGED_FROM`, `OWNER_DECISIONS_SOURCE`, `BANK_ACCOUNTS_SOURCE`, `INTAKE_ADDRESS`, `NAV_SOFTWARE_ID`, `NAV_SOFTWARE_DEV_TAX_NUMBER`, `NAV_REQUEST_ID_PREFIX`, `EAFA_BASE_URL` (an environment variable of the same name wins; `DEPLOY_ENV` names another file) | make-env.sh, ship.sh, deploy-email-worker.sh |
| `~/.config/self-accounting/cf-service-token.json` | `client_id`, `client_secret` of `accounting-edge` | make-env.sh (id), deploy-email-worker.sh and set-worker-secrets.sh (both) |
| `~/.config/self-accounting/r2-app-token.json` | the app's R2 S3 credentials; written by make-env.sh on its first run | make-env.sh |
| `~/.config/self-accounting/telegram.env`, `anthropic.env`, `owner.env` | `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID`; `ANTHROPIC_API_KEY`; `OWNER_TAX_ID`, `OWN_EU_VAT_NUMBER`, `FALLBACK_FORWARD` (optional: a missing value is asked for) | make-env.sh, deploy-email-worker.sh, set-worker-secrets.sh |
| `~/.config/self-accounting/nav-test.env` | NAV **test** credentials for the live NAV tests: never shipped, no deploy script reads it | — |

An example `deploy.env`:

```sh
SSH_HOST=myserver
APP_PUBLIC_URL=https://accounting.example.com
ACCESS_TEAM_DOMAIN=myteam.cloudflareaccess.com
ACCESS_AUD=<64 hex characters>
MANAGED_FROM=2027-04-01
OWNER_DECISIONS_SOURCE=/path/outside/the/repository/owner-decisions.json
BANK_ACCOUNTS_SOURCE=/path/outside/the/repository/bank-accounts.json
INTAKE_ADDRESS=invoices@example.com
NAV_SOFTWARE_ID=HU12345676-ABC0001
NAV_SOFTWARE_DEV_TAX_NUMBER=12345676
```

### A shared tunnel

If the host's tunnel also serves other apps, remember that its ingress is remote-managed and
`cf tunnels config update` **replaces the whole configuration**: an update that lists only the
accounting rule takes the other apps offline. So any change starts from the current configuration
(cf runs from `edge/`):

```sh
cd edge
T=<tunnel id>
npx cf tunnels config get $T > tunnel.before.json        # keep this copy
jq '(.result // .) | {config: .config}' tunnel.before.json > tunnel.new.json
# edit tunnel.new.json: change only the rule you mean to; the other apps' rules stay,
# and the last rule stays the catch-all {"service": "http_status:404"}
npx cf tunnels config update $T --body "$(cat tunnel.new.json)"
npx cf tunnels config get $T | jq '(.result // .).config.ingress'   # check every hostname is there
rm tunnel.*.json
```

The tunnel credentials live on the host (`cloudflared.service`), not in this repository or the env
file. The app stack does not depend on cloudflared to start; it only needs port 8090 free on the
host.

### R2 layout

One bucket, three prefixes:

| Prefix | Written by | Protection |
| --- | --- | --- |
| `documents/<yyyy>/<MM>/<sha256>` | the app | lock: no delete or overwrite for 8 years |
| `statements/<yyyy>/<MM>/<sha256>` | the app (bank statements) | **none** unless you add a lock rule; see below |
| `intake/pending/`, `intake/delivered/` | the email-intake Worker | delivered mail deleted after 30 days |

The app writes each file once under its content hash and checks for the key before writing, so the
lock never blocks it. Bank statements are supporting documents too, but `statements/` is outside
the `documents/` lock. To cover them, add a second lock rule (it cannot be undone for the objects
it covers):

```sh
npx cf r2 buckets locks replace accounting --body '{"rules":[
  {"id":"documents-8-years","enabled":true,"prefix":"documents/","condition":{"type":"Age","maxAgeSeconds":252460800}},
  {"id":"statements-8-years","enabled":true,"prefix":"statements/","condition":{"type":"Age","maxAgeSeconds":252460800}}]}'
```

### The app's R2 token

`deploy/make-env.sh` creates it on its first run with the cf CLI: account API token
`accounting-app-r2` with the permission groups "Workers R2 Storage Bucket Item Write" and "…Item
Read", on bucket `accounting` only. R2 derives the S3 credentials from it (access key id = token
id, secret = SHA-256 of the token value), and the script saves them in `r2-app-token.json`.

If the cf login is not allowed to create account tokens, the script asks for the credentials
instead. Then do the one dashboard step: **R2 → Manage API tokens → Create Account API token**,
name `accounting-app-r2`, permission **Object Read & Write**, **Apply to specific buckets only** →
`accounting`, and paste the Access Key ID and Secret Access Key it shows.

### The owner decisions file

The app ships no supplier or bank decisions. Yours (each supplier's VAT treatment and supply kind,
bank counterparties' categories) go in a JSON file outside the repository, in the format of
[`deploy/owner-decisions.example.json`](../deploy/owner-decisions.example.json); point
`OWNER_DECISIONS_SOURCE` at it. `make-env.sh` installs it as
`/opt/accounting/config/owner-decisions.json`, which the app reads at start
(`OWNER_DECISIONS_FILE`, backend/app/README.md). Raise `version` whenever you change it. Without
it the app simply asks about every new supplier.

### Bank accounts

Without a list the app has one bank account: Revolut Pro (HUF), with a monthly statement. To add
your BinX account (or change the list):

1. Copy [`deploy/bank-accounts.example.json`](../deploy/bank-accounts.example.json) to a place
   outside the repository, for example next to your `deploy.env`. It lists the Revolut account and
   a BinX account:

   | Field | Meaning |
   | --- | --- |
   | `code` | the account's fixed name in the app: lowercase letters, digits and dashes. Keep `revolut-pro-huf` as it is: your imported Revolut statements belong to it |
   | `bank` | `Revolut` or `BinX`, exactly so: it decides which export the import reads |
   | `name` | what the app shows |
   | `currency` | the account's currency (`HUF`; a BinX account is always HUF) |
   | `iban` | optional, the account number |
   | `statements` | `MONTHLY` (Revolut: a reminder on the 1st–3rd for last month's statement) or `QUARTERLY` (BinX: a reminder on the 1st–5th after each quarter for its "Tranzakció export") |

2. Set `BANK_ACCOUNTS_SOURCE` in `deploy.env` to that file's path.
3. Run `deploy/make-env.sh`. It checks the file is an account list, installs it as
   `/opt/accounting/config/bank-accounts.json` and writes `BANK_ACCOUNTS_FILE=/config/bank-accounts.json`
   into the env file; every other line already there stays as it is.
4. Apply it: `ssh -t <host> sudo -u accounting /opt/accounting/update.sh --reapply`, or ship a new
   release with `deploy/ship.sh`. The update's migrate run checks the list first: a mistake (a bank
   other than `Revolut` or `BinX`, a duplicate `code`, a missing `statements`, …) stops the update
   with a message naming the file, the account's `code` and the field, and the running release stays.
   An account that already has imported statements cannot leave the list or change its bank or
   currency; one without imports that leaves the list is removed.

The BinX account then appears on the Bank page: choose it, and upload its "Tranzakció export (CSV)".

## 2. First deployment, in order

All commands run on your machine from the repository root. `SSH_HOST` is the ssh destination; its
login user needs Docker access and sudo. The cf CLI must be logged in (`npx cf auth whoami` in
`edge/`).

1. **Prepare the server** (idempotent; creates the `accounting` user and `/opt/accounting`):

   ```sh
   scp deploy/provision-server.sh <host>:/tmp/
   ssh -t <host> sudo bash /tmp/provision-server.sh
   ```

2. **Write the server's env file** (`/opt/accounting/accounting.env`, mode 600, owner
   `accounting`). It reads `deploy.env` and the token files, creates the R2 token if needed, asks
   for the optional secrets with hidden input (`TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID`,
   `ANTHROPIC_API_KEY`, `OWN_EU_VAT_NUMBER`, `OWNER_TAX_ID`; Enter leaves one empty), and generates
   the three database passwords: `DB_ADMIN_PASSWORD` (the Postgres superuser `postgres`: backups
   and maintenance), `DB_OWNER_PASSWORD` (`app_owner`, which owns the schema and runs the
   migrations) and `DB_APP_PASSWORD` (`app_rw`, the running app: rows only, no schema changes). It
   also generates `APP_CURSOR_KEY`, which signs the cursors of paged lists. A rerun keeps the
   passwords and the cursor key the server already has. It does not write the NAV credentials: NAV
   stays off until you set them on the server by hand. It writes the switchover date `MANAGED_FROM`
   from `deploy.env` (see [The switchover date](#the-switchover-date)) and, when
   `OWNER_DECISIONS_SOURCE` or `BANK_ACCOUNTS_SOURCE` is set, installs
   [the owner decisions file](#the-owner-decisions-file) or [the bank accounts](#bank-accounts).

   ```sh
   deploy/make-env.sh
   ```

   The files are staged in the server's `/dev/shm` (RAM) and installed with sudo by
   `deploy/install-env.sh`; nothing is written in the repository. Running it again keeps the
   server's existing database passwords (Postgres only reads them when its volume is first created,
   through `db-init/10-roles.sh`) and cursor key, and every line it does not write byte for byte
   (the NAV credentials, `APP_PREVIOUS_CURSOR_KEY`, anything you added); the lines it writes take
   the new values. It prints only key names and counts, and saves the old file as
   `accounting.env.previous`.

3. **Build, ship and start the app:**

   ```sh
   deploy/ship.sh
   ```

   It refuses a dirty working tree, builds `accounting-app:<12-char git sha>` for `linux/amd64`
   with `deploy/build-image.sh` (buildx; frontend included when `frontend/package.json` exists;
   force with `FRONTEND=build` or `FRONTEND=none`), streams it with `docker save | gzip | ssh <host> 'gunzip | docker load'`,
   installs `docker-compose.yml`, `update.sh` and `db-init/10-roles.sh` into `/opt/accounting/`,
   and runs `update.sh <tag>` there. The server pulls the Postgres image itself.
   The first start takes about a minute: Postgres creates the two roles, the `migrate` run
   creates the schema, then the app starts.

   The backend build takes every dependency, spring-platform included, from Maven Central, so it
   needs no credentials. To test a build without shipping: `deploy/build-image.sh accounting-app:test`.

   The backend build generates its jOOQ classes from a migrated database. The builder stage has
   PostgreSQL 18 (production's major version) installed as a cached layer, and the Gradle step
   runs inside `deploy/with-codegen-db.sh`, which starts a throwaway server on a tmpfs with the
   roles of `db-init/10-roles.sh` and stops it afterwards. Nothing generated is committed.

4. **Deploy the email-intake Worker and set its secrets.** Deploying creates the Email Routing
   rule `<intake address> → accounting-email-intake` and the 15-minute retry cron. It does not
   touch MX, SPF or a catch-all rule; Email Routing must already be enabled on that domain.

   ```sh
   (cd edge && pnpm install && pnpm test)
   deploy/deploy-email-worker.sh
   ```

   `deploy-email-worker.sh` passes `APP_PUBLIC_URL` and `INTAKE_ADDRESS` from `deploy.env` to the
   Worker's config (`EMAIL_INTAKE_APP_URL`, `EMAIL_INTAKE_ADDRESS`); a plain `cf deploy` without
   them fails. It deploys the Worker together with its secrets, because cf refuses to create a
   Worker whose required secrets are missing: `ACCESS_CLIENT_ID` and `ACCESS_CLIENT_SECRET` from
   `cf-service-token.json`, and `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID` and `FALLBACK_FORWARD`
   from `telegram.env` / `owner.env`, asked for (hidden) when missing (`deploy/worker-secrets.sh`
   reads them for both scripts). They travel in a private temporary file that is removed after
   the deploy. To change a secret later, update its file and run `deploy/set-worker-secrets.sh`.

5. Run the [verification checklist](#verification-checklist).

## 3. How the email-intake Worker works

- **On arrival.** It stores the raw message at `intake/pending/<time>-<uuid>.eml`, then posts it
  to `/api/v1/intake/email` with the service token. On a 2xx it moves the message to
  `intake/delivered/`. On anything else it keeps the message pending and only logs the failure.
- **Every 15 minutes (cron).** It retries pending messages older than 5 minutes, oldest first, at
  most 5 per run. A failure that means the app is unavailable (no answer, an Access redirect, a
  5xx) ends the run's attempts; a 4xx concerns that one message, so the next one is still tried.
- **Alerts.** A message still pending after **24 hours** is reported once over Telegram; the
  `stuckAlertedAt` custom metadata on the object prevents a second alert. There are no uptime
  alerts. Other Telegram messages: a message over 20 MiB is rejected back to the sender; if R2
  cannot store a message it is forwarded to `$FALLBACK_FORWARD`.

## Verification checklist

On the server, define once per shell:

```sh
dc() { sudo -u accounting env APP_IMAGE_TAG="$(sudo -u accounting cat /opt/accounting/state/current-tag)" \
  docker compose -f /opt/accounting/docker-compose.yml --env-file /opt/accounting/accounting.env "$@"; }
```

- [ ] `dc ps`: db and app are `healthy`.
- [ ] Loopback only: `sudo ss -tlnp 'sport = :8090'` shows `127.0.0.1:8090` and nothing on
      `0.0.0.0` or `[::]`; `dc ps --format '{{.Service}} {{.Ports}}'` shows no port for db.
- [ ] The tunnel is up: `systemctl is-active cloudflared`, and any other app on the same tunnel
      still loads.
- [ ] Unauthenticated access is blocked: `curl -sI https://<app host>` redirects to
      `<team>.cloudflareaccess.com`.
- [ ] The owner can log in from a browser and the app loads.
- [ ] Health through Access with the service token (on your machine; prints `{"status":"UP"}`):

      ```sh
      curl -s \
        -H "CF-Access-Client-Id: $(jq -r .client_id ~/.config/self-accounting/cf-service-token.json)" \
        -H "CF-Access-Client-Secret: $(jq -r .client_secret ~/.config/self-accounting/cf-service-token.json)" \
        https://<app host>/api/v1/health
      ```

- [ ] The service token reaches nothing but intake: the same curl against `/api/v1/dashboard`
      answers `403`.
- [ ] The owner's details: Settings shows the database, the last NAV sync, Telegram and the jobs
      (`GET /api/v1/operations/health`).

- [ ] The app checks the JWT itself: `dc exec app curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8080/api/v1/dashboard`
      prints `401`.
- [ ] Intake: mail a PDF to `<intake address>`. It appears in the app, and the raw message is
      under `intake/delivered/` in bucket `accounting`.
- [ ] Retry: `dc stop app`, mail another PDF (it stays in `intake/pending/`), `dc start app`; within
      15 minutes it is delivered and moved to `intake/delivered/`.

The container healthcheck is actuator's readiness on loopback port 8081 inside the container (never
published, no token): `dc exec app curl -s http://127.0.0.1:8081/actuator/health/readiness` prints
`{"status":"UP"}` once the app is ready. `update.sh` also requires
`curl http://127.0.0.1:8090/api/v1/health` on the host to answer 200, which proves the port
cloudflared forwards to is live and every health check passes. `/api/v1/health` is the one path
open without a token, and it says only `{"status":"UP"}` (200) or `{"status":"DOWN"}` (503); the
details are `/api/v1/operations/health`, for the owner only. `dc logs app` shows one JSON object per line (ECS: `@timestamp`,
`log.level`, `message`, …); `traceId` ties together every line of one request.

## Updates and rollback

**Update** = run `deploy/ship.sh` again from the commit to deploy. On the server, `update.sh <tag>`:

1. checks the image `accounting-app:<tag>` is loaded;
2. dumps the database to `/opt/accounting/dumps/before-<tag>-<time>.sql.gz` (the last 5 are
   kept);
3. runs the new image's one-off `migrate` service (`docker compose run --rm migrate`: the image
   with `--app.migrate-only=true --spring.main.web-application-type=none`, logged in as
   `app_owner`). It also provisions the e-mail Worker's service client (`ACCESS_SERVICE_CLIENT_ID`)
   with the intake role, removing any other. It applies the app's Flyway migrations and
   platform-web's own, upserts the configured bank accounts, and exits; no web server, scheduler,
   Telegram poller or start-up job (the owner decisions seed runs when the app starts) runs. The
   same arguments migrate under any profile, `local` included (its dev token endpoint exists only
   in a web app). If it
   fails, `update.sh` stops there and the running release stays as it was (Postgres rolls back the
   failed migration);
4. starts the new image as `app_rw`, which only validates the schema (a migration that is not
   applied stops its start), and waits up to 5 minutes for the container healthcheck and for
   `http://127.0.0.1:8090/api/v1/health` to answer on the host;
5. records the tag as current and the old one as previous. If the new image does not start or
   does not become healthy, it restarts the previous tag and exits with an error.

Build and ship without switching: `deploy/ship.sh --no-deploy`, then later
`ssh -t <host> sudo -u accounting /opt/accounting/update.sh <tag>`.

**Rollback** to the previous release (its image is still loaded):

```sh
ssh -t <host> sudo -u accounting /opt/accounting/update.sh --rollback
ssh -t <host> sudo -u accounting /opt/accounting/update.sh --status
```

Flyway migrations only go forward; the older release starts on the newer schema because Flyway
ignores applied migrations it does not know. If the release being rolled back changed the schema in a way
the previous code cannot handle, restore the dump that `update.sh` took before it (on the server,
with `dc` from above; `<dump>` is `before-<bad tag>-<time>.sql.gz`):

```sh
dc stop app
dc exec -T db psql -U postgres -d postgres -c 'ALTER DATABASE accounting RENAME TO accounting_failed'
dc exec -T db createdb -U postgres --owner app_owner accounting
sudo -u accounting gunzip -c /opt/accounting/dumps/<dump> |
  dc exec -T db psql -U postgres -d accounting --quiet --set ON_ERROR_STOP=1 --single-transaction
sudo -u accounting /opt/accounting/update.sh --rollback
dc exec -T db dropdb -U postgres accounting_failed      # once everything checks out
```

Old images pile up on the server; remove ones that are neither current nor previous with
`docker image rm accounting-app:<tag>`.

## Backups

[`deploy/db-backup.sh`](../deploy/db-backup.sh) backs up every Postgres container you list, with
rclone to off-site storage (e.g. Backblaze B2 through its S3 API):

- Install it as `/usr/local/sbin/db-backup`, run it from cron (e.g. `/etc/cron.d/db-backup` at
  03:15, logging to `/var/log/db-backup.log`).
- Settings: `/etc/db-backup.conf` (root, 600; `DB_BACKUP_CONF` names another file):
  `DBS="accounting:accounting-db-1"` (name:container pairs; `provision-server.sh` adds the
  accounting entry when the file exists), `REMOTE=<rclone remote>:<bucket>/db`, optional
  `TELEGRAM_BOT_TOKEN`/`TELEGRAM_CHAT_ID` for failure alerts. rclone must be installed and the
  remote configured for root.
- Each database: `pg_dump -Fc` inside its container, checked with `pg_restore --list`, kept in
  `/var/backups/db/<name>/` for 14 days and copied to `REMOTE/daily/<name>/` (35 days) and, on
  the 1st, `REMOTE/monthly/<name>/` (about 8 years). `/var/backups/db/last-success` holds the time
  of the last fully successful run.
- The dumps are not encrypted by the script: keep the remote private, or use an rclone crypt
  remote.
- Test a restore once, into a throwaway container, before you rely on it.

Restore one database (example: accounting, into the stopped stack's empty db):

```sh
rclone copyto <remote>:<bucket>/db/daily/accounting/accounting-<date>.dump /tmp/a.dump
dc exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists' < /tmp/a.dump
```

Documents are in R2 under the bucket lock and need no server backup. `/opt/accounting/dumps/` only
holds the update-time dumps for rollback; it is not a backup.

## The switchover date

`MANAGED_FROM` in the env file is the one switch between the accountant and the app: returns whose
period ends before it are the accountant's (the app keeps a shadow and compares it with what they
filed), from it the app files. `deploy/make-env.sh` writes the value from `deploy.env` (or the
environment: `MANAGED_FROM=2027-07-01 deploy/make-env.sh`). A later date is a longer shadow phase;
a far-future date keeps the app in shadow mode indefinitely; empty leaves the date to the Settings
page. It must be the first day of a month, or the app does not start.

Apply a change like any env change (below). At start-up the app records the new date and
re-evaluates the filings as a Settings change would: open tasks of periods now the accountant's
become `EXTERNAL` and their alerts close, and a return already approved or filed in the app is
kept. While `MANAGED_FROM` is set the Settings page shows the date read-only.

## NAV submission (EAFA_BASE_URL)

`EAFA_BASE_URL` turns on NAV submission of the VAT return and its A60 over eÁFA M2M. Empty or left
out leaves it off: the filing page says NAV submission is not switched on, and returns are filed by
hand with the guide as before. To turn it on, set it in `deploy.env` to
`https://api.eafa.nav.gov.hu/analyticsService/v2` (the test system:
`https://api-test.eafa.nav.gov.hu/analyticsService/v2`, with test credentials only), rerun
`deploy/make-env.sh` and apply it (below). `make-env.sh` writes the line on every run, so a value set
only by hand in the server's `accounting.env` is emptied by the next run: keep it in `deploy.env`.
It needs the NAV settings (`NAV_BASE_URL` … `NAV_TAX_NUMBER`, `NAV_SOFTWARE_ID`,
`NAV_SOFTWARE_DEV_TAX_NUMBER`): eÁFA uses the same technical user, tax number and software block.

Even when it is on, the app never files a return by itself. After approval it sends the return to NAV
for checking only; it files it only when you press Submit to NAV (on the web, or the second Telegram
button), and you can always skip it and file by hand.

The one technical user needs, besides its Online Számla rights (eÁFA M2M specification 2.4, p. 11):

1. In NAV's Felhasználókezelő → Felhasználók, allow the technical user to use the eÁFA machine
   interface (section 4.1). The primary user does this.
2. In the eÁFA web interface (SSO), give it the VM2M rights "VM2M Kényelmi szolgáltatások,
   lekérdezések", "VM2M Bevallás kezelés" and "VM2M Bevallás jóváhagyás" (section 4.2). Without the
   last one a filed return waits for the primary user's approval in eBEV; the app warns about it.

Test and production users and keys cannot be swapped (pp. 8, 11–12): a test run needs the same rights
on a test technical user. A refused user shows as the alert "NAV refused the technical user", naming
these rights.

To check the connection before any return exists, press **Settings › eÁFA connection › Test the eÁFA
connection**. It sends one `queryDeclarationList` (the returns filed by machine in the past 35 days,
spec pp. 167–169) to the system `EAFA_BASE_URL` names, through the read-only client that has no
upload, finalize or submit operation, and says whether the login, password, signing key, the
"VM2M Kényelmi szolgáltatások, lekérdezések" right and the address work, with NAV's own error code
and message. It needs only that query right. An unreachable NAV is tried twice more (1 and 2 minutes
later); every test is in the log.

## Secret rotation

After changing the env file (rerun `deploy/make-env.sh`, or edit it with
`sudo -u accounting -e /opt/accounting/accounting.env`), apply it with
`ssh -t <host> sudo -u accounting /opt/accounting/update.sh --reapply`; compose recreates only the
services whose configuration changed.

| Secret | When | How |
| --- | --- | --- |
| Access service token `accounting-edge` | **before it expires** (set a reminder a month ahead) | Extend it: `npx cf zero-trust access service-tokens refresh <token id>`. To change its secret as well: `npx cf zero-trust access service-tokens rotate <token id> --previous-client-secret-expires-at <now + 1 day, RFC 3339>`, store the new `client_secret` in `cf-service-token.json`, then run `deploy/set-worker-secrets.sh`. The client ID stays the same, so the app needs no change. |
| R2 token `accounting-app-r2` | if leaked | Delete it (dashboard or `npx cf accounts tokens delete <token id>`), delete `r2-app-token.json`, rerun `deploy/make-env.sh` (creates a new one) and apply. |
| `APP_CURSOR_KEY` | if leaked | Move the current value to `APP_PREVIOUS_CURSOR_KEY`, put `openssl rand -base64 32` in `APP_CURSOR_KEY`, apply. Cursors already handed out stay readable; once no open page needs them, empty `APP_PREVIOUS_CURSOR_KEY` and apply again. |
| `DB_ADMIN_PASSWORD`, `DB_OWNER_PASSWORD`, `DB_APP_PASSWORD` | if leaked | `dc exec db psql -U postgres -d postgres -c "ALTER ROLE <postgres, app_owner or app_rw> PASSWORD '<new>'"`, put the same value in the env file, apply. make-env.sh never changes them on its own. |
| `TELEGRAM_BOT_TOKEN` | if leaked | @BotFather → `/revoke`, then rerun `deploy/make-env.sh` and `deploy/set-worker-secrets.sh`, apply. |
| `ANTHROPIC_API_KEY` | if leaked | New key in the Anthropic console, rerun `deploy/make-env.sh`, apply. |

## Reference: files

| File | Runs on | Does |
| --- | --- | --- |
| `deploy/Dockerfile` | your machine (buildx) | app image; frontend and backend stages build natively, runtime is amd64; no credentials |
| `deploy/build-image.sh` | your machine | builds the image |
| `deploy/with-codegen-db.sh` | Docker build | runs the backend build next to a throwaway Postgres for jOOQ codegen |
| `deploy/docker-compose.yml` | server | db, app (`accounting-app:${APP_IMAGE_TAG}`, never built there, published on `127.0.0.1:8090`), the one-off `migrate` |
| `deploy/db-init/10-roles.sh` | server (`/opt/accounting/db-init/`), `backend/compose.yaml`, the integration tests | creates `app_owner` and `app_rw` when a database volume is first created |
| `deploy/accounting.env.example` | — | what the env file contains |
| `deploy/owner-decisions.example.json` | — | the format of the owner decisions file (fictional suppliers) |
| `deploy/bank-accounts.example.json` | — | the format of the bank account list (a Revolut and a BinX account) |
| `deploy/provision-server.sh` | server (root) | user, directories; checks Docker, cloudflared.service and port 8090 |
| `deploy/make-env.sh` | your machine | writes the server's env file and installs the owner decisions and bank account files |
| `deploy/install-env.sh` | server (root, streamed by make-env.sh) | merges and installs the env file, keeping the lines make-env.sh does not write; installs the files under `/opt/accounting/config` |
| `deploy/ship.sh` | your machine | build (build-image.sh), ship, deploy |
| `deploy/update.sh` | server (accounting) | switch tag, dump, migrate, health wait, rollback |
| `deploy/db-backup.sh` | server (root, cron) | nightly dumps of the listed Postgres containers to off-site storage |
| `deploy/deploy-email-worker.sh` | your machine | deploys the email-intake Worker for your app URL and intake address |
| `deploy/set-worker-secrets.sh` | your machine | changes the Worker's secrets on the deployed Worker |
| `deploy/worker-secrets.sh` | your machine | sourced by the two Worker scripts: where each Worker secret comes from |
| `deploy/test/update-test.sh` | your machine (Docker) | end-to-end test of update.sh with the real image, or (`--jar`) the image's runtime stage around a built jar, for this machine's platform and on a free port |
| `deploy/test/install-env-test.sh` | your machine (Docker) | make-env.sh and install-env.sh against a stand-in server, with invented settings |
| `deploy/test/compose-config-test.sh` | your machine (docker CLI) | the app and migrate get `BANK_ACCOUNTS_FILE` and mount `/config` |
| `deploy/test/app-env-test.sh` | your machine (docker CLI) | every setting `application.yaml` reads reaches the app container, and none with an app default arrives empty |

The four tests under `deploy/test` run in backend's `./gradlew build` (`check` depends on the
`deployTest-*` tasks in `backend/build.gradle.kts`), so a failing one fails the build; each runs
again only when a deploy file, `application.yaml` or the app jar changed.
