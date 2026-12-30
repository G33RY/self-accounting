# Storno (érvénytelenítő) and modifying (módosító) invoices

Research for the storno and modification chains (2026-12-29). What the app does with it is in
`docs/app-terv.md` (invoices, VAT). Quotes are verbatim; where a text could not be read, the note says so.

## Sources and how they were read

| Source | Read | How |
| --- | --- | --- |
| Áfa tv. (2007. évi CXXVII. tv.), https://net.jogtar.hu/jogszabaly?docid=a0700127.tv | yes | Copy of the page downloaded 2026-12-26, state "Hatály: ( 2026.XII.1. - 2026.XII.31. )". The live page could not be searched on 2026-12-29 (the fetch truncated it). The 2027.I.1. state was not read. |
| NAV, "Kitöltési útmutató a 2665 jelű bevalláshoz" (ÁNYK), https://nav.gov.hu/pfile/file?path=%2Fnyomtatvanyok%2Fletoltesek%2Fnyomtatvanykitolto_programok%2Fnyomtatvanykitolto_programok_nav%2F2665%2F2665-kitoltesi-utmutato | yes | PDF downloaded 2026-12-26 (121 pages, PDF creation date 2026-08-04; p.18: "A 2665 számú bevallás kizárólag a 2026. évi adómegállapítási időszakok adóadatainak…"). On 2026-12-29 the web reader rejected the PDF. |
| NAV, `2665_mezoazonositok.xlsx` (ÁNYK field ids, file modified 2025-12-18) | yes | The table the app's `Form2665` is built from. |
| NAV Online Számla interface specification v3.0 (EN), `docs/API docs` of github.com/nav-gov-hu/Online-Invoice | in planning | Page numbers below are the English PDF's, as recorded when the work was planned; not re-read for this note. |
| Adóvilág (NAV KI), https://adovilag.hu/2025/09/01/a-szamla-ervenytelenitesevel-kapcsolatos-tudnivalok/ | yes | Secondary. |
| Afapraxis, https://afapraxis.hu/Cikk/afa-csokkenesenek-elszamolasa-onellenorzes-nelkul | yes | Secondary. |
| onadozo.hu, https://www.onadozo.hu/kerdesek-valaszok/afa-bevallas-31sora-18709 | yes | Secondary. |
| NAV eVAT forum, https://github.com/nav-gov-hu/eVAT/discussions/309 | yes | Secondary (users quoting the ÁNYK guide). |

## The statute

**Áfa tv. 153/C. § (1)** (the buyer: deducted VAT that later decreases):

> (1) Abban az esetben, ha a levonható előzetesen felszámított adó összegét meghatározó tényezőkben
> utólag, az adólevonási jog keletkezését követően változás következik be, és ennek eredményeként az
> eredetileg levonható előzetesen felszámított adó összege csökken, az adóalany a különbözetet abban az
> adómegállapítási időszakban köteles a 153/A. § (1) bekezdése szerint megállapított fizetendő adó
> összegét növelő tételként figyelembe venni, amelyben
> a) a különbözet alapjául szolgáló, a 127. § (1) bekezdésében említett okiratot módosító vagy azt
> érvénytelenítő okirat az adóalany személyes rendelkezésére áll, de nem később, mint a módosító vagy
> érvénytelenítő okirat kibocsátásának hónapját követő hónap 15. napja, feltéve, hogy az eredetileg
> levonható előzetesen felszámított adó összege közvetlenül olyan, a 127. § (1) bekezdésében említett
> okiraton alapul, amelyet más fél (hatóság) bocsátott ki;
> b) részére a pénzt visszatérítik a 77. § (4) bekezdése szerinti esetben;
> c) a változás bekövetkezik az a) és b) pontok alá nem tartozó esetekben.

**Áfa tv. 153/C. § (2)** (deductible VAT that later increases): "a különbözetet legkorábban abban az
adómegállapítási időszakban jogosult … a levonható előzetesen felszámított adó összegét növelő tételként
figyelembe venni, amelyben a különbözet alapjául szolgáló, a 127. § (1) bekezdésében említett okiratot
módosító okirat a személyes rendelkezésére áll."

**Áfa tv. 153/B. § (1)** (the seller: VAT already declared that decreases):

> (1) Abban az esetben, ha az adóalany által korábban megállapított és bevallott adóalap vagy az
> adóalany által korábban fizetendő adóként megállapított és bevallott adó csökken, az adóalany a
> különbözetet – ha az a fizetendő adót érinti, a 153/A. § (1) bekezdése szerint megállapított fizetendő
> adót csökkentő tételként – legkorábban abban az adómegállapítási időszakban jogosult figyelembe venni,
> amelyben
> a) az eredeti számlát érvénytelenítő számla vagy az azt módosító számla a jogosult személyes
> rendelkezésére áll; […]

**Áfa tv. 168. § (2)**: "A számlával egy tekintet alá esik minden más, az (1) bekezdéstől eltérő okirat
is, amely megfelel 170. §-ban meghatározott feltételeknek és kétséget kizáróan az adott számlára
hivatkozva, annak adattartalmát módosítja."

**Áfa tv. 170. § (1)**: "A 168. § (2) bekezdésében említett okirat kötelező adattartalma a következő:
a) az okirat kibocsátásának kelte; b) az okirat sorszáma, amely az okiratot kétséget kizáróan
azonosítja; c) hivatkozás arra a számlára, amelynek adattartalmát az okirat módosítja; […] e) a számla
adatának megnevezése, amelyet a módosítás érint, valamint a módosítás természete, illetőleg annak
számszerű hatása, ha ilyen van."

**Áfa tv. 127. § (1) a)**: "Az adólevonási jog gyakorlásának tárgyi feltétele, hogy az adóalany
személyes rendelkezésére álljon a) a 120. § a) pontjában említett esetben a nevére szóló, az ügylet
teljesítését tanúsító számla;"

## The 2665 return (2026)

**Row 31** (guide p.60): "31. sor: Ebbe a sorba kell beírni a fizetendő adót növelő tétel összesen
összegét." Footnote 145: "Áfa tv. 153/C. § (1) bekezdés." And: "A „számlakorrekcióval érintett adó”
mezőben a 31. sor c) oszlopában feltüntetett összegből az áthárított adót tartalmazó számla utólagos
módosítása, érvénytelenítése miatt keletkezett fizetendő adó összeget kell kiemelni. A kapcsolódó
számlamódosításoknak, érvénytelenítéseknek a 2665M-02-K lapon is szerepelnie kell."

**Rows 64, 65, 66** (guide p.67–68), the same paragraph under each: "Abban az esetben, ha a levonható
előzetesen felszámított adó összegét meghatározó tényezőkben utólag, az adólevonási jog keletkezését
követően változás következik be, és ennek eredményeként az eredetileg levonható előzetesen felszámított
adó összege csökken, annak kihatását nem ebben a sorban, hanem a 31. sorban kell figyelembe venni,
fizetendő adót növelő tételként."

**Row 07** (guide p.48): "Ebbe a sorba kell beírni az ügyletek adóalapjának utólagos csökkenésével járó
számlahelyesbítés adatát." Sales rows: "Utólagos számlakorrekció esetén ebben a sorban negatív tétel is
feltüntethető." (e.g. p.47, footnote "Áfa tv. 77-78. §").

**2665M-02-K** (guide p.114): "ha az adatszolgáltatással érintett számlákat a számlakibocsátó módosítja,
vagy érvényteleníti, arról a számla befogadónak adatot kell szolgáltatnia abban a bevallásában, amelyben
a módosítás, érvénytelenítés hatását figyelembe veszi." (footnote: Áfa tv. 10. számú melléklet 9–14.
pont).

**Field ids** (`2665_mezoazonositok.xlsx`, sheet 01-01): row 31 has `[01_01]A31` = `0B0001C0031AA`
(the "számlakorrekcióval érintett adó" field, which the guide's row-109 formula calls "31. sor „a”
rovat"), `[01_01]B31` = `0B0001C0031BA`, `[01_01]C31` = `0B0001C0031CA`. The guide names only column
c and the "a" field for row 31; the app fills those two and leaves b empty.

## Secondary sources

- Adóvilág (author of NAV KI): the buyer "legkésőbb az érvénytelenítő számla kiállításának hónapját
  követő hónap 15. napját magában foglaló adómegállapítási időszakban akkor is meg kell állapítania, és
  be kell vallania, ha az érvénytelenítő számlát eddig az időpontig nem kapta meg" (Áfa tv. 153/C. § (1)
  a)). The seller "a már bevallott fizetendő adót csökkentő tételt legkorábban abban az
  adómegállapítási időszakban veheti figyelembe, amikor az érvénytelenítő számlát a vevő
  rendelkezésére bocsátotta" (153/B. § (1) a)).
- Afapraxis: the seller's decrease "abban a bevallási időszakban kell elvégezni, szükség esetén
  önellenőrzés útján is, amelyben az érvénytelenített számlában felszámított áfa bevallásra került".
  The planning reading of the same article: where no VAT was deducted there is nothing to correct
  (not re-quoted here).
- onadozo.hu: a correction in the original's own period changes rows 64–66 ("a 64-66.sorok lesznek
  ennyivel kevesebbek"); a later expert reply: "a helyes törvényi hivatkozás a 153/C.§".
- eVAT forum #309: users quote the guide's row-31 text and name the eÁFA code "MP31 Fizetendő adót
  növelő tétel az Áfa tv. 153/C alapján".

## NAV Online Számla (interface specification v3.0, EN)

- Line VAT and line gross are optional (XSD `lineVatData`, `lineGrossAmountData` minOccurs="0"; EN
  p.141). The VAT per rate (`summaryByVatRate` with `vatRateVatAmount` and `vatRateVatAmountHUF`) is
  mandatory (EN p.165) and is what NAV checks against net × rate (ID 890, EN p.353). Line nets may
  differ from the summary by one unit (EN p.219).
- Exempt and out-of-scope lines must carry 0 VAT (errors 71, 72, EN p.216). Simplified invoices carry
  no VAT amounts (EN p.149, p.166).
- A storno mirrors its original with every sign reversed and, with the original and earlier
  modifications, sums to zero (EN p.177, warnings 1200–1230). A modification carries only the
  difference (EN p.178–179); `lineOperation` is always `CREATE` (error 60). Every reference points at
  the base invoice (EN p.163); `modificationIndex` is not checked by NAV (EN p.118).

## What the app does (and what it leaves blocked)

- **Buyer's storno, confirmed for 2026** (`RuleBook`, `purchaseStornoCorrection`): the storno is at the
  owner's disposal on its issue date (the owner's decision, 2026-12-29). The correction period is the
  VAT period containing the earlier of that day and the 15th of the month after the issue month, which
  with that decision is the issue date's period. In the original's own period the storno's lines net
  rows 64–66 to zero; in a later period the deducted VAT (VAT × deductible share of the original's
  lines) is a payable-increasing item on row 31 (and its "a" field). Row 31 is rounded on its own, so
  the original's row 66 and the later row 31 may differ by one thousand forints. An original never
  counted in a return gets no row 31 (Afapraxis).
- **2027**: the statute's 2027.I.1. state and the 2765 form were not read, so the 2027 rule is
  provisional.
- **Blocked**: the seller's side (153/B. § (1) a) "legkorábban" against Afapraxis's "the original's
  period"); the VAT effect of a modification and the 2665M sheets (the app builds none); a storno of an
  original whose lines are not all domestic purchases or purchases without VAT.
- **Linking and review**: a storno or modification is linked to its original by the original's number
  and the issuer (NAV `invoiceReference`). A purchase storno that reverses every line of its original
  exactly is confirmed without review; one that differs, or whose original is not stored yet, waits
  for review and holds its return (STORNO_PERIOD_ORDER blocks a storno whose correction period comes before its original's period).
- **Payments**: NAV's description of a storno (its lines with its original and earlier modifications
  sum to zero, interface specification EN p.177) means the chain owes nothing. The app keeps such a
  chain out of the unpaid list and the paid-sales reconciliation while no payment is matched to it; a
  supplier's refund of a purchase storno is the storno's payment, a business expense credit, never
  revenue.
- **Invoices stored earlier**: NAV invoices stored before the mapper read `invoiceReference`,
  `modificationIndex` and the VAT split are mapped again from their stored XML at start; lines the
  owner edited are kept, and an invoice without stored XML is blocked (NAV_XML_MISSING).
