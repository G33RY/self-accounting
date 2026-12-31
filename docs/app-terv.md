# self-accounting: a rendszer terve

Állapot: 2026-12-27. Ez a dokumentum írja le a rendszert és a modulok közötti szerződést. A tények forrása a `research_notes/` jegyzetek; a számok és jogszabályhelyek a `RuleBook`-ban vannak, forrással.

## Cél

A rendszer kiváltja a könyvelőt egy másodállású, áfakörös, átalányadózó egyéni vállalkozónál. A tulajdonosnak ennyi marad:

1. A számlák bekerülnek: feltöltés az appban (PWA, megosztás menü) vagy továbbítás a beállított befogadó címre (pl. `invoices@example.com`).
2. Bevallásonként egy jóváhagyás (Telegram-gomb vagy webes jóváhagyó oldal).
3. A NAV felé utalás, a rendszer által megadott összeggel, számlaszámmal és közleménnyel.

Minden más a rendszer dolga: begyűjtés, kiolvasás, osztályozás, számítás, bevallás-előkészítés, határidő-figyelés, egyeztetés, figyelmeztetés.

## Alapelvek

- **Nem találgat.** Amit a rendszer nem ismer (új bank, ismeretlen ÁFA-eset, hiányzó státusz, új jogszabály-év), arra blokkoló `Issue`-t ad: az érintett bevallás nem készül el, és a tulajdonos értesítést kap. Csak egy ember oldja fel.
- **Minden szabály forrással.** Az éves számok `Sourced` értékek (CONFIRMED vagy PROVISIONAL). Az előzetes számra épülő eredmény ezt kiírja, és külön jóváhagyást kér.
- **Időben változó profil.** A `TaxpayerProfile` minden tulajdonsága időszakok listája (másodállás, ÁFA-státusz, gyakoriság, adózási mód, tevékenység, település, közösségi adószám). Változás = új időszak, nem a múlt átírása. Ha egy változás már beadott időszakot érint, a rendszer önellenőrzési javaslatot készít, csendes javítást soha.
- **Tiszta motorok.** A `core` modul nem végez I/O-t és nem függ keretrendszertől; minden szabály egységtesztelhető. Az app modul csak adatot gyűjt, tárol, és a motorok eredményét viszi tovább.
- **Pénz:** `BigDecimal`, teljes pontossággal számolva; kerekítés csak ahol a jogszabály előírja (fizetendő egész forint HALF_UP; a '65 főlapja ezer forint).
- **Napló.** Minden beadás, jóváhagyás, profilváltozás és beküldött XML naplózva, a dokumentumok 8 évig megőrizve (R2 bucket lock).

## Tárolás (R2)

Egy bucket van, `accounting`. Az e-mail-befogadó Worker az `intake/` előtag alatt dolgozik; az app minden objektuma a `documents/` előtag alá kerül, és csak ezen az előtagon van 8 éves bucket lock. Az előtag az R2-tárolóba van beégetve, beállítással nem módosítható, így egy hibás beállítás sem tehet dokumentumot a lock alól kívülre. Minden kulcs tartalom szerinti és egyszer írható:

| Mi | Kulcs |
|---|---|
| feltöltött vagy e-mailben jött bizonylat | `documents/<év>/<hó>/<sha256>` (beérkezés hónapja) |
| NAV számla-XML | `documents/nav-xml/<év>/<hó>/<sha256>` (kiállítás hónapja) |
| bankkivonat CSV | `documents/statements/<év>/<hó>/<sha256>` |
| beadott bevallás igazolása (PDF) | `documents/filing-receipts/<év>/<hó>/<sha256>` |
| a könyvelő bevallása vagy NAV-nyugtája (árnyékidőszak) | `documents/accountant-returns/<év>/<hó>/<sha256>` |

Ha egy dokumentum tárolt fájlja hiányzik, az megőrzési incidens: a letöltés 404 („a tárolt fájl hiányzik”, a kulccsal), és dokumentumonként egy CRITICAL riasztás nevezi meg a dokumentumot és a kulcsot. A napi tárolás-ellenőrzés futásonként legfeljebb 500 dokumentumnál nézi meg, hogy az objektum megvan-e, ott folytatva, ahol az előző abbahagyta, így a hiányt előbb találja meg, mint aki megnyitná.

## Modulok

| Modul | Tartalom | Állapot |
|---|---|---|
| `backend/core` | RuleBook, munkanapnaptár, profil, átalány-motor, ÁFA-motor, Revolut és BinX CSV, kötelezettség-naptár, HIPA, jelzések, osztályozás, párosítás, egyeztetés, önellenőrzés | kész, az app használja |
| `backend/nav` | NAV Online Számla v3 kliens (JAXB a NAV XSD-kből), eÁFA M2M kliens, később M2M Document API (2658) | épül |
| `backend/app` | Spring Boot: Postgres + Flyway, REST API (OpenAPI), ütemezett feladatok, Telegram-bot, e-mail-befogadás, Claude-kiolvasás, R2, MNB-árfolyam, jóváhagyások; a buildelt frontendet is ez szolgálja ki | épül |
| `frontend` | Vue 3 + Vite PWA (share target), angol (alapértelmezett) és magyar felület, a TS-kliens az app OpenAPI-jából generálva | első változat kész |
| `edge` | Cloudflare Worker: e-mail-befogadó (a befogadó cím); 15 percenként újraküldi az R2-ben várakozó leveleket, és Telegramon szól, ha egy levél 24 óránál tovább elakad | épül |
| `deploy` | Docker Compose a szerveren: app és Postgres; az app-image a fejlesztői gépen épül, a szerver nem buildel. Az adatbázist a `deploy/db-backup.sh` menti. | épül |

## Hálózat és biztonság

- Egy hosztnév (pl. `accounting.example.com`). A forgalom a szerver Cloudflare Tunneljén (a hoszton futó cloudflared) jön; nyilvános port nincs, az app csak a `127.0.0.1:8090` loopback portot nyitja. A tunnel minden kérést az apphoz visz; az app szolgálja ki a frontendet (`/`) és az API-t (`/api`).
- Cloudflare Access védi a teljes hosztnevet: a tulajdonos e-mail-címe vagy egy service token (az e-mail-befogadó Worker) jut be. Az app minden kérésnél ellenőrzi az Access JWT-t (`Cf-Access-Jwt-Assertion`, audience és a csapat tanúsítványai), így a tunnel megkerülése sem ad hozzáférést. Akit az Access beenged, az a tulajdonos (minden jog, kivéve a levélbefogadást); a Worker service tokenje csak levelet adhat le, más service token semmit. Token nélkül csak a `/api/v1/health` válaszol, és csak `UP`/`DOWN`. Fejlesztéskor (`local` profil) a platform helyi edge-e ugyanilyen tokent ellenőriz, a könyvtár fejlesztői kulcsával.
- Titkok: a szerveren egy csak az alkalmazás felhasználója által olvasható env fájlban; a repóban soha. Egy NAV technikai felhasználó van, minden szükséges joggal (a tulajdonos döntése, 2026-12-29): az eÁFA ugyanazt a felhasználót, adószámot és software-blokkot használja, mint az Online Számla, és csak az `EAFA_BASE_URL` beállításával kapcsol be. Beadni ennek ellenére csak a tulajdonos kifejezett parancsára tud (lásd [Beadás a NAV-nak](#beadás-a-nav-nak)).
- Telegram: long polling (csak kimenő kapcsolat); a bot csak a beállított chat ID-tól fogad parancsot.
- Claude (Sonnet 5.5) csak a PDF-ek kiolvasására; osztályozást nem végez. Kulcs nélkül a dokumentum kézi kitöltésre vár.

## Adatfolyam

```
NAV Online Számla (OUTBOUND/INBOUND, naponta) ─┐
E-mail (befogadó cím → Worker → /api/intake/email) ──┤
Feltöltés (PWA, share target) ──────────────────┼─► dokumentum + számla ─► osztályozás ─► főkönyv
Banki CSV (Revolut havonta, BinX negyedévente) ─┤        (Claude kiolvas)    (szabályok +
MNB árfolyam (naponta) ─────────────────────────┘                             szállítói memória)
                                                                                  │
                         kérdés a tulajdonosnak ◄── bizonytalan / ismeretlen ◄────┤
                                                                                  ▼
                  ÁFA-motor (havi) · átalány-motor (negyedéves) · HIPA (éves) · naptár · jelzések
                                                                                  ▼
                          bevallás-tervezet ─► jóváhagyás (Telegram/web) ─► beadás ─► fizetés-egyeztetés
```

## Bevallások és csatornák 2027-ben

| Bevallás | Gyakoriság, határidő | Beadás most | Beadás később |
|---|---|---|---|
| 2665 ÁFA (+ A60, ha uniós szolgáltatás volt) | havonta, a következő hó 20. | a rendszer kiszámolja, kitöltési útmutatót ad (eÁFA web), és a 2665-höz ÁNYK-ba betölthető XML-t | eÁFA M2M: jóváhagyás után a NAV ellenőrzi, beadás csak a tulajdonos parancsára (`EAFA_BASE_URL`; `docs/eafa-m2m.md`) |
| 2658 járulék, SZJA-előleg | negyedévente, a következő hó 12. | kitöltési lista (ONYA) | M2M Document API (ÜPO-regisztráció kell) |
| HIPA (sávos, Htv. 39/A.) | évente május 31.; bevallás csak ha az adó több az előlegnél | kitöltési lista (ONYA) | M2M |
| Éves SZJA | május 20. | eSZJA ellenőrzőlista | — |

Fizetés: a rendszer megadja az összeget, a NAV-számlát és a közleményt; a banki kivonatban felismeri a befizetést (`NavPaymentMatcher`: adónem, összeg, határidő ±60 nap), és összeveti a bevallás fizetendőjével. Ha egy bevallás minden fizetési sora párosult, befizetettnek jelöli, a banki tétel azonosítójával. Eltérő összeg, késés vagy semmihez nem illő befizetés: figyelmeztetés. A kézi „befizetve” jelölés tartalék marad.

## Az app és a core motorok

- **Számla-osztályozás:** a core `InvoiceClassifier` a szállítói memóriával. Amit csak a tulajdonos dönthet el, abból partnerenként egy kérdés lesz, első válaszként a motor javaslatával; a válasz a partnerre megjegyződik, a nyitott számlák újraosztályozódnak. A saját közösségi adószám: `OWN_EU_VAT_NUMBER`.
- **Bank-osztályozás:** a core `BankTransactionClassifier`. Ismeretlen bejövő pénz: küldőnként egy kérdés (bevétel / saját átvezetés / magánpénz), a válasz megjegyződik.
- **Bevétel:** jóváírás ↔ kimenő számla párosítás, MNB-árfolyammal. A magyar ÁFA-alap nélküli devizás bevétel árfolyama nyitott jogi kérdés: `OUT_OF_SCOPE_REVENUE_RATE` (alapértelmezés `UNDECIDED`, ami blokkol).
- **MNB-árfolyam igény szerint:** számolás előtt a rendszer azonnal letölti az MNB-től azokat az árfolyamokat, amelyek a tárolt devizás számlákhoz (kelte, teljesítés, fizetés napja, soronkénti teljesítési időpont) és banki tételekhez (könyvelés napja) kellenek, de hiányoznak (havonta egy kérés, legfeljebb 24 hónapra vissza, időkorláttal; amire az MNB nem válaszolt, azt egy óra múlva kérdezi újra). Indításkor ugyanez fut a háttérben a legkorábbi szükséges naptól (`mnb-rates-backfill`). `FX_RATE_MISSING` csak akkor marad, ha az MNB hibázik.
- **Számlák forintban:** a számla tárolt forintösszegei (sorok, nettó, ÁFA, bruttó) ugyanazzal a szabállyal készülnek, amellyel az ÁFA-bevallás számol (core `FxConverter.vatForints`): a számlán feltüntetett forint az irányadó, különben az Áfa tv. 80. § (1) szerinti nap MNB-árfolyama, amelyet a teljesítési szabály határoz meg. Amíg a teljesítés napja vagy az árfolyam nem ismert, az összeg üres marad (nem 0); a partnerlisták ezeket kihagyják és megszámolják. Javítás, új kiolvasás, NAV-adat azonnal, az MNB-árfolyamok megérkezése és minden indítás az `invoice-forints` feladattal számolja újra.
- **Kötelezettség-naptár:** a core `ObligationCalendar`, teljesítés-követéssel. Bevalláshoz kötött tétel akkor kész, ha beadva és befizetve; a havi kivonat-feltöltés, ha a havi számlák importjai lefedik a hónapot, a negyedéves kivonat-feltöltés, ha a negyedéves számlák (BinX) importjai lefedik a negyedévet (vagy egy korábbi BinX-kérdésre „nem” volt a válasz), az évváltás-kérdés a megválaszolásával; a többi kézzel jelölhető késznek, indoklással. A `managedFrom` előtt véget érő időszakra szóló, a könyvelő által beadott bevallások (áfa, A60, 2658, éves SZJA, HIPA) készek („a könyvelő adta be”), így soha nem késnek. A tulajdonos teendői (havi és negyedéves kivonat-feltöltés, évváltás), a befizetések (HIPA-előleg, kamarai hozzájárulás) és a döntések nyitva maradnak; az alanyi adómentességi nyilatkozat akkor kész, ha a profil szerint az áfastátusz általános marad („maradsz az áfakörben”).
- **Átvétel a könyvelőtől (`managedFrom`):** az átállás dátuma, az első időszak kezdőnapja, amelyet az app ad be (hónap első napja). A szerveren a `MANAGED_FROM` környezeti változó adja; ha meg van adva, az dönt, a Beállításokban csak olvasható (`managedFromSource: ENV`), más dátum mentése 409. Ha nincs megadva, a Beállításokban (`PUT /api/settings`) állítható. Ez az egyetlen kapcsoló: későbbi dátum hosszabb árnyékidőszak, a messzi jövőbe tett dátum az appot árnyék-módban tartja. A változást az app indításkor ugyanúgy alkalmazza, mint egy beállítás-módosítást. Az előtte **véget érő** időszakok (áfahónap vagy -negyedév, 2658-as negyedév, HIPA-év, éves SZJA) bevallását a könyvelő adta be: a rendszer `EXTERNAL` állapotú árnyékként számolja ki, összevetésre; nem feladat, nem hagyható jóvá, nincs róla jóváhagyási kérés. A dátumon átnyúló időszak (az év HIPA- és éves SZJA-bevallása) az appé. A változás előtt keletkezett feladatot lecseréli, a riasztásait lezárja; amit a tulajdonos az appban már jóváhagyott vagy beadott, az marad. Amíg nincs megadva, nem készül bevallás, és egy CRITICAL riasztás kéri. Az első saját áfabevallás 82. sora a könyvelő utolsó bevallásának 86. sora (pl. 2027-04-01-nél a márciusi áfabevallásáé): a tulajdonos adja meg (`openingVatCarryForward`, ezer Ft), vagy rögzíti a könyvelő arra a bevallásra vonatkozó számait, ami üres érték esetén kitölti; addig az a bevallás blokkolt; a dátum áthelyezése törli.
- **Árnyékidőszak:** az átvétel adóévének a könyvelő által beadott bevallásait (pl. 2027-04-01-nél áfa január–március, 2658 Q1) az app összeveti a saját árnyékszámításával. A könyvelő számait a tulajdonos beírja (`PUT /api/filings/{id}/accountant-figures`: áfánál minden sor, amit az app '65-öse kitölt, és mindig a 84., 85., 86.; 2658-nál a TB és a szocho negyedéves összege), vagy csatolja a bevallást, ÁNYK PDF-et vagy NAV-nyugtát, és Claude kiolvassa a fő sorokat (AI által olvasott, nem ellenőrzött, mint a számláknál). Emellett a bank is jelez, a tulajdonos közreműködése nélkül: az árnyék fizetendő összege a NAV-befizetéssel, amelyet a párosítás az adónemhez és időszakhoz rendel. Eredmény bevallásonként: egyezik / eltér (soronként, összegekkel) / nincs rögzítve. Az eltérés WARNING riasztás (Telegram) a sorok listájával, soha nem jóváhagyási feladat: vagy az app, vagy a könyvelő téved, a tulajdonos megkérdezi őt. A könyvelő rögzített 86. sora a következő árnyék 82. sora, így minden időszak önmagában vethető össze. A vezérlőpult összesítést mutat („Árnyékidőszak: 4-ből 2 egyezik, 1 eltér, 1 nincs rögzítve”), amíg az app első saját bevallásának határideje el nem telik.
- **Jelzések:** a core jelzései riasztások lesznek, deduplikációs kulccsal. CRITICAL és WARNING Telegramra is megy, INFO csak a weben látszik. A határidő-emlékeztetők is innen jönnek (7 nap: INFO; 3, 1 nap: WARNING; a napon és lejárat után: CRITICAL, lejártnál egyszer).
- **HIPA:** évente egy bevallás (sávos módszer) az év lezárulta után. A befizetett előleget rögzíteni kell (`PUT /api/filings/hipa-advance/{év}`), kivéve az első évben; addig a bevallás blokkolt.
- **Havi egyeztetés:** minden hónap 5-én a core egyeztetési ellenőrzései az év elejétől az előző hónap végéig. A sikertelen ellenőrzés figyelmeztetés, ugyanazzal a megállapítással csak egyszer.
- **Önellenőrzés:** ha egy beadott ÁFA- vagy járulékbevallás újraszámolva eltér, a core `SelfRevision` dönt, a riasztás a különbséget mutatja. Az önellenőrzési pótlékot az eÁFA M2M önellenőrzésnél a szabálykönyv szabálya számolja (`SelfCheckSurchargeRules`, Art. 209–212. §); a kézzel beadott önellenőrzésnél nem.
- **Jóváhagyás előzetes adatokkal:** a weben a begépelt megerősítés kell. Telegramon a „Jóváhagyom” gomb után egy második gomb jön („Előzetes adatokkal is jóváhagyom”), amely 10 percig és egyszer érvényes. A napló rögzíti, melyik úton történt.
- **Tulajdonosi döntések:** a tulajdonos döntései (szállítók ÁFA-kezelése, bankpartnerek kategóriája) a repón kívüli JSON fájlból (`OWNER_DECISIONS_FILE`, formátuma: `deploy/owner-decisions.example.json`) verziózott seedként töltődnek be indításkor, verziónként egyszer; amit a tulajdonos azóta az appban másképp döntött el, azt a seed nem írja felül. Az átállás dátuma nem a seedben van, hanem a `MANAGED_FROM` változóban. Minden számla üzleti célú: magáncélú használatról a rendszer nem kérdez.
- **Állami e-mailek:** `nav.gov.hu` → CRITICAL „NAV értesítés”; más `gov.hu` feladó → WARNING „Állami értesítés érkezett”. Egyikből sem lesz bizonylat. A domainek beállíthatók (`NAV_SENDER_DOMAINS`, `GOV_SENDER_DOMAINS`).

## Nyelv

Minden, a tulajdonosnak szóló szöveg katalóguskód paraméterekkel (`messages_en.properties`, `messages_hu.properties`); alapértelmezés az angol, a magyar választható. Az API a kérés `Accept-Language` fejléce szerint ad szöveget (`code`, `params`, `message`), a Telegram és az emlékeztetők a tulajdonos `language` beállítása szerint. A tárolt adat, a kódok, az enumok és a NAV-tartalom nem változik; a tárolt szöveg `{key, params, english}` alakú, és olvasáskor fordul. Ez a dokumentum magyar marad.

## Számlák ellenőrzése és javítása

- **Eredet:** minden mező tudja, ki adta az értékét (Claude, NAV, tulajdonos); Claude és a NAV olvasata változatlanul megmarad, Claude bizonyossága mezőnként.
- **Adószámok besorolása:** a kiolvasott számot alakja dönti el: `12345678-1-42`, 11 vagy 8 számjegy → adószám; országkód + áfaszám (`HU12345678`, `IE…`, `DE…`) → közösségi adószám; ha mindkettő szerepel, mindkettő megmarad, a szállító és a vevő oldalán is. A tulajdonost az adószáma, a törzsszáma, a `HU` + törzsszám vagy az `OWN_EU_VAT_NUMBER` azonosítja, bármelyik mezőben.
- **Egy hiba kódonként:** a bevallás és az áttekintés hibái kódonként összevonódnak: darabszám, az érintett számlák (`invoiceIds`) és az első szövege. Az áttekintés egyetlen „ellenőrzésre vár” sora minden számlát egyszer számol.
- **Ellenőrzések:** összegek (nettó + ÁFA = bruttó, sorok összege, kulcs × nettó), magyar adószám formátuma és CDV-je, közösségi adószám formátuma (VIES nélkül), dátumok, ISO-deviza és tizedesei, a tulajdonos a számla helyes oldalán, Claude olvashatatlan és bizonytalan mezői, eltérés a NAV-tól. Blokkoló hiba mellett a számla csak indoklással hagyható jóvá (felülbírálás, naplózva).
- **NAV-egyeztetés:** ha a NAV is jelenti a feltöltött számlát, az összegekben, dátumokban, devizában, árfolyamban, adószámokban és a sorokban a NAV értéke érvényes.
- **Egy gombos ellenőrzés:** kiolvasás után Telegram-üzenet a számla adataival és „Helyes” gombbal; hiba esetén a hibák listája és a szerkesztő link.
- **Újraolvasás:** a tulajdonos megjegyzésével (pl. „a végösszeg a 2. oldalon”) a dokumentum újra kiolvasható; az eredmény javaslat, csak elfogadáskor módosít, és a tulajdonos vagy a NAV által adott mezőt elfogadáskor sem írja felül.
- **Javítás felhasználás után:** mentéskor a bevallások azonnal újraszámolódnak. Tervezet vagy jóváhagyásra váró bevallás új verziót kap; **jóváhagyott**, beadott vagy befizetett bevallás nem változik, hanem önellenőrzési javaslat és CRITICAL riasztás készül. NAV-ból jött érték módosítása indoklást kér, és WARNING riasztást ad.
- **Sztornó és módosítás:** a NAV `STORNO` és `MODIFY` számlája az eredeti számlához kapcsolódik (az eredeti száma és a kibocsátó alapján, `InvoiceChains`). Az eredetit pontosan visszafordító bejövő sztornó ellenőrzés nélkül jóváhagyott (`storno-review`); minden más sztornó és módosítás, és amelyiknek az eredetije még nincs az appban, ellenőrzésre vár, és addig blokkolja a bevallását. A vevő sztornója abban az időszakban helyesbít, amikor a rendelkezésére állt (Áfa tv. 153/C. § (1) a); a tulajdonos döntése szerint a kelte napján): az eredeti időszakában a 64–66. sorban kioltja az eredetit, későbbi időszakban az eredetin levont áfa a 31. sorban visszakerül; ha az eredeti egy bevallásban sem szerepelt, nincs teendő. Az eladói oldal, a módosítás áfahatása és a 2665M lapok blokkolnak (research_notes/storno-modositas.md). A számla oldala és a lista mutatja a láncot („Sztornózva”). A nullára kijövő lánc nem tartozik: kikerül a kifizetetlenek közül és az egyeztetésből, ha nincs rajta párosított fizetés; a szállító visszautalása a sztornó fizetése, üzleti kiadásként, soha nem bevételként.
- **NAV-számlák újraolvasása:** induláskor a `nav-invoice-remap` a korábban tárolt NAV-számlákat a tárolt XML-ből újra leképezi (100-asával); a tulajdonos által szerkesztett sorok maradnak, a hiányzó XML blokkoló `NAV_XML_MISSING`. Egy futás egy INFO riasztást ad, a változás után a bevallások újraszámolódnak.
- **Tételsorok:** a Claude-olvasás minden tételt külön sorként rögzít, és tételenként összeveti az áfaösszesítővel (eltérés: blokkoló ellenőrzés, nincs találgatás). Ha a NAV jelenti a számlát, a NAV sorai teljesen felváltják az olvasottakat (`NavLines`), kivéve a tulajdonos által beírt sorokat. Induláskor a `nav-lines-repair` a korábban így megmaradt számlákat javítja; a NAV-adat nélküli, korábban olvasott számlákat csak kérésre olvassa újra tételenként az `item-lines-reread`.
- **Ellenőrzöttség:** `AI_UNVERIFIED` (csak Claude olvasta), `NAV_VERIFIED`, `OWNER_VERIFIED`, `MANUAL`. Csak Claude által olvasott számlára épülő bevallás blokkolt, a számlák megnevezésével; hétfőnként emlékeztető a 3 napnál régebbi ilyen számlákról.

## Eszköznyilvántartás

A tárgyi eszközök áfa-nyilvántartása (angolul „Asset library”, `asset` modul): miből áll egy eszköz, mennyi áfát vontak le rá, és meddig korrigálhatja ezt a használata megváltozása (Áfa tv. 135–136. §). Csak azt tartja, amit a bevallás igényel: nincs gyári szám, garancia vagy hely.

- **Eszköz:** név, fajta, a használatba vétel hónapja, kivezetéskor a napja. Ingatlan (`PROPERTY`) 240 hónapig korrigálható (NAV Adózási kérdés 2023/8); egyéb tárgyi eszköz (`ASSET`) 60 hónapig, ehhez nincs hivatalos forrás.
- **Számlasorok:** egy beszerzési sorból eszköz lesz, vagy bővítésként egy meglévőhöz kerül; a kapcsolat a számlasoron él (`asset_id`), így minden szerkesztésen és NAV-újraolvasáson átmegy. Egy sor „nem tárgyi eszköz”-ként is jelölhető (`notAsset`). Az értékesítési sor megnevezi az eladott eszközt (`soldAssetId`); az eladott állapot ebből a kapcsolatból következik, nincs tárolva, és a sztornózott eladás visszaadja a használatban lévő állapotot.
- **Levont áfa:** forintban, vagy ismeretlenként az okával (pl. a számla még ellenőrzésre vár); soha nem 0. Az érvénytelenített vagy sztornózott számla sora nem számít.
- **Bevallás:** a 77. sor (a 76-ból) az időszak eszközben lévő sorainak alapja és levont áfája. Későbbi időszakú beszerzési sztornó a 31. sorba megy; azonos időszakú soronként a 77-be, különben az `ASSET_CHAIN_UNMAPPED` blokkol. Az eszközben nem lévő, nem is jelölt árubeszerzési sor nem blokkoló figyelmeztetés (`ASSET_UNDECIDED_GOODS`).
- **Kérdések:** a korrekciós időszakon belüli eladás és az áfakörből való kilépés blokkolja a bevallást (`CAPITAL_ASSET_ADJUSTMENT_UNANSWERED`), amíg a tulajdonos nem válaszol: nincs korrekció, visszafizetendő áfa (35. sor, alap és adó) vagy további levonás (75. sor, adó). Az összeget az app nem számolja. Ha a kérdés tartalma megváltozik, újra kérdez, a korábbi választ megmutatva. A 35., 75. vagy 77. sort tartalmazó bevallást az app nem küldi eÁFA-n (`EAFA_CAPITAL_ASSET_ADJUSTMENT`): ÁNYK-fájllal megy.
- **A NAV-nál elveszett sor:** ha egy NAV-újraolvasás után a kapcsolt sor eltűnik, az `ASSET_LINK_LOST` blokkol, amíg a tulajdonos a helyes sort nem kapcsolja, vagy le nem zárja.
- **Nem épült meg:** egy eladási sor egy eszközt ad el; a bővítés sora az eszköz használatba vételi hónapját kapja; a kivezetés nem kérdez áfát; a 35. sor nem veszi az adómentes értékesítések alapját.

## Kézi beadás

NAV M2M nélkül: a jóváhagyott bevalláshoz kitöltési útmutató tartozik (hol kell beadni, lépések, minden érték lapra, sorra és rovatra, ahol a NAV dokumentumai ezt azonosítják). Az értékek a jóváhagyott verzió tárolt eredményéből jönnek, így az útmutató nem térhet el a bevallástól. Az ÁFA-bevallásnál soronként látszik, hogy az eÁFA előtölti-e az Online Számlából, kézzel kell-e beírni (külföldről vett szolgáltatás: 18., 27., 67. sor), vagy számított; az Online Számlában nem szereplő számlák „Egyéb” bizonylatként felvivendők. A NAV nem teszi közzé, mely sorokat tölti elő az eÁFA, ezért ez a számlák eredetéből következtetett jelölés, és az útmutató minden sor ellenőrzését kéri.

**Betölthető XML csak a 2665-höz** készül, mert csak ehhez tesz közzé a NAV mezőazonosító-táblát (`2665_mezoazonositok.xlsx`, 2026.01.01). A többihez nem:

- **A60:** a mezőazonosítók csak a nyomtatványsablonban (`.tem.enyk`) vannak, közzétett táblában nem.
- **2658:** szintén csak a sablonban; az útmutató a sablon sorszövegeiből vett sorszámokat adja (NY 22. sor; EV-01..03 1., 2., 5., 35., 36., 38. sor, c) rovat), XML-t nem.
- **HIPA (26HIPAK):** nincs mezőazonosító-tábla, és a főlapnak nincsenek sorszövegei; az értékek név szerint szerepelnek.
- **Éves SZJA:** a 2026-os (2653-as) nyomtatvány még nem jelent meg, a sorok évente változnak; az útmutató név szerint adja az átalányadós számokat.

A sablonazonosítót sosem találgatjuk: a 2665-ös leképezés a `NAV_2665_2_0.tem.enyk` (v2.0, 2026.08.26) sablonhoz készült, és a szabálykönyv évenként rögzíti az érvényes sablont (`anykTemplates`). **Sablonkarbantartás:** új NAV-sablonverziónál a szabálykönyvbe kerül az új verzió; amíg a mezőazonosítókat valaki össze nem vetette az új sablonnal, az export a blokkoló `ANYK_TEMPLATE_CHANGED` hibával megtagadja az XML-t, az útmutató továbbra is működik. Az app nem figyeli hálózaton a NAV-ot; a verzióváltást a szabálykönyv évenkénti karbantartása hozza. 2027-re csak a 2765 tervezete jelent meg, ezért 2027-re nincs XML. Önellenőrzéshez sincs XML (eredeti összegek és pótléklap kellene).

Beadás után a tulajdonos megadja az érkeztetési számot (kötelező; formátumát a NAV nem közli, ezért úgy tároljuk, ahogy beírták) és opcionálisan feltölti az igazolás PDF-jét; a bevallás ekkor SUBMITTED. Az ÁFA-bevallás és az A60 az appból is beadható (lásd alább); ez alapértelmezésben kikapcsolt.

### Beadás a NAV-nak

A tulajdonos szavai: „make it only work after i specifically tell it to submit. also i should be able to skip the submit. it must never submit by itself”. Ha az `EAFA_BASE_URL` be van állítva, a jóváhagyott ÁFA-bevallást (és az A60-at, ha van sora) az app egyszer, a jóváhagyás után elküldi a NAV-nak ellenőrzésre (feltöltés, véglegesítés, státusz); ez nem beadás. A bevallás oldalán és Telegramon látszik a NAV ellenőrzésének eredménye. Beadni csak a tulajdonos parancsa tud: a weben a „Beadás a NAV-nak” megerősítésével (`confirm: SUBMIT`), Telegramon az összesítő utáni, egyszer használható, 10 percig érvényes második gombbal. Egy parancs előbb az áfabevallást, aztán az A60-at adja be. A beadás bármikor kihagyható („Ne az appból add be”), ekkor a kézi út változatlanul működik. Ütemezett feladat, eseményfigyelő vagy indításkori futás soha nem ad be; ezt architektúrateszt őrzi. Részletek: `docs/eafa-m2m.md`.

## Adatmodell (app, Postgres)

- `profile_version`: a teljes `TaxpayerProfile` JSON-ban, verziózva, indoklással.
- `document`: sha256 (egyedi), forrás (EMAIL, UPLOAD, NAV), fájlnév, MIME, tároló kulcs, e-mail feladó/tárgy, állapot (RECEIVED, EXTRACTED, NEEDS_REVIEW, LINKED, IGNORED).
- `invoice` + `invoice_vat_line`: irány, forrás, NAV-számlaszám, partner adatai (név, adószám, közösségi adószám, ország), kelte, teljesítés, fizetési határidő, mit számláz (egyszeri, időszakos, előleg) a számlázott időszakkal és a fizetés napjával (a külföldi szállító számlájának teljesítési napjához, Áfa tv. 55–59. §), deviza, nettó/ÁFA/bruttó eredetiben és forintban, árfolyam + dátum + forrás, ÁFA-kezelés soronként, levonható arány, besorolás állapota, deduplikációs kulcs; mezőnkénti eredet, Claude és a NAV eredeti olvasata, Claude bizonyossága, ellenőrzöttség (ki, mikor).
- `invoice_proposal`: újraolvasási javaslat (megjegyzés, Claude olvasata, elfogadás).
- `bank_account`, `bank_import`, `bank_transaction`: a `core.bank.BankTransaction` mezői + kategória + kapcsolt számla + besorolás állapota.
- `supplier_memory`: partner → kategória / ÁFA-kezelés, ki és mikor döntött.
- `fx_rate`: deviza, dátum, árfolyam, egység, forrás.
- `filing_payment_match`: bevallás fizetési sora ↔ banki terhelés (eltérés, késés, indok).
- `obligation_done`: kézzel késznek jelölt kötelezettségek (kulcs, ki, miért).
- `telegram_confirmation`: a második Telegram-gomb egyszer használható, 10 percig érvényes tokenje.
- `filing_accountant_figures`: a könyvelő beadott számai bevallásfajtánként és időszakonként (sorok, forrás: beírt vagy AI által olvasott, dokumentum, érkeztetési szám, a kiolvasás problémái).
- `filing`: fajta, időszak, verzió, állapot (DRAFT, BLOCKED, AWAITING_APPROVAL, APPROVED, SUBMITTED, ACCEPTED, REJECTED, SUPERSEDED, EXTERNAL: a könyvelő adta be, árnyékszámítás), számított eredmény (JSON), bemenetek hash-e, issue-k, előzetes bemenetek, határidő, fizetendő összeg és számla, jóváhagyás (mikor, melyik csatornán), érkeztetési szám és az igazolás dokumentuma.
- `question`: nyitott kérdés a tulajdonosnak (mire vonatkozik, válaszlehetőségek, válasz).
- `alert`: jelzés (kód, súlyosság, üzenet, deduplikációs kulcs, nyugtázás).
- `notification`: elküldött értesítések (deduplikációs kulccsal, hogy egy emlékeztető ne menjen ki kétszer).
- `audit_log`.

## API vázlat (`/api`)

- `GET /dashboard`: következő határidők, nyitott kérdések, jelzések, éves számok (bevétel, maradék adómentes rész, értékhatár), félreteendő tartalék; a HIPA-sor elmagyarázza, hogyan jön ki a sávos összeg (fix sávos alap, adóköteles napok, mérték; az első évben az általános módszert is megnevezi).
- `POST /documents` (multipart feltöltés), `GET /documents`, `GET /documents/{id}/file`
- `POST /intake/email` (nyers MIME, csak service tokennel)
- `GET /invoices` (szűrés ellenőrzöttségre is), `GET, PATCH /invoices/{id}`, `POST /invoices/{id}/confirm`, `POST /invoices/{id}/re-extract`, `POST /invoices/{id}/proposals/{pid}/accept`
- `GET, PUT /settings` (nyelv, `managedFrom` és forrása, nyitó átvitt követelés)
- `GET /bank-accounts`, `POST /bank-imports` (multipart CSV), `GET /bank-transactions`, `PATCH /bank-transactions/{id}`
- `GET /questions`, `POST /questions/{id}/answer`
- `GET /filings`, `GET /filings/{id}`, `POST /filings/{id}/approve`, `POST /filings/{id}/mark-submitted` (érkeztetési szám, igazolás PDF), `POST /filings/{id}/mark-paid`, `GET /filings/{id}/guide`, `GET /filings/{id}/anyk-xml`, `GET /filings/annual-income-tax/{év}/guide`
- `GET /profile`, `PUT /profile`
- `GET /obligations`, `POST /obligations/done`, `POST /obligations/undone`
- `GET /filings/{id}/payment-matches`, `POST /filings/match-payments`, `PUT /filings/hipa-advance/{év}`
- `GET /filings/shadow`, `GET /filings/{id}/shadow`, `GET, PUT /filings/{id}/accountant-figures`, `POST /filings/{id}/accountant-figures/document`
- `GET /alerts`, `POST /alerts/{id}/ack`
- `POST /sync/nav`
- `GET /health`

## Ütemezett feladatok

| Mikor | Mit |
|---|---|
| induláskor | a tulajdonos rögzített döntései; megváltozott `MANAGED_FROM`: a bevallások újraszámolása (kért `filings-refresh` futás) |
| naponta 04:45 | a 30 napnál régebben kézbesített modulközi események törlése |
| naponta 05:30 | tárolás-ellenőrzés: legfeljebb 500 dokumentum tárolt fájlja megvan-e |
| naponta 06:00 | NAV Online Számla szinkron (35 napos ablakok, OUTBOUND + INBOUND) |
| naponta 06:15 | MNB-alapkamat az önellenőrzési pótlékhoz (a szabálykönyv megerősített története az alap; ellentmondó vagy hézagos válasz nem kerül használatba, jelzést ad) |
| munkanapokon 12:30 | MNB árfolyamok |
| naponta 07:00 | bevallás-tervezetek frissítése (ÁFA, járulék, HIPA); változásnál új verzió; utána árnyék-összevetés |
| naponta 07:15 | adófizetések párosítása a bevallásokhoz; utána árnyék-összevetés |
| naponta 08:00 | jelzések riasztásként (határidők 7, 3, 1 nappal előtte, a napon, lejárat után; értékhatárok; tartalék; hiányzó kivonat) |
| hónap 5. 07:30 | havi egyeztetés az előző hónap végéig |
| hónap 1–3. | „töltsd fel a havi kivonatot” (a havi számlák, pl. Revolut) |
| negyedév első hónapjának 1–5. napja | negyedéves kivonat (BinX „Tranzakció export”) feltöltése, amíg egy import le nem fedi az előző negyedévet |
| induláskor | korábban tárolt NAV-számlák újraleképezése a tárolt XML-ből (`nav-invoice-remap`) |
| kérésre | bejövő sztornók felülvizsgálata, ha a lánc egy számlája változott (`storno-review`) |
| hétfő 09:00 | 3 napnál régebbi, csak Claude által olvasott számlák listája |
| január | évváltás-ellenőrzőlista a core-ból: teendő → WARNING, blokkoló → CRITICAL; egy kérdés zárja le |
| percenként | Claude-kiolvasás, e-mail-feldolgozás és Telegram-üzenetek újrapróbálása tételenként, a saját újrapróbálási szabályuk szerint |
| 5 percenként | modulközi események újrakézbesítése, ha egy figyelő hibázott vagy a folyamat leállt; egy óra után riasztás (`EVENT_UNDELIVERED`) |

Minden futás a `job_run` naplóba kerül. Egy hibás futást a feladat újrapróbálási szabálya szerint
újra próbál (exponenciális, felső korláttal); az utolsó után `GAVE_UP` és egy riasztás. Egy 10 percnél
többet késő időpont `MISSED`, riaszt, és a feladat bepótlási ablakán belül egyszer lefut. A kézi
indítások (NAV szinkron, újraszámolás, párosítás, árfolyam-pótlás) `202`-vel válaszolnak; futás
közben a második indítás `409`. Részletek: `backend/app/README.md`, docs/spring-platform-adoption.md §5.

A profil és a beállítások mentése, valamint egy kivonat importja eseményt küld; a bevallások
újraszámolását és a fizetések párosítását ez kéri, így a mentés után egy percen belül fut le
(docs/spring-platform-adoption.md §2.3).

## Fázisok

- **0.a** NAV tesztkörnyezet: technikai felhasználó, tokenExchange és lekérdezés OK (a fejlesztői gépről). A szerverről induló hívás a telepítéssel jön.
- **0.b** Alapok: core motorok, nav és app modul, frontend, edge, deploy.
- **0.c** Visszamenőleges audit a vállalkozás indulásától a NAV tételes adószámla ellen (XML-feltöltés).
- **0.d** eÁFA M2M próbabeadás (2665 + A60) a tesztkörnyezetben; M2M Document API (2658).
- **1** Árnyék-mód: a könyvelő beadja az átállás előtti időszakokat (pl. `MANAGED_FROM=2027-04-01` mellett áfa január, február, március; 2658 Q1), az app kiszámolja és összeveti.
- **2** Átállás: az app a `MANAGED_FROM` hónapjának áfaidőszakától és negyedévének 2658-asától ad be; a nyitó átvitt követelés a könyvelő utolsó áfabevallásának 86. sora. Utána a meghatalmazás visszavonása.

## Nyitott kockázatok

- Egyéni vállalkozó saját teljes 2665-öt eÁFA M2M-en még nem igazoltan adott be.
- Az M2M Document API éretlen; addig kitöltési lista + ONYA.
- Adószámla önlekérdezés nem igazolt, ezért a tételes adószámla XML-t kézzel kell feltölteni.
- A NAV tárhelyhez nincs API; a NAV értesítő e-mailjei a befogadó címre továbbítódnak, és a rendszer jelzést ad róluk.
- A bankkivonatok folytonosságát (core `statementContinuity`) az app még nem ellenőrzi: a Revolut CSV nem tartalmazza a kiválasztott időszakot, az első és utolsó sorból becsülve a csendes napok hiánynak látszanának.
- Az ÁNYK XML-ben a negatív szám formátuma (`-N`, pl. a 83. sorban) a NAV leírásából nem igazolt; az ÁNYK betöltéskori ellenőrzése jelzi, ha hibás.
- Az érkeztetési szám formátuma nem ismert, ezért nincs ellenőrizve.
- Az eÁFA előtöltött sorainak listáját a NAV nem közli; a jelölés a számlák forrásából következtetett.
- A 2658 sorszámai a sablon sorszövegeiből származnak, nem közzétett táblából; a HIPA és az éves SZJA sorai név szerint szerepelnek.
- Az app használata előtti kényszerű alanyi adómentesség-vesztést az évváltás-ellenőrzőlista nem ismeri; csak a rendszer saját jelzését veszi figyelembe.
