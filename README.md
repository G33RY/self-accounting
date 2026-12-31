<div align="center">

<img src="frontend/public/favicon.svg" width="88" height="88" alt="">

# Self-accounting

**The accountant, automated, for a Hungarian sole trader.**

It collects your invoices and bank statements, computes every tax return,<br>
and asks you for one thing per return: your approval.

[![License: MIT](https://img.shields.io/badge/license-MIT-1f5c47)](LICENSE)
![Kotlin 2.5](https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white)
![Spring Boot 4.2](https://img.shields.io/badge/Spring_Boot-4.2-6DB33F?logo=springboot&logoColor=white)
![Vue 3](https://img.shields.io/badge/Vue-3-42B883?logo=vuedotjs&logoColor=white)
![PostgreSQL 18](https://img.shields.io/badge/PostgreSQL-18-4169E1?logo=postgresql&logoColor=white)
![Self-hosted](https://img.shields.io/badge/self--hosted-yes-555)

**[Features](#what-it-does) · [Screens](#screens) · [Run it](#run-it-locally) · [Docs](#documentation)**

<br>

<picture>
  <source media="(max-width: 600px) and (prefers-color-scheme: dark)" srcset="docs/images/dashboard-phone-dark.png">
  <source media="(max-width: 600px)" srcset="docs/images/dashboard-phone.png">
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/dashboard-dark.png">
  <img src="docs/images/dashboard-light.png" alt="The overview: what waits for you, the next deadlines, how much to set aside, and the year's revenue against the flat-rate limit" width="100%">
</picture>

<sub>Every name, number and amount in these screenshots is invented.</sub>

</div>

---

## Who it is for

A Hungarian **egyéni vállalkozó** who is **áfakörös** (in the VAT system) and taxed under **átalányadó** (flat-rate income tax), possibly as a second job (*másodállás*). For that profile it does what an accountant does, from collecting the documents to telling you exactly what to pay, to whom and with what reference.

It is self-hosted and single-owner: one person, one server, their own data.

> [!IMPORTANT]
> This is not tax advice and not an official NAV product. It encodes the rules for one taxpayer profile, each with its legal source. Read what it prepares before you approve it. The licence comes with no warranty.

## What it does

### 📥 Collects everything

- Your sales and purchase invoices from **NAV Online Számla**, every day
- PDFs you **email** to your intake address, **upload**, or **share** from your phone
- **Bank statements** (Revolut and BinX CSV), matched to invoices and tax payments
- **MNB exchange rates** for every foreign-currency date it needs
- The **MNB base rate**, checked every morning, for the self-revision surcharge

### 🧾 Reads and checks invoices

- Claude reads PDF invoices line by line, and every field shows where its value came from
- NAV's data, the AI's and yours are kept apart; you confirm what the AI read
- VAT treatment, supply date and the forint value follow the Áfa tv., with the paragraph cited
- Reverse charge, EU and non-EU services, and storno and modification chains

### 📊 Computes every return

- **2665** VAT return, with **A60** when you had EU services
- **2658** contributions and SZJA advance, and **HIPA** (local business tax)
- A checklist for the **annual SZJA** return
- The flat-rate revenue limit, and how much to **set aside** right now
- An **asset library**: the VAT register of capital assets, with rows 35, 75 and 77 of the 2665

### ✅ Asks once, never guesses

- One approval per return, on the web or with a **Telegram** button
- Filing by hand: an **ÁNYK** XML to load, and a line-by-line guide
- **eÁFA M2M**: sends to NAV only when you say so, and you can always skip it
- Anything it doesn't recognise stops the return and tells you how to fix it

### 📅 Keeps the calendar

- Every deadline, worked out with the Hungarian work calendar
- Reminders 7, 3 and 1 days before, and on the day
- Recognises your tax payments in the bank and marks the return paid
- Spots a filed return that changed, and proposes a self-revision (*önellenőrzés*)

### 🔒 Keeps the records safe

- Documents are stored for 8 years in Cloudflare R2, behind a bucket lock
- Behind Cloudflare Access and a Tunnel: the server opens no public port
- Every approval, submission and change goes into an audit log
- English or Hungarian, on desktop or as an installable phone app (PWA)

## Screens

### A VAT return, ready for your approval

The lines of form 2665, the amount, NAV's account number and the payment reference to copy.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/vat-return-dark.png">
  <img src="docs/images/vat-return-light.png" alt="A VAT return awaiting approval, with its lines and the payment details" width="100%">
</picture>

### An invoice the AI read, next to the original

An EU supplier's service in euros: reverse charge, the MNB rate, paid from the bank.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/invoice-review-dark.png">
  <img src="docs/images/invoice-review-light.png" alt="An invoice under review: the PDF on the left, the fields read from it on the right" width="100%">
</picture>

### The bank, categorised and matched

Revenue linked to its invoices, tax payments recognised, and one new sender waiting for your answer.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/bank-dark.png">
  <img src="docs/images/bank-light.png" alt="Bank transactions with their categories and linked invoices" width="100%">
</picture>

### On your phone

Mobile first: share an invoice to it, and approve a return on the go.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/phone-pair-dark.png">
    <img src="docs/images/phone-pair.png" alt="The overview and a VAT return on a phone" width="640">
  </picture>
</p>

## How it works

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/how-it-works-dark.png">
    <img src="docs/images/how-it-works-light.png" alt="Invoices, bank statements and exchange rates come in by themselves; Self-accounting reads, computes and watches the deadlines; you approve; it produces the ÁNYK XML, sends to eÁFA on your word, and tells you what to pay" width="620">
  </picture>
</p>

### Principles

- **It never guesses.** An unknown VAT case, a missing profile period, a new bank layout or a tax year without rules becomes a blocking issue. The return isn't produced, and you are told what is missing and how to fix it.
- **Every rule has a source.** Each yearly figure (rates, thresholds, form codes, deadlines) lives in one rule book as a sourced value with its legal reference and certainty. A result built on a provisional figure says so and asks for a separate approval.
- **The engines are pure.** `backend/core` does no I/O and reads no clock, so every tax rule is unit-tested in isolation, with golden examples from official sources.
- **Money is exact.** Amounts keep full precision, and rounding happens only where the law says, in the mode it says.
- **The past isn't rewritten.** Your profile changes over time as periods. A change that touches a filed return produces a self-revision proposal, never a silent fix.

### Built with

- **[`backend/core`](backend/core)** — Kotlin 2.5 with no framework. The rule book, the VAT, flat-rate tax and HIPA engines, the work calendar, classification, payment matching, reconciliation and self-revision.
- **[`backend/nav`](backend/nav)** — the NAV Online Számla v3 and eÁFA M2M clients, with JAXB bindings generated from NAV's XSDs.
- **[`backend/app`](backend/app)** — Spring Boot 4.2 and Spring Modulith, PostgreSQL 18 with Flyway and jOOQ, scheduled jobs, the Telegram bot, the Claude reader and R2 storage.
- **[`frontend`](frontend)** — Vue 3, Vite and TypeScript. An installable PWA with a share target, in English and Hungarian, with an API client generated from OpenAPI.
- **[`edge`](edge)** — a Cloudflare Worker that receives invoice email, retries, and alerts you when a message gets stuck.
- **[`deploy`](deploy)** — Docker Compose for the server. The app image is built on your machine, never on the server.

## Run it locally

You need Docker, Node.js 22 or later with pnpm, and a JDK to start Gradle. Gradle downloads the JDKs it builds with on its own.

```sh
cd backend
# 1. The app's database, and the one jOOQ is generated from
docker compose up -d db codegen
# 2. Build and run every check
./gradlew build
# 3. Start the backend (local profile)
SPRING_PROFILES_ACTIVE=local java -jar app/build/libs/app.jar
```

```sh
cd frontend
# 4. In another terminal: http://localhost:5173
pnpm install
pnpm dev
```

The local profile keeps documents on disk and replaces Cloudflare Access with a local sign-in that the web app uses by itself, so there's no login step. The integration tests need Docker. Before committing, run `./gradlew build` in `backend/` and `pnpm check` in `frontend/` and `edge/`.

## Hosting

The app runs on one Linux server with Docker, behind Cloudflare Access and a Cloudflare Tunnel, with documents in R2 and invoice email received by a Worker. [`docs/deploy.md`](docs/deploy.md) walks through all of it: the Cloudflare resources, the first setup, updates and rollback, backups and secret rotation.

Your real settings (NAV technical user, bank accounts, owner decisions) stay in files outside the repository. The repository has only examples, such as [`deploy/accounting.env.example`](deploy/accounting.env.example) and [`deploy/bank-accounts.example.json`](deploy/bank-accounts.example.json).

## Documentation

- **[`backend/app/README.md`](backend/app/README.md)** — the application in depth, covering modules, configuration, what it does with each engine, invoice review, filing, the API and the background jobs.
- **[`frontend/README.md`](frontend/README.md)** — the web app, covering commands, the API client, languages and formats.
- **[`docs/deploy.md`](docs/deploy.md)** — production setup and operations.
- **[`docs/app-terv.md`](docs/app-terv.md)** — the system design and the contract between the modules (in Hungarian).
- **[`docs/eafa-m2m.md`](docs/eafa-m2m.md)** — submitting VAT returns to NAV over eÁFA M2M (in Hungarian).
- **[`research_notes/`](research_notes)** — the tax research behind the rules, with sources.
- **[`AGENTS.md`](AGENTS.md)** — the rules of the code base, for people and coding agents alike.

## License

[MIT](LICENSE). NAV's XML schemas under `backend/nav` are NAV's own and are included unchanged.
