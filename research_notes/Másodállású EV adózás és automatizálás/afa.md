# Hungarian VAT (ÁFA) obligations for a small VAT-registered (áfakörös) sole trader with domestic + EU/non-EU transactions — 2026 and 2027

Profile assumed throughout: Hungarian egyéni vállalkozó (EV), second job (másodállású), átalányadózó for SZJA (40% költséghányad), VAT-registered under the general rules (NOT alanyi adómentes), 1–2 outgoing and 2–3 incoming invoices a month, some EU/non-EU partners, invoicing in Billingo. Research date: 2026-12-26.

Primary sources used (short names below):
- **NAV 14** = NAV info booklet "Hasznos tudnivalók kezdő áfaalanyoknak" (published 2026-01-22): https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak
- **NAV 24** = NAV info booklet "Bevallási, adófizetési információk" (published 2026-01-26): https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F24.-Bevallasi-adofizetesi-informaciok
- **2665 guide** = NAV kitöltési útmutató a 2665 jelű bevalláshoz (2026 VAT return): https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato
- **NAV 100** = NAV info booklet "Az egyéni vállalkozók átalányadózásának alapvető szabályai" (published 2026-01-14): https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2F2026%2F100.-az-egyeni-vallalkozok-atalanyadozasanak-alapveto-szabalyai-2026.-01.-14
- **Áfa tv.** = 2007. évi CXXVII. törvény, current consolidated text on Jogtár (fetched 2026-12-26): https://net.jogtar.hu/jogszabaly?docid=a0700127.tv

---

## 1. VAT return (65-ös bevallás: 2665 for 2026, 2765 for 2027) — frequency, thresholds, deadlines, payment

### Takeaway
Frequency is set by law, not chosen: an EV that registered for VAT **without a predecessor (jogelőd nélkül)** is a **monthly (havi)** filer in the year of registration and the following calendar year; after that it depends on the "elszámolandó adó" of the second preceding year (≥ +1M HUF → monthly; < 250k HUF and ≤ 50M HUF sales and **no közösségi adószám** → annual; everyone else → quarterly). Because this taxpayer has EU transactions and therefore a közösségi adószám, **annual filing is excluded** — realistically monthly (if new) or quarterly. Return and payment are due on the **20th of the month after the period**; VAT is paid to NAV account **10032000-01076868** (adónem 104).

### Cited Findings
- New taxpayers: monthly return is required "az adóalanynak a bejelentkezés évének, valamint az azt követő évnek az általános forgalmi adó kötelezettségéről, feltéve, hogy jogelőd nélkül alakult." — [NAV 14, p. 28](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak) (legal basis cited there: Art. 2. számú melléklet I. B) 3. pont).
- Monthly also required if the second-preceding-year's elszámolandó adó (annualised) is **positive and ≥ 1 million HUF**. — [NAV 14, p. 28](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Annual return only if (a) second-preceding-year elszámolandó adó, regardless of sign, < 250,000 HUF, **and** (b) sales ex-VAT ≤ 50 million HUF, **and** (c) **no közösségi adószám**. — [NAV 14, p. 29](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Quarterly is the residual category (e.g., because the annual thresholds are exceeded or because a közösségi adószám was obtained). — [NAV 14, p. 29](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Reference year: in 2026 the 2024 data decide frequency, in 2027 the 2025 data (incl. self-revisions of that year). — [BDO, "Áfabevallás gyakorisága 2026-2027" (2026-10-17)](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/afabevallas-gyakorisaga-2026-2027-havi,-negyedeves-vagy-eves,-es-mikor-kell-valtani)
- In-year mandatory switch: quarterly→monthly when the year-to-date elszámolandó adó is positive and reaches 1M HUF; annual→quarterly when it reaches ±250k HUF, sales > 50M HUF, or **a közösségi adószám is obtained during the year** (the first quarterly return then covers 1 Jan → end of that quarter). — [BDO (citing NAV 24)](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/afabevallas-gyakorisaga-2026-2027-havi,-negyedeves-vagy-eves,-es-mikor-kell-valtani)
- More frequent filing can be requested from NAV (e.g., for refunds/investment). — [BDO](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/afabevallas-gyakorisaga-2026-2027-havi,-negyedeves-vagy-eves,-es-mikor-kell-valtani)
- Deadlines: monthly → 20th of the month after the month; quarterly → 20th of the month after the quarter; annual → 25 February of the following year. Positive tax must be paid by the same date; a negative balance can be reclaimed from that date. — [NAV 14, p. 27](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- If the deadline falls on a non-working day it moves to the next working day. — [2665 guide, §6](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato); e.g., the July-2027 period's deadline is 23 Aug 2027 because of non-working days — [alon.hu (2026-12)](https://www.alon.hu/orszagos-hirek/2026/12/atalakul-az-afabevallas-magyarorszagon-ket-fontos-hataridore-kell-figyelni) (seen in search snippet only).
- A return must be filed even when the balance is zero or negative. — [NAV 14, p. 29](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Form: the year-prefixed '65 form (2665 for 2026), marked as monthly/quarterly/annual; must be filed electronically. — [NAV 14, pp. 26–27](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Payment: "10032000-01076868 NAV Általános forgalmi adó bevételi számla, adónemkód 104"; amounts are rounded to thousand HUF; return amounts entered in thousand HUF. — [2665 guide, §6](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato). IBAN HU68 1003 2000 0107 6868 0000 0000 per NAV's account list valid from 1 Nov 2026 — [NAV számlaszám-jegyzék](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fszamlaszamok%2Fszamlaszamok%2Fadoztatasi-szamlaszamok-iban-szamlaszamok-es-adonemek-jegyzeke-pdf) (seen via search snippet).
- Refund thresholds: NAV pays out a negative balance only if it reaches 1M HUF (monthly), 250k HUF (quarterly) or 50k HUF (annual); otherwise it is carried forward. — [NAV 14, p. 26](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Domestic purchase invoices from which deduction is claimed must be listed (all of them, **no value threshold**) on the 2665M-02 (M lap) partner summaries when filing via ÁNYK; eÁFA filers are exempt from M lap. — [2665 guide, "Összesítő jelentés"](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato); [NAV 14, pp. 29–30](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- M-lap extra columns (actually deducted VAT by 5/18/27% and pro-rata) became voluntary from 30 Jul 2025 and were legislated to become mandatory from the period including 1 Jul 2026 (Act LXXXIII of 2025), but the Finance Ministry announced the government would propose that they not be applied in practice. — [ado.hu (updated 2026-06-29)](https://ado.hu/ado/uj-szintre-lep-az-afabevallasok-ellenorizhetosege-reszletesebb-adatokat-kerhet-a-nav-a-levonhato-afarol/); [2665 guide](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)

### Inferences
- With EU B2B services (which require a közösségi adószám, see §4), this taxpayer **cannot be an annual filer**. **A business that starts mid-year as a new taxpayer without a predecessor files monthly for its registration year and the following year; see §10 for the statutory text and the outlook after that.** Afterwards, with a tiny tax balance, it would normally become **quarterly** (the közösségi adószám blocks annual).
- Monthly cadence for a monthly filer in 2027: Jan-2027 return due 22 Feb 2027 (20 Feb is a Saturday), etc. Always check the NAV adónaptár for working-day shifts.
- The 2027 return form will be "2765" by NAV's year-prefix naming convention (2665 → 2026). I did not see the 2765 form or its guide published.

### Gaps
- Exact registration year of this taxpayer is unknown, so the 2026/2027 frequency can't be stated definitively.
- Whether the government's planned "do not apply" amendment for the stricter M-lap columns was actually enacted (possibly in Act LXXX of 2026) was not confirmed; only the PM announcement is sourced.
- I didn't verify the 2026 change on retroactive VAT registration (mandatory monthly returns for an uncovered period) mentioned by one secondary source.

---

## 2. eÁFA — NAV's pre-filled VAT return draft (status 2026/2027)

### Takeaway
eÁFA (eafa.nav.gov.hu) has been an **optional** filing channel since 2024. NAV builds a draft return from Online Számla data, online cash-register data and customs data, which the taxpayer must check, complete and approve. Under **Act LXXX of 2026** (promulgated 30 Nov 2026), eÁFA becomes **mandatory from 1 July 2027 only for the largest monthly filers** (notified by NAV by 15 Dec 2026), and **from the period including 1 Jan 2028 for practically every VAT taxpayer**, this EV included. **In 2027 this taxpayer can still choose ÁNYK (2765) or eÁFA.** Foreign invoices (Google/Meta/AWS etc.) are **not** in NAV's data and must be entered manually. Using eÁFA removes the M-lap obligation but **not** the A60 obligation.

### Cited Findings
- Channels: the '65 form (ÁNYK), or eÁFA either (a) on NAV's web interface, where the taxpayer supplements/modifies the data provided, declares the deduction right and approves the draft, or (b) via M2M. If several channels are used for the same period, the first submitted counts. — [NAV 14, p. 27](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak) (Áfa tv. 184. § (2), (6))
- "Az eÁfa rendszer használata nem váltja ki a 26A60-as összesítő nyilatkozat benyújtását" — the A60 must still be filed as a form. — [NAV 14, p. 27](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- eÁFA filers are exempt from the M-lap (belföldi összesítő jelentés). — [NAV 14, p. 30](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak); [BDO eÁFA (updated 2026-12-02)](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/eafa-mit-jelent-a-nav-afabevallas-tervezete,-es-hogyan-dolgozzon-vele)
- Draft sources: Online Számla data, online cash register invoice/receipt data, customs decisions; anything else is missing from the draft. — [BDO eÁFA](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/eafa-mit-jelent-a-nav-afabevallas-tervezete,-es-hogyan-dolgozzon-vele)
- Incoming invoices are auto-coded as **fully deductible**; partial or blocked deduction (e.g., phone 30%, car) must be recoded by the taxpayer. Domestic reverse-charge purchases appear only on the payable side and must be recoded if deductible. Data not held by NAV (e.g., invoices without data reporting) must be entered manually on the web interface. NAV states that changing the auto tax code is the taxpayer's responsibility; the draft never becomes a return without approval. — [BDO eÁFA](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/eafa-mit-jelent-a-nav-afabevallas-tervezete,-es-hogyan-dolgozzon-vele)
- Deduction must be declared: per NAV's eÁFA FAQ (via search snippet), the taxpayer must at least declare the deduction right and amount for the data shown, otherwise no input VAT can be deducted. — [eafa.nav.gov.hu Kérdések és válaszok](https://eafa.nav.gov.hu/kerdesek-es-valaszok) (page did not render in fetch; content seen only via search summary)
- Web interface usable below 100,000 invoices per period; ERROR messages block submission, WARNINGs don't; self-revision (önellenőrzés) on the web interface has been possible since 1 Jul 2024; login via KAÜ through NAV Felhasználókezelő (uam.nav.gov.hu); M2M XSD 2.0 from 3 Aug 2026; NAV's Excel "eÁFA Tool" exists. — [BDO eÁFA](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/eafa-mit-jelent-a-nav-afabevallas-tervezete,-es-hogyan-dolgozzon-vele)
- Mandatory timeline (Act LXXX of 2026, adopted 24 Nov, promulgated 30 Nov 2026): from 1 Jul 2027 the paper/form route is removed but in H2 2027 this applies only to first-wave taxpayers; others may still file on the form under the rules in force on 30 Jun 2027, and eÁFA is mandatory for them from the period including 1 Jan 2028. — [Adózóna, "Áfa 2027-től" (2026-12-21)](https://adozona.hu/2027_es_adovaltozasok/2027_afa_valtozas_bevallas_KZSF8B); [BDO eÁFA](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/eafa-mit-jelent-a-nav-afabevallas-tervezete,-es-hogyan-dolgozzon-vele)
- First wave = largest-tax-performance taxpayers (adóteljesítmény ≥ 1.9 bn HUF) that are monthly filers in the period including 1 Sep 2026 and established in Hungary; first mandatory eÁFA return for July 2027. Paper filing stays only for a narrow group (e.g., occasional new-means-of-transport cases). — [Andersen (2026-11-05, on the bill)](https://hu.andersen.com/hu/hirek/eafa-kotelezo-hasznalata-anyk-kivezetes/)
- Corrections: a return filed in ÁNYK can still be self-revised on the form after the switch; an eÁFA return must be self-revised in eÁFA; if an eÁFA return is later self-revised on the form, further corrections must be on the form. The tax register behind a web-approved return can be downloaded until the 90th day after approval. — [Andersen](https://hu.andersen.com/hu/hirek/eafa-kotelezo-hasznalata-anyk-kivezetes/) (describes the bill; enacted per Adózóna/BDO, but these specific details were not re-checked against the promulgated text)
- Older reports that ÁNYK would end on 31 Dec 2026 are superseded. — [BDO eÁFA](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/eafa-mit-jelent-a-nav-afabevallas-tervezete,-es-hogyan-dolgozzon-vele)

### Inferences
- For this profile, eÁFA web is a good fit: very few invoices, outgoing Billingo invoices are already in Online Számla, and domestic 27% incoming invoices also appear (reported by the suppliers). Manual work: (1) add each foreign (EU/non-EU) supplier invoice as a reverse-charge item (payable + deductible), (2) recode partially deductible items (phone, car-related), (3) check that AAM supplier invoices carry no deductible VAT, (4) **still file the A60 separately** in ÁNYK/online form.
- Plan to move to eÁFA during 2027 voluntarily so the mandatory switch on 1 Jan 2028 is routine.

### Gaps
- I couldn't fetch NAV's own eÁFA FAQ page (JS-rendered), so the exact web-UI handling of foreign reverse-charge invoices (which "beszédes adókód" to use) is not confirmed from NAV.
- What Act LXXX of 2026 says about A60 (Andersen says the bill "settles" its rules) was not read in the primary text.

---

## 3. Input VAT deduction (levonási jog) as an átalányadózó

### Takeaway
Átalányadózás is purely an SZJA regime; it does not affect VAT. An áfakörös átalányadózó **can deduct input VAT** under the normal Áfa tv. rules (business use for taxable supplies, invoice in own name, timing). If deducting, record-keeping goes beyond the simple revenue register. Statutory blocks/limits apply: passenger car purchase (100% blocked), car fuel/running (blocked/50%), **phone 30% non-deductible**, restaurant/entertainment, taxi, parking, motorway tolls, food/drinks.

### Cited Findings
- "Az átalányadózást alkalmazó egyéni vállalkozó – ha áfalevonási jogát nem érvényesíti – csak bevételi nyilvántartást vezet." (i.e., if they do deduct, more records are needed) — [NAV 100, p. 5](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2F2026%2F100.-az-egyeni-vallalkozok-atalanyadozasanak-alapveto-szabalyai-2026.-01.-14)
- Opting for átalányadó does not make one alanyi adómentes; one stays in VAT unless AAM is declared. — [Zappla (secondary)](https://zappla.hu/tudastar/atalanyadozo-es-az-afa)
- General right: deduction "abban a mértékben, amilyen mértékben az adóalany … a terméket, szolgáltatást adóköteles termékértékesítése, szolgáltatásnyújtása érdekében használja". — [Áfa tv. 120. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Formal condition: an invoice **in the taxpayer's own name** certifying the transaction; for reverse-charge services, an invoice in own name or, if not yet available, all documents needed to compute the tax. Deductible amount can't exceed the tax on the invoice. — [Áfa tv. 127. § (1) a), bb), (4)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Timing: the tax can be deducted in the period it arises or later (within the limitation period); input VAT from the current period or from the preceding calendar year can be included without self-revision; beyond that, via self-revision at the original period. Reverse-charge payable tax can be offset in the same period. — [NAV 14, p. 25](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak) (Áfa tv. 153/A. §)
- Blocked (Áfa tv. 124. § (1)): motor petrol; other fuel for a passenger car; other goods for running/maintaining a passenger car; the passenger car itself; motorbikes > 125 cm³; yachts/leisure boats; residential property; food; drinks. (2): residential construction services; taxi; parking; road-use (toll) service; restaurant (vendéglátó-ipari) services; entertainment. — [Áfa tv. 124. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Phone: **30%** of the input VAT on fixed, mobile and VoIP voice telephone services is non-deductible (124. § (3)); exception if ≥ 30% of the cost is demonstrably re-invoiced (125. § (1) e)). — [Áfa tv. 124. § (3), 125. § (1) e)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv). Standalone mobile internet is generally not caught by the 30% rule — [ado.hu (secondary)](https://ado.hu/ado/szemelygepkocsi-uzemelteteset-fenntartasat-terhelo-afa-levonasa/)
- Passenger car services/rental: **50%** of input VAT on services for running/maintaining a passenger car and on renting it is non-deductible (124. § (4)); for rental the taxpayer may instead apply the general 120–121. § rules (125/A. §). — [Áfa tv. 124. § (4), 125/A. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Exceptions require separate records; "túlnyomó rész" = at least 90%. — [Áfa tv. 126. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Mixed taxable/exempt activity needs pro-rata (row 68). — [2665 guide, row 68](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- Later reduction of deductible VAT (e.g., change of use) is shown in row 31 as a payable-increasing item. — [2665 guide, rows 64–66](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato); [Áfa tv. 153/C. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)

### Inferences
- For SZJA, the átalányadó base is revenue × (1 − 40%), so deducted input VAT changes nothing in SZJA; the VAT deduction is a pure cash benefit. For a second-job EV with few costs, deductible VAT will be small (mostly SaaS/ads reverse-charge items, which net to zero anyway, plus a few domestic 27% invoices).
- Mixed private/business use (e.g., a laptop or phone used privately): deduct only the business-use share (Áfa tv. 120. § "abban a mértékben"), and keep a documented ratio.

### Gaps
- The exact content of the "extra" record-keeping an átalányadózó must keep when deducting VAT (Szja tv. reference) was not found in NAV 100.

---

## 4. Outgoing invoices to foreign customers (EU B2B, non-EU B2B, B2C abroad)

### Takeaway
B2B services under the general rule (Áfa tv. 37. § (1)) are taxed where the **customer** is established, so a Hungarian seller invoices **without Hungarian VAT**. For EU business customers the invoice must say **"fordított adózás"** (in an English invoice: "Reverse charge"), show both parties' EU VAT numbers, be issued by the **15th of the month after performance**, appear in return **rows 91 + 92**, and in the **A60, sheet 03**. Non-EU B2B: row 91 only, no A60; "fordított adózás" wording not strictly required. A közösségi adószám is a legal precondition (Áfa tv. 257/B. §). B2C services abroad: generally Hungarian 27% VAT (37. § (2)), except electronic/telecom/broadcasting services to EU consumers above the €10,000 EU-wide threshold → OSS.

### Cited Findings
- Place of supply B2B: where the customer (adóalany) is established; B2C: where the supplier is established. — [Áfa tv. 37. § (1)–(2)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- For 37. § (1) services from a non-Hungarian supplier the customer pays the tax (reverse charge). — [Áfa tv. 140. § a)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- **Közösségi adószám is required** for supplying 37. § services to a business established in another member state and for receiving 37. § services from one; it must be requested from NAV beforehand. — [Áfa tv. 257/B. § (1) c)–d), (3)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv). For an EV the request goes through the VAT declaration in the registration/change-notification data sheet ("F" lap or the one-stop-shop EV data sheet). — [NAV 14, p. 9](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Which country's invoicing rules apply: the supplier's member state (Hungary) when the supplier isn't established in the place-of-supply state and the customer pays the tax, **or** when the place of supply is outside the EU. — [Áfa tv. 158/A. § (2)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Mandatory invoice content: issue date, serial no., seller's tax number, buyer's tax number "amely alatt mint adófizetésre kötelezettnek … teljesítették", names/addresses, description (optional TESZOR), performance date if different, "pénzforgalmi elszámolás" if applicable, tax base and unit price, rate, VAT, exemption reference, **"fordított adózás" if the buyer pays the tax**. — [Áfa tv. 169. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- In a foreign-language invoice the phrase can be in that language, e.g. "Reverse charge". — [jogkodex / NAV guidance, via search snippet](https://jogkodex.hu/doc/2255313)
- For non-EU partners the "fordított adózás" phrase need not appear, as it isn't certain the buyer owes tax in its country. — [ado.hu (secondary, older)](https://ado.hu/szamvitel/mit-irjunk-a-szamlara-ha-nem-kell-afat-felszamitanunk-ii-resz/) (seen in search snippet)
- Issue deadline: for services where the customer pays the tax under the equivalent of VAT Directive Art. 196, **within the 15th of the month following performance**; otherwise immediately (if paid by performance) or within 8 days. — [Áfa tv. 163. § (2)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Return rows: **row 91** = value of all services with place of supply outside Hungary (EU, non-EU, B2B and B2C abroad); **row 92** = from row 91, intra-EU B2B 37. § (1) services, must equal the A60 sheet 03 total; corrections go in the period when the customer is notified; **row 93** = intra-EU services not under 37. § (1) (not in A60). — [2665 guide, rows 91–93](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- A60 (összesítő nyilatkozat): 2026 form is **26A60**, electronic only, counts as a return for sanctions; it lists intra-EU services supplied (with customer's EU VAT no. and net value) and services received from EU-registered suppliers where the taxpayer pays the tax. Frequency: **monthly filer → by the 20th after the month; quarterly → by the 20th after the quarter**. No A60 for a period with no intra-EU transactions. Switch to monthly A60 if quarterly intra-EU **goods** exceed €50,000 (not services). — [NAV 24, pp. 18–19](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F24.-Bevallasi-adofizetesi-informaciok); [NAV 14, p. 27](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- A60 sheet **03** = intra-EU services supplied; sheet **04** = services received. — [NAV 26A60 form page (search snippet)](https://nav.gov.hu/print/nyomtatvanyok/letoltesek/nyomtatvanykitolto_programok/nyomtatvanykitolto_programok_nav/26A60); consistent with [2665 guide rows 18 and 92](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- B2C to EU consumers: for telecom, broadcasting and electronic services (and distance sales) the €10,000 EU-wide threshold is HUF 3,100,000 for Hungarian taxpayers; below it Hungarian VAT applies, above it the customer-country VAT through OSS (quarterly OSS return). Other B2C services: the €10k rule doesn't apply. — [Cloudcart (secondary, summarising NAV)](https://cloudcart.com/hu/blog/oss-afa-tavertekesites); NAV page: [secure.nav.gov.hu – távolról nyújtható szolgáltatások](https://secure.nav.gov.hu/nav/ado/afa/tavolrol_nyujthato_szolgaltatsok.html?query=MOSS) (older page, not fetched)

### Inferences
- Billingo checklist for an EU B2B service invoice: partner type "foreign/EU" with VIES-valid VAT number; VAT key "fordított adózás"/"EUFAD37" (Billingo's key naming not verified); note text "Reverse charge – Article 196 of Council Directive 2006/112/EC" plus "fordított adózás"; own HU-prefixed EU VAT number shown; issue by the 15th of the next month.
- Non-EU B2B: VAT key "outside the scope / place of supply outside Hungary"; row 91 only. Keep evidence that the customer is a business (37. § (1) depends on it).
- Because each EU B2B sale and each EU-supplier purchase must go on the A60, a monthly filer with EU activity files the A60 monthly — check every month.

### Gaps
- Billingo's exact VAT-key names (e.g., "EUFAD37", "HO") and wording defaults weren't verified from a Billingo source.
- I didn't verify which months have no A60 filing requirement on NAV's current A60 guide (only via NAV 24).
- OSS threshold figure (3.1M HUF) comes only from secondary sources here.

---

## 5. Incoming services from EU (and non-EU) suppliers — SaaS, Google, AWS, Meta ads

### Takeaway
For 37. § (1) B2B services bought from an EU supplier with no Hungarian establishment, the Hungarian buyer **self-assesses 27% Hungarian VAT** (rows **18 payable**, **67 deductible**) and reports the purchase on the **A60 sheet 04**. Non-EU suppliers: row **27** payable + row **67** deductible, no A60. With full deduction the net cash effect is zero. Tax point: for 37. § reverse-charge services the special 60. § rules don't apply, so tax arises at **performance (teljesítés)**, and the HUF conversion uses the rate valid at performance. If you don't give your EU VAT number, the supplier usually charges its own (e.g., Irish) VAT, which is **not deductible in the Hungarian return**.

### Cited Findings
- Row 18: services with Hungarian place of supply under 37. § (1) (incl. prepayments) where the supplier is registered in another member state, not established in Hungary, and the Hungarian customer pays the tax; must equal the A60 sheet 04 total; negative items allowed for later invoice corrections. — [2665 guide, row 18](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- Row 19: other EU-supplier services (non-37. § (1), e.g., property-related), no A60. — [2665 guide, row 19](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- Row 27: services from third-country suppliers (incl. prepayments) and the tax on them; the deductible part goes in row 67. — [2665 guide, row 27](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- Row 67: deductible tax on services from EU and non-EU suppliers shown in rows 18, 19 and 27. — [2665 guide, row 67](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- Payable reverse-charge tax may be offset in the same period by the deductible tax arising in that period. — [NAV 14, p. 25](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Deduction documents for reverse charge: invoice in own name, or if none is available when the tax is set, all documents needed to compute it. — [Áfa tv. 127. § (1) bb)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Tax point: Áfa tv. 60. § (rule for invoice receipt / payment / 15th of next month) "nem alkalmazható arra a szolgáltatásnyújtásra, amely esetében az adót a 140. § a) pontja szerint a szolgáltatás igénybevevője fizeti". — [Áfa tv. 60. § (5)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv). For periodic billing (SaaS subscriptions) performance is the last day of the billing period, with sub-rules (invoice/due date earlier, or due date up to 60 days later). — [Áfa tv. 58. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- A60 covers services received from a supplier with a VAT number in another member state where the Hungarian buyer pays the tax. — [NAV 24, p. 19](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F24.-Bevallasi-adofizetesi-informaciok)
- Without a közösségi adószám: foreign providers charge VAT when they treat the customer as a non-business, which they presume when no EU VAT number is given; remedy: give the EU VAT number and ask for a corrected invoice. — [Adózóna Q&A on Google invoice VAT (2023)](https://adozona.hu/kerdesek/2023_2_20_Google_szamla_AFA_kezelese_pey) (seen via search snippet)
- The EU-service reverse-charge liability doesn't depend on whether the provider had a VAT number at the time; deduction requires the invoice. — [search summary of Adózóna/related sources](https://adozona.hu/afa/Afabevallas_hianyzo_kozossegi_adoszam_6QNF2V) (snippet only; not verified in full text)

### Inferences
- Typical items (Google Ireland Ads/Workspace, Meta Platforms Ireland, AWS EMEA SARL Luxembourg, many SaaS via Irish/Dutch entities) → row 18 + row 67 + A60 sheet 04 with the supplier's EU VAT number. US entities that invoice directly (no EU establishment) → row 27 + row 67, no A60.
- Foreign VAT charged by mistake (e.g., Irish 23%) can't go in the Hungarian return. It could only be recovered from the supplier (corrected invoice) or via the EU VAT refund procedure (Directive 2008/9/EC). I didn't research the latter procedure here.
- In eÁFA these foreign invoices are not in NAV's data and must be added manually each period (see §2).

### Gaps
- No NAV primary text confirming the refund route for wrongly charged foreign VAT.

---

## 6. Incoming invoices from alanyi adómentes (AAM) domestic suppliers and non-VAT items

### Takeaway
An AAM supplier's invoice contains **no VAT**, so there's nothing to deduct. It doesn't belong in the deductible rows or the M-lap (which lists only invoices used for deduction). It's still a valid business receipt (relevant to SZJA records, though átalányadózók don't deduct actual costs).

### Cited Findings
- An AAM taxpayer's invoice may not show VAT and must say "alanyi adómentes" or otherwise clearly refer to the exemption. — [NAV 14, p. 13](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Deductible amount can't exceed the tax shown on the invoice. — [Áfa tv. 127. § (4)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- M-lap covers only received invoices with domestic direct-charge (egyenes adózás) VAT where deduction is exercised. — [2665 guide, "Összesítő jelentés"](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- AAM thresholds (relevant if the taxpayer reconsiders status): 20M HUF for 2026, **22M HUF for 2027**, 24M HUF for 2028; the choice for 2027 must be notified by **31 Dec 2026**. — [NAV, "2027-től emelkedik az alanyi adómentesség értékhatára"](https://nav.gov.hu/ado/afa/2027-tol_emelkedik_az_alanyi_adomentesseg_ertekhatara) (seen via search summary); [NAV "Emelkedik az alanyi adómentesség értékhatára"](https://nav.gov.hu/ado/afa/Emelkedik_az_alanyi_adomentesseg_ertekhatara)
- An AAM taxpayer still has VAT duties for reverse-charge cross-border transactions and must file (monthly "alkalmi" returns) when it has payable tax or A60-relevant EU transactions; AAM taxpayers file A60 monthly. — [NAV 14, pp. 13, 28](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak); [NAV 24, p. 18](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F24.-Bevallasi-adofizetesi-informaciok)

### Inferences
- In eÁFA, AAM supplier invoices will appear (from Online Számla) with 0 VAT. Check they aren't coded as deductible.
- Switching to AAM would not remove EU reverse-charge payments; it would remove deduction on them, making foreign SaaS/ads 27% more expensive. That is why staying áfakörös often makes sense with EU purchases. The decision deadline for 2027 is 31 Dec 2026.

### Gaps
- None material.

---

## 7. Pénzforgalmi elszámolás (cash accounting) option

### Takeaway
Available if annual sales ≤ **125M HUF**; it must be chosen/declared to NAV, applies for whole calendar years, and every invoice must say "pénzforgalmi elszámolás". VAT is payable when payment is received, and input VAT is deductible only when you pay. It **doesn't apply to intra-EU supplies of goods**, and in practice not to reverse-charge services. Benefit for this profile is small; it adds a wording requirement and makes your domestic customers' deduction wait for payment.

### Cited Findings
- Mechanics: domestic output VAT due on receipt of payment; input VAT deductible at the earliest in the period you pay the supplier; partial payments pro rata. Not applicable to e.g. hire-purchase with title transfer, exempt intra-EU supplies, special-scheme supplies. — [NAV 14, p. 15](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak) (Áfa tv. XIII/A. fejezet)
- Invoice must show "pénzforgalmi elszámolás", otherwise the scheme can't be applied. — [NAV 14, p. 16](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak); [Áfa tv. 169. § h)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Eligibility: annual sales ex-VAT ≤ 125,000,000 HUF in the previous year (actual) and the current year (expected/actual); fixed-asset sales, intra-EU exempt goods supplies and certain exempt items are excluded from the cap. Can be chosen with registration (pro rata cap). It continues automatically; to leave for next year notify by 31 Dec. If lost by exceeding the cap, it can't be re-chosen until the end of the second following year. Choice/termination must be declared to NAV. — [NAV 14, pp. 16–17](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- A buyer from a cash-accounting supplier can deduct only after paying. — [NAV 14, p. 17](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Secondary sources conflict on whether KKV status is also required (Billingo says yes; iTaxSolution says no). — [Billingo szótár](https://www.billingo.hu/tudastar/szotar/penzforgalmi-elszamolas); [iTaxSolution](https://www.itaxsolution.hu/penzforgalmi-afa-magyarorszagon-teljes-utmutato-vallalkozoknak/)

### Inferences
- With 1–2 outgoing invoices a month, few domestic 27% sales, foreign B2B sales without HU VAT, and reverse-charge purchases that net to zero, cash accounting gives little liquidity benefit. It mainly helps if domestic customers pay late. Downsides: mandatory invoice wording, tracking payment dates per invoice for the return, and the scheme can't be left mid-year.

### Gaps
- KKV-condition conflict not resolved against the Áfa tv. XIII/A chapter text (not extracted).

---

## 8. Invoice content, NAV Online Számla, and EUR/foreign-currency conversion

### Takeaway
Hungarian invoice content is set by Áfa tv. 169. §. Every invoice issued under Hungarian rules, including to foreign businesses and private persons, must be reported in real time to NAV Online Számla; Billingo does this automatically once linked with a NAV technical user. On foreign-currency invoices the **VAT amount must also be shown in HUF**. The default rate is a **commercial bank's FX selling rate**; MNB or ECB rates may be used only after **prior notification to NAV**, apply to all foreign-currency transactions, and bind until the end of the following year. The rate date is generally **performance (teljesítés)**, but for periodic settlements under 58. § it is the **invoice issue date**.

### Cited Findings
- Invoice content list: see §4 (Áfa tv. 169. § a)–r)). — [Áfa tv. 169. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- HUF VAT on foreign-currency invoices: "az áthárított adót … a 80. § szerint meghatározott árfolyam alkalmazásával – forintban kifejezve abban az esetben is fel kell tüntetni, ha az egyéb adatok külföldi pénznemben kifejezettek." — [Áfa tv. 172. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Rate date: (a) intra-EU goods acquisition, prepayment and 60. § cases → when payable tax is determined; (b) 58. § periodic cases → **at invoice issue**; (c) otherwise → **at performance**. — [Áfa tv. 80. § (1)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Rate source: the last rate valid at that time that (a) a Hungarian licensed credit institution quotes as FX selling rate, or (b) MNB publishes, if the taxpayer so decides and **notifies NAV in advance**; the MNB choice covers all foreign-currency transactions and can't be changed until the end of the year after the choice. — [Áfa tv. 80. § (2)–(4)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- ECB rate alternative under the same rules as the MNB choice (prior notification). — [Áfa tv. 80/A. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Online Számla: invoices from invoicing software must be reported **immediately**, machine-to-machine; this covers every invoice issued under the Áfa tv. — [NAV 14, p. 29](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak) (Áfa tv. 10. számú melléklet; 23/2014. NGM rendelet)
- Hungarian invoicing rules (so Online Számla too) apply to EU B2B reverse-charge services and services with place of supply outside the EU issued by a Hungarian supplier. — [Áfa tv. 158/A. § (2)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Since 2021 reporting covers invoices to foreign businesses and foreign private persons; Billingo sends invoice data to NAV automatically on issue after linking via a NAV technical user (secret keys entered in Billingo); reporting can be turned off per invoice (Billingo then takes no responsibility). — [Billingo NAV Online Számla szinkron](https://www.billingo.hu/funkciok/nav-online-szamla-szinkron); [Billingo tudástár – adatszolgáltatás 2021-től](https://www.billingo.hu/tudastar/olvas/nav-online-adatszolgaltatas-2021-tol) (both via search snippets)

### Inferences
- For EUR invoices to EU customers with no HU VAT, the HUF conversion matters mainly for return rows 91/92 and the A60 (both in HUF). Use the rate at the performance date (or the invoice date for periodic/retainer billing under 58. §).
- If Billingo is set to use MNB rates, make sure the MNB (or ECB) choice has been notified to NAV; otherwise legally a bank's selling rate applies.
- Write your EV registration number on invoices so a Hungarian payer doesn't withhold SZJA advance (Szja tv. 46. § (4) b)) — [NAV 100, p. 5 fn. 17](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2F2026%2F100.-az-egyeni-vallalkozok-atalanyadozasanak-alapveto-szabalyai-2026.-01.-14). This is an SZJA point, not VAT.

### Gaps
- Which NAV form is used to notify the MNB/ECB rate choice (likely the change-notification data sheet) wasn't confirmed.
- I didn't verify Billingo's current default exchange-rate source or its per-invoice rate date setting.

---

## 9. Changes in 2026 and 2027 relevant to this profile

### Takeaway
2026: the AAM threshold rose to 20M HUF; stricter M-lap columns were legislated for periods from 1 Jul 2026 but announced as not to be applied; the eÁFA M2M XSD 2.0 started 3 Aug 2026. 2027: the AAM threshold rises to 22M HUF; Act LXXX of 2026 makes eÁFA mandatory from 1 Jul 2027 for large monthly filers and **from 2028 for everyone, this EV included**; 2027 is the last year this EV can file on the ÁNYK form. It also brings the first ViDA-related domestic elements, a new rule allowing late deduction on intra-EU goods acquisitions, and a 7-day deadline for manual receipt data reporting. ViDA's EU-wide intra-EU e-invoicing/digital reporting is not yet in force for 2027.

### Cited Findings
- AAM threshold: 18M (2025) → **20M HUF (2026)** → **22M HUF (2027)** → 24M HUF (2028); 2027 choice notified by 31 Dec 2026. — [NAV 2027 AAM page](https://nav.gov.hu/ado/afa/2027-tol_emelkedik_az_alanyi_adomentesseg_ertekhatara); [NAV 2026 AAM page](https://nav.gov.hu/ado/afa/Emelkedik_az_alanyi_adomentesseg_ertekhatara) (via search summaries)
- Since 2025, AAM for Hungarian-established businesses is governed by the cross-border small-business exemption framework. — [NAV 14, p. 12](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak)
- Act LXXX of 2026 (adopted 24 Nov, promulgated 30 Nov 2026): mandatory eÁFA in two waves (1 Jul 2027 largest; 1 Jan 2028 everyone else); manual receipt data reporting deadline extended to 7 days; 5% housing VAT and domestic reverse charge kept; a new rule allows the missed deduction on intra-EU goods acquisition retroactively; "first domestic elements of the ViDA package" appear. — [Adózóna (2026-12-21)](https://adozona.hu/2027_es_adovaltozasok/2027_afa_valtozas_bevallas_KZSF8B); [Adózóna headline article](https://adozona.hu/afa/2027_kozepetol_kotelezo_az_eAfa_7_napra_no__Q3AA9F)
- M-lap detailed columns: formally effective from the period including 1 Jul 2026 (Act LXXXIII of 2025), but the government announced it would make them inapplicable. — [ado.hu (updated 2026-06-29)](https://ado.hu/ado/uj-szintre-lep-az-afabevallasok-ellenorizhetosege-reszletesebb-adatokat-kerhet-a-nav-a-levonhato-afarol/)
- eÁFA M2M on XSD 2.0 from 3 Aug 2026. — [BDO eÁFA](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/eafa-mit-jelent-a-nav-afabevallas-tervezete,-es-hogyan-dolgozzon-vele)
- Secondary sources disagree on the full ViDA timeline in Hungary (2030 vs. a phased 2025–2035 rollout). — [Adózóna 2027 search summary sources: kontozz.hu, vrg.co.hu](https://vrg.co.hu/2025/10/09/mit-jelent-az-eu-afareformja-a-magyar-vallalkozasoknak/)

### Inferences
- Action items around the turn of the year: (1) decide by **31 Dec 2026** whether to stay áfakörös for 2027 (likely yes, given EU reverse-charge purchases); (2) confirm the 2027 VAT frequency (monthly if registered in 2026 without a predecessor; otherwise based on 2025 data, and never annual with a közösségi adószám); (3) consider moving to eÁFA in 2027 before it becomes mandatory on 1 Jan 2028; (4) keep filing the A60 separately.
- **UNCONFIRMED for 2027:** the 2765 form/guide and the 27A60 form names; whether the A60 is integrated into eÁFA under Act LXXX of 2026; which ViDA elements Act LXXX introduces and whether any affect a small EV in 2027.

### Gaps
- The full text of Act LXXX of 2026 wasn't reviewed (Adózóna article paywalled beyond the lead); details on ViDA elements and A60 changes are missing.
- EU ViDA dates (e.g., mandatory intra-EU B2B e-invoicing/digital reporting from 2030) were not verified from an EU primary source in this session.

---

## 10. Addendum (example context: a new EV registered mid-2026, filing monthly, with USD/EUR invoices from EU and non-EU suppliers) — frequency law, közösségi adószám, A60 cadence, EU vs non-EU reverse charge, exchange rates

### Takeaway
- **Correct legal location:** the VAT filing-frequency rules are in **Art. (2017. évi CL. tv.) 2. melléklet I. B) 3.1**, not the 1. melléklet. The A60 cadence is in **Áfa tv. 4/A. számú melléklet I. 2–10**.
- **A közösségi adószám does NOT force monthly filing.** It only (a) excludes annual filing (3.1.3.2) and (b) forces an annual filer to switch to quarterly in the year the EU VAT number is issued (3.1.4).
- **The monthly obligation comes from being new:** a taxpayer that started without a predecessor files monthly "a bejelentkezés évének, valamint az azt követő évnek" (3.1.13). For a mid-2026 start that means **monthly for 2026 and 2027**. From **2028** the frequency is based on **2026** data, annualised pro rata. Annual is impossible while holding a közösségi adószám, so expect **quarterly from 2028** unless the annualised 2026 net payable VAT is positive and ≥ 1M HUF (then monthly). Moving to a *less* frequent cadence mid-year isn't possible; only more frequent.
- **A60 follows the VAT-return cadence:** monthly filer → monthly A60 by the 20th; quarterly → quarterly. No A60 for a period with no intra-EU transactions. The €50,000 monthly-A60 trigger concerns goods only.
- **Non-EU vs EU purchased services:** both are reverse-charged by the Hungarian buyer under **Áfa tv. 140. § a)** (not 142. §, which is the domestic reverse-charge list). EU supplier: **row 18** payable + **row 67** deductible + **A60 sheet 04**. Non-EU supplier (e.g., a US SaaS entity): **row 27** payable + **row 67** deductible, **no A60**.
- **Exchange rate:** default = a Hungarian licensed bank's FX *selling* rate. Alternatives: **MNB** or **ECB** rate, only after **prior notification to NAV**. The choice covers all foreign-currency-based transactions and is **locked until the end of the year after the year of choice**. Rate date: **teljesítés** by default; **invoice issue date** for periodic/subscription settlements (58. §); **payment date** for prepayments (59. §). Payment date doesn't matter otherwise.

### Cited Findings
**Frequency (Art. 2. melléklet I. B) 3.1, current text on Jogtár: [Art. – 2017. évi CL. tv.](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv))**
- 3.1.1: default is quarterly ("az e mellékletben foglalt kivételekkel negyedévenként"). — [Art. 2. melléklet I. B) 3.1.1](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- 3.1.2: monthly if the second-preceding-year's elszámolandó adó, "éves szinten összesített – vagy annak időarányosan éves szintre átszámított – összege pozitív előjelű, és az egymillió forintot elérte", plus the special cases in 3.1.9–3.1.11 and **3.1.13**. — [Art. 2. melléklet I. B) 3.1.2](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- 3.1.3: annual if, in the second preceding year, the (annualised) elszámolandó adó regardless of sign < 250,000 HUF **and** sales ≤ 50M HUF, "**feltéve, hogy nem rendelkezik közösségi adószámmal**". — [Art. 2. melléklet I. B) 3.1.3](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- 3.1.4: annual → quarterly mid-year if the ±250k / 50M thresholds are reached **or "az adóév közben az adóhatóság számára közösségi adószámot állapított meg"**; the first return covers 1 Jan → end of that quarter. — [Art. 2. melléklet I. B) 3.1.4](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- 3.1.5–3.1.6: quarterly/annual → monthly mid-year when the year-to-date elszámolandó adó is positive and reaches 1M HUF. — [Art. 2. melléklet I. B) 3.1.5–3.1.6](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- 3.1.8: self-revision or later assessment of a current-year return doesn't change the current year's frequency. — [Art. 2. melléklet I. B) 3.1.8](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- **3.1.13: "ha jogelőd nélkül alakult, havonként kell adóbevallást benyújtania a bejelentkezés évének, valamint az azt követő évnek az általános forgalmi adó kötelezettségéről."** — [Art. 2. melléklet I. B) 3.1.13](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- 3.1.14: after a retroactive VAT registration/change notification, monthly returns are required for the uncovered prior period. — [Art. 2. melléklet I. B) 3.1.14](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- Deadlines: monthly return by the 20th of the following month; quarterly ("évközi") by the 20th after the quarter. — [Art. 2. melléklet I. B) 1.1](https://net.jogtar.hu/jogszabaly?docid=a1700150.tv)
- NAV's restatement: a new taxpayer (no predecessor) is monthly in the registration year and the following year; NAV may allow more frequent filing on request, and mid-year changes go only toward more frequent filing. — [NAV 14, p. 28](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F14.-informacios-fuzet---hasznos-tudnivalok-kezdo-afaalanyoknak); [BDO (citing NAV 24)](https://www.bdo.hu/hu-hu/aktualitasok-blog/blog/afabevallas-gyakorisaga-2026-2027-havi,-negyedeves-vagy-eves,-es-mikor-kell-valtani) — BDO: "A NAV tájékoztatója év közbeni áttérést csak gyakoribb bevallásra ír le; a ritkább gyakoriság a következő években, a második évvel korábbi adatok alapján állhat be." BDO's example: a company founded in 2025 is monthly in 2025 and 2026, and its 2027 frequency is set from annualised 2025 part-year data.

**A60 cadence (Áfa tv. 4/A. számú melléklet I.)**
- Point 2: "Az összesítő nyilatkozatot a **havi bevallásra kötelezett adóalany havonta, a tárgyhónapot követő hónap 20. napjáig**, a negyedéves bevallásra kötelezett adóalany negyedévente, a tárgynegyedévet követő hónap 20. napjáig nyújtja be". — [Áfa tv. 4/A. sz. melléklet I. 2.](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Point 3: regardless of return frequency, quarterly → monthly A60 if quarterly intra-EU **goods** supplies/acquisitions exceed €50,000. Point 4 covers reverting after four quarters. — [Áfa tv. 4/A. sz. melléklet I. 3–4.](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Point 6: items go in the A60 for the period when the tax liability arose; corrections to EU B2B service values go in the period when the customer was notified. — [Áfa tv. 4/A. sz. melléklet I. 6.](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Point 8: no A60 for a period with no intra-EU goods supplies/acquisitions or services supplied **or received**. Points 9–10: it counts as a return for sanctions and is filed only on the electronic form. — [Áfa tv. 4/A. sz. melléklet I. 8–10.](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)

**Reverse charge on purchased services: EU vs non-EU**
- B2B general-rule services are supplied where the customer is established (37. § (1)); for these the **customer pays the tax** if the supplier isn't established in Hungary (140. § a)). This covers both EU and third-country suppliers. — [Áfa tv. 37. § (1), 140. § a)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- 142. § (1) lists **domestic** reverse-charge cases (e.g., construction services, labour hire, waste and other Annex 6 goods, certain property, collateral, insolvency sellers, emission allowances), not cross-border services. — [Áfa tv. 142. § (1)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- EU supplier → **row 18** (37. § (1) services incl. prepayments, supplier registered in another member state and not established in Hungary; must equal the **26A60 sheet 04** total; negative correction lines allowed). — [2665 guide, row 18](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- Non-EU supplier → **row 27** ("harmadik országbeli adóalanytól igénybe vett szolgáltatás ellenértékét (ideértve az előleget is) és az utána megállapított adó összegét"); "A levonható adó összegét az áfaalanyoknak a **67. sorba** kell beírniuk." — [2665 guide, row 27](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- Row 67 = deductible tax on rows 18, 19 and 27 services. — [2665 guide, row 67](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)
- The A60 covers services received only from suppliers "a Közösség más tagállamában adószámmal rendelkező adóalanytól". Third-country suppliers aren't in scope. — [NAV 24, p. 19](https://nav.gov.hu/pfile/file?path=%2Fugyfeliranytu%2Fnezzen-utana%2Finf_fuz%2Frejtett%2FInformacios-fuzetek---Aktualis%2F24.-Bevallasi-adofizetesi-informaciok); legal requirement of a közösségi adószám only for EU-established counterparties — [Áfa tv. 257/B. § (1) c)–d)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Tax point for reverse-charge services: the special 60. § tax-point rule does **not** apply to 140. § a) services (60. § (5)), so the general rule applies: tax arises at **teljesítés** (56. §). For periodic billing, teljesítés is the last day of the billing period, or the invoice date if invoice and due date both precede the period end, or the due date if later (capped at 60 days after period end) (58. § (1)–(1a)). — [Áfa tv. 56. §, 58. §, 60. § (5)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- **Prepayments (e.g., subscription paid upfront by card before the service period):** 59. § applies to prepayments for 140. § a) services as well. Tax is set when the prepayment is made, and the prepayment is **not** treated as VAT-inclusive (27% is calculated on top). — [Áfa tv. 59. § (1), (3)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv); row 18 explicitly includes prepayments — [2665 guide, row 18](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato)

**Exchange rate for USD/EUR on both sides (Áfa tv. 80–80/A. §)**
- Rate **date** (80. § (1)): (a) intra-EU goods acquisition, **prepayment**, and 60. § cases → when the payable tax is determined; (b) **58. § periodic settlements → at invoice issue**; (c) **all other cases → at teljesítés**. — [Áfa tv. 80. § (1)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Rate **source** (80. § (2)): the **last** rate valid at that time that (a) a Hungarian licensed credit institution quotes as its FX **selling** rate (default), or (b) the **MNB** publishes, if the taxpayer so decides and **notifies NAV in advance**. — [Áfa tv. 80. § (2)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Scope and lock-in: the MNB choice "valamennyi olyan termékértékesítésre, szolgáltatásnyújtásra és termék Közösségen belüli beszerzésre kiterjed, amely esetében az adó alapja külföldi pénznemben kifejezett", and "attól a választása évét követő naptári év végéig nem térhet el". — [Áfa tv. 80. § (3)–(4)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- **ECB** alternative: the last ECB rate published at the relevant time; non-EUR currencies (e.g., **USD**) are converted via their euro cross rates; the same choice/notification/lock-in rules as for MNB apply. — [Áfa tv. 80/A. § (1)–(3)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- If a currency has no Hungarian bank quote, the MNB/ECB euro value for the previous calendar quarter is used. — [Áfa tv. 80. § (5)](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- Outgoing invoices: VAT (if any) must also be shown in HUF at the 80. § rate. — [Áfa tv. 172. §](https://net.jogtar.hu/jogszabaly?docid=a0700127.tv)
- How to notify: an EV reportedly marks the MNB/ECB choice on the **T101E** data/change form (companies use T201T). — [Zappla (secondary)](https://zappla.hu/tudastar/devizas-szamla-mnb-arfolyam-nav-bejelentes) (seen via search summary); the NAV T101/T201T guides reference the 80. § (2) b) / 80/A. § notification — [NAV 20T201T guide (2020, archival)](https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Farchiv_programok%2Fnyomtatvanykitolto_2020%2F20T201T%2F20T201T_ANYK_utmutato_20200903.pdf)

### Inferences
- **Concrete calendar for this taxpayer:** monthly 2665 returns for every month from the start month of 2026 through Dec 2026 (Dec 2026 due 20 Jan 2027), then monthly 2765 returns Jan–Dec 2027 (Dec 2027 due 20 Jan 2028). Plus a monthly 26A60/27A60 for any month with an EU B2B sale or an EU-supplier service. In 2028, 2026 is the reference year, so its partial-year elszámolandó adó is annualised. With low net VAT (reverse-charge items net to zero) the expected 2028 frequency is **quarterly**, with quarterly A60. Confirm with the accountant once the 2026 returns are final.
- **Rate date per transaction type:**
  - One-off foreign service (invoice after delivery): teljesítés date.
  - Monthly/annual SaaS or ads billing: invoice date, if it is a 58. § periodic settlement.
  - Subscription charged **before** the service period: card payment date (prepayment, 59. § + 80. § (1) a)). The full invoice at performance then only adjusts the difference.
  - Outgoing EUR invoices to EU/non-EU B2B clients (no HU VAT): teljesítés date, or invoice date for periodic/retainer billing. The HUF value feeds rows 91/92 and the A60.
  - Payment date is irrelevant except for prepayments (and cash accounting, which this taxpayer doesn't use).
- **Choice and lock-in:** if no notification was made, the legally applicable rate is a Hungarian bank's FX selling rate. Many accountants and Billingo default to MNB, which is only valid with a prior notification. If the MNB/ECB choice is notified in 2026, it binds through **31 Dec 2027**. Because the choice covers every foreign-currency-based transaction for which the taxpayer must convert, it should cover both outgoing invoices and self-assessed purchases. That last point is my reading of 80. § (2)–(3), not an explicit NAV statement.
- **Weekend/holiday:** "az utolsó … érvényes" means the last published rate before that moment (e.g., Friday's MNB rate for a Sunday teljesítés).
- **USD invoices with an ECB election:** the ECB doesn't publish HUF/USD directly, so it's computed as (EUR/HUF) ÷ (EUR/USD) per 80/A. § (2).

### Gaps
- No current (2026) NAV primary text confirming that the MNB/ECB election is made on the **T101E** for an EV; only a secondary source and an archival 2020 T201T guide.
- No explicit NAV statement that the 80. § election also governs the buyer's conversion for self-assessed reverse-charge purchases (inferred from the statute).
- Whether the accountant already filed an MNB/ECB election for this taxpayer is unknown; it decides which rate is legally correct for 2026–2027.
