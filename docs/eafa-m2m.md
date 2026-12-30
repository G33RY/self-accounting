# eÁFA M2M: beadás, jogosultságok, analitika és A60

Állapot: 2026-12-30. Ez a dokumentum írja le, hogyan adható be a havi ÁFA-bevallás (2665/2765) és az A60 összesítő nyilatkozat az eÁFA M2M felületen, mit kell ehhez a tulajdonos ügyeihez az analitikába írni, és hol tart a kód. Minden NAV-működésre vonatkozó állítás forrással szerepel; ahol a forrás hallgat vagy kétértelmű, az a [Nyitott kérdések](#nyitott-kérdések) közé került.

Források és jelölésük:

- **spec N. o.**: *eÁFA M2M rendszer, Interfészspecifikáció 2.4* (2026-11-30), PDF-oldalszám (a lábléc „N/283” értéke).
- **APIGW 2.4.1**: *NAV API Gateway interface specification v0.3* (angol), fejezetszám.
- **katalógus N**: a NAV `TAX_CODE_CATALOG_20260904_extended.xlsx` „Sorszám” oszlopa (eVAT GitHub, `docs/standard_adokod`). Az érvényes katalógust a `queryTaxCodeCatalog` adja (spec 65., 199. o.), ez a fájl csak a 2026-09-04-i állapot.
- **minta**: NAV eVAT-M2M mintafájlok: `sample xml 2.0/…` (analitika) és `A60 sample XML/…`.
- **XSD**: `backend/nav/src/main/resources/xsd/ear/{earAPI,earBase,earData,statementData}.xsd`.

## Mi ez, és hol tartunk

Az eÁFA M2M gép-gép felület: az adózó szoftvere tételes, bizonylatszintű áfaanalitikát tölt fel, ebből a NAV előállítja a bevallást, és az adózó jóváhagyása után ez az XML „tölti be jogilag a bevallás funkcióját” (spec 7., 11. o.). Aki eÁFA-n ad be, annak nem kell M-lapot kitöltenie (spec 11. o.). A hitelesítés és az aláírás ugyanaz, mint az Online Számlánál (technikai felhasználó, SHA-512 jelszóhash, SHA3-512 `requestSignature`; spec 11., 13., 18–19. o.).

| Környezet | Alap-URL | OpenAPI |
|---|---|---|
| Teszt | `https://api-test.eafa.nav.gov.hu/analyticsService/v2/<operáció>` | `https://api-test.eafa.nav.gov.hu/v2/xmlapi/public/openapi/` |
| Éles | `https://api.eafa.nav.gov.hu/analyticsService/v2/<operáció>` | `https://api.eafa.nav.gov.hu/v2/xmlapi/public/openapi/` |

(spec 214–215. o.; az éles listában a `queryDeclarationVersion` sora elírásból `api-test`-re mutat, spec 215. o.)

A repó előkészít és a tulajdonos parancsára bead: a jóváhagyott ÁFA-bevallást és A60-at az app egyszer elküldi a NAV-nak ellenőrzésre, beadni viszont csak a tulajdonos kifejezett parancsára ad be, és a beadás mindig kihagyható (a tulajdonos döntései, 2026-12-29; lásd [Mit csinál most a kód](#mit-csinál-most-a-kód-és-mit-nem)). Élő teszthívás még nem sikerült: a NAV átjárója a fejlesztői gépről és a szerverről is elutasítja (lásd [Mit csinál most a kód](#mit-csinál-most-a-kód-és-mit-nem)).

## A beadás folyamata

A 18 művelet listája: spec 14. o. A bevallás és az A60 **két külön feltöltés**: a `manageDeclarationUpload` `declarationSchema` mezője vagy `VAT_DECLARATION`, vagy `A60` (spec 145. o.), és egy feltöltés egy sémájú XML-t visz (`earData.xsd` vagy `statementData.xsd`, spec 146., 149. o.). Egy adózónak egyszerre csak egy érvényes feltöltési azonosítója lehet, az új igénylés a régit azonnal törli (spec 143. o.), ezért a két feltöltés csak egymás után futhat.

| # | Operáció | Kérés lényege | Válasz lényege | Jog |
|---|---|---|---|---|
| 0 | `queryDeclarationVersion` | `declarationSchema` + időszak, jelleg, gyakoriság, `navCorrection` | legmagasabb `version`, `declarationReferenceIndex`, `declarationProcessingId` | Kényelmi (170–177. o.) |
| 1 | `manageAttachmentUpload` (opcionális) | multipart: XML + fájl (PDF/JPEG/PNG), `contentHash` SHA3-512 | `claimCheckId`, 72 óráig él | csak autentikáció (141–143. o.) |
| 2 | `manageDeclarationUpload` | `partitionCount` (≤ 16), `contentHash`, `declarationSchema`, `xsdVersion`, `requestPeriodStart/End`, opcionálisan `attachmentIdList` | `declarationUploadId` (72 óráig él), `cancelledDeclarationUploadId` | Bevallás kezelés (143–148. o.) |
| 3 | `manageDeclarationPartition` | multipart: XML (`declarationUploadId`, `partition`) + octet-stream | ugyanaz visszaigazolva | csak autentikáció (148–150. o.) |
| 4 | `manageDeclarationFinalize` | `declarationUploadId`, `preliminaryConfirmation` = `false` | `declarationProcessingId`; státusz `RECEIVED` | Bevallás kezelés (150–152. o.) |
| 5 | `queryDeclarationProcessingStatus` | `declarationProcessingId`, `declarationSchema` | státusz, validációs üzenetek, hosszú lefutású warningok, eBEV-státusz | Kényelmi (177–185. o.) |
| 6 | `manageDeclarationSubmission` | `declarationProcessingId`, `declarationSchema` | `contentHash`, `declarationSummary` (A60-nál nincs), `bevfeldData` (BEVFELD XML, base64) | Bevallás jóváhagyás (152–153. o.) |
| 7 | `queryDeclarationList` / `queryVatDeclarationData` / `queryDeclarationData` | dátumtartomány, illetve `declarationProcessingId` + séma | beadott bevallások listája; a feltöltött gzip XML; BEVFELD XML | Kényelmi (164–169., 203–204. o.) |

### Lépésenként

0. **Verzió.** A `version` 1-től indul, és ugyanarra az időszakra minden új feltöltésnél pontosan 1-gyel nő; ugrás nem megengedett (spec 30–31., 34. o.). A következő számot a `queryDeclarationVersion` adja (spec 170., 174. o.). Az A60 helyesbítő mintája `CORRECTION` jelleggel `version` = 1-et használ (A60 minta 3), vagyis a számozás a fejadatok egyedi kombinációján belül értendő (spec 33–34. o.).
1. **Melléklet.** Csak a faktorálási szerződéshez kell (spec 28. o.); nálunk nem várható. Legfeljebb 12 fájl, egyenként 100 MB; a `claimCheckId`-nek a finalize-ig élnie kell (spec 142–143. o.).
2. **Feltöltés kezdeményezése.** `xsdVersion`: `eardata_2.0` (bevallás) vagy `statementData_1.0` (A60). Az `eardata_1.0` már nem használható, a múltbeli időszakokra sem (spec 146. o.). A 2027-es változások nem hoznak új XSD-verziót, de 2027-től a 07-es és 08-as melléklap tilos (spec 145. o.). A `requestPeriodStart/End` egyezzen a fejadatokkal (spec 145–146. o.).
3. **Partíciók.** A kliens kiszámolja a kész XML SHA3-512 hash-ét, gzippel tömöríti, és legfeljebb 128 MB-os bájtdarabokra vágja; minden darab egyszer tölthető fel, csere nincs, csak új feltöltési azonosítóval (spec 149., 211. o.). Content-type `multipart/form-data`: az első rész `application/xml`, a második `application/octet-stream` (spec 24., 149. o.). Az aláírás itt eltér: `requestSignature` = nagybetűs SHA3-512( `requestId` + UTC időbélyeg `YYYYMMDDHHmmss` + aláírókulcs + nagybetűs SHA3-512(octet-stream) ) (APIGW 2.4.1). Minden más műveletnél a fájlhash elmarad (APIGW 2.4.2).
4. **Véglegesítés.** A NAV ellenőrzi, hogy minden bejelentett partíció és melléklet megjött (különben `DECLARATION_PARTITION_NOT_FOUND`), majd `RECEIVED` státusszal eltárolja a bevallást (spec 151., 211. o.).
5. **Lekérdezés (poll).** `declarationStatus`: `RECEIVED` → `PROCESSING` → `BEVFELD_CHECK` → `FINISHED` vagy `ABORTED`; beadás után `SUBMITTED` (spec 178. o.). Az `ABORTED` blokkoló hibát jelent; javítva, új verzióval újra kell tölteni (spec 211., 213. o.). Az üzenetek: `technicalValidationMessages` (`ERROR`) és `businessValidationMessages` (`ERROR`/`WARN`/`INFO`, `pointer.lineNumber` mutat az analitikasorra; spec 182–183. o.). A `longRunWarningStatus` (`POST_EVALUATOR_PROCESSING`, `POST_EVALUATED`, `POST_EVALUATOR_FAILED`, `POST_EVALUATOR_ABORTED`) nem feltétele a beadásnak, de érdemes megvárni (spec 178–179., 184. o.). Az `ebevStatus` értékei: `PENDING_MULTIPLE_APPROVALS`, `PENDING_AUTHORIZATION` (jogosultsághiány miatt áll), `EBEV_READY` (az eBEV befogadta) (spec 184–185. o.). Lekérdezési gyakoriságot a spec nem ad meg.
6. **Beadás = jóváhagyás.** Csak `FINISHED` státuszú bevallás vagy A60 adható be; `FINISHED` állapotban 30 napig marad, utána automatikusan `ABORTED` lesz, és elölről kell kezdeni (spec 153. o.). Nálunk ez a lépés a tulajdonos jóváhagyása után fut (app-terv, 2. fázis).
7. **Utólag.** A `queryDeclarationList` csak az **M2M-en** beküldött bevallásokat és nyilatkozatokat listázza, legfeljebb 35 napos `taxpointDateFrom..To` ablakban (a kezdőnap nem lehet jövőbeli), és legfeljebb 100 találatot ad (spec 166–167. o.). A `queryVatDeclarationData` a feltöltött gzip XML-t adja vissza, csak `SUBMITTED` státusznál, a beadástól számított 90 napig (spec 204. o.). A `queryDeclarationData` a BEVFELD XML-t adja (spec 164–166. o.).

### Önellenőrzés, helyesbítés, javítás

- A `declarationMethod` értéke `BASE`, `SELF_CHECK` (önellenőrzés) vagy `CORRECTION` (helyesbítés) (spec 31. o.). Módosítani csak korábban sikeresen beadott, `SUBMITTED` bevallást lehet; a `modificationReference/declarationReferenceId` annak a feldolgozási azonosítója, a `declarationReferenceIndex` 1-től nő (spec 32–34. o.). Alapbevallásban a `modificationReference` tilos (spec 33. o.).
- Az önellenőrzés a **teljes** bevallást tartalmazza, csak a javított mezők térnek el (spec 34. o.). Kell hozzá az `originalDeclarationSummary` (az eredeti fő számok ezer forintban; spec 28., 69–70. o.) és a 04-es melléklap (`selfCheckAttachment`, ismételt önellenőrzésnél `repeatedSelfCheck` = true; spec 77. o.).
- NAV-felhívásra javításnál: `navCorrection` = true, `barCodeReference` kitöltve, és a jelleg ugyanaz, mint a javított bevallásé (spec 31., 33–34. o.).
- Warning jelzi, ha az M2M-en beadott alapbevallás 15 napon belüli önellenőrzésénél pótlékot számoltak (E0016, spec 262. o.), illetve ha MP31-es tétel kerül önellenőrzésbe, amit a következő bevallásban kellene rendezni (E0017, spec 262. o.).
- Az A60 javítását lásd az [A60](#a60-összesítő-nyilatkozat) fejezetben.

### Korlátok

| Mi | Érték | Forrás |
|---|---|---|
| Nem fájlfeltöltő kérés törzse | ≤ 10 MB, egysoros XML | spec 24–25. o. |
| Partíció | ≤ 128 MB (tömörítve), ≤ 16 db | spec 25., 145., 149. o. |
| Melléklet | ≤ 100 MB, ≤ 12 db, PDF/JPEG/PNG | spec 142. o. |
| Válaszidő | jellemzően < 200 ms; szinkron timeout 5 s; abszolút 60 s, és a timeout nem jelenti, hogy a művelet sikertelen | spec 25. o. |
| Időbélyeg | szerveridő ± 1 nap | spec 17. o. |
| `requestId` | `[+a-zA-Z0-9_]{1,30}`, sikeres kérésenként egyedi | spec 17. o. |
| Forgalomkorlátozás | „várható”, túllépéskor HTTP 429 `TOO_MANY_REQUESTS`; számszerű keret nincs megadva | spec 25., 208., 210. o.; APIGW 2.5 |
| Karbantartás | HTTP 503 `SERVICE_UNAVAILABLE` | spec 25., 210. o. |

A HTTP 200 nem jelent üzleti sikert; a hibakód a `funcCode`/`errorCode`-ban jön (spec 24. o.). A felhasználóra vagy az adózóra vonatkozó hibák egy része HTTP 500 (`NOT_REGISTERED_CUSTOMER`, `INVALID_USER_RELATION`; spec 207. o.).

## Jogosultságok

A jogosultság kétszintű (spec 11. o.):

1. **Interfész-hozzáférés:** a NAV Felhasználókezelőben, a Felhasználók menüben az elsődleges felhasználó (az adózó, a törvényes képviselője vagy az állandó meghatalmazottja) engedi meg, hogy a technikai felhasználó elérje az eÁFA gépi interfészét (4.1. pont).
2. **VM2M-jogok:** az eÁFA webes felületén állíthatók be, SSO-val (4.2. pont).

Technikai felhasználót csak elsődleges felhasználó hozhat létre; a teszt- és az éles felhasználók és kulcsok nem cserélhetők fel (spec 8., 11–12. o.). Az ONYA-t a spec nem említi.

| Jog | Operációk |
|---|---|
| VM2M Kényelmi szolgáltatások, lekérdezések | `queryCustomsDeclarationDigest` (157. o.), `queryCustomsDeclarationTaxCode` (162. o.), `queryDeclarationData` (164. o.), `queryDeclarationList` (167. o.), `queryDeclarationVersion` (170. o.), `queryDeclarationProcessingStatus` (177. o.), `queryDocumentList` (185. o.), `queryDocumentListResult` (187. o.), `queryInvoiceTaxCode` (195. o.), `queryTaxCodeCatalog` (199. o.), `queryVatDeclarationData` (203. o.) |
| VM2M Bevallás kezelés | `manageDeclarationUpload` (143. o.), `manageDeclarationFinalize` (150. o.) |
| VM2M Bevallás jóváhagyás | `manageDeclarationSubmission` (152. o.) |
| külön jog nem kell (csak autentikáció) | `manageAttachmentUpload` (141. o.), `manageDeclarationPartition` (148. o.; azért, mert az upload ID már jogosultsághoz kötött) |
| a spec nem nevez meg jogot | `queryAttachmentList`, `purgeAttachment` (154–156. o.) |

Hiányzó jog esetén a válasz `FORBIDDEN` (HTTP 403; spec 207., 209. o.), `QUERY_ROLE_FORBIDDEN` vagy `FILING_ROLE_FORBIDDEN` (spec 19., 223. o.); beadás közben pedig `ebevStatus` = `PENDING_AUTHORIZATION` (spec 184. o.).

**Ellentmondás a spec-ben:** a 12. oldal szerint „az eÁFA M2M-hez beállított technikai felhasználó teljes jogú felhasználónak minősül, tehát a bevallás beadására is képes”, és a szerepek szétválasztása az ügyviteli szoftver dolga. A 11. oldal és az operációnkénti „Szükséges jogosultság” sorok viszont külön jogokat írnak le. Az app-terv szabálya (az éles lekérdező felhasználó csak lekérdezési jogot kap, a beadási jogú felhasználó külön van, és csak a 2. fázistól) a granulált jogokra épül; hogy ez a NAV-nál valóban így állítható-e, nyitott kérdés.

## Az analitika ennél az adózónál

### Viszony az Online Számlához

- M2M-en az adózó a bevallási időszak **teljes és tételes** áfaanalitikáját küldi: minden bizonylatot, ami a fizetendő vagy a levonható adót befolyásolja (spec 26., 28., 47. o.). Az M2M-ben nincs olyan mód, hogy a NAV előtöltött tervezetét csak kiegészítjük. Az előtöltött tervezet a webes eÁFA csatorna sajátja (research `afa.md` 2. fejezet), az M2M spec ilyet nem ír le. Vagyis a belföldi Online Számla-számlákat is nekünk kell sorról sorra beküldeni.
- A NAV az Online Számla-adatokkal **ellenőriz**, és figyelmeztet: nullás analitika, holott van számlaadat (E0007, 258. o.); a mi adókódunk eltér a NAV által a számlához képzett kódtól (PE0001, 262. o.); levonásba helyezett számla nincs az Online Számlában (PE0002, 263. o.); a levonásba helyezett számla az adatszolgáltatás szerint fizetendő (PE0003, 263. o.); a partner adószáma eltér (PE0009, 266. o.); fizetendő tétel hiányzik (PE0012/PEF0002, 268. o.); 27%-os fizetendő tételhez nincs MP07 (PEF0003, 269. o.). Ezek az I. melléklet WARNING-fejezetében vannak (256–275. o.); a figyelmeztetés nem akadályozza a beadást (spec 213. o.).
- Segédműveletek: a `queryInvoiceTaxCode` egy Online Számla-számlához megadja a NAV-képzett adókódokat és az áfa-releváns warningokat (spec 195–198. o.); a `queryDocumentList`/`queryDocumentListResult` aszinkron listázza az időszak bizonylatait (35 napos ablak, az eredmény 24 óráig elérhető; spec 185–188. o.).
- A `taxpointDate`-et nem szabad egyszerűen az Online Számla teljesítési dátumából venni (spec 53. o.).

### Minden tételre érvényes szabályok

- `lineNumber` 1-től, hézag és ismétlés nélkül; a `totalRowCount` egyezzen a sorok számával (spec 48., 51. o.). Nullás bevallás: `totalRowCount` = 0, tétel nélkül (spec 49. o.).
- `sourceDocumentId`: a bizonylat eredeti sorszáma, nem a belső azonosító; egy számla több soron is szerepelhet, adókódonként (spec 51. o.). A számlát nem szabad összevontan szerepeltetni (spec 52. o.). `sourceDocumentType`: `INVOICE` a belföldi, a közösségi és a harmadik országbeli számla is (spec 52. o.).
- `taxpointDate`: fizetendő tételnél az adófizetési kötelezettség keletkezésének napja, és az időszakba kell esnie; levonható tételnél a levonási jog megnyílásának napja, ami az időszakba vagy korábbra eshet. Ha nem tároljuk napra pontosan, az időszak utolsó napja is helyes (spec 7–8., 53. o.).
- `invoiceModificationOrCancellation`: alapból `false`; `true` csak MP31-gyel együtt (spec 53–54. o.). Sztornónál és módosításnál a `taxBase`/`taxAmount` negatív is lehet (spec 66. o.).
- `partnerStatus`: `DOMESTIC` (magyar adószámos partner, az alanyi adómentes is) → `domesticTaxData/taxNumber` (8 jegy) és `partnerName` kötelező; `OTHER` (külföldi) → `communityVatNumber` országkóddal (`[A-Z]{2}[0-9A-Z]{2,13}`; ha nem ismert: `0000`) vagy `thirdStateTaxId`, ha tároljuk; `PRIVATE_PERSON` (magánszemély) → adószám nélkül (spec 57–59. o.). A cím nem kötelező (spec 60. o.); Írországban az irányítószám `0000` (spec 61. o.).
- `taxPosition`: legfeljebb egy `PAYABLE`, egy `DEDUCTIBLE`, és egy `OTHER`, ami nem állhat mással együtt. Az összeg forintban, két tizedessel; a NAV az adókód kulcsa alapján összeveti az adóalapot és az adót, és eltérésnél blokkol (spec 65–66. o.).
- `standardTaxCode` kötelező; az `ownTaxCode` opcionális, de segíti a hibakeresést (spec 64–65. o.).

### Esetek

| # | Eset | Partner | `standardTaxCode` (forrás) | Pozíció | Sor | A60 |
|---|---|---|---|---|---|---|
| 1 | Kimenő belföldi B2B szolgáltatás 27% | `DOMESTIC` + törzsszám + név | `MP07` (spec 269. o., PEF0003; katalógus 48) | `PAYABLE`: alap, 27% adó | 07 (katalógus 48) | – |
| 2 | Kimenő uniós B2B szolgáltatás, 37. § (1), EUFAD37 | `OTHER` + `communityVatNumber` + név | `DH91 DH92` (minta 015, 22. tétel; katalógus 188) | `OTHER`: alap = forint-ellenérték, `taxAmount` 0 (minta 015) | 91 + 92 (katalógus 188) | 03 |
| 3 | Bejövő uniós B2B szolgáltatás (Google IE, Meta IE, AWS LU, SaaS), önadózás 27% | `OTHER` + `communityVatNumber` + név | `MP18 MD67` (minta 002, 12. tétel; katalógus 99) | `PAYABLE` és `DEDUCTIBLE`, mindkettő alap + 27% (minta 002) | 18 + 67 (katalógus 99) | 04 |
| 4 | Bejövő nem uniós szolgáltatás | `OTHER` + `thirdStateTaxId`, ha tároljuk | `MP27 MD67` (katalógus 112; NAV-mintában nincs) | `PAYABLE` + `DEDUCTIBLE` | 27 + 67 (katalógus 112) | – |
| 5 | Bejövő belföldi számla 27% | `DOMESTIC` + törzsszám + név | `MD66` (spec 68. o.; katalógus 156) | `DEDUCTIBLE` | 66 (katalógus 156) | – |
| 6 | Bejövő számla alanyi adómentes (AAM) szállítótól | `DOMESTIC` + törzsszám (spec 57. o.) | `KL V00`, vagy a számla kihagyható (spec 67. o.; katalógus 193) | `DEDUCTIBLE`, 0 levonható | – | – |
| 7 | Közösségen belüli termékbeszerzés 27% (Áfa tv. 19. § a)) | `OTHER` + `communityVatNumber` + név | `MP14 MD69` (spec 2.4, személyautó-példa; MPnn/MDnn = nn. sor, eVAT Readme) | `PAYABLE` és `DEDUCTIBLE`, alap + 27% | 14 + 69 | 02 – az A60 termékbeszerzési listáját a rendszer nem állítja össze, ezért ilyen A60-nál a beküldés blokkol (`EAFA_A60_GOODS_UNSUPPORTED`) |
| 8 | Import áfa vámhatározatból (Áfa tv. 155. §) | – | `MD70` volna, de a spec nem írja le a határozat partneradatait: nincs sora, blokkol (`EAFA_NO_TABLE_ROW`) | – | 70 (kézi kitöltés az útmutatóval) | – |

Megjegyzések az esetekhez:

- **1.** A NAV-képzett kódot a `queryInvoiceTaxCode` adja; ha eltér a miénktől, PE0001 figyelmeztetést kapunk (spec 262. o.), ezért beküldés előtt érdemes összevetni.
- **2–4.** Belföldi beszerzési kód (MD63–MD66, MD68, MD72–MD75) `OTHER` partnerrel figyelmeztetést ad (E0012), uniós vagy harmadik országbeli kód (MD67, MP01–MP03 stb.) `DOMESTIC` partnerrel szintén (E0013) (spec 260. o.). A 3. és 4. eset számlája nincs az Online Számlában, ezért a tulajdonos dokumentumaiból kerül be. A PE0002 feltétele nem zárja ki a külföldi számlát, így ezekre figyelmeztetés várható (nyitott kérdés).
- **3.** Az MP18 a 2665 18. sorát, az MD67 a 67. sort jelenti (katalógus 99). Az A60 04-es lapjára ugyanez az ügylet kerül (A60 minta 2: `standardTaxCode` = `MP18`).
- **5. Részleges levonás.** Ha a levonást az Áfa tv. 124. § százalékban korlátozza, kell a `deductionOptions`: a `taxBase`/`taxAmount` a számla szerinti teljes összeg, a `deductionRate` a levonható hányad (0 < x < 1, négy tizedes), a `deductionAmount` a ténylegesen levont összeg (spec 67–69. o.). MD64/MD65/MD66 mellett a `deductionRate` kötelező (spec 68. o.). A spec saját példája a telefon: `MD66`, alap 370, adó 100, `deductionRate` 0.7, `deductionAmount` 70 (spec 68. o.). Személyautó üzemeltetése: a jogszabály szerint 50% nem vonható le (Áfa tv. 124. § (4), research `afa.md` 3. fejezet); kódolása ugyanígy várható, de erre a spec nem ad példát. Teljesen tiltott tétel (üzemanyag, vendéglátás): `KL V00`, `deductionOptions` nélkül; ha egy számlán eltérő levonhatóságú tételek vannak, külön sorba kell őket tenni (spec 67–69. o.).
- **6.** Ha a számla minden tétele `KL V00`, és máshol sem kell szerepelnie, az egész számla kihagyható; ha mégis szerepel, minden tétele `KL V00` (spec 67. o.).

### Összegzés és kerekítés

- A tételsorokon nyers, kerekítetlen értékek állnak (spec 66. o.). A `declarationSummary` viszont ezer forintban van: előbb bevallási soronként összeadjuk a tételeket, utána kerekítünk matematikai szabállyal (spec 71. o.). A `sumAccountedTax` = fizetendő − levonható − `sumResidualTax`. Pozitív vagy nulla érték a `sumPayableTax`-ba kerül (nullánál is kötelező, 0-val); negatív érték a `sumDeductibleTax`-ba (ha visszaigényeljük, ekkor `declarationStatements` is kell) vagy a `sumTransferableTax`-ba (spec 72–73. o.). Az előző havi `sumTransferableTax` lesz a következő havi `sumResidualTax` (spec 71., 73. o.). Az eltérés ERROR (spec 71. o.).
- Korlátozott levonásnál csak a levonható részt szabad összesíteni (spec 72. o.).
- A 03-as melléklapot a NAV maga készíti az analitikából (spec 65., 73. o.); nálunk melléklap nem várható.

### XML-vázlat (illusztráció; XSD-n átmegy, NAV-on nem próbált)

Egy havi alapbevallás: egy EUFAD37-es értékesítés és egy ír szolgáltatás-beszerzés. A szerkezet a 008-as és 002-es NAV-mintát követi; a számok és azonosítók kitaláltak. 2026-12-27-én `xmllint --schema`-val átment a repó `earData.xsd`-jén, de NAV üzleti validáció (adókód, összegzés, Online Számla-egyeztetés) nem futott rajta.

```xml
<!-- ILLUSZTRÁCIÓ: XSD-valid, NAV-on nem próbált; értékek kitaláltak -->
<data:VatDeclarationData xmlns:data="http://schemas.nav.gov.hu/EAR/2.0/data"
                         xmlns:base="http://schemas.nav.gov.hu/EAR/2.0/base">
  <data:declarationInfo>
    <base:taxNumber>12345678</base:taxNumber>
    <base:declarationType>NONE</base:declarationType>
    <base:declarationKind>NONE</base:declarationKind>
    <base:declarationFrequency>MONTHLY</base:declarationFrequency>
    <base:declarationPeriodStart>2027-03-01</base:declarationPeriodStart>
    <base:declarationPeriodEnd>2027-03-31</base:declarationPeriodEnd>
    <base:version>1</base:version>
    <base:declarationMethod>BASE</base:declarationMethod>
    <base:navCorrection>false</base:navCorrection>
  </data:declarationInfo>
  <data:vatAnalytics>
    <data:totalRowCount>2</data:totalRowCount>
    <data:vatAnalyticsItem>                                  <!-- 2. eset: EUFAD37 -->
      <data:lineNumber>1</data:lineNumber>
      <data:sourceDocumentId>EV-2027-0012</data:sourceDocumentId>
      <data:sourceDocumentIssueDate>2027-03-31</data:sourceDocumentIssueDate>
      <data:sourceDocumentType>INVOICE</data:sourceDocumentType>
      <data:taxpointDate>2027-03-31</data:taxpointDate>
      <data:invoiceModificationOrCancellation>false</data:invoiceModificationOrCancellation>
      <data:partnerInfo>
        <data:partnerStatus>OTHER</data:partnerStatus>
        <data:partnerTaxData><data:communityVatNumber>DE123456789</data:communityVatNumber></data:partnerTaxData>
        <data:partnerName>Example GmbH</data:partnerName>
      </data:partnerInfo>
      <data:taxInformation>
        <data:standardTaxCode>DH91 DH92</data:standardTaxCode>
        <data:taxPosition>
          <data:positionType>OTHER</data:positionType>
          <data:taxBase>400000</data:taxBase>
          <data:taxAmount>0</data:taxAmount>
        </data:taxPosition>
      </data:taxInformation>
    </data:vatAnalyticsItem>
    <data:vatAnalyticsItem>                                  <!-- 3. eset: ír SaaS, önadózás -->
      <data:lineNumber>2</data:lineNumber>
      <data:sourceDocumentId>IE-INV-0001</data:sourceDocumentId>
      <data:sourceDocumentIssueDate>2027-03-31</data:sourceDocumentIssueDate>
      <data:sourceDocumentType>INVOICE</data:sourceDocumentType>
      <data:taxpointDate>2027-03-31</data:taxpointDate>
      <data:invoiceModificationOrCancellation>false</data:invoiceModificationOrCancellation>
      <data:partnerInfo>
        <data:partnerStatus>OTHER</data:partnerStatus>
        <data:partnerTaxData><data:communityVatNumber>IE1234567X</data:communityVatNumber></data:partnerTaxData>
        <data:partnerName>Example Ireland Ltd</data:partnerName>
      </data:partnerInfo>
      <data:taxInformation>
        <data:standardTaxCode>MP18 MD67</data:standardTaxCode>
        <data:taxPosition>
          <data:positionType>PAYABLE</data:positionType>
          <data:taxBase>50000</data:taxBase>
          <data:taxAmount>13500</data:taxAmount>
        </data:taxPosition>
        <data:taxPosition>
          <data:positionType>DEDUCTIBLE</data:positionType>
          <data:taxBase>50000</data:taxBase>
          <data:taxAmount>13500</data:taxAmount>
        </data:taxPosition>
      </data:taxInformation>
    </data:vatAnalyticsItem>
  </data:vatAnalytics>
  <data:declarationSummary>                                 <!-- ezer Ft: 18. sor 14, 67. sor 14 -->
    <data:sumAccountedTax>0</data:sumAccountedTax>
    <data:sumPayableTax>0</data:sumPayableTax>
  </data:declarationSummary>
</data:VatDeclarationData>
```

## A60 összesítő nyilatkozat

Az eÁFA M2M fogad A60-at a `statementData.xsd` szerint (namespace `http://schemas.nav.gov.hu/EAR/2.0/statement`), külön feltöltésként, `declarationSchema` = `A60`-nal, ugyanazzal az upload → partition → finalize → status → submission lánccal (spec 113., 145., 152–153. o.). Ha egy időszakban nem volt közösségi ügylet, arra az időszakra nem kell A60, nullás sem (spec 113. o.).

**Fejadatok** (`statementInfo`; spec 114–117. o.; XSD `earBase:StatementInfoType`):

- `vatIdentificationNumber`: a saját közösségi adószám `HU` nélkül (8 jegy, A60 minta 1).
- Egyéni vállalkozónál kötelező a `taxIdentificationNumber` (adóazonosító jel, 10 jegy), a `surName` és a `firstName`; a `taxpayerTitle` opcionális.
- `statementMethod`: `BASE` vagy `CORRECTION`.
- `statementFrequency`: `MONTHLY` | `QUARTERLY` | `QUARTERLY_TO_MONTHLY` | `MONTHLY_TO_QUARTERLY`. A negyedévesre visszatérés csak annak lehetséges, aki „nem havi áfabevalló” (spec 114. o.), ezért nálunk `MONTHLY`.
- `statementPeriodStart/End`: a naptári hónap; töredékidőszak is lehet, például ha a közösségi adószám hónap közben indult.
- `version`: 1-től, ugrás nélkül.

**03-as lap, `intraCommunitySupplyOfServicesList/intraCommunitySupplyOfServicesItem`** (spec 127–129. o.): `countryCode` (uniós enum), `customerVatIdentificationNumber` (a vevő közösségi adószáma országkód **nélkül**, spec 119. o.), `valueOfSupplyOfServicesWithoutVAT`. Csak 37. § (1) szerinti szolgáltatás kerül ide, előleggel együtt.

**04-es lap, `intraCommunityAcquisitionsOfServicesList/intraCommunityAcquisitionsOfServicesItem`** (spec 129–131. o.): `countryCode`, `serviceProviderVatIdentificationNumber` (ha nem ismert: `0`, és az ismeretlen partnereket tagállamonként egy sorba vonjuk össze; spec 130. o.; az analitikában ugyanez `0000`, spec 59. o.), `valueOfAcquisitionsOfServicesWithoutVAT`. A 37. § (1)-en kívüli fordított adós szolgáltatás (például ingatlanhoz kapcsolódó) nem kerül ide (spec 130. o.).

**Összegek és sorok:** a lapokon ezer forintra kerekített, ezer forintos egész szám áll (`StatementValueType`, legfeljebb 12 jegy; spec 119., 129., 131. o.). A kerekítés módját a 119. oldal nem írja le; a bevallásnál matematikai kerekítés van (spec 71. o.). Alapnyilatkozatban partnerenként és időszakonként egy sor lehet (spec 127., 129. o.), ezért partnerenként összesítünk. Az opcionális `sourceDocumentList/sourceDocumentItem` (`sourceDocumentId`, `standardTaxCode`, `taxBase` **forintban**, opcionálisan `taxBaseInInvoiceCurrency` és `currency`) tételesen alátámasztja a sort (spec 140. o.; A60 minta 2). Az ügylet arra az időszakra kerül, amelyben az adófizetési kötelezettség keletkezett, utólagos ellenérték-módosításnál pedig arra, amelyben az igénybevevő a korrekcióról értesült (spec 119. o.). Az A60-nak egyeznie kell az időszak bevallásával (spec 119. o.); a 2665-ben a 92. sor a 03-as, a 18. sor a 04-es lap összegével egyenlő (research `afa.md` 4–5. fejezet).

**Helyesbítés** (spec 117–118., 127., 136. o.; A60 minta 3): `statementMethod` = `CORRECTION`, a fejben `modificationReference` (az XSD-ben ez a neve, a spec `statementModificationReference`-nek hívja) `statementReferenceId`-vel (az előzmény-A60 `declarationProcessingId`-je, A60 minta 3 megjegyzése) és `statementReferenceIndex`-szel; NAV-felhívásra `barCodeReference` is. A tételek `category` mezője `DELETE` vagy `NEW`; partnerenként legfeljebb 2 sor lehet, és opcionálisan kitölthető a `reasonsForCorrectionForSupplyAndAcquisitionsOfServices` (`taxIdentificationNumberOrCountryCodeCorrection`, `amountDataCorrection`, `periodDateCorrection`). Helyesbíteni csak az adót és az adóalapot nem érintő hibát lehet, az elévülési időn belül (spec 136. o.). A NAV maga is javíthat, illetve 15 napon belül hiánypótlásra hívhat fel (spec 136. o.).

### A60 XML-vázlat (illusztráció; XSD-n átmegy, NAV-on nem próbált)

A szerkezet az 1–2. A60-mintát követi; az értékek kitaláltak. A `statementData.xsd`-n átment (2026-12-27), a NAV-on nem próbált.

```xml
<!-- ILLUSZTRÁCIÓ: XSD-valid, NAV-on nem próbált -->
<st:statementData xmlns:st="http://schemas.nav.gov.hu/EAR/2.0/statement"
                  xmlns:base="http://schemas.nav.gov.hu/EAR/2.0/base">
  <st:statementInfo>
    <base:taxIdentificationNumber>8123456789</base:taxIdentificationNumber>
    <base:surName>Minta</base:surName>
    <base:firstName>Elek</base:firstName>
    <base:vatIdentificationNumber>12345678</base:vatIdentificationNumber>
    <base:statementMethod>BASE</base:statementMethod>
    <base:statementFrequency>MONTHLY</base:statementFrequency>
    <base:statementPeriodStart>2027-03-01</base:statementPeriodStart>
    <base:statementPeriodEnd>2027-03-31</base:statementPeriodEnd>
    <base:version>1</base:version>
  </st:statementInfo>
  <st:intraCommunitySupplyOfServicesList>                   <!-- 03-as lap -->
    <st:intraCommunitySupplyOfServicesItem>
      <st:countryCode>DE</st:countryCode>
      <st:customerVatIdentificationNumber>123456789</st:customerVatIdentificationNumber>
      <st:valueOfSupplyOfServicesWithoutVAT>400</st:valueOfSupplyOfServicesWithoutVAT>
    </st:intraCommunitySupplyOfServicesItem>
  </st:intraCommunitySupplyOfServicesList>
  <st:intraCommunityAcquisitionsOfServicesList>             <!-- 04-es lap -->
    <st:intraCommunityAcquisitionsOfServicesItem>
      <st:countryCode>IE</st:countryCode>
      <st:serviceProviderVatIdentificationNumber>1234567X</st:serviceProviderVatIdentificationNumber>
      <st:valueOfAcquisitionsOfServicesWithoutVAT>50</st:valueOfAcquisitionsOfServicesWithoutVAT>
      <st:sourceDocumentList>
        <st:sourceDocumentItem>
          <st:sourceDocumentId>IE-INV-0001</st:sourceDocumentId>
          <st:standardTaxCode>MP18</st:standardTaxCode>
          <st:taxBase>50000</st:taxBase>
        </st:sourceDocumentItem>
      </st:sourceDocumentList>
    </st:intraCommunityAcquisitionsOfServicesItem>
  </st:intraCommunityAcquisitionsOfServicesList>
</st:statementData>
```

## Mit csinál most a kód, és mit nem

Bekapcsolás: `EAFA_BASE_URL` (üres = ki). Ugyanazt a NAV technikai felhasználót, adószámot és software-blokkot használja, mint az Online Számla (`NAV_*`).

| Rész | Hol | Mit csinál |
|---|---|---|
| Olvasó kliens | `backend/nav/…/eafa/EafaClient.kt` | `queryTaxCodeCatalog`, `queryInvoiceTaxCode`, `queryDeclarationList` |
| Előkészítő és beadó kliens | `backend/nav/…/eafa/EafaSubmissionClient.kt` | `queryDeclarationVersion`, `manageDeclarationUpload`, `manageDeclarationPartition` (gzip, APIGW 2.4.1 multipart aláírás, ≤ 16 partíció), `manageDeclarationFinalize` (`preliminaryConfirmation=false`), `queryDeclarationProcessingStatus`, `queryDeclarationData` (BEVFELD), `manageDeclarationSubmission`; hívásonként egy kísérlet. Az előkészítő fele (`EafaPreparationClient`) nem tud beadni. |
| XML-írók | `backend/nav/…/eafa/` | analitika (`eardata_2.0`) és A60 (`statementData_1.0`), XSD-ellenőrzéssel; golden fájlok a NAV-mintákra (002, 008, 015; A60 1–3) és az 1–6. esetre |
| Előkészítés | `backend/app/…/filing/internal/eafa/` | jóváhagyáskor `eafa_submission` sorok (bevallás, és A60, ha van sora); az `eafa-prepare` feladat egyszer feltölti és véglegesíti; az `eafa-status` 5 percenként követi. Feltöltés előtt az analitika soronkénti összege egyezik a jóváhagyott sorokkal, az A60 a jóváhagyott A60-sorokkal; eltérésnél `BLOCKED`, semmi nem megy fel. |
| Beadás | `backend/app/…/filing/api/EafaSubmitCommands.kt` | csak a tulajdonos parancsára (web: `confirm=SUBMIT` + `If-Match`; Telegram: egyszer használható, 10 perces második gomb); előbb a parancs rögzül és a sor `READY → SUBMITTING` lesz, csak utána hív a NAV-hoz. Válasz nélküli beadás: `SUBMIT_UNCONFIRMED`, státuszlekérdezés dönti el, újra soha nem ad be. |
| Kihagyás | ugyanott | bármikor a NAV-os beadás előtt; a bevallás jóváhagyott marad, a kézi út és az ÁNYK XML működik |
| Önellenőrzés, helyesbítés | `SelfCheckSheets`, `EafaSubmissions.navCorrection` | önellenőrzés csak M2M-en beadott bevallásra; NAV-kérte helyesbítés a levél 10 jegyű vonalkódjával; A60-helyesbítés, ha a partnersorok változtak |
| Tesztek | `EafaSubmissionIT`, `EafaArchitectureTest`, `EafaSubmissionClientTest`, `EafaXmlWriterTest`, `EafaDocumentBuilderTest` | hamis NAV-szerverrel, hálózat nélkül |

Állapotok: `PREPARING → PROCESSING → READY → SUBMITTING → SUBMITTED → EBEV_READY` vagy `PENDING_AUTHORIZATION`; `SUBMITTING → SUBMIT_UNCONFIRMED`; továbbá `BLOCKED`, `ABORTED`, `EXPIRED` (30 nappal a NAV ellenőrzése után; 5 nappal előtte figyelmeztetés), `GAVE_UP` (429/5xx/időtúllépés 6 próba után, 5 perctől 1 óráig duplázva; vagy jogosultsági hiba), `SKIPPED`.

Az önellenőrzési pótlék szabálya (Art. 209–212. §) **be van állítva** (`SelfCheckSurchargeRules`, a tulajdonos 2026-12-30-án megerősítette), és az M2M önellenőrzés pótlékát ez számolja. A napok számítása a NAV útmutatóiból és kalkulátorából jön, nem a törvényből, ezért a szabály előzetesként jelöli. A pótlékot a feltöltéskor, a beadás napjára számolja. A szabálykönyv az MNB-alapkamatot 2026-12-30-ig ismeri; ezt az `mnb-base-rate` feladat naponta bővíti az MNB alapkamat-webszolgáltatásából (`alapkamat.asmx`), így az alapkamat a legutóbbi sikeres ellenőrzés napjáig ismert. Ha az MNB válasza ellentmond a szabálykönyv megerősített adatainak vagy hézagot hagy, a rendszer nem használja, és `MNB_BASE_RATE_REJECTED` jelzést ad. Egy még nem ismert napra a pótlékot igénylő önellenőrzés blokkoló jelzést kap (`EAFA_SURCHARGE_RATE_UNKNOWN`).

**Élő teszt, 2026-12-27, fejlesztői gép:** minden kérés a `https://api-test.eafa.nav.gov.hu`-ra (a sima `GET /` és a nyilvános `/v2/xmlapi/public/openapi/` is), valamint a `GET https://api.eafa.nav.gov.hu/v2/xmlapi/public/openapi/` HTTP 200-at adott, de egy HTML „Request Rejected … Your support ID is: …” oldallal (F5-szerű WAF-tiltás). Ugyanerről a gépről az Online Számla TEST működik. A support ID-kat (kérésenként egyet) a tulajdonos megőrizte a NAV-megkereséshez; a nyilvános repóban nincsenek.

A tiltás nem eÁFA-hibaválasz: a spec szerint ezek XML-ek (`GeneralExceptionResponse`/`GeneralErrorResponse`, spec 205–212. o.), és már a hitelesítés nélküli OpenAPI-oldal is tiltva van. **A jogosultságok ezért nincsenek ellenőrizve, eÁFA-adatot nem kaptunk.** Az Online Számla TEST-be feltöltött számlák (27% belföldi, EUFAD37 uniós szolgáltatás, AAM, STORNO) mind `DONE` státuszt kaptak, figyelmeztetés nélkül; ezekre a `queryInvoiceTaxCode` lesz az első valódi próba.

**Élő teszt, 2026-12-30, szerver:** a NAV átjárója a szerverről indított éles kapcsolatpróbát is elutasította. A tiltás tehát nem egy hálózathoz (a fejlesztői gép címéhez) kötött. A tulajdonos aznap jelezte a NAV-nak a Levélküldés űrlapon (lásd lent, „Hová jelezzük”).

### Hová jelezzük

- **Éles hiba:** a NAV Levélküldés űrlapja, https://nav.gov.hu/ugyfeliranytu/keressen_minket/levelkuldes, „az eÁFA-rendszer gép-gép kapcsolatát érintő informatikai hibák” tárggyal (forrás: https://nav.gov.hu/print/ado/eafa/informaciok/Felkeszules_az_eAFA_hasznalatara).
- **M2M fejlesztői kérdés:** `eafa_m2m@nav.gov.hu`. Ez váltja a spec 216. oldalán szereplő `init.eafa_teszt_support@nav.gov.hu` címet.

## Nyitott kérdések

1. **WAF-tiltás oka.** Mivel a szerverről is tiltott (2026-12-30), nem a fejlesztői gép hálózata az ok; marad a geo-szabály, a kliensjellemző (TLS, User-Agent) vagy egy általános tiltás. A spec a teljes HTTP-kérést (fejléc és törzs) és a pontos időpontot kéri a bejelentéshez (spec 216. o.); hová: lásd „Hová jelezzük”. A spec azt is kéri, hogy tesztrendszeri *feldolgozási* hibát ne jelentsünk, mert a tesztkörnyezet rendelkezésre állása nem garantált (spec 212. o.); a hálózati tiltás viszont nem ilyen.
2. **`requestVersion`.** A spec szerint jelenleg az egyetlen elfogadott érték az `1.0` (spec 17. o.), más érték `INVALID_REQUEST_VERSION` (spec 210. o.); az URL-beli `v2` a szolgáltatás verziója, nem az adatmodellé (spec 25. o.). A `REQUEST_VERSION_NOT_ALLOWED` „jövőben bevezetendő” kód, `2.0` jelöléssel (spec 208–209. o.). Az `1.0` marad, amíg az első sikeres hívás meg nem erősíti.
3. **Megvannak-e a VM2M-jogok?** Nem tudjuk, hogy a technikai felhasználónak van-e eÁFA-interfész-hozzáférése és milyen VM2M-joga van; a tiltás miatt nem ellenőrizhető.
4. **Kapható-e csak lekérdezési jog?** A spec 12. oldala szerint az M2M technikai felhasználó „teljes jogú”, a 11. oldal és az operációnkénti jogok szerint viszont a jogok külön állíthatók. Az app-terv biztonsági szabálya ezen múlik.
5. **Külföldi számlák.** A kódolás (MP18 MD67, MP27 MD67) mintán, illetve katalóguson alapul. Kérdés, hogy a PE0002 („nincs az Online Számlában”) minden ilyen tételre figyelmeztet-e, és hogy elég-e a `thirdStateTaxId` nélküli `OTHER` partner. A 2. esetben (`OTHER` pozíció) a `taxpointDate` szabályát a spec nem írja le (spec 53. o. csak a fizetendő és a levonható oldalt).
6. **Részleges levonás.** Az autó 50%-os korlátozása `MD66` + `deductionRate` 0.5 kódolással; a spec csak a telefonra ad példát (spec 68. o.).
7. **Forintkerekítés a tételsoron.** A spec 66. oldala szerint az összeg „két tizedespont pontossággal”, ugyanott viszont „tételsor szintjén … forintra” kell kerekíteni; a NAV-minta tizedest küld (`103682.7`, minta 008). A tesztfeltöltés dönti el.
8. **A60: M2M vagy nyomtatvány.** A spec szerint az A60 M2M-en beadható (spec 113., 152. o.). A NAV 14. sz. füzete szerint az eÁFA használata nem váltja ki a 26A60 benyújtását (research `afa.md` 2. fejezet). Az olvasatunk: a kötelezettség megmarad, és az M2M ennek egyik csatornája. Meg kell erősíteni, hogy az M2M-en beadott A60 teljesíti-e a 27A60 kötelezettséget, és hogy a webes eÁFA-val beadó adózónak kell-e mégis nyomtatvány.
9. **A könyvelő által ÁNYK-n beadott időszakok.** Az M2M önellenőrzés csak M2M-en beadott, `SUBMITTED` bevallásra hivatkozhat (spec 33–34. o.), és a `queryDeclarationList` is csak az M2M-beadásokat listázza (spec 166. o.). A 2026-os és az árnyék-módos (2027 február–április) időszakok önellenőrzése tehát valószínűleg nyomtatványon megy, és ezeket a bevallásokat M2M-ről nem tudjuk lekérdezni (research `afa.md` 2. fejezet, Andersen).
10. **Mikor számít beadottnak?** A `SUBMITTED` vagy az `EBEV_READY`? A spec csak annyit mond, hogy a jóváhagyás után az XML a bevallás (spec 7. o.); a határidőhöz kapcsolódó időpontot nem nevezi meg.
11. **Forgalomkorlát és lekérdezési gyakoriság.** Számot a spec nem ad (spec 25. o.; APIGW 2.5); a kliens hívásonként egy kérést küld, nem vár és nem próbál újra; a 429-es és más átmeneti hibát a hívó ütemezett feladat ismétli a saját `RetryPolicy`-ja szerint, percek múlva (a `nav-sync` feladat mintájára).
12. **`contentHash`.** A 149. oldal szerint a tömörítés előtti XML hash-e kell, a 144. oldal „a teljes (nem partíciókra osztott) állomány hash-ét” írja. Az első feltöltés dönti el.
13. **XSD-verziók élesben.** A 146. oldali táblázat dátumai „(teszt rendszeren)” jelzésűek; az A60 `xsdVersion` értéke `statementData_1.0`, a namespace viszont `EAR/2.0/statement`.
14. **Kötelező eÁFA 2028-tól** (research `afa.md` 2. fejezet, 2026. évi LXXX. tv.). 2027-ben választható; a spec erről nem szól. Terv: 2027-ben áttérés M2M-re (app-terv 2. fázis).

15. **`ebevStatus`.** A spec leírja (184–185. o.), a repó XSD-je nem tartalmazza; a kliens engedékenyen olvassa. Az XSD-t nem frissítettük.
16. **Multipart mezőnevek.** A partíció részeinek nevét a spec nem adja meg; a NAV mintakliensének neveit használjuk.
17. **Megismételt beadás.** Hogy egy már beadott bevallásra küldött második `manageDeclarationSubmission` mit ad, a spec nem írja. Az app ezért soha nem ismétel: válasz nélküli beadás után csak lekérdez, és ha a NAV 10 perc múlva is `FINISHED`-et mutat, a tulajdonosnak szól, hogy nyomja meg újra.
18. **Elveszett véglegesítési válasz.** Ha a `queryDeclarationVersion` a mi verziónkat mutatja, annak feldolgozási azonosítóját vesszük át, és nem töltünk fel újra; a spec ezt az esetet nem tárgyalja.
19. **`barCodeReference` hossza.** Az XSD `[0-9]{10}`; a terv „legfeljebb 64 karaktert” írt, a kód az XSD-t követi.
20. **A60-fejléc egyéni vállalkozónál.** A név nincs az app beállításai között, ezért az A60 M2M-en blokkolt (`EAFA_A60_NAME_MISSING`), és kézzel adandó be.
21. **A60 helyesbítése nulla sorra** és a megszűnt partnerek `DELETE` sorainak pontos szabálya nem tisztázott; ilyenkor kézi út.
22. **eBEV követése** a beadás után 7 napig, 30 percenként.
23. **Önellenőrzési pótlék.** A törvény szövege (Art. 209. § (2), 211. §, 212. §, időállapot 2026-12-01; a 2026. évi LXXX. törvény nem módosítja) és a NAV kitöltési útmutatói alapján a számoló: napi mérték az alapkamat 365-öd része, százalékban három tizedesre csonkolva; ismételt önellenőrzésnél másfélszeres; az eredeti határidőt követő naptól a benyújtás napjáig (a törvény ezt nem mondja ki, a NAV 2678 útmutató és pótlékkalkulátor igen); ezer forintra kerekítve (2665 útmutató). Az eÁFA-mentesség (211. § (3) c)) a beadástól, késve beadott bevallásnál az esedékességtől számított 15 napig tart, az esedékesség után is. Az MNB-alapkamat: 6,50% 2024-09-25-től, 6,25% 2026-02-25-től, 6,00% 2026-06-24-től, 5,75% 2026-07-22-től, 5,50% 2026-08-26-tól, változatlan 2026-12-15-én. A tulajdonos 2026-12-30-án megerősítette, a szabály be van állítva.

## Teendők a tulajdonosnak

1. **Hálózati próba:** kész (2026-12-30). A szerverről is tiltott, tehát a tiltás nem egy hálózathoz kötött.
2. **NAV-megkeresés:** az éles hibát a tulajdonos 2026-12-30-án jelezte a Levélküldés űrlapon; a NAV válaszát várjuk. A 4., 8. és 10. nyitott kérdés fejlesztői kérdés: ezek az `eafa_m2m@nav.gov.hu` címre mennek.
3. **Jogok a tesztkörnyezetben:** a NAV Felhasználókezelőben engedélyezd a teszt technikai felhasználónak az eÁFA gépi interfészt (spec 11. o., 4.1); az eÁFA teszt webes felületén add meg neki a „VM2M Kényelmi szolgáltatások, lekérdezések” jogot. A 0.d próbabeadáshoz – csak a tesztben – a „VM2M Bevallás kezelés” és a „VM2M Bevallás jóváhagyás” jogot is (spec 11. o., 4.2).
4. **Éles felhasználó:** egy technikai felhasználó, mindhárom VM2M joggal (a tulajdonos döntése, 2026-12-29); a beállítás lépései a `docs/deploy.md`-ben.
5. **Az első sikeres hívás után:** a `queryTaxCodeCatalog` válaszával igazold a fenti kódokat (MP07, DH91 DH92, MP18 MD67, MP27 MD67, MD66, KL V00), erősítsd meg a `requestVersion` = `1.0`-t, futtasd le a `queryInvoiceTaxCode`-ot a beküldött tesztszámlákra (EUFAD37, AAM, STORNO), és frissítsd ezt a dokumentumot.
6. **Csatornadöntések** a NAV válasza után: hol adjuk be az A60-at 2027-ben (M2M vagy nyomtatvány), és hogyan önellenőrizzük a könyvelő által ÁNYK-n beadott időszakokat.
