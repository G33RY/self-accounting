# Technical automation surface for a Hungarian átalányadózó, VAT-registered sole trader (late 2026)

Research date: 2026-12-26. The NAV specs were read from NAV's own GitHub repos (the Online Számla v3.0 spec dated 2026.12.14, eÁFA M2M spec 2.4, M2M "Adózói adatok lekérdezése" spec 1.5, M2M "új bizonylat" spec 1.0). Other facts come from vendor pages and Hungarian tax-advisor articles, and each one is marked with its source.

## 1. NAV Online Számla API (v3.0): can it collect outgoing AND incoming invoices?

### Takeaway
Yes, for domestic invoices. The v3.0 REST/XML API (`/invoiceService/v3`) lets a technical user query both OUTBOUND invoices (where the EV is the seller) and INBOUND invoices (where the EV is the buyer). It returns full invoice XML with line items and VAT markers. Only the EV themselves, as primary user, can create the technical user and its keys in the web UI. EU suppliers that don't report to NAV, and domestic invoices that leave out the buyer's tax number, will never appear in INBOUND queries.

### Cited Findings
- **Environments:** Test frontend `https://onlineszamla-test.nav.gov.hu/` with API `https://api-test.onlineszamla.nav.gov.hu/`. Production frontend `https://onlineszamla.nav.gov.hu/` with API `https://api.onlineszamla.nav.gov.hu/`. The current API doc is "Online Szamla_interfesz specifikáció_HU_v3.0". The repo holds only XSDs, example XMLs and docs; NAV publishes no functional client code. — [nav-gov-hu/Online-Invoice README](https://github.com/nav-gov-hu/Online-Invoice)
- The repo's spec folder holds versions dated up to **2026.12.14**, so v3.0 is still the live version in Dec 2026. NAV's GitHub org shows Online-Invoice last pushed 2026-12-14. — [Online-Invoice docs/API docs/hu](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu); [nav-gov-hu GitHub org](https://github.com/nav-gov-hu)
- **Technical user prerequisites (spec v3.0, 2026.12.14):**
  - The taxpayer needs a valid Online Számla registration.
  - The API can't be used with web (primary or secondary) users. It needs a **technical user**, and **only the primary user** can create one in the Online Számla web UI.
  - Only the primary user can generate the **signing key (aláírókulcs)**, which feeds `requestSignature`, and the **exchange key (cserekulcs)**, which decodes the data-reporting token.
  - The primary user decides whether the technical user may query invoice data afterwards.
  - Test and production registrations, users and keys are separate.
  - Source: [Online Számla interfész specifikáció v3.0 (2026.12.14), §"Adózókra vonatkozó használati követelmények"](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu)
- **Practical walkthrough (2026):** onlineszamla.nav.gov.hu → Felhasználók → Felhasználókezelés → Új felhasználó → Technikai felhasználó → set a password and allow "számlák lekérdezése". The UI then shows the generated login, XML signing key and exchange key. — [eFi.blog "Belföldi számlák a NAV-tól" (2026-04-30)](https://fns.pappito.com/2026/04/30/belfoldi-szamlak-a-nav-tol/)
- **Request authentication** (shown in the same 2026 Python script):
  - `passwordHash` = uppercase SHA-512 of the password.
  - `requestSignature` = uppercase SHA3-512 of `requestId + timestamp(yyyyMMddHHmmss UTC) + signKey`.
  - Header carries `requestVersion` 3.0 and `headerVersion` 1.0.
  - A `software` block is required (softwareId, name, operation, dev data).
  - The script calls `queryInvoiceDigest` with `invoiceDirection` OUTBOUND/INBOUND and `invoiceIssueDate` from/to, then `queryInvoiceData` (INBOUND also needs `supplierTaxNumber`).
  - Source: [eFi.blog](https://fns.pappito.com/2026/04/30/belfoldi-szamlak-a-nav-tol/)
- **INBOUND rules:**
  - OUTBOUND search requires the technical user's tax number on the seller side of the invoice. INBOUND search requires it on the buyer side.
  - **"Invoices that do not contain the buyer's tax number cannot be searched from the buyer side, only from their own issuer side."**
  - `queryInvoiceChainDigest` can also take a `predecessorTaxNumber` (legal predecessor).
  - Source: [spec v3.0 (2026.12.14)](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu)
- **Date window:** For `queryInvoiceDigest`, the gap between `invoiceIssueDate` (or `insDate`) from/to can't exceed **35 days (840 hours)**, or the request is rejected. Results are paged. — [spec v3.0](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu); also implemented as a 35-day guard in community clients ([kzolti/nav-connect](https://github.com/kzolti/nav-connect))
- **Rate limits (spec §1.6.11 "Forgalomkorlátozás"):**
  - Limit is per technical user regardless of IP: **max 60 requests/sec**.
  - Applies to `queryInvoiceChainDigest`, `queryInvoiceCheck`, `queryInvoiceData`, `queryInvoiceDigest` and `queryTransactionList`.
  - `tokenExchange`, `manageInvoice`, `queryTransactionStatus` and `manageAnnulment` are currently not limited.
  - Over the limit the server returns HTTP 429 with `Retry-After`. Limits may change, and abusive users can be restricted.
  - Absolute timeout is 60 s.
  - Source: [spec v3.0](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu)
- **Data available:**
  - `queryInvoiceData` returns the invoice as **base64-encoded invoice XML** plus an `auditData` node.
  - The VAT-rate model includes `vatPercentage`, `vatExemption` and `vatOutOfScope` case codes, such as **`EUFAD37`** ("Áfa tv. 37. §-a alapján") and `EUFADE` ("Másik tagállamban"). It also has a boolean **`vatDomesticReverseCharge`** (domestic reverse charge) and `noVatCharge`.
  - Source: [spec v3.0](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu); [CHANGELOG_3.0.md](https://github.com/nav-gov-hu/Online-Invoice/blob/master/src/schemas/nav/gov/hu/OSA/CHANGELOG_3.0.md)
  - The 2026 script pulls line-level fields (line number, description, quantity, unit, unit price, net, VAT rate, VAT amount, gross). — [eFi.blog](https://fns.pappito.com/2026/04/30/belfoldi-szamlak-a-nav-tol/)
- **Permission gotcha:** `tokenExchange` only works if the technical user also has the "Számlák kezelése" permission (see issue #64). — [pzs/nav-online-invoice README](https://github.com/pzs/nav-online-invoice)
- **Open-source clients:**
  - **PHP:** `pzs/nav-online-invoice` v3.0.6, supports v3.0. Covers queryTaxpayer, tokenExchange, manageInvoice, manageAnnulment, queryTransactionStatus, queryInvoiceData, queryInvoiceDigest, queryTransactionList, queryInvoiceChainDigest and XML validation. — [GitHub](https://github.com/pzs/nav-online-invoice)
  - **Node:** `kzolti/nav-connect` — [GitHub](https://github.com/kzolti/nav-connect)
  - **Other:** `mikaelz/nav-online-invoice` (PHP fork) — [GitHub](https://github.com/mikaelz/nav-online-invoice); `Klafaa/Nav-API` — [GitHub](https://github.com/Klafaa/Nav-API)
  - **Odoo:** module `l10n_hu_nav_inbound_query` (35-day windows, paging, truncation flags) — [Odoo Apps](https://apps.odoo.com/apps/modules/19.0/l10n_hu_nav_inbound_query)
  - **Python:** a self-contained script is in the [eFi.blog post](https://fns.pappito.com/2026/04/30/belfoldi-szamlak-a-nav-tol/)

### Inferences
- For this user, one read-only technical user (query permission only, no "számlák kezelése" unless tokenExchange is needed) can pull all Billingo-issued outgoing invoices (OUTBOUND) and all domestic B2B incoming invoices (INBOUND) monthly. A 2-3 day lookback stays far inside the 35-day window and the 60 req/s limit.
- NAV is a **completeness check, not a full source**. Incoming invoices from non-HU EU SaaS vendors are never in Online Számla, so they need a separate channel (section 7). A domestic supplier who leaves out the buyer's tax number (treating the EV as a private person) won't show up INBOUND either.
- Reverse-charge and out-of-scope markers (`vatDomesticReverseCharge`, `EUFAD37`) let the EV's own outgoing EU B2B invoices be classified automatically for the 65 return and for the bevételi nyilvántartás.

### Gaps
- I didn't confirm whether an egyéni vállalkozó who has never registered in Online Számla can register as primary user with Ügyfélkapu+/DÁP alone. Billingo's "NAV összekötés" flow implies the EV is already registered, since Billingo reports on their behalf, but I didn't open that page.
- The exact semantics of the per-user rate limit window (60 req/s) beyond the spec text weren't tested live.

## 2. Billingo API v3

### Takeaway
Billingo API v3 is a REST/JSON API at `https://api.billingo.hu/v3`, authenticated with an `X-API-KEY` header. It covers documents (list, get, PDF download, Online Számla status, payments), partners, spendings, bank accounts and bulk export. It has **no webhooks** and rate limits are per minute. Generating API keys is listed as included on every plan, including Free. "Invoice generation via API" is a paid add-on from 1 999 Ft + ÁFA/month, so read-only use for bookkeeping appears to work without the add-on, but that is not confirmed.

### Cited Findings
- **Basics:** Base URL `https://api.billingo.hu/v3`. Security scheme `api_key` sent as the `X-API-KEY` header. Keys are generated at `https://app.billingo.hu/api-key`. Latest default SwaggerHub version is 3.0.14 (17 versions published). — [SwaggerHub Billingo API v3 registry](https://api.swaggerhub.com/apis/Billingo/Billingo); [spec 3.0.14](https://api.swaggerhub.com/apis/Billingo/Billingo/3.0.14)
- **Endpoints in spec 3.0.14:**
  - Documents:
    - `/documents` (GET list, POST create) and `/documents/{id}` (GET)
    - `/documents/{id}/download` ("Download a document in PDF format")
    - `/documents/{id}/public-url`
    - `/documents/{id}/online-szamla` (NAV reporting status)
    - `/documents/{id}/payments` (GET/PUT/DELETE payment history)
    - `/documents/{id}/send` (email)
    - `/documents/{id}/cancel` and `/documents/{id}/create-modification-document`
  - Bulk export: `/document-export` (POST) → `/document-export/{id}/poll` → `/document-export/{id}/download`
  - Other resources: `/partners`, `/products`, `/spendings` (expenses), `/bank-accounts`, `/document-blocks`, `/organization`
  - Utilities: `/currencies` ("Get currencies exchange rate"), `/utils/check-tax-number/{tax_number}`, `/utils/time`
  - Source: [Billingo OpenAPI 3.0.14](https://api.swaggerhub.com/apis/Billingo/Billingo/3.0.14)
- **Rate limiting:** Responses carry `X-RateLimit-Limit` ("Request limit per minute"), `X-RateLimit-Remaining`, `X-RateLimit-Reset` and `Retry-After`. The numeric limit isn't stated in the spec. List endpoints page with `per_page` max 100. — [Billingo OpenAPI 3.0.14](https://api.swaggerhub.com/apis/Billingo/Billingo/3.0.14)
- **Webhooks:** The word "webhook" doesn't appear anywhere in the 3.0.14 OpenAPI document, so polling is required. — [Billingo OpenAPI 3.0.14](https://api.swaggerhub.com/apis/Billingo/Billingo/3.0.14)
- **Docs location:** V3 docs are at `https://api.billingo.hu/`. V2 (`billingo.readthedocs.org`) gets no further development and is not recommended. — [Billingo support: API dokumentáció](https://support.billingo.hu/content/951124290)
- **Pricing page, Dec 2026, "Automatizálás, integrációk" table:**
  - "Korlátlan API kulcs generálás": Igen on Business, Pro, Standard, Basic **and Free**.
  - "Számlagenerálás API-n keresztül" and "Tömeges számlagenerálás": "extra díjas" on all tiers.
  - The add-on "API és tömeges számlagenerálás" costs **1 999 Ft + ÁFA/hótól**.
  - Plan prices: Free 0 Ft, Basic 1 690 Ft, Standard 2 490 Ft, Pro 3 290 Ft, Business 3 999 Ft + ÁFA/month.
  - Standard adds "NAV bejövő számlaszinkron" and "Kiadáskezelés". Pro adds bank sync with three accounts and automatic matching of bank transactions to outgoing invoices.
  - Source: [billingo.hu/arak](https://www.billingo.hu/arak)
- **Key creation path and scopes:** Beállítások → API (összekötés) → API V3 → Új API kulcs, with scope "olvasási jog" (read) or read+write. Online accountants (Hepp) ask clients for a **read-only** key to download their invoices automatically. — [Hepp könyvelő: Billingo API beállítás](https://heppkonyvelo.hu/billingo-api-beallitas/); [Billingo support: WooCommerce API beállítások](https://support.billingo.hu/content/3401842693)
- **Contradicting claim:** A third-party summary said a 402 response means the subscription lacks API access, and quoted an older add-on price (2 390 Ft). I couldn't verify either against an official Billingo page. — (search-result summary only; treat as unverified)

### Inferences
- For a bookkeeping pipeline, the endpoints that matter are `GET /documents` (filter by date), `GET /documents/{id}/download` (PDF archive), `GET/PUT /documents/{id}/payments` (marking paid feeds the cash-basis bevételi nyilvántartás) and possibly `/spendings`.
- With 1-2 invoices a month, the per-minute rate limit is irrelevant.
- Billingo data overlaps with NAV OUTBOUND. Billingo's unique value is **payment status/date**, since átalányadó income is recognized when paid, plus the PDF.

### Gaps
- I couldn't confirm officially whether read-only API calls on a Free or Basic plan succeed without the "API és tömeges számlagenerálás" add-on. Test with a read-only key.
- The numeric per-minute limit is not published.

## 3. eÁFA: API for the pre-filled VAT return, and submitting the 65 programmatically

### Takeaway
Yes, the 2665 can be filed fully programmatically through **eÁFA M2M**. This is REST/XML at `https://api.eafa.nav.gov.hu/analyticsService/v2/...`, using the same technical-user and keys model as Online Számla, with eÁFA permissions added. The flow:
1. Upload your own VAT analytics plus the A60 statement as XML.
2. NAV builds the return.
3. You approve or submit it via the API.

There is also a lighter **web "XML upload"** path, and NAV's Excel→eÁFA-XML converter, **eVAT-Tool**. The M2M operations I found don't include one that downloads NAV's whole pre-filled draft. You get per-invoice tax codes and warnings (`queryInvoiceTaxCode`) and assemble the analytics yourself. For a tiny filer, NAV itself says the web UI is the intended path.

### Cited Findings
- **Background:** NAV went live with eÁFA on 2024-01-01 and accepted returns from 2024-02-01 via web and M2M. M2M sends a document-level analytics XML (DATA.xml) built on NAV's standard tax-code structure. NAV validates it and builds the draft return, which the taxpayer can approve by machine. NAV says M2M is not only for large firms but also for filers with fewer than 100k invoices whose bookkeeping is already digital. — [Andersen Adószótár: M2M eÁFA-bevallás (2026-02-23)](https://hu.andersen.com/hu/andersen-adoszotar/m2m-gep-gep-eafa-bevallas/)
- **Spec 2.4 operations** (on GitHub, in `nav-gov-hu/eVAT/docs/spec`):
  - Filing: `manageDeclarationUpload` → `manageDeclarationPartition` → `manageDeclarationFinalize` → `queryDeclarationProcessingStatus` → `manageDeclarationSubmission`
  - Attachments: `manageAttachmentUpload`, `queryAttachmentList`
  - Lookups: `queryInvoiceTaxCode` ("tax codes and VAT-relevant WARNs for an invoice"), `queryCustomsDeclarationDigest`, `queryCustomsDeclarationTaxCode`, `queryTaxCodeCatalog`
  - Retrieving filed returns: `queryDeclarationList` (returns filed through M2M), `queryDeclarationData` (download the filed return as **BEVFELD XML**, viewable in ÁNYK), `queryVatDeclarationData` ("download already-submitted analytics and A60 statements"), `queryDeclarationVersion`
  - Endpoints: production `https://api.eafa.nav.gov.hu/analyticsService/v2/<operation>`, test `https://api-test.eafa.nav.gov.hu`
  - Source: [eAFA M2M rendszer Interfészspecifikáció 2.4 (PDF)](https://github.com/nav-gov-hu/eVAT/tree/master/docs/spec)
- **Auth and permissions (spec 2.4):**
  - The primary user must create a technical user, or extend an existing one, in the Felhasználókezelő. Communication happens only through the technical user. Signing and exchange keys are generated for it.
  - Permissions are two-level: access to the eÁFA interface, then eÁFA-specific rights set on the eÁFA web UI.
  - The header uses the same `login`/`passwordHash` (uppercase SHA-512) structure as Online Számla. NAV says that software that can talk to Online Számla "must also be able" to talk to eÁFA M2M, because it uses the same technology.
  - **A technical user set up for eÁFA M2M counts as full-rights and can file the return.**
  - Rights named in the spec include "VM2M Kényelmi szolgáltatások, lekérdezések" for query operations. Secondary sources name "VM2M Bevallás kezelés" for filing.
  - Source: [eÁFA M2M spec 2.4](https://github.com/nav-gov-hu/eVAT/tree/master/docs/spec); [Scribd copy of v0.7 spec](https://www.scribd.com/document/880137168/eA-FA-M2M-rendszer-interfesz-specifikacio-v0-7)
- **Sample XMLs** for analytics (v1 and 2.0) and **A60 statements** are in the repo: alapnyilatkozat with summary values, with source documents, helyesbítés, and javítás. There is also an `eÁFA_M2M_Analitika_szamitasok_v1.0.pdf`. — [nav-gov-hu/eVAT/eVAT-M2M](https://github.com/nav-gov-hu/eVAT/tree/master/eVAT-M2M)
- **XML upload on the web (since Dec 2025):**
  1. Restructure the VAT analytics into NAV's Excel template and map your tax codes to NAV standard tax codes.
  2. NAV's converter turns it into eÁFA XML.
  3. Upload it on the eÁFA web UI; pre-validation runs.
  4. If there are no errors, the return can be filed in eÁFA.
  
  Behind the scenes this uses the M2M system. Written by a NAV department head. — [Adóvilág: Új lehetőség az eÁFA-ban: XML-feltöltés (2026-01-05)](https://adovilag.hu/2026/01/05/uj-lehetoseg-az-eafa-ban-xml-feltoltes/)
- **Converter:** NAV's **eVAT-Tool**, current release 1.2.16, converts a filled Excel template into eÁFA analytics XML. — [nav-gov-hu/eVAT-Tool](https://github.com/nav-gov-hu/eVAT-Tool)
- **Web vs M2M:** The web UI mainly suits small businesses that keep their own books, where the offered return is "nearly correct" and can be filed with small corrections. M2M is for complex or automated flows. — [Adóvilág (NAV author)](https://adovilag.hu/2026/01/05/uj-lehetoseg-az-eafa-ban-xml-feltoltes/)
- **Timing conflict:**
  - Infotéka (a bookkeeping-software vendor) says the eÁFA M2M **test** surface became available 2026-07-03 and **production** 2026-08-01. It also says A60 submission details were unknown as of Sep 2026. — [Infotéka Kontír.NET hírlevél 2026.09.04](https://tudasbazis.infoteka.hu/kontir_hirlevel_20260904.htm)
  - This conflicts with Andersen's statement that M2M filing has existed since 2024-02. Most likely Infotéka means the **M2M 2.0** interface, whose 2.0 spec secondary sources date to 2026-05-19. — [Andersen](https://hu.andersen.com/hu/andersen-adoszotar/m2m-gep-gep-eafa-bevallas/)
- **For an EV:** A VAT-registered EV can file the 2665 on the eÁFA web UI, via eÁFA XML or via M2M (plus ÁNYK while it lasts). ONYA is **not** an option for the 2665. — [Zappla: ÁNYK kivezetése (2026-11-04)](https://zappla.hu/tudastar/anyk-kivezetese-onya-egyeni-vallalkozo)

### Inferences
- **Realistic build for this user:**
  1. Pull INBOUND/OUTBOUND invoices from Online Számla, add the EU invoices by hand.
  2. Call `queryInvoiceTaxCode` to get NAV's standard tax codes for the domestic ones.
  3. Generate the analytics XML plus A60.
  4. Upload through M2M and poll status.
  5. Either submit through the API, or stop before `manageDeclarationSubmission` and approve in the web UI as a human checkpoint.
- Holding a full-rights technical-user credential that can file returns is a security consideration. Consider a separate technical user for eÁFA with tightly guarded secrets.
- With 2-3 invoices a month, the web eÁFA "kiajánlott" return plus manual addition of EU reverse-charge items may take less effort than an M2M integration. The M2M build mainly pays off as a learning or automation project.

### Gaps
- I found no M2M operation that returns NAV's complete pre-filled draft (the "kiajánlott bevallás") as data. Only per-invoice tax codes are queryable. A more careful read of spec 2.4 might reveal one.
- I didn't verify the exact eÁFA permission names, such as "VM2M Bevallás kezelés", against spec 2.4.
- Whether the 2028 KKV eÁFA mandate in NAV's October 2026 proposal changes anything for 2027 Q1 filers (ÁNYK 2665 still allowed?) is unresolved. See section 4.

## 4. Filing returns: ÁNYK vs ONYA vs M2M, official API, last mile

### Takeaway
- **Current law:** ÁNYK-based electronic filing is allowed only until **2026-12-31** (322/2024. Korm. rendelet 152. § (13)). From 2027 the channels are **ONYA** (web form filler), **eÁFA** (VAT) and **M2M**.
- **NAV's 2026-10-15 proposal:** keep szja/tao in ÁNYK during 2027 and make eÁFA mandatory for SMEs only from 2028. As of late October this was not enacted law, and I couldn't confirm its status at 2026-12-26.
- **An official machine API exists:** the NAV **M2M Document API**. An EV can register a client and themselves as user, then submit ÁNYK-type forms such as the 2658 (and forms that can now only be filed in ONYA) as XML. A "new form" API is also specified. NAV provides no installable M2M client.

### Cited Findings
- **Legal basis:** ÁNYK e-filing is allowed "until 2026-12-31" (322/2024. Korm. rendelet 152. § (13), inserted by 164/2025. Korm. rendelet). From 2027: ONYA, eÁFA, M2M. — [Zappla (2026-11-04, reviewed by an accountant)](https://zappla.hu/tudastar/anyk-kivezetese-onya-egyeni-vallalkozo)
- **First live deadline:** The 2026 Q4 **2658** járulékbevallás, due **2027-01-12**. It can already be filed in ONYA (onya.nav.gov.hu, login via **Ügyfélkapu+ or DÁP**). — [Zappla](https://zappla.hu/tudastar/anyk-kivezetese-onya-egyeni-vallalkozo)
- **Per form from 2027 (current law; Zappla table):**
  - 2658: ONYA or M2M.
  - 2665 VAT: eÁFA or M2M, not ONYA.
  - HIPAK (helyi iparűzési adó via NAV): ONYA, available since April 2026.
  - Annual SZJA: eSZJA (not ÁNYK-based). NAV had not said where a self-prepared 26SZJA can be filed.
  - UJEGYKE (meghatalmazás): ONYA.
  - Source: [Zappla](https://zappla.hu/tudastar/anyk-kivezetese-onya-egyeni-vallalkozo)
- **NAV proposal (2026-10-15), phased phase-out:**
  - SZJA and TAO returns stay fileable in ÁNYK in 2027.
  - The largest firms move to eÁFA during 2027; SMEs and most VAT filers from **2028-01-01**.
  - Driven by a survey: 55% of accountants cited lack of preparation time, and 64% of developers hadn't started testing.
  - Zappla stresses that as of 2026-10-27 this was a proposal and the law text still said Dec 31.
  - Sources: [ICT Európa (updated 2026-10-16)](https://icteuropa.hu/nem-all-le-teljesen-az-anyk-2026-vegen-fokozatos-atallast-javasol-a-nav/); [Zappla](https://zappla.hu/tudastar/anyk-kivezetese-onya-egyeni-vallalkozo)
- **Two separate NAV developments:**
  - **eÁFA M2M** (VAT only).
  - **M2M** (all other ÁNYK forms). For M2M there was "more promise than realized capability" as of Sep 2026.
  - NAV has "practically withdrawn from direct communication with end users who file", so software vendors must build ÁNYK replacements.
  - Source: [Infotéka hírlevél 2026.09.04](https://tudasbazis.infoteka.hu/kontir_hirlevel_20260904.htm)
- **M2M FAQ (NAV GitHub wiki):**
  - M2M is a programmer tool. **NAV does not make an installable M2M client**; for manual filing use ONYA.
  - Clients can be registered by a company's legal representative **and by egyéni vállalkozók**, in ÜPO.
  - Client registration isn't restricted to software companies.
  - The **Document API accepts all forms fileable via ÁNYK, and also forms whose ÁNYK filing was disabled and are ONYA-only**. The "new form" API is expected to carry ONYA forms and was still in design.
  - Users register per client. In test, the nonce (normally single-use within 72 h) can be reused.
  - Business operations exist on REST and SOAP; file upload is REST only (`NavM2mCommon/FilestoreUploadService`).
  - Organisational registration came in M2M 2.0. Accountants with UJEGYKE authorisations need to register only once.
  - Source: [nav-gov-hu/M2M wiki: Kérdések és válaszok](https://github.com/nav-gov-hu/M2M/wiki/K%C3%A9rd%C3%A9sek-%C3%A9s-v%C3%A1laszok)
- **M2M specs:**
  - In repo: "M2M általános interfész specifikáció 0.4", "M2M ÁNYK bizonylat interfész specifikáció 0.7", "M2M új bizonylat interfész specifikáció 1.0" and "M2M adózói adatok lekérdezése 1.5".
  - SwaggerHub: `NAVGOVHU/m2m_common`, `NAVGOVHU/m2m_document`.
  - Source: [nav-gov-hu/M2M](https://github.com/nav-gov-hu/M2M)
- **"New form" API (spec 1.0):**
  - Operations: calculation (kalkuláció), validation, submission ("Bizonylat beküldés") and submission status.
  - Each form type and version has its own XSD plus calculation and validation XSLTs, published in a public repository (form id like `T1042E`, taken from the XSD namespace in the "nav-gov-hu-templates" GitHub).
  - Submission returns status and validation errors if ready within 60 s; otherwise poll.
  - A form type may be blocked from submission by the ÜPO registration settings.
  - Source: [M2M új bizonylat interfész specifikáció 1.0](https://github.com/nav-gov-hu/M2M/tree/master/docs/spec)
- **NAV's M2M XML Editor:** NAV's GitHub org hosts `m2m-xml-editor`, a Java 17 / Spring Boot desktop and server app last updated 2026-12-10. It opens M2M XMLs as forms from XSD/UIModel, validates them, prints to HTML/PDF and supports "NAV M2M beküldés és státuszkövetés" in supported cases. — [nav-gov-hu/m2m-xml-editor](https://github.com/nav-gov-hu/m2m-xml-editor)
- **Unknowns:** NAV had not said which interface will correct old ÁNYK forms in 2027, or whether ÁNYK-exported XML can be loaded into ONYA. Old ÁNYK saves opening in 2027 was also not addressed. — [Zappla](https://zappla.hu/tudastar/anyk-kivezetese-onya-egyeni-vallalkozo)

### Inferences
- **Realistic last mile for this user in 2027:**
  - **2658 (quarterly):** ONYA web form (Ügyfélkapu+/DÁP), or M2M Document API with XML generated by the tool. The M2M route needs ÜPO client and user registration and an API key.
  - **2665 (VAT):** eÁFA web (review the offer and add EU items), eÁFA XML upload, or eÁFA M2M.
  - **HIPA:** ONYA.
  - **Annual SZJA (26SZJA):** eSZJA draft completion. An átalányadózó's 13-as lap data must be entered.
- The tool can compute every figure and emit XML or a checklist. Final submission can stay a human click, which is lower risk, or become M2M, which is fully automated but needs maintaining as M2M matures.
- Since M2M was described as immature in Sep 2026, a pragmatic design is: generate figures plus a pre-filled ONYA/eÁFA checklist first, and add M2M submission later.

### Gaps
- I couldn't confirm whether the October 2026 NAV proposal was enacted before 2026-12-26 (an amendment to 322/2024. Korm. rendelet). This decides whether the Q4 2026 2665 (due 2027-01-20) can still go through ÁNYK.
- I didn't verify whether ONYA supports **importing an XML** for the 2658. One secondary source (Simplyx) claims ONYA XML import exists for non-VAT forms; Zappla says it's unconfirmed.
- The exact M2M authentication scheme (API key plus signing; SHA-256 is listed as required) wasn't read in detail from the "általános" spec 0.4.

## 5. Tax account (adószámla) querying, and automating NAV payments / bank data

### Takeaway
- **Tax account:** NAV's M2M "Adózói adatok lekérdezése" API (spec 1.5) has REST and SOAP operations for the **summary and itemised tax account**, public-debt balance, **missing returns** and KOMA. It is permissioned through UJEGYKE representation rights, and I couldn't confirm whether it works for self-queries. Otherwise the tax account is viewed in ONYA or the Ügyfélportál.
- **Bank side:** PSD2 AIS gives **read-only** transaction data. **GoCardless Bank Account Data (ex-Nordigen) is closed to new small customers.** **Enable Banking** covers ~27 Hungarian institutions (OTP, K&H, Erste, MBH, Raiffeisen, CIB, UniCredit, MagNet, Gránit, Revolut, Wise…), many flagged beta, with a free path for your own accounts.
- **Paying NAV:** Automating the transfer itself (PIS) found no turnkey, self-serve option for a private developer; treat it as manual or bank-app.

### Cited Findings
- **M2M "Adózói adatok lekérdezése" spec 1.5 (REST):**
  - Tax account: `/NavM2mAdozo/adozoService/OsszesitettAdoszamla` (summary tax account) and `/TetelesAdoszamla` (itemised tax account).
  - Others: `/KoztartozasEgyenleg` (public-debt balance), `/HianyzoBevallas` (missing returns), `/KoztartozasMentesseg` (KOMA), plus employer and EFO queries. Each also has a SOAP version.
  - Operations are described as "the representative queries a represented taxpayer's data". Required rights: UJEGYKE D/1 ADÓÜGYEK, E/7 Adószámlaügyek / E/7.b Adószámla lekérdezése.
  - Answers come within 30 s, or with FOLYAMATBAN status and later polling.
  - SwaggerHub: `NAVGOVHU/NavM2mAdozo/1.0`.
  - Source: [M2M adózói adatok lekérdezése interfész specifikáció 1.5 (docx)](https://github.com/nav-gov-hu/M2M/tree/master/docs/spec)
- **GoCardless:**
  - GoCardless stopped new Bank Account Data registrations. Support told users it would be available only to enterprise customers (Invoice Ninja discussion, Sep 2025). — [invoiceninja discussion #11305](https://github.com/invoiceninja/invoiceninja/discussions/11305)
  - A Dec 2026 dev post says onboarding stays closed to new smaller customers into 2027, and recommends Enable Banking (free certificate-free sandbox), Salt Edge, Tink or Isabel. The author maintains a competing product, so weigh it accordingly. — [DEV Community (Dec 2026)](https://dev.to/johnfrandsen/gocardless-bank-account-data-is-closed-to-new-signups-until-2027-a-practical-playbook-for-eu-2pdi)
- **Existing GoCardless integrators** such as Synci still list 30 Hungarian institutions through GoCardless: OTP, K&H, Erste Retail, CIB, Gránit and others. Connections last 180 days, with up to 730 days of history on first sync. — [Synci Hungary](https://synci.io/banks/hungary)
- **Enable Banking Hungary:**
  - Hungarian banks mainly use redirect-based SCA.
  - Enable's overview covers the major ASPSPs, including OTP, K&H, Raiffeisen and MBH. MBH still has three separate APIs (ex-MKB, ex-Takarékbank, ex-Budapest Bank).
  - Source: [Enable Banking docs: Hungary](https://enablebanking.com/docs/markets/hu/)
- **Enable Banking's HU list as of 2026-09-14** (via BankMCP), 27 banks:
  - Not beta: bunq, iBanFirst, ING Wholesale, MagNet, N26, PayPal, Revolut, UniCredit, Wise.
  - Beta: Airwallex, CIB, DiPocket, **Erste**, Finductive, Finom, Gránit, Juni, **K&H**, MBH (ex-MKB), MBH (ex-Takarékbank), Oberbank, **OTP**, **Raiffeisen**, SumUp, Swan, Viva.com, Wamo.
  - Consent lasts 180 days. BankMCP says registration at Enable Banking is "free for your own accounts".
  - Source: [BankMCP Banks in Hungary](https://bankmcp.dk/banks/hu/)
- **Billingo's own bank sync:** Pro plan includes "Bankszinkron három számlával" and automatic matching of transactions to outgoing invoices. Basic includes bank sync with one account. — [billingo.hu/arak](https://www.billingo.hu/arak)

### Inferences
- **For reconciliation** (did the client pay? which day, for cash-basis income recognition?), cheaper options than building AIS are Billingo bank sync, or the bank's CSV/MT940 export. If building, Enable Banking's free own-account access is the self-serve route. Re-consent is needed every 180 days.
- **For "what do I owe NAV"**, the M2M tax-account API is the official route if self-query is allowed. Otherwise compute liabilities locally and check ONYA manually.
- **Payments to NAV:** generate the transfer details (NAV account numbers per tax type, amount, reference = adóazonosító jel) and let the user pay in the bank app.

### Gaps
- Whether an EV can call `OsszesitettAdoszamla`/`TetelesAdoszamla` **for themselves** (no képviseleti relationship) is not stated in the parts of the spec I read.
- I found no Hungarian bank offering a self-serve PIS API for an individual developer. Enable Banking payment support in HU (its "Payment Specifics" section) wasn't read.
- Bank CSV export formats per bank (OTP, K&H…) weren't researched.

## 6. Exchange rates: MNB web service

### Takeaway
MNB's official HUF rates come from the SOAP service `http://www.mnb.hu/arfolyamok.asmx`. It works over **plain HTTP only**; HTTPS returns 404. `GetExchangeRates(startDate, endDate, currencyNames)` returns an XML document escaped inside the SOAP result string. Typed community clients exist. Billingo's API also exposes `/currencies`, and Billingo plans include automatic MNB middle-rate handling on invoices.

### Cited Findings
- **Official service:** MNB's documentation describes a .NET web service at `arfolyamok.asmx`. `GetExchangeRates` takes startDate and endDate as YYYY-MM-DD plus a comma-separated list of three-letter currency codes, and returns a string. — [MNB documentation (PDF)](https://www.mnb.hu/letoltes/documentation-on-the-mnb-s-web-service-on-current-and-historic-exchange-rates.pdf)
- **Client notes (itslorant/mnb-exchange-rates):**
  - Operations: GetCurrentExchangeRates, GetExchangeRates, GetCurrencyUnits, GetCurrencies, GetDateInterval, GetInfo.
  - `SOAPAction: "http://www.mnb.hu/webservices/MNBArfolyamServiceSoap/GetExchangeRates"`.
  - The response payload is a doubly-encoded XML string. Numbers use a decimal comma (`365,67000`).
  - Some currencies are quoted per 100 units (JPY), so divide by the unit.
  - No rates on non-banking days; to get "the rate in force on date X", query a ~1-week window back.
  - **HTTP only** (HTTPS gives 404), so no transport integrity. Faults come back with HTTP 500.
  - Source: [itslorant/mnb-exchange-rates README](https://github.com/itslorant/mnb-exchange-rates)
- **Other clients:** Python `hnwfs/mnb-soap` ([GitHub](https://github.com/hnwfs/mnb-soap/blob/master/src/mnb/mnb.py)), PHP `codeconjure/mnb-exchange-rates` ([Packagist](https://root.packagist.org/packages/codeconjure/mnb-exchange-rates)), Java facade `landov/MNBWebservice` ([GitHub](https://github.com/landov/MNBWebservice)).
- **Billingo:** "MNB középárfolyam kezelése automatikusan" and foreign-currency invoicing in 37 currencies on paid plans ([billingo.hu/arak](https://www.billingo.hu/arak)); API `/currencies` "Get currencies exchange rate" ([OpenAPI 3.0.14](https://api.swaggerhub.com/apis/Billingo/Billingo/3.0.14)).

### Inferences
- For VAT on EU reverse-charge purchases and for HUF conversion of EUR invoices, fetch MNB rates for the relevant date (the tax-point rule is a legal question for the other researchers) and store the rate alongside each invoice for audit.
- Because the endpoint is HTTP-only, cross-check occasionally or cache.

### Gaps
- Which exchange-rate date applies (teljesítés vs számla kelte, MNB vs ECB option for VAT) is a tax-law question outside this scope.
- I didn't check whether MNB offers an alternative HTTPS/REST endpoint.

## 7. Collecting EU supplier invoices automatically

### Takeaway
No central source exists. Non-Hungarian EU suppliers don't report to NAV Online Számla, so these invoices must come from email, vendor portals or vendor APIs. I didn't do dedicated research here, and the notes below are mostly inference.

### Cited Findings
- **The NAV gap:** INBOUND queries only find invoices that carry the buyer's (the EV's) Hungarian tax number and were reported to Online Számla by a Hungarian issuer. — [Online Számla spec v3.0](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu)
- **Billingo's options:** Billingo offers "Kiadáskezelés" (expense management, Standard+) and "Billingón kívül kiállított bizonylatok rögzítése" in the Átalányadó Asszisztens. Its API has `/spendings` CRUD, so EU invoices could be registered into Billingo programmatically. — [billingo.hu/arak](https://www.billingo.hu/arak); [Billingo Átalányadó Asszisztens](https://www.billingo.hu/szolgaltatasok/atalanyado-asszisztens); [Billingo OpenAPI 3.0.14](https://api.swaggerhub.com/apis/Billingo/Billingo/3.0.14)

### Inferences
- With 1-3 EU SaaS invoices a month, the pragmatic options are:
  - A dedicated mailbox or label, with IMAP or Gmail API polling and PDF attachment extraction.
  - LLM/OCR extraction of supplier, VAT ID, net amount, currency and date.
  - Vendor-specific APIs where they exist (Stripe-billed vendors often expose hosted invoice PDFs; AWS, Google Cloud and GitHub have billing exports).
- A human confirmation step before the figures feed the 65/A60 analytics is advisable.

### Gaps
- I didn't research which specific SaaS vendors expose invoice APIs, or EU e-invoicing (Peppol/ViDA) timelines that might later bring structured EU invoices.

## 8. Existing products to compare against (build vs buy)

### Takeaway
- **Billingo's Átalányadó Asszisztens Plusz** covers most of the computation: SZJA, TB, SZOCHO with allowances, a HIPA estimate, frame tracking, deadline and payment reminders with NAV account numbers, and **58-return XML preparation** (stated as "load into ÁNYK", which is outdated after the ÁNYK phase-out). It costs ~2 490 Ft + ÁFA/month standalone, or comes with Billingo Business at 3 999 Ft + ÁFA/month.
- No source showed Billingo preparing the 65 VAT return.
- **Online accountant services** for an átalányadó EV cost roughly 12 000-30 000 Ft + ÁFA/month. They pull invoices automatically from Billingo/Számlázz.hu/NAV and file the returns under a meghatalmazás.

### Cited Findings
- **Billingo Átalányadó Asszisztens (basic):**
  - Included in Basic, Standard and Pro.
  - SZJA/TB/SZOCHO calculation, Excel summaries, átalányadó and AAM frame tracking, invoice/payment matching, manual entry of non-Billingo documents.
  - From 1 990 Ft + ÁFA/month (20 280 Ft/year).
  - Source: [Billingo Átalányadó Asszisztens](https://www.billingo.hu/szolgaltatasok/atalanyado-asszisztens)
- **Billingo Átalányadó Asszisztens Plusz:**
  - Accounts for tax and contribution allowances, estimates HIPA, warns about the kamarai hozzájárulás and other payment obligations, and "automatically prepares the '58 return".
  - Included in Business and One, or as an add-on from 2 490 Ft + ÁFA/month (24 990 Ft/year).
  - The service page says the monthly due return is prepared as **downloadable XML "to check and load into ÁNYK"**, and it lists deadline reminders and which bank accounts to pay each tax to.
  - Sources: [Billingo support: Átalányadó Asszisztens és Plusz (2026-05-06)](https://support.billingo.hu/content/2070249487); [Billingo service page](https://www.billingo.hu/szolgaltatasok/atalanyado-asszisztens)
- **Billingo plan prices (Dec 2026):** Free 0, Basic 1 690, Standard 2 490 (adds NAV incoming-invoice sync and expense management), Pro 3 290 (bank sync with 3 accounts and auto-matching), Business 3 999 Ft + ÁFA/month (includes Asszisztens Plusz). — [billingo.hu/arak](https://www.billingo.hu/arak)
- **OkosKönyvelőm:** Átalányadós 15 000 Ft + ÁFA/month. "Tételes / ÁFA-s könyveléshez 19 990 Ft-tól". Prepares and files returns under meghatalmazás, sets up the Online Számla connection, and integrates Számlázz.hu and Billingo. — [okoskonyvelom.hu](https://okoskonyvelom.hu/)
- **Hepp könyvelő:**
  - Átalányadó accounting "from 12 000 Ft". Pulls invoices from the client's invoicing app, needs a read-only Billingo API key, and sends monthly and quarterly payment notices covering járulék, IPA, kamara and ÁFA.
  - Its ÁSZF (older) lists "from 20 990 Ft/month up to 50 invoices", so its prices are inconsistent.
  - Sources: [Hepp átalányadó](https://heppkonyvelo.hu/atalanyado-konyveles/); [Hepp Billingo API](https://heppkonyvelo.hu/billingo-api-beallitas/); [Hepp ÁSZF](https://heppkonyvelo.hu/altalanos-szerzodesi-feltetelek/)
- **Market range** for an átalányadó EV: 11 900-30 000 Ft/month (aggregator average). Profit-adó starts at 30 000 Ft/month. — [JóSzaki árak](https://joszaki.hu/arak/online-konyveles); [Profit-adó](https://profit-ado.hu/online-konyveles/)
- **Zappla:** a mobile invoicing app, not an accountant. Free tier of 5 invoices/month, paid from 1 490 Ft/month. Tracks the átalányadó frame and tax deadlines. — [zappla.hu](https://zappla.hu/)

### Inferences
- **Buy-only baseline:** Billingo Business (~3 999 Ft + ÁFA/month) covers 58 preparation, reminders and income-side calculations. The user would still handle the **65 VAT return** in eÁFA (web offer plus EU items), the annual SZJA in eSZJA, and HIPA in ONYA by hand.
- **Full-service baseline:** an online accountant at ~15-20k Ft + ÁFA/month (VAT-registered usually costs more, e.g. OkosKönyvelőm "ÁFA-s 19 990 Ft-tól") removes all filing work.
- **The self-built tool's distinctive value** would be: a unified NAV INBOUND/OUTBOUND + Billingo + EU-email ledger, VAT analytics/A60 generation for eÁFA (which Billingo doesn't appear to do), MNB conversion, and reminders. Filing can stay a human step in ONYA/eÁFA.

### Gaps
- I couldn't verify Számlázz.hu's átalányadó or "könyvelés" offering; its `/atalanyadozas/` page returned 404. Kulcs-Soft, Számlaközpont and other desktop packages weren't researched.
- Whether Billingo updated its 58 XML export to ONYA/M2M for 2027 is not stated on the pages read.
- No source confirmed any consumer product that prepares the **65 VAT return** for a VAT-registered átalányadó EV, apart from full-service accountants.

## 9. Shadow mode next to an accountant: what the taxpayer can see, read-only data access, and a reconciliation design

Situation: an accountant files the monthly 2665 and the quarterly 2658 under an Ügyfélkapu meghatalmazás. The accountant reads from Billingo (as an invited user), from their own NAV Online Számla technical user, and from a Google Drive folder. That folder holds invoice PDFs, an Excel of transactions and monthly PDF bank statements. Incoming invoices include USD and EUR invoices from non-HU suppliers. The user received NAV notices about a missing ÁFA return in June and October 2026. Goal: compute everything independently for a few months, then compare against what was filed and against NAV's records, without filing anything.

### Takeaway
- **What the taxpayer can see:** with their own KAÜ (Ügyfélkapu+/DÁP) login, the taxpayer sees every return filed in their name and the full tax account. Channels:
  - **NAV Ügyfélportál (ÜPO):** submitted forms with PDF/XKR download, itemised adószámla with PDF/XLS/XML exports, missing-returns view.
  - **eBEV:** "Beküldött dokumentumok" (submitted documents), and folyószámla-kivonat as PDF or XML, asynchronous.
  - **ONYA:** shows only documents that were filed through ONYA.
- **Official machine access:** NAV's **M2M "adózói adatok"** API (tax account, missing returns). It is designed for representative→represented queries, and **I couldn't confirm whether self-query works**. A commercial tool (KapuSegéd) gets the adófolyószámla through NAV's official M2M connection and sells an API on top. It targets accountants.
- **No API found:**
  - The KÜNY tárhely (NAV notices).
  - The eÁFA web UI.
  - The list of returns filed by someone else. eÁFA M2M's `queryDeclarationList` only lists returns filed through eÁFA M2M.
- **Online Számla:** the taxpayer can create their **own technical user next to the accountant's**. Any number can coexist, each with separate keys and permissions.

### Cited Findings

**Seeing filed returns and the tax account (taxpayer side)**
- **ÜPO (ugyfelportal.nav.gov.hu, KAÜ login):**
  - Shows "a NAV részére beküldött űrlapok és a NAV-tól kapott dokumentumok lekérdezése", **"a hiányzó bevallások megjelenítése"**, a personal Adónaptár that syncs to Google, Outlook and Apple calendars, and a timeline.
  - Data formats: the old eBEV formats "PDF, az ÁNYK programmal megnyitható XKR, XLS és XML" remain available for some services.
  - Source: [Adóvilág: NAV Ügyfélportál (2022)](https://adovilag.hu/2022/08/02/nav-ugyfelportal/)
- **ÜPO Adószámla:**
  - Set the type to **"tételes"** to see, per tax type (szja, tb járulék, szocho…), filed returns (assessments) on the left and credited payments and NAV transfers on the right, with dates.
  - "Járulék adatok" shows monthly contribution bases and amounts computed from the filed returns.
  - Warning: the overpayment shown is "not always real".
  - Source: [primkonyveles.hu: ÜPO, ONYA és társaik (2023)](https://primkonyveles.hu/upo-onya-es-a-tobbiek-1/)
- **Download format:** The ÜPO adószámla statement can be downloaded in several formats; PDF is recommended for humans. Payments made with the 58 return show as temporary "overpayment" until the return is processed. — [Számlázz.hu tudástár: adószámla lekérdezése](https://tudastar.szamlazz.hu/gyik/hol-tudom-lekerdezni-az-adohatosag-altal-vezetett-adoszamlat-egyeni-vallalkozokent)
- **eBEV folyószámla-kivonat** (Szolgáltatások › Folyószámla és pótlékadatok › Folyószámla kivonat):
  - Two-step and asynchronous: [Új lekérdezés] → [Indítás].
  - Then a **PDF or XML** file appears in the "Letöltés" column after minutes, sometimes hours. Requests from the last 30 days stay listed.
  - **Copies of filed returns:** eBEV Szolgáltatások › Bevallás (dokumentum) lekérdezés › Beküldött dokumentumok.
  - Source: [NAV: ÁNYK - eBEV GYIK](https://nav.gov.hu/ugyfeliranytu/valaszol-a-nav/anyk_ebev)
- **eBEV and ONYA document lists:**
  - eBEV "Beküldött dokumentumok" lists returns filed through any channel, and the download needs ÁNYK to open.
  - **ONYA's "Dokumentumok" shows only documents filed through ONYA**, not ÁNYK filings.
  - ÜPO's missing-returns check works only if the adónaptár is configured, and covers a fixed list of forms. The list shown is an older one (21xx/22xx, including 2258 and 2265).
  - Source: [riport.app (Számlázz.hu) Quickipedia](https://quickipedia.riport.app/hc/hu/articles/360022091760-Hogyan-tudom-ellen%C5%91rizni-hogy-milyen-dokumentumok-bevall%C3%A1sok-ker%C3%BCltek-bek%C3%BCld%C3%A9sre-a-NAV-fel%C3%A9)
- **Who gets the eBEV receipt when an accountant files:**
  - Since 2019 standard practice is for the meghatalmazott to file from **their own** tárhely. An EV accountant uses their own KÜNY tárhely; an office employee uses the office's Cégkapu. — [NAV: Cégkapu GYIK](https://nav.gov.hu/ugyfeliranytu/valaszol-a-nav/cegkapu)
  - Secondary reports say NAV changed eBEV receipt delivery for data-protection reasons, so that **only the submitter receives the acceptance receipt** (in the tárhely used for submission). This contradicts an older statement on the NAV Cégkapu page that all authorised representatives get it. — [Adópraxis: Változott az eBEV-nyugták kézbesítése](https://adopraxis.hu/cikk/valtozott-az-ebev-nyugtak-kezbesitese) (not opened; via search summary)
  - A receipt only proves transmission. Processing errors arrive later as a separate NAV notice ("Értesítés - Intézkedés"). — [KapuSegéd tudástár: Bevallások lista](https://kapuseged.hu/tudastar/bevallasok/bevallasok-lista/)
- **NAV M2M "Adózói adatok lekérdezése" API (spec 1.5):**
  - Operations: `OsszesitettAdoszamla`, `TetelesAdoszamla`, `KoztartozasEgyenleg`, **`HianyzoBevallas`** ("returns the missing-return data of a represented taxpayer for the representative"), `KoztartozasMentesseg`.
  - Rights: UJEGYKE adószámla rights (D/1, E/7, E/7.b).
  - Source: [M2M adózói adatok lekérdezése 1.5](https://github.com/nav-gov-hu/M2M/tree/master/docs/spec)
  - An EV can register an M2M client in ÜPO. — [M2M wiki](https://github.com/nav-gov-hu/M2M/wiki/K%C3%A9rd%C3%A9sek-%C3%A9s-v%C3%A1laszok)
- **KapuSegéd (commercial, accountant-oriented):**
  - Downloads tárhely messages several times a day.
  - Gets the **NAV adófolyószámla through "a NAV hivatalos M2M kapcsolatán"**, with statements "bármely napra, PDF-ben, XLSX-ben és XML-ben".
  - Flags **missing and erroneous returns from ÜPO data**, links filed returns with the acceptance receipt, and offers return PDF/XKR downloads.
  - Has a REST API (API key, OpenAPI YAML/JSON) covering taxpayers, tárhely messages, returns, adófolyószámla and payment obligations.
  - Setup: you connect your Ügyfélkapu(s) and set up the NAV M2M connection.
  - Has an "adózó" (taxpayer) role. Some return types, such as a private person's SZJA, have no XKR, only PDF.
  - Sources: [kapuseged.hu](https://kapuseged.hu/); [KapuSegéd API-leírás](https://kapuseged.hu/api-leiras/); [KapuSegéd: bevallás és nyugta letöltése](https://kapuseged.hu/tudastar/bevallasok/bevallas-es-elfogado-nyugta-letoltese/)
- **eÁFA M2M:** `queryDeclarationList` lists **"eÁfa M2M-en beküldött bevallások"** only (35-day window on taxpointDate). `queryDeclarationData` downloads the BEVFELD XML "uploaded by the user". So it can't see returns an accountant filed through ÁNYK or the eÁFA web UI. — [eÁFA M2M spec 2.4](https://github.com/nav-gov-hu/eVAT/tree/master/docs/spec)

**NAV Online Számla: a separate, read-only technical user**
- **Multiple users:** "Az adózó tetszőlegesen megválaszthatja, hogy … hány technikai felhasználót igényel". Each technical user gets its own signing and exchange keys, and the primary user decides per technical user whether it may query invoice data. — [Online Számla spec v3.0 (2026.12.14)](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu)
- **Who counts as primary user:** "az adózó maga vagy törvényes képviselője vagy állandó meghatalmazottja", so the EV can act as primary user themselves even if the accountant also is one. — [eÁFA M2M spec 2.4, definitions](https://github.com/nav-gov-hu/eVAT/tree/master/docs/spec)
- **Read-only setup:** create the user with "számlák lekérdezése" only. `tokenExchange` (needed only for *submitting* invoices) requires "Számlák kezelése", which pure queries don't need. — [eFi.blog (2026)](https://fns.pappito.com/2026/04/30/belfoldi-szamlak-a-nav-tol/); [pzs/nav-online-invoice](https://github.com/pzs/nav-online-invoice)
- **Rate limit headroom:** 60 req/s per technical user, so two users don't share a quota. — [spec v3.0 §1.6.11](https://github.com/nav-gov-hu/Online-Invoice/tree/master/docs/API%20docs/hu)
- **Avoid eÁFA M2M credentials in shadow mode:** a technical user granted eÁFA M2M access is a full-rights user that "can also file the return". — [eÁFA M2M spec 2.4](https://github.com/nav-gov-hu/eVAT/tree/master/docs/spec)

**Bank data: PDF statements vs CSV/structured exports vs open banking**
- **Formats Hungarian accounting software imports:** Novitax lists OTP-specific exports (a "traditional OTP" CSV/DAT/CTR/CAM format, OTP XML statement, signed OTP Direkt XML) and the Electra text format (.STM) for OTP, Commerzbank, Erste, K&H, MKB. — [Novitax: elektronikus bankkivonat import/export](https://tudastar.novitax.hu/elektronikus-bankkivonat-import-es-export-lehetosegek/)
- **Older workaround:** for OTP Direkt, export account history to Excel, then save as CSV. — [IMA ERP wiki: Bank](https://wiki.imaerp.hu/index.php?title=Bank)
- **No Hungarian PDF parser found:** generic parsers exist, such as config-driven `transtractor-lib` and `pdf_statement_reader`, which uses pikepdf to decrypt password-protected PDFs. — [transtractor-lib](https://github.com/HenryNebula/transtractor-lib); [pdf_statement_reader](https://github.com/marlanperumal/pdf_statement_reader)
- **Open banking:** Enable Banking covers OTP, K&H, Erste, MBH, Raiffeisen and others, many in beta, with 180-day consent. See section 5. — [BankMCP / Enable Banking HU list](https://bankmcp.dk/banks/hu/)

**Google Drive access to the shared folder**
- **Listing the folder:** use `files.list` with query `'<folderId>' in parents and trashed = false`. Also available: `modifiedTime > '…'` for incremental sync, and `sharedWithMe`. — [Google Drive API: Search for files](https://developers.google.com/workspace/drive/api/guides/search-files)
- **Scopes:** `drive.file` (non-sensitive) only covers files the app created, or files the user opened or shared with the app through the Picker. Reading an existing shared folder therefore needs a broader read scope such as `drive.readonly`. Public apps using sensitive or restricted scopes must complete verification. — [Google Drive API: Choose scopes](https://developers.google.com/workspace/drive/api/guides/about-auth)
- **7-day token expiry:** an OAuth app with External user type in **"Testing"** status gets refresh tokens that **expire after 7 days** (except for basic profile scopes). Publish the app ("In production"), even unverified for personal use, to avoid scheduled jobs breaking weekly. — [Google: Using OAuth 2.0 (refresh token expiration)](https://developers.google.com/identity/protocols/oauth2) (read via search summary; the page rendered in another locale)

**MNB rates for USD as well as EUR**
- `GetExchangeRates(startDate, endDate, currencyNames)` takes a **comma-separated** list, e.g. `EUR,USD`. Rates exist only for banking days, so query a window back and take the latest rate on or before the date. Some currencies are quoted per 100 units, though USD and EUR are per 1. — [MNB web service documentation (PDF)](https://www.mnb.hu/letoltes/documentation-on-the-mnb-s-web-service-on-current-and-historic-exchange-rates.pdf); [itslorant/mnb-exchange-rates](https://github.com/itslorant/mnb-exchange-rates)

### Inferences

**Read-only credential set for shadow mode** (nothing that can file):
- Billingo **read-only** API key (see section 2).
- A **new** Online Számla technical user owned by the EV, with query permission only, created alongside the accountant's.
- Google Drive: either OAuth with `drive.readonly` and a published consent screen, or a Google Cloud service account that the folder is shared with as Viewer. Sharing with a service account wasn't verified in a source here.
- Bank: CSV/XLS or XML export from netbank, or Enable Banking AIS. Prefer these over PDF parsing, and keep the PDF only as the audit document the accountant uses.
- NAV records:
  - **Manual monthly download** of the ÜPO/eBEV itemised adószámla (**XML** where offered, otherwise XLS/PDF) and of the filed 2665/2658 (PDF or XKR).
  - Later, if self-query is possible, the M2M `TetelesAdoszamla`/`HianyzoBevallas` operations.
  - KapuSegéd is a paid shortcut that already wraps M2M and ÜPO. It means giving a third party Ügyfélkapu-level access, which is a material trust decision.

**What to compare.** Per month for the 2665, per quarter for the 2658, three-way: own computation ↔ accountant's filed return ↔ NAV tax account.

1. **ÁFA, monthly:**
   - Output VAT on domestic sales (OUTBOUND, normal rates).
   - **EU B2B sales base** (out-of-scope/`EUFAD37`-type invoices; no Hungarian VAT, but they feed the return and the EU recapitulative statement, if that applies).
   - Input VAT from domestic purchases (INBOUND).
   - **Reverse-charge bases for EU/third-country services** (USD/EUR SaaS invoices × MNB rate): self-assessed output VAT and the matching deductible input VAT.
   - Net VAT payable or reclaimable.
   - Compare each figure with the filed 2665 (PDF/XKR) and with the ÁFA adónem assessment on the tételes adószámla for that period.
2. **Payments:** outgoing bank transfers to NAV accounts (from the bank export) vs credits (jóváírás) on the tételes adószámla, by tax type and date.
3. **2658, quarterly, per month:**
   - Cash-basis revenue: invoices paid in the month (payment dates from Billingo payments and the bank export).
   - Income after the költséghányad.
   - The TB-járulék base and szocho base, and the resulting amounts.
   - Compare with the filed 2658 and with ÜPO "Járulék adatok" and the adószámla assessments.
   - The legal rules for these bases are covered in the other researchers' notes.
4. **Invoice completeness:**
   - Billingo documents ↔ NAV OUTBOUND (every issued invoice reported).
   - Drive PDFs ↔ NAV INBOUND ∪ EU invoices: every incoming invoice in Drive is either in NAV INBOUND or is a non-HU supplier invoice.
   - Every NAV INBOUND invoice has a PDF in Drive.

**Detecting missing filings:**
- Keep a due-date calendar per form: 2665 monthly; 2658 quarterly, e.g. Q4 2026 due 2027-01-12 per [Zappla](https://zappla.hu/tudastar/anyk-kivezetese-onya-egyeni-vallalkozo).
- After each due date plus a grace period, check that (a) a return for the period appears in the ÜPO/eBEV submitted list, and (b) an assessment for that period and tax type appears on the tételes adószámla.
- Also check the ÜPO missing-returns view, which needs the adónaptár set up correctly, and any "Értesítés - Intézkedés" or missing-return notice in the EV's own tárhely.
- The June and October 2026 missing-ÁFA notices are exactly the case this check should catch. Retro-check them by downloading the tételes adószámla for 2026 and listing which months have no ÁFA assessment. The cause could be late filing, a wrong period, a frequency mismatch, or filing under the wrong tax number. Find out from the notice text and the accountant before attributing it.

**Shadow-mode outputs:** a monthly diff report, flagged when a difference exceeds a tolerance (e.g. ±1 000 Ft for rounding, exact match on counts), plus a list of unexplained items to raise with the accountant. Nothing is submitted.

### Gaps
- **Self-query not confirmed:** whether an EV can call the M2M `TetelesAdoszamla`/`HianyzoBevallas` operations **on themselves**, without a representative relationship. The spec text frames every operation as representative→represented. KapuSegéd's use of M2M shows the API works for representatives, but not for self-queries.
- **"ÜCC":** I found no NAV system by this name. It most likely means ÜPO (NAV Ügyfélportál), which is what this section covers.
- **Whether the EV gets the acceptance receipt:** I couldn't confirm whether the EV (as opposed to the accountant) receives the eBEV acceptance receipt in their own KÜNY tárhely for returns the accountant files today. Sources conflict, and the main one is from ~2019.
- **No API found for the tárhely (KÜNY/Cégkapu) or for the eÁFA web UI.** Tárhely access appears to be portal-only, with third parties automating the portal. I didn't verify how KapuSegéd reads the tárhely.
- **Machine-readability of the files:** I didn't verify the exact structure of the ÜPO adószámla XML/XLS export, or whether the XKR return files are easily machine-parseable.
- **eÁFA web UI for the taxpayer:** I didn't verify what a taxpayer logging into the eÁFA web UI themselves sees of returns their accountant filed through ÁNYK, for example the kiajánlott return and its differences.
- **Bank formats:** each bank's current business-netbank export formats (CSV/XLS/camt.053/MT940) weren't confirmed. The user's specific bank wasn't identified.
