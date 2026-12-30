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

[What it does](#what-it-does) · [Screens](#screens) · [How it works](#how-it-works) · [Run it locally](#run-it-locally) · [Deploy](#deploy) · [Docs](#documentation)

<br>

<picture>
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

<table>
<tr>
<td width="50%" valign="top">

**📥 Collects everything**
- Your sales and purchase invoices from **NAV Online Számla**, every day
- PDFs you **email** to your intake address, **upload**, or **share** from your phone
- **Bank statements** (Revolut and BinX CSV), matched to invoices and tax payments
- **MNB exchange rates** for every foreign-currency date it needs

</td>
<td width="50%" valign="top">

**🧾 Reads and checks invoices**
- Claude reads PDF invoices, line by line; every field shows where its value came from
- NAV's data, the AI's and yours are kept apart; you confirm what the AI read
- VAT treatment, supply date and the forint value follow the Áfa tv., with the paragraph cited
- Reverse charge, EU and non-EU services, storno and modification chains

</td>
</tr>
<tr>
<td valign="top">

**📊 Computes every return**
- **2665** VAT return, with **A60** when you had EU services
- **2658** contributions and SZJA advance, **HIPA** (local business tax)
- A checklist for the **annual SZJA** return
- The flat-rate revenue limit, and how much to **set aside** right now

</td>
<td valign="top">

**✅ Asks once, never guesses**
- One approval per return, on the web or with a **Telegram** button
- Filing by hand: an **ÁNYK** XML to load and a line-by-line guide
- **eÁFA M2M**: sends to NAV only when you say so, and you can always skip it
- Anything it doesn't recognise stops the return and tells you how to fix it

</td>
</tr>
<tr>
<td valign="top">

**📅 Keeps the calendar**
- Every deadline, worked out with the Hungarian work calendar
- Reminders 7, 3 and 1 days before, and on the day
- Recognises your tax payments in the bank and marks the return paid
- Spots a filed return that changed and proposes a self-revision (*önellenőrzés*)

</td>
<td valign="top">

**🔒 Keeps the records safe**
- Documents are stored for 8 years in Cloudflare R2, behind a bucket lock
- Behind Cloudflare Access and a Tunnel: the server opens no public port
- Every approval, submission and change goes into an audit log
- English or Hungarian, on desktop or as an installable phone app (PWA)

</td>
</tr>
</table>

## Screens

<table>
<tr>
<td width="50%" valign="top">

**A VAT return, ready for your approval**<br>
<sub>The lines of form 2665, the amount, NAV's account number and the payment reference to copy.</sub>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/vat-return-dark.png">
  <img src="docs/images/vat-return-light.png" alt="A VAT return awaiting approval, with its lines and the payment details">
</picture>

</td>
<td width="50%" valign="top">

**An invoice the AI read, next to the original**<br>
<sub>An EU supplier's service in euros: reverse charge, the MNB rate, paid from the bank.</sub>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/invoice-review-dark.png">
  <img src="docs/images/invoice-review-light.png" alt="An invoice under review: the PDF on the left, the fields read from it on the right">
</picture>

</td>
</tr>
<tr>
<td valign="top">

**The bank, categorised and matched**<br>
<sub>Revenue linked to its invoices, tax payments recognised, one new sender waiting for your answer.</sub>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/bank-dark.png">
  <img src="docs/images/bank-light.png" alt="Bank transactions with their categories and linked invoices">
</picture>

</td>
<td valign="top">

**On your phone**<br>
<sub>Mobile first: share an invoice to it, approve a return on the go.</sub>

<p align="center">
<img src="docs/images/dashboard-phone.png" alt="The overview on a phone" width="45%">&nbsp;&nbsp;<img src="docs/images/vat-return-phone.png" alt="A VAT return on a phone" width="45%">
</p>

</td>
</tr>
</table>

## How it works

```mermaid
flowchart LR
    subgraph In["Comes in by itself"]
        NAV["NAV Online Számla<br/>daily sync"]
        MAIL["Invoices by email<br/>Cloudflare Email Worker"]
        UP["Upload or share<br/>from your phone"]
        BANK["Bank statements<br/>Revolut · BinX CSV"]
        MNB["MNB exchange rates"]
    end

    subgraph App["Self-accounting"]
        READ["Read and check<br/>Claude · NAV · your fixes"]
        CORE["Tax engines<br/>pure, rule-sourced"]
        CAL["Calendar and alerts"]
    end

    YOU{{"Your approval<br/>web or Telegram"}}

    subgraph Out["Goes out"]
        ANYK["ÁNYK XML<br/>and a filing guide"]
        EAFA["eÁFA M2M<br/>only on your word"]
        PAY["What to pay,<br/>where, with what reference"]
    end

    NAV --> READ
    MAIL --> READ
    UP --> READ
    BANK --> CORE
    MNB --> CORE
    READ --> CORE
    CORE --> CAL
    CORE --> YOU
    YOU --> ANYK
    YOU --> EAFA
    YOU --> PAY
```

### Principles

- **It never guesses.** An unknown VAT case, a missing profile period, a new bank layout or a tax year without rules becomes a blocking issue. The return isn't produced, and you are told what is missing and how to fix it.
- **Every rule has a source.** Each yearly figure (rates, thresholds, form codes, deadlines) lives in one rule book as a sourced value with its legal reference and certainty. A result built on a provisional figure says so and asks for a separate approval.
- **The engines are pure.** `backend/core` does no I/O and reads no clock, so every tax rule is unit-tested in isolation, with golden examples from official sources.
- **Money is exact.** Amounts keep full precision, and rounding happens only where the law says, in the mode it says.
- **The past isn't rewritten.** Your profile changes over time as periods. A change that touches a filed return produces a self-revision proposal, never a silent fix.

### Built with

| Part | Stack |
| --- | --- |
| [`backend/core`](backend/core) | Kotlin 2.5, no framework: the rule book, the VAT, flat-rate tax and HIPA engines, the work calendar, classification, payment matching, reconciliation and self-revision |
| [`backend/nav`](backend/nav) | The NAV Online Számla v3 and eÁFA M2M clients, with JAXB bindings generated from NAV's XSDs |
| [`backend/app`](backend/app) | Spring Boot 4.2 and Spring Modulith, PostgreSQL 18 with Flyway and jOOQ, scheduled jobs, the Telegram bot, the Claude reader and R2 storage |
| [`frontend`](frontend) | Vue 3, Vite and TypeScript, an installable PWA with a share target, in English and Hungarian, with an API client generated from OpenAPI |
| [`edge`](edge) | A Cloudflare Worker that receives invoice email, and retries and alerts when a message gets stuck |
| [`deploy`](deploy) | Docker Compose for the server: the app image is built on your machine, never on the server |

## Run it locally

You need Docker, Node.js 22 or later with pnpm, and a JDK to start Gradle. Gradle downloads the JDKs it builds with on its own.

```sh
# 1. The databases: one for the app, one the build generates jOOQ classes from
cd backend
docker compose up -d db codegen

# 2. Build everything and run every check (needs Docker for the integration tests)
./gradlew build

# 3. Start the backend with the local profile: documents on disk, a local sign-in instead of Cloudflare Access
SPRING_PROFILES_ACTIVE=local java -jar app/build/libs/app.jar
```

```sh
# 4. In another terminal, the web app on http://localhost:5173
cd frontend
pnpm install
pnpm dev
```

The local profile hands the web app a development sign-in token by itself, so there's no login step. Before committing, run `./gradlew build` in `backend/` and `pnpm check` in `frontend/` and `edge/`.

## Deploy

The app runs on one Linux server with Docker, behind Cloudflare Access and a Cloudflare Tunnel, with documents in R2 and invoice email received by a Worker. [`docs/deploy.md`](docs/deploy.md) walks through it all: the Cloudflare resources, the first deployment, updates and rollback, backups and secret rotation.

Your real settings (NAV technical user, bank accounts, owner decisions) stay in files outside the repository; the repository only has examples, such as [`deploy/accounting.env.example`](deploy/accounting.env.example) and [`deploy/bank-accounts.example.json`](deploy/bank-accounts.example.json).

## Documentation

| Document | What's in it |
| --- | --- |
| [`backend/app/README.md`](backend/app/README.md) | The application in depth: modules, configuration, what it does with each engine, invoice review, filing, the API and the background jobs |
| [`frontend/README.md`](frontend/README.md) | The web app: commands, the API client, languages and formats |
| [`docs/deploy.md`](docs/deploy.md) | Production setup and operations |
| [`docs/app-terv.md`](docs/app-terv.md) | The system design and the contract between the modules (in Hungarian) |
| [`docs/eafa-m2m.md`](docs/eafa-m2m.md) | Submitting VAT returns to NAV over eÁFA M2M (in Hungarian) |
| [`research_notes/`](research_notes) | The tax research behind the rules, with sources |
| [`AGENTS.md`](AGENTS.md) | The rules of the code base, for people and coding agents alike |

## License

[MIT](LICENSE). NAV's XML schemas under `backend/nav` are NAV's own and are included unchanged.
