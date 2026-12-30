# NAV manual-filing import formats (2665/2765 ÁFA + A60, 2658/2758, HIPAK, SZJA)

Research date: 2026-12-27. Every fact links a source with its version and date where the source gives one.
**UNVERIFIED** marks anything not confirmed in an official NAV document.
Templates were downloaded and read as text only, never run.

## Feasibility verdict

| Form | Generate importable XML from official field IDs? | Why |
| --- | --- | --- |
| **2665 ÁFA (2026 periods)** | **Yes** | NAV publishes an official field-ID spreadsheet (`2665 mezőazonosítók.xlsx`, 2026.01.01, 2379 IDs). Every ID also appears in the template `NAV_2665_2_0.tem.enyk`. The ÁNYK XML format is officially documented and allows XML built by your own program (spec v6.7, §2). |
| **2765 ÁFA (2027 periods)** | **Yes for the draft; it must be revalidated when the final version ships.** And **eÁFA is the better long-term path.** | NAV published a 2765 draft field-ID xlsx on 2026.12.02 and reserves the right to change it. 1871 of its 1937 IDs are identical to 2665, including all core rows. eÁFA becomes mandatory for all VAT filers from 2028-01-01, and ÁNYK submission ends 2028-06-30. eÁFA's own web "XML Analitika feltöltése" accepts an M2M-schema XML uploaded by hand in a browser, and NAV treats that as M2M mode. |
| **A60 (26A60)** | **Partly** | The ÁNYK template exists (26A60 v3.0). Its field IDs come only from the template: NAV publishes no xlsx for it, and its pages are dynamic. The eÁFA M2M schema includes A60 (`declarationSchema` = `VAT_DECLARATION` \| `A60`; `statementData.xsd`). Whether the eÁFA **web** XML upload accepts A60 is UNVERIFIED. |
| **2658 járulék** | **Partly** | The ÁNYK template exists (2658 v3.0) and ONYA supports the form. NAV publishes **no field-ID xlsx**, so IDs must be taken from the template. Some fields use plain numeric IDs (for example `26613`) instead of the `LLDDDDB…` pattern. The monthly sheets EV-01/02/03 are dynamic (`0CXXXX…`). Doable, but the mapping has to be hand-curated. |
| **HIPAK (26HIPAK)** | **Partly** | The ÁNYK template exists (26HIPAK v10.0, **10 versions during 2026**) and ONYA supports the form. There is no xlsx. Main-page (`Főlap`) fields carry no row labels in the template, so they must be mapped by hand against the printed form. |
| **SZJA (2553 → 2653)** | **Partly; e-SZJA web pre-fill plus manual entry is the realistic path** | e-SZJA has "Adatbetöltés" (load from XML), but its format isn't documented. The 2653 template (2026 tax year) is not published yet. Row numbers change every year. |

**Bottom line:** for 2665/2765 the import path is well supported. For 2658, HIPAK, A60 and SZJA it is technically possible, but field IDs must come from the template files, with no published reference table to check them against. Plan VAT on eÁFA XML upload; ÁNYK XML has an end date.

## Open risks

1. **ÁNYK sunset.** ÁNYK submissions are accepted until 2028-06-30, and NAV won't accept returns for 2028 tax periods via ÁNYK. eÁFA is mandatory from 2027-07-01 for the largest monthly filers and from 2028-01-01 for every other VAT filer. Source: NAV news "Több idő az ÁNYK-átállásra", 2026-12-11, https://nav.gov.hu/sajtoszoba/hirek/Tobb_ido_az_ANYK-atallasra
2. **The new ONYA-XML import format is not the old ÁNYK XML.** NAV lists "ONYA-XML import" as a migration path and is publishing new per-form XSD files (from 2026-06) and XPath files (from 2026-07). The NAV M2M 4.0 bizonylat API went live on 2026-07-31. Source: NAV "ÁNYK-átállás" page, https://nav.gov.hu/fooldal-elemei/fooldali-csempek/anyk-atallas- . Whether ONYA's "Adatbetöltés" accepts the old `nyomtatvanyok` (eazon) XML, the new per-form XSD, or both is **UNVERIFIED**. NAV's ONYA guides only say "XML". Third-party GitHub repos (for example `bogumil-gh/NAV_F10X`, unofficial) show the new layout: `NAV_<form>.xsd`, `_nyomtatvanyinfo.xml`, `_xpath.xml`.
3. **Template churn.** Field IDs can be inserted or renamed in a new template version. The spec itself warns that later-inserted fields may not follow the row/column pattern (spec v6.7 §2.2.4.1). Examples: 26HIPAK went through v1.0 to v10.0 within 2026, and 2665 v2.0 (2026.08.26) renamed rows 41/45 on 01-02. 2765 drops pages 07 and 08 compared with 2665 (draft). Re-diff the IDs whenever a new version ships.
4. **Calculated fields.** The ÁNYK XML must contain every filled field, **including calculated ones** (spec §2), so the app must reproduce NAV's arithmetic. Whether ÁNYK/ONYA recalculate on load or only flag mismatches when you run "Ellenőrzés" is UNVERIFIED (see Q3).
5. **No explicit licence on field IDs.** NAV's site footer only says: "A honlapon szereplő információk változatlan tartalommal és formában szabadon terjeszthetők… szerzői jogvédelem alatt állnak." That is, the information may be freely redistributed unchanged, but the site is under copyright. Using IDs as interoperability identifiers looks low-risk, but I found no statement that covers it, so treat licensing as UNVERIFIED. Don't redistribute NAV's files; ship only the mapping.
6. **The receipt number and notification e-mail format (Q6) is undocumented.** Auto-linking a filing to NAV's confirmation can't rest on an official spec.

---

## Q1. ÁNYK / ONYA XML import format

**ÁNYK XML (official).** Source: "NAV nyomtatványok xml szerkezete" v6.7, file dated 2013.05.13,
https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvany_apeh%2Fkeretprogramok%2Fld_abevjava%2FNAV_nyomtatvanyok_XML_szerkezete_2013.05.13_ .
NAV also publishes the same XSD (v6.6) as `src/schemas/hu/gov/nav/abev/nyomtatvanyok.xsd` in https://github.com/nav-gov-hu/eVAT .

- Encoding: `windows-1250` or `UTF-8`. Namespace: `http://www.apeh.hu/abev/nyomtatvanyok/2005/01`.
- Structure (elements must follow schema order):
  ```xml
  <nyomtatvanyok xmlns="http://www.apeh.hu/abev/nyomtatvanyok/2005/01">
    <!-- optional <csomaginformacio>; <abev> is written by ÁNYK only, never in user-built files -->
    <nyomtatvany>
      <nyomtatvanyinformacio>
        <nyomtatvanyazonosito>2665A</nyomtatvanyazonosito>   <!-- max 30 -->
        <!-- optional <nyomtatvanyverzio> (max 5), ÁNYK fills it -->
        <adozo><nev>…</nev><adoszam>12345678</adoszam><adoazonosito>…</adoazonosito></adozo> <!-- at least one; adoszam 8 or 11 digits, adoazonosito 10 -->
        <!-- choice: <munkavallalo> | <albizonylatazonositas> -->
        <idoszak><tol>20260101</tol><ig>20260331</ig></idoszak>  <!-- optional, YYYYMMDD -->
      </nyomtatvanyinformacio>
      <mezok>
        <mezo eazon="0B0001C0007BA">1000000</mezo>
      </mezok>
    </nyomtatvany>
    <!-- batch (kötegelt) forms: one <nyomtatvany> per part, e.g. 2665A + 2665M per partner -->
  </nyomtatvanyok>
  ```
- Fields marked "H" (filled in by the tax office) are ignored. Every filled field, including calculated ones, must be present.
- Spec §2 says the file may be generated by program "from the user's own data source", with the form filler used only to check it. This is the official basis for generating these files.
- **eazon format** (§2.2.4.1): 11 characters `LLDDDDBMMMT` for non-table fields; 13 characters `LLDDDDBSSSSOT` for table fields.
  - `LL` page (`0A` = first page); `DDDD` dynamic page number (`0001` for static pages; templates show `XXXX`, which you replace with the page's sequence number).
  - `B` block, `SSSS` row, `O` column letter, `T` = `A` (normal) or `H` (office-filled).
  - On 2665 the `SSSS` equals the printed row number, including rows 110–114 inserted later.
- Ways to get the IDs from ÁNYK: print with "Közös azonosító nyomtatása"; Szerviz → Fejlesztőknek → "Mező definiciós file (.csv) létrehozása"; "Teszt XML file készítése". Same spec.

**ONYA (official guides, undated PDFs, fetched 2026-12-27):**
- Single form: open the form, then "További funkciók" → "Adatbetöltés" (load). Loaded XML data overwrites what's on the form, except that when you're logged in with identification, the pre-filled taxpayer identity data stays. You can edit after loading, and "Ellenőrzés" flags errors. https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek_egyeb%2Fonya-segedletek%2Fonline-nyomtatvanykitolto-alkalmazas--adatkimentes-es-adatbetoltes-mukodesenek-bemutatasa
- Bulk: "Csoportos műveletek" → Import, for "ügyviteli vagy egyéb rendszerben előállított" (business-system-generated) XML files. Each item gets a success or failure reason. It fails on an invalid document, missing authorization for the form, or missing authorization for the taxpayer. The imported document's history ("Események") records that it came from import. There are separate Ellenőrzés and Beadás (submit) packages. Submission is blocked on serious errors, and you choose whether non-serious errors block. https://nav.gov.hu/pfile/file?path=/nyomtatvanyok/letoltesek_egyeb/onya-segedletek/online-nyomtatvanykitolto-alkalmazas--csoportos-muveletek
- **Exact XML schema ONYA accepts: UNVERIFIED** (see Open risk 2). Cheapest way to settle it: fill one form in ONYA, run "Adatkimentés" (save), and compare the saved XML with the ÁNYK format.

**ONYA availability** (NAV form pages carry an `onyaLink`): 2658 = yes, 26HIPAK = yes, 2665 = no, 26A60 = no (checked 2026-12-27).

## Q2. Field IDs from templates, example rows, versions, 27xx publication

Published versions (NAV ÁNYK catalogue https://nav.gov.hu/api/declarationForms/anyk plus the form pages, checked 2026-12-27):

| Form | Template | Program dates | Field-ID xlsx? |
| --- | --- | --- | --- |
| 2665 | `NAV_2665_2_0.tem.enyk`; 2665A doc 0.17, 2665M doc 0.10 | v1.0 2026.01.01, v2.0 2026.08.26 | **Yes**: https://nav.gov.hu/pfile/file?path=/nyomtatvanyok/letoltesek/nyomtatvanykitolto_programok/nyomtatvanykitolto_programok_nav/2665/2665_mezoazonositok.xlsx1 (2026.01.01; columns Nyomtatvány, Adóazon, Adattípus, Max_hossz, Lap, Sor, Oszlop, Dinamikus, EAzon) |
| 2658 | `NAV_2658_3_0.tem.enyk` | v1.0 2026-01-28, v3.0 2026-11-19 | No |
| 26A60 | `NAV_26A60_3_0.tem.enyk` | v1.0 2025-12-31, v2.0 2026-04-28, v3.0 2026-09-01 | No |
| 26HIPAK | `NAV_26HIPAK_10_0.tem.enyk` (parts 26HIPAKA + 26HIPAKM) | v1.0 2026-01-27 … v10.0 2026-12-08 | No |
| 2553 (SZJA 2025) | `NAV_2553_9_0.tem.enyk` | v9.0 (catalogue) | No |

Download pattern: page `https://nav.gov.hu/nyomtatvanyok/letoltesek/nyomtatvanykitolto_programok/nyomtatvanykitolto_programok_nav/<FORM>`; template JAR `https://nav.gov.hu/pfile/programFile?path=/nyomtatvanyok/letoltesek/nyomtatvanykitolto_programok/nyomtatvanykitolto_programok_nav/<FORM>/nav_<form>`.
The `.tem.enyk` inside (`application/nyomtatvanyok/`) is plain windows-1250 XML: `<META fid=… vid=…>` holds field id and internal variable name, and `<GUIITEM type="data" fid=… prompt=…>` holds the layout and labels. You can read it without running anything.

**2665 examples**, verified against the xlsx, the template and the 2665A form image (2026.08.26). All are 2665A, column B = adó alapja (tax base), C = adó (tax):

| eazon | Meaning |
| --- | --- |
| `0A0001E001A` | Taxpayer adószám (main page) |
| `0A0001F001A` / `0A0001F002A` | Return period start / end |
| `0A0001F005A` / `0A0001F006A` | Bevallás jellege / gyakorisága (return type / frequency) |
| `0B0001C0005BA` / `…0005CA` | 01-01 row 05: 5% sales, base / tax |
| `0B0001C0007BA` / `…0007CA` | Row 07: 27% sales, base / tax |
| `0B0001C0018BA` / `…0018CA` | Row 18: EU service received, reverse charge (Áfa tv. 37.§) |
| `0B0001C0036BA` / `…0036CA` | Row 36: total payable |
| `0D0001C0076BA` / `…0076CA` | 01-03 row 76: total deductible |
| `0D0001D0082BA`–`0D0001D0086BA` | 01-03 rows 82–86: balance and payable/reclaimable block |
| `0BXXXXC0001AA` | 2665M page 02 (dynamic; replace `XXXX` with the page sequence number) |

**2658 examples** from template v3.0. There are no row numbers on the main page; meanings come from META `vid`. EV-01, EV-02 and EV-03 are the 1st, 2nd and 3rd month of the quarter; each is dynamic, up to 99 pages:

| eazon | Meaning |
| --- | --- |
| `0A0001C001A` / `0A0001C002A` | adószám / adóazonosító jel |
| `0A0001D001A` / `0A0001D002A` | Return period from / to |
| `0A0001D003A` / `0A0001D004A` | bev_jelleg / bev_típus (return type) |
| `0CXXXXB004A` / `0CXXXXB005A` | EV-01: insured period from / to |
| `0CXXXXB007A` | EV-01: foglalkoztatás minősége (employment type code) |
| `0CXXXXD0001CA` | EV-01 row 1: szocho (social contribution tax) base |
| `0CXXXXD0002CA` | EV-01 row 2: szocho 13% |
| `0CXXXXD0005CA` | EV-01 row 5: szocho payable |
| `0CXXXXE0035CA` / `0CXXXXE0036CA` / `0CXXXXE0038CA` | EV-01 rows 35 / 36 / 38: TB-járulék (social security contribution) base / 18.5% / payable |
| `0DXXXX…`, `0EXXXX…` | Same rows on EV-02 and EV-03 |

Caveat: 2658 also uses numeric non-eazon IDs (`26613`, `26635`, …) for some fields; whether they belong in the XML is UNVERIFIED.

**26HIPAK examples** (v10.0): `0D0001E0021BA` (EGY sheet row 21, simplified tax base under Htv. 39/A.§), `0E0001E0031BA` (OS sheet row 31, same), `0F0001C0001BA` (01-01 row 1, net turnover). Main page `0A0001D001A`/`D002A` (period dates, date type). Main-page `C`/`D` blocks have no row labels in the template.

**27xx publication** (checked 2026-12-27):
- **2765: draft published.** "Tájékoztató a 2765 számú áfabevallás adatszerkezetéről", 2026.12.02, says NAV reserves the right to change it. Files: `2765A_TERVEZET.pdf`, `2765M_TERVEZET.pdf`, `2765_mezőazonosítók.xlsx` (1937 IDs). https://nav.gov.hu/nyomtatvanyok/letoltesek_egyeb/nyomtatvanytervezetek/2765-szamu-bevallas-tervezete
  - Compared with 2665: 1871 IDs are shared, 508 exist only in 2665 and 66 only in 2765.
  - All the 2665 examples above are present and unchanged.
  - 2765 has no pages 07 or 08.
- **2758, 27A60, 27HIPAK, 2653: not published.** The NAV form pages return "A keresett oldal nem található" (page not found), and the only drafts listed are 2708 and 2765. https://nav.gov.hu/nyomtatvanyok/letoltesek_egyeb/nyomtatvanytervezetek

## Q3. Official NAV statement on XML import, checks after import, licence

- **Generating the XML yourself is officially sanctioned**: ÁNYK XML spec v6.7, §2 (link in Q1).
- **ONYA**: "ügyviteli vagy egyéb rendszerben előállított dokumentumokat az ONYA-ba importálni" (import documents produced in business or other systems into ONYA), from the Csoportos műveletek guide. Checks: an import fails on invalid documents or missing authorization. "Ellenőrzés" can be run singly or in bulk. Submission runs the check and blocks on serious errors; you choose whether non-serious errors block. (Same guide.)
- **ÁNYK**: the spec says files must contain all calculated fields, and the `abev` block (error count, hash) is written by ÁNYK itself. Whether ÁNYK recalculates on import or only reports discrepancies during "Ellenőrzés" is **UNVERIFIED**.
- **eÁFA XML upload**: technical pre-check, then business validation, then a BEVFELD draft. ERROR-level results block submission (see Q4).
- **Licence**: no specific licence on field IDs found. The site footer is the only statement (Open risk 5).

## Q4. eÁFA web: pre-fill, items that aren't pre-filled, file import

Sources:
- eÁFA "Webes felület felhasználói kézikönyv" (web user manual) v1.9, 2026.07.06; listed as updated 2026.07.10 at https://eafa.nav.gov.hu/dokumentaciok
- "eÁFA-rendszer – XML Analitika feltöltése", updated 2026.10.14: https://eafa.nav.gov.hu/rest/cms/api/uploads/eAFA_XML_analitika_feltoltese_pdf_95f05c4dce.pdf

**Pre-filled sources (manual §1):**
- Online Számla invoice data
- OPG/ePG receipts (nyugta)
- Customs resolutions for imports from third countries (vámhatározat)
- OSA/OSZ, pénzforgalmi adatok (payment data), eVÁM

**Items you add by hand** under the Bizonylatlista's "Egyéb" documents (manual §5.6.4):
- Documents you record yourself, including incoming invoices and corrections to them
- "Eltérés az adatszolgáltatástól": overriding a reported invoice
- Receipt summaries (nyugta-összesítő) and manual replacement of missing receipt reporting (§5.6.5.5)
- Tax-code changes on any item (supplementary-sheet data is asked for when the chosen code needs it)

**Likely gaps for a sole trader** (inference from the source list; UNVERIFIED as a complete list):
- Purchases from foreign suppliers that aren't in Online Számla, such as reverse-charge EU services (row 18 on 2665)
- Non-invoice items
These must be added as "Egyéb" documents or included in an uploaded XML.

**XML upload:**
- Available since 2025-12-01. Where: "Kimutatások és bevallások" → period card → "XML Analitika feltöltése".
- Schema: the eÁFA M2M XSD (`earData.xsd` VatDeclarationData), carrying declarationInfo, statements, per-document vatAnalytics (including RECEIPT), declarationSummary, sheetList and attachments.
- Packaging: SHA3-512 hash (uppercase hex) computed before compression; ZIP split into `.001…` parts, at most 12 × 10 MB.
- Validation: pre-check, then business validation, then a draft. ERROR blocks submission. Only the primary user can submit.
- Versions and corrections: `<version>` goes up by 1 after each withdrawal. Self-revision via "XML Analitika önellenőrzése" with `<declarationReferenceId>`.
- Legal status: counts as M2M mode under Áfa tv. 184.§(2)c.
- Schemas and spec v2.4: https://github.com/nav-gov-hu/eVAT
- Optional NAV Excel→XML converter: https://github.com/nav-gov-hu/eVAT-Tool (news 2026-07-21). NAV says any XSD-conformant generator is fine.
- "XML Analitika letöltése" exports a period's data as XML (manual §7.9), which is useful for round-trip testing.

## Q5. e-SZJA for átalányadózó EV

Source: e-SZJA felhasználói dokumentáció (user documentation), https://eszja.nav.gov.hu/help/eSZJA_felhasznaloi_dokumentacio.pdf (no version or date in the text; fetched 2026-12-27).

- The online filler has **"Adatbetöltés"** ("A felhasználónak lehetősége van az adóbevallását XML formátumból betölteni": you can load your return from XML) and "Adatkimentés" (§8). The format isn't specified. It is probably the ÁNYK `nyomtatvanyok` XML of the SZJA form, but that is **UNVERIFIED**. Test it by saving with Adatkimentés first.
- Filing paths offered: accept or modify NAV's draft, or file with the ÁNYK package (§3.3).
- The latest published SZJA template is **2553 v9.0** (tax year 2025, page `25SZJA`). **2653 (tax year 2026) is not yet published**, and NAV's 2026 page returns 404.
- In 2553 the **átalányadó (flat-rate) data is on sheet 13-06, not 13-13** (template v9.0). 13-01 … 13-08 are the business-income sheets.
  - Row 115 "Az átalányadó alapjába beszámító bevétel" (income counted toward the flat-rate tax base): `0Y0001C0115BA`/`CA`/`DA`
  - Row 116 "Az átalányban megállapított adóköteles jövedelem" (taxable income set at the flat rate): `0Y0001C0116CA`/`DA`
  - Row 118 (closing EV): `0Y0001C0118CA`/`DA`
  - Rows 120 onward are information rows.
  - Main-page summary: A sheet row 15 "egyéni vállalkozó átalányadózás szerint megállapított jövedelme" (EV income determined under the flat-rate regime): `0B0001C0015DA`
  - 13-01 row 9/10 (opt in to / out of flat-rate for next year): `0T0001F0009AA`, `0T0001G0010AA`
- Sheet and row numbering for 2653 must be re-checked when NAV publishes it (expected early 2027; UNVERIFIED).

## Q6. Érkeztetési szám format and NAV confirmation e-mail

- **Not found in any official NAV source** I could reach. The ÁNYK XML spec, the eÁFA M2M spec 2.4, the eÁFA manual, the ONYA guides and the e-SZJA docs don't define the érkeztetési szám (filing receipt number) format.
  - e-SZJA shows "érkeztetési szám és iktatószám" (receipt and registry number) on declarations (§7.4), with no format.
  - eÁFA M2M identifies a filing by `declarationUploadId` (pattern `[+a-zA-Z0-9_]{1,30}`) and `declarationProcessingId`, and eBEV acceptance is shown as `ebevStatus` = `EBEV_READY` (spec 2.4, pp. 181–184).
- **E-mail:** eÁFA sends e-mails only for opt-in topics (deadline the day before, change of filing frequency, return awaiting approval, late document for a closed period) to the contact address (manual §9.2). Official receipts go to the KAÜ értesítési tárhely (notification inbox); the user is told about them by e-mail.
- **The sender domain and subject line are UNVERIFIED.** The only public mentions are phishing warnings quoting *spoofed* senders (for example `ertesites@tarhely.gov.hu`, `ertesites@kozpontirendszer.gov.hu`; NKI, https://nki.gov.hu/figyelmeztetesek/tajekoztatas/tajekoztatas-karos-programot-tartalmazo-csalo-e-mailekrol-2/ ), which can't be used as a spec. Official notices never carry attachments; the documents sit in the tárhely.
- **Recommendation:** don't auto-link on e-mail headers. Let the user paste or enter the érkeztetési szám, or parse the KR/receipt PDF downloaded from the tárhely. If an e-mail matcher is still wanted, build it from a real notification in the user's own mailbox and treat the result as a heuristic.
