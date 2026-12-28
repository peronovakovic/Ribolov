# Zahtjevi za dozvole i izdavanje

Implementirano 11.12.2026. Ovo je drugi dio cjeline „Dozvole” (korak 3 plana). Službenik udruženja unosi zahtjev za osobu iz evidencije, odobrava ga uz provjeru uslova i evidentira uplatu. Zatim izdaje dozvolu s jedinstvenim brojem (DOZ-04 do DOZ-09). Obaveza i uplata dozvole koriste isti registar kao članarina (UPL-01 do UPL-04). Opoziv i provjera izdate dozvole opisani su u [Opoziv i provjera dozvola](Opoziv_i_provjera_dozvola.md), a zamjena dozvole, povrat i zatvaranje bez izdavanja u [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md). Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

Od 24.12.2026. zahtjev šalje i sam ribolovac, sa stranice udruženja, a neplaćen odobren zahtjev ističe automatski (V033, V034). Vidi [zahtjev ribolovca](#zahtjev-ribolovca) i [istek neplaćenog zahtjeva](#istek).

## Zahtjev

1. Zahtjev unosi administrator ili operater udruženja koje izdaje dozvolu, ili ga [ribolovac šalje sam](#zahtjev-ribolovca). Kada ga unosi službenik, osoba mora biti u evidenciji tog udruženja, a ne mora imati korisnički nalog (DOZ-04).
2. Službenik bira osobu, proizvod iz kataloga i dane:
   - dnevna dozvola traži jedan dan;
   - raspon datuma traži prvi i posljednji dan, najviše onoliko dana koliko dopušta verzija proizvoda;
   - godišnja dozvola važi za tekuću godinu od danas ili za sljedeću godinu od 1. januara.
3. Prvi dan ne može biti prije današnjeg. Dozvola od današnjeg dana počinje u trenutku izdavanja. Kasnija dozvola počinje u ponoć prvog dana. Kraj je ponoć poslije posljednjeg dana. Dani se računaju po vremenu Europe/Sarajevo.
4. Zahtjev koristi verziju proizvoda koja je u ponudi na prvi dan i pamti njenu cijenu. Nova cijena u katalogu ne mijenja već unesen zahtjev (KP-12).
5. Dozvola ne može važiti poslije posljednjeg dana ponude te verzije.
6. Prije unosa web traži izračun. Prikazuje period, cijenu, osnov oslobađanja za besplatnu dozvolu, područja i uslove korištenja. Izračun ništa ne upisuje.
7. Izračun i unos provjeravaju iste uslove. Unos ne uspijeva dok neki uslov nije ispunjen, a poruka imenuje prvi takav uslov.

<a id="zahtjev-ribolovca"></a>

## Zahtjev ribolovca

1. Ribolovac uz dozvolu u cjenovniku na stranici udruženja bira „Zatraži dozvolu”. Ako još nema [profil ribolovca](Portal_ribolovca.md#profil), prvo ga otvara.
2. Bira dane i traži izračun: period, cijenu, područja i uslove korištenja. Zatim šalje zahtjev. Važe isti uslovi kao kada zahtjev unosi službenik (DOZ-04, DOZ-06).
3. Identitet ne mora biti provjeren pri slanju, ali mora prije odobravanja. Službenik ga lično provjerava, kao i za svaku drugu osobu.
4. Prvi zahtjev udruženju uvodi osobu u njegovu evidenciju. Do tada udruženje ne vidi njen profil.
5. Službenik u detaljima zahtjeva vidi da je zahtjev poslan preko portala. Vidi i moguće duplikate u evidenciji svog udruženja. To je samo upozorenje: sistem ništa ne spaja i ništa ne javlja ribolovcu (OSO-05).
6. Ribolovac povlači zahtjev dok čeka odluku. Povučen zahtjev je otkazan, s razlogom „Zahtjev je povukao podnosilac.”. Zahtjev koji je unio službenik ne može povući.
7. Poslije odobravanja ribolovac u „Moji zahtjevi” vidi iznos, rok i uputstvo za uplatu udruženja (UPL-02). Uplatu evidentira službenik. Izdata dozvola se pojavljuje u „Moje dozvole”.
8. Uputstvo za uplatu, do 1000 znakova, unosi administrator udruženja uz podatke organizacije. Dok ga nema, portal upućuje na kontakt udruženja.

Zahtjev se šalje samo u vlastito ime, dok korisnik ne radi u ulozi udruženja.

## Uslovi

Server provjerava uslove pri unosu, odobravanju i izdavanju (DOZ-06, DOZ-07):

| Uslov | Unos | Odobravanje | Izdavanje |
| --- | --- | --- | --- |
| Proizvod nije povučen iz prodaje | Da | Da | Ne |
| Prvi dan nije prošao, a za dozvolu od danas period nije istekao | Da | Da | Da |
| Identitet osobe je lično provjeren | Ne | Da | Da |
| Udruženje bez prekida upravlja svakim područjem obuhvata za cijeli period dozvole | Da | Da | Da |
| Nijedna zabrana ribolova ne djeluje u obuhvatu tokom perioda | Da | Da | Da |
| Osoba ima aktivno članstvo za cijeli period, kada ga proizvod traži | Da | Da | Da |
| Osoba nema dozvolu istog proizvoda za period koji se preklapa (DOZ-09) | Da | Da | Da |
| Ne postoji drugi otvoren zahtjev za isti proizvod i period | Da | Ne | Ne |

- Za dozvolu od danas nadležnost i zabrane se provjeravaju od trenutka provjere.
- Članstvo je aktivno kada je odobreno u udruženju izdavaocu, a članarina je plaćena ili je član oslobođen plaćanja. Takvo članstvo mora pokrivati svaki dan dozvole. Suspendovano članstvo se ne računa.
- Detalji podnesenog zahtjeva navode sve uslove koji trenutno sprečavaju odobravanje. Za odobren zahtjev navode one koji sprečavaju izdavanje. Dok ih ima, web ne nudi tu radnju.
- Odobren zahtjev se izdaje i kada je proizvod u međuvremenu povučen iz prodaje.

## Stanja zahtjeva

| Stanje | Značenje | Mogući prelazi |
| --- | --- | --- |
| Podnesen | Čeka odluku | Odobren, Odbijen, Otkazan |
| Odobren | Ima obavezu plaćanja | Dozvola izdata; Otkazan dok nema uplate; Istekao kada rok prođe bez uplate; Zatvoren bez izdavanja poslije izvršenog povrata |
| Istekao | Rok za uplatu je prošao bez evidentirane uplate (od V034) | Dozvola izdata, ako je uplata primljena u roku; Otkazan dok nema uplate; Zatvoren bez izdavanja poslije izvršenog povrata |
| Dozvola izdata | Dozvola je izdata | — |
| Odbijen | Odbijen uz razlog | — |
| Otkazan | Otkazan uz razlog | — |
| Zatvoren bez izdavanja | Uplata je vraćena prije izdavanja (od V015) | — |

- Odluka nosi verziju zahtjeva iz posljednjeg pregleda, pa zastarjeli pregled ne mijenja zahtjev.
- Odobravanje, odbijanje, otkazivanje, uplata i izdavanje zaključavaju zahtjev. Istovremene radnje nad istim zahtjevom odlučuju se jedna za drugom.
- Razlog odbijanja i otkazivanja je obavezan, do 1000 znakova. Zatvoren zahtjev se ne otvara ponovo, a za istu dozvolu može se unijeti novi.

## Odobravanje i plaćanje

1. Odobravanje ponovo provjerava uslove, uz provjeren identitet (DOZ-06). Zatim otvara obavezu plaćanja na iznos iz zahtjeva (UPL-01).
2. Rok za uplatu je 48 sati od odobravanja, a najkasnije početak dozvole koja počinje kasnijeg dana. Dozvola od danas plaća se odmah, na šalteru, pa je rok najkasnije njen kraj. Poslije roka neplaćen zahtjev [ističe](#istek).
3. Besplatna dozvola (cijena 0) dobija obavezu koja je oslobođena već pri nastanku. Osnov je osnov oslobađanja iz verzije proizvoda. Uplata se ne evidentira, a dozvola se izdaje odmah, u istoj transakciji s odobravanjem (DOZ-06, KP-43).
4. Uplatu evidentira administrator ili operater: gotovinu uz broj blagajničke potvrde ili bankovni prenos uz referencu s izvoda (UPL-02). Prima se samo puna uplata na iznos dozvole (UPL-03).
5. Pravila jedinstvenosti su ista kao kod članarine (UPL-04). Ponovljeno slanje istog obrasca s istim ključem operacije vraća već evidentiranu uplatu. Isti broj potvrde u istoj godini ili ista referenca prenosa se odbijaju.
6. Zahtjev s evidentiranom uplatom ne može se otkazati. Otkazivanje odobrenog zahtjeva bez uplate zatvara njegovu obavezu, s istim razlogom.
7. Uplata za dozvolu se ne stornira, ni u aplikaciji ni u bazi. Novac se vraća punim povratom koji vodi administrator; vidi [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md#povrat). Storno uplate za dozvolu (UPL-06, UPL-08) tek slijedi.
8. Obaveze dozvola se ne prikazuju u kartici „Članarine”. Stanje plaćanja i uplate vide se uz zahtjev.

<a id="istek"></a>

## Istek neplaćenog zahtjeva

1. Zahtjev kojem je prošao rok, a nema evidentiranu uplatu, prelazi u stanje „Istekao” (DOZ-05, KP-41). To radi pozadinski posao, svakog minuta. Trenutak isteka ostaje zapisan.
2. Obaveza poslije isteka ostaje otvorena, jer uplata u banci može biti primljena u roku, a evidentirana kasnije:
   - uplata primljena najkasnije na dan roka omogućava izdavanje, uz ponovnu provjeru svih uslova;
   - uplata primljena poslije roka ne daje dozvolu. Administrator je vraća punim povratom i zahtjev se zatvara bez izdavanja.
3. Istekao zahtjev bez uplate službenik može otkazati, čime se zatvara i obaveza.
4. Istekao zahtjev ne sprečava novi zahtjev za istu dozvolu i period.
5. Posao se uključuje postavkom `PERMIT_REQUEST_EXPIRY_ENABLED=true`. Podrazumijevano je isključen, a VPS konfiguracija ga uključuje. Dok je isključen, zahtjevi ne ističu.

## Plaćeno, a dozvola nije izdata

Iznad liste zahtjeva stoji spisak plaćenih zahtjeva za koje dozvola nije izdata (KP-44). Za svaki navodi datum uplate, koliko dana čeka i razloge koji sprečavaju izdavanje. Vide ga administrator i operater udruženja.

## Izdavanje

1. Izdaje se odobren zahtjev koji je plaćen ili oslobođen plaćanja, kao i istekao zahtjev čija je uplata primljena u roku. Server prije izdavanja ponovo provjerava uslove (DOZ-07).
2. Ako uslov više nije ispunjen, na primjer zbog nove zabrane, dozvola se ne izdaje. Uplata ostaje, a zahtjev ostaje odobren i plaćen, s navedenim razlogom (KP-15). Administrator ga razrješava punim povratom, poslije kojeg je zahtjev zatvoren bez izdavanja; preraspodjela tek slijedi.
3. Dozvola od danas počinje u trenutku izdavanja. Kasnija dozvola počinje u ponoć prvog dana. Ako je taj dan prošao, dozvola se ne izdaje s izmijenjenim periodom; potreban je novi zahtjev.
4. Broj je oblika `GGGG-NNNNNN`: godina izdavanja po vremenu Europe/Sarajevo i redni broj u toj godini. Brojevi se dodjeljuju bez praznina, a brojač godine se pri izdavanju zaključava. Zato istovremena izdavanja dobijaju različite brojeve.
5. Izdavanje je idempotentno (DOZ-08). Ponovljen poziv za izdat zahtjev vraća istu dozvolu, a dva istovremena izdavanja istog zahtjeva daju jednu dozvolu.
6. Dozvola čuva broj, izdavaoca, osobu, ime i prezime nosioca u trenutku izdavanja, proizvod i njegovu verziju, početak, kraj, iznos, autora i vrijeme izdavanja. Sadržaj izdate dozvole se ne mijenja; od V014 jedina izmjena je [opoziv](Opoziv_i_provjera_dozvola.md#opoziv), poslije kojeg zahtjev ostaje „Dozvola izdata”. Od V015 zahtjev može dobiti i [zamjensku dozvolu](Zamjena_dozvole_i_povrat.md#zamjena-dozvole), uz najviše jednu neopozvanu dozvolu.

Ko šta smije:

| Radnja | Administrator udruženja | Operater udruženja |
| --- | --- | --- |
| Pregled zahtjeva i dozvola udruženja | Da | Da |
| Unos, odobravanje, odbijanje, otkazivanje | Da | Da |
| Evidencija uplate i izdavanje | Da | Da |

Ribolovac šalje, prati i povlači samo vlastite zahtjeve. Uputstvo za uplatu mijenja samo administrator udruženja. Administrator sistema, ribočuvar i analitičari ne vide zahtjeve ni dozvole. Cijenu, pa i besplatnu dozvolu, određuje samo administrator, kroz katalog. Operater ne može spustiti cijenu pojedinačnog zahtjeva.

<a id="odluke"></a>

## Odluke i pojednostavljenja

Sljedeće odluke su donesene bez posebne potvrde i lako se mijenjaju prije nastavka:

- **Nema nacrta zahtjeva.** Izračun prije unosa zamjenjuje nacrt iz DOZ-05, a unesen zahtjev je odmah podnesen.
- **Istek ne zatvara obavezu.** Tako se kasnije evidentirana uplata, primljena u roku, i dalje veže za isti zahtjev. Mjerodavan je datum prijema uplate, a ne trenutak evidentiranja.
- **Uplata poslije roka se vraća.** Dozvola se tada ne izdaje ni uz saglasnost službenika; ribolovac šalje novi zahtjev.
- **Uplaćeno bez izdavanja nema posebno stanje.** Takav zahtjev ostaje odobren i plaćen, a detalji navode razlog. Od V015 administrator ga punim povratom zatvara bez izdavanja; preraspodjela slijedi.
- **Zahtjev ne čuva način plaćanja** (DOZ-04); on je zapisan na uplati. Kanal nastanka, službenik ili portal, čuva se od V034. Raniji zahtjevi su označeni kao uneseni kod službenika.
- **Jedan otvoren zahtjev po proizvodu i periodu.** Tako ista dozvola ne dobija dvije obaveze plaćanja.
- **Dozvola ne traje poslije ponude.** Ovo odgovara na pitanje otvoreno u [katalogu](Katalog_dozvola.md#odluke). Period dozvole mora stati u ponudu verzije pod kojom je kupljena, a nadležnost se provjerava za cijeli period dozvole.
- **Članstvo bez prekida.** Proizvod koji traži članstvo traži odobreno i plaćeno ili oslobođeno članstvo za svaki dan dozvole.
- **Operater odobrava i izdaje.** Specifikacija provjeru pri odobravanju dodjeljuje operateru (DOZ-06). Administrator ima ista prava.
- **Broj nosi godinu izdavanja.** Godišnja dozvola za sljedeću godinu izdata u decembru nosi broj tekuće godine.
- **Rijetka trka na prvom broju godine.** Kada dva izdavanja istovremeno uzimaju prvi broj nove godine, jedno može dobiti 409. Ponovljeno izdavanje tada uspijeva.
- **Autor i vrijeme su na zapisima.** Vidi se ko je zahtjev unio, odobrio, zatvorio i izdao, kada i s kojim razlogom. Zahtjevi i dozvole ne upisuju događaje u administrativni audit.

## Model i granice modula

```mermaid
erDiagram
    ORGANIZATION ||--o{ PERMIT_REQUEST : izdavalac
    PERSON ||--o{ PERMIT_REQUEST : nosilac
    PRODUCT_VERSION ||--o{ PERMIT_REQUEST : verzija
    PERMIT_REQUEST |o--o| OBLIGATION : "obaveza plaćanja"
    OBLIGATION ||--o{ PAYMENT : uplate
    PERMIT_REQUEST ||--o| PERMIT : izdata
    ROLE_ASSIGNMENT ||--o{ PERMIT_REQUEST : "unio, odobrio, zatvorio"
    ROLE_ASSIGNMENT ||--o{ PERMIT : izdao
```

Zahtjev, dozvola i brojač brojeva pripadaju modulu `permits`. Obaveza i uplata ostaju u modulu `billing`, koji ih jedini mijenja.

- `billing :: api` izlaže `PermitCharges`, kojim zahtjev otvara, zaključava i zatvara obavezu i evidentira uplatu. Izlaže i `MembershipStanding`, koji provjerava aktivno članstvo za period. Oba rade samo unutar postojeće transakcije, pa je odobravanje s obavezom jedna transakcija.
- `billing :: model` izlaže `Obligation`, `Payment` i `Staff` za JPA vezu zahtjeva s obavezom.
- `permits` sada zavisi i od `people :: model`, `billing :: api`, `billing :: model` i `rules :: api`. `billing` ne zavisi od `permits`.

Obaveza ima vrstu: članarina ili dozvola. Svaka obaveza ima JPA vezu na osobu koja je duguje, a samo članarina ima vezu na članstvo.

Veze su JPA relacije sa stranim ključevima. Nema kolone `code` ni skalarnih referenci u entitetima. Stanje zahtjeva i režim početka su enum-i.

## Baza i RLS

Migracija V013 proširuje `billing.obligation` i `billing.payment` i dodaje `permits.permit_request`, `permits.permit` i `permits.permit_number`.

- **Obaveza.** Dobija vrstu i osobu; postojećim obavezama članarine osoba se upisuje iz članstva.
  - Obaveza dozvole nastaje za osobu iz evidencije udruženja, u ime administratora ili operatera tog udruženja.
  - Iznos je veći od nule i obaveza je neizmirena, ili je iznos 0 i obaveza je oslobođena.
  - Jedina izmjena obaveze dozvole je zatvaranje, dok nema uplate, u ime službenika koji radi.
- **Uplata.** Uplata za dozvolu se ne stornira.
- **Zahtjev.** Okidač zahtjeva provjerava:
  - unos: podnesen zahtjev, autor službenik udruženja izdavaoca, osoba iz evidencije, objavljena verzija vlastitog proizvoda i ispravan period;
  - da se sadržaj zahtjeva nikad ne mijenja, nego samo stanje i podaci o koracima;
  - da su prelazi dozvoljeni, a da autor koraka radi u svoje ime;
  - da odobravanje veže obavezu iste osobe i iznosa, uz provjeren identitet;
  - da otkazivanje odobrenog zahtjeva traži zatvorenu obavezu.
- **Dozvola.** Okidač dozvole odbija svaku izmjenu. Pri upisu zaključava zahtjev i provjerava:
  - odobren zahtjev i podatke koji odgovaraju zahtjevu;
  - početak i ime nosioca s provjerenim identitetom;
  - izdavaoca u vlastitom kontekstu;
  - plaćenu ili oslobođenu obavezu;
  - nadležnost nad obuhvatom, zabrane i članstvo kada se traži.
- **Jedinstvenost.** Broj i zahtjev dozvole su jedinstveni. Od V015 zahtjev ima najviše jednu neopozvanu dozvolu. Ograničenje isključenja ne dopušta dvije dozvole istog proizvoda iste osobe s preklopljenim periodom.
- **Brojač.** Počinje od nule i raste samo za jedan.
- **RLS.**
  - Službenik udruženja čita zahtjeve i dozvole svog udruženja i upisuje samo za njega.
  - Runtime račun mijenja samo kolone stanja i koraka zahtjeva i posljednji broj brojača.
  - Dozvolu ne mijenja, a zahtjeve, dozvole i brojeve ne briše.
  - Administrator sistema, ribočuvar i administrativni kontekst ne vide ništa.

Migracija V034 dodaje zahtjevu kanal nastanka i trenutak isteka, a organizaciji uputstvo za uplatu:

- Ribolovac čita samo vlastite zahtjeve, obaveze, uplate, povrate i članstva, uz ponudu udruženja koju vidi i na njegovoj stranici.
- Zahtjev upisuje samo u svoje ime i za osobu koju predstavlja njegov nalog. Mijenja ga samo povlačenjem, dok je podnesen.
- U evidenciju udruženja uvodi samo sebe.
- Službenik vidi ko je njegovom udruženju poslao zahtjev preko portala.
- Posao za istek radi bez korisnika. Čita i mijenja samo odobrene zahtjeve kojima je rok prošao, a okidač odbija istek prije roka ili uz uplatu.
- Jedinstveni indeks ne dopušta dva podnesena zahtjeva iz portala za istu osobu, verziju i prvi dan, pa dvostruki klik ostavlja jedan zahtjev.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`/api/v1/permit-requests` sadrži:

- `GET /` za zahtjeve udruženja, s pretragom po imenu i stanju, 50 po stranici, od posljednjeg unesenog;
- `POST /preview` za izračun bez upisa;
- `POST /` za unos zahtjeva;
- `GET /{id}` za detalje, s obavezom, uplatama, dozvolom i neispunjenim uslovima;
- `POST /{id}/approval`, `POST /{id}/rejection` i `POST /{id}/cancellation` za odluke;
- `POST /{id}/payments` za uplatu, sa zaglavljem `Idempotency-Key`; ponovljen ključ vraća 200 umjesto 201;
- `POST /{id}/permit` za izdavanje;
- `GET /unissued` za plaćene zahtjeve bez dozvole, s razlozima.

Zahtjevi ribolovca su na `/api/v1/portal/permit-requests`. Pri slanju portal šalje `productVersionId` iz pregleda cijene. Ako se verzija ponude za izabrani dan promijenila, API vraća 409 i traži novi pregled. Vidi [Portal ribolovca](Portal_ribolovca.md#api-i-web).

Datumi zahtjeva razmjenjuju se kao kalendarski datumi, a početak, kraj, rok i izdavanje kao UTC trenuci. Iznos je tekst s decimalnom tačkom.

Odgovori za greške:

- Neispravni podaci, prvi dan u prošlosti, period koji ne odgovara trajanju, pogrešan iznos uplate i nedostatak ključa operacije daju 400.
- Radnja bez uloge službenika udruženja ili bez CSRF tokena daje 403.
- Tuđi zahtjev, osoba izvan evidencije udruženja i tuđi proizvod daju 404, isto kao nepostojeći zapis.
- Zastarjela verzija, nedozvoljen prelaz, neispunjen uslov, povučen proizvod ili proizvod izvan ponude, otkazivanje plaćenog zahtjeva i već upotrijebljen ključ ili referenca daju 409.

Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Web ima karticu „Zahtjevi za dozvole” za administratora i operatera udruženja. Od 24.12.2026. ponovo je vidljiva. Skrivena ostaje samo kartica „Historija promjena”; razvojni build je prikazuje kada `localStorage` ima `ribolov.deferred-tabs=show`, što koriste UI testovi.

- Lista se pretražuje po imenu i stanju i prikazuje osobu, dozvolu s periodom, iznos, stanje i broj izdate dozvole.
- Novi zahtjev bira osobu iz evidencije i dozvolu u prodaji. Polja za dane zavise od trajanja proizvoda. Prvo dugme računa i provjerava, a drugo unosi prikazani zahtjev. Izabrana dozvola ostaje za sljedeći unos.
- Detalji prikazuju stanje, plaćanje i rok, period, iznos, autore koraka, uplate, izdatu dozvolu i neispunjene uslove. Radnje zavise od stanja: odobravanje, odbijanje, otkazivanje, uplata i izdavanje.
- Obrazac uplate predlaže iznos dozvole i današnji datum. Ako veza pukne, ponovljeno slanje istog obrasca šalje isti ključ operacije.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Online plaćanje i podsjetnik prije roka uplate. Odluka, uplata i istek roka vide se u [obavještenjima ribolovca](Portal_ribolovca.md#obavještenja).
- Preraspodjela uplate plaćenog zahtjeva bez dozvole (UPL-05). Puni povrat i zatvaranje bez izdavanja uvedeni su naknadno; vidi [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md).
- Manja ili veća neraspoređena uplata (UPL-03, KP-13).
- Storno uplate za dozvolu (UPL-06, UPL-08). Opoziv i prikaz dozvole kao buduće, važeće, istekle ili opozvane uvedeni su naknadno; vidi [Opoziv i provjera dozvola](Opoziv_i_provjera_dozvola.md). Zamjena dozvole i povrat također; vidi [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md).
- Fotografija. Naknadno su uvedeni [dokument za štampu s QR kodom](Dokument_dozvole_i_provjera_na_terenu.md#dokument-dozvole), [preuzimanje PDF-a iz portala](Portal_ribolovca.md#preuzimanje-pdf) i [obavještenja e-poštom](Portal_ribolovca.md#e-posta).
- Terenski paket i provjera bez mreže. Provjeru koju rade službenici udruženja opisuje [Opoziv i provjera dozvola](Opoziv_i_provjera_dozvola.md#provjera-dozvole), a online provjeru ribočuvara [Dokument dozvole i provjera na terenu](Dokument_dozvole_i_provjera_na_terenu.md#provjera-na-terenu).
- Dopunski reviri uz postojeću dozvolu (DOZ-09) i lista dozvola pri suspenziji članstva (CLA-05).
- Događaji zahtjeva i dozvola u administrativnom auditu.

## Provjera

Zahtjev ribolovca i istek, lokalno, 24.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 108 |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 83, na PostgreSQL-u 15 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima: profil, zahtjev, povlačenje i uputstvo za uplatu na širini telefona, te istek i spisak neizdatih kod službenika |

Prvi dio, lokalno, 11.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 79, od toga 4 za zahtjeve za dozvole |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 51, od toga 4 za zahtjeve za dozvole, na PostgreSQL-u 15.1 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Testovi bez PostgreSQL-a pokrivaju:

- izračun, unos i neispravne periode za sva tri trajanja;
- provjeren identitet, otvoren zahtjev, ponudu, članstvo, kalendarsku godinu i zabranu;
- odobravanje s rokom plaćanja, pogrešan iznos i ponovljenu uplatu s istim ključem;
- otkazivanje plaćenog zahtjeva, izdavanje i ponovljeno izdavanje;
- preklapanje s izdatom dozvolom i sljedeći broj;
- besplatnu dozvolu, odbijanje i otkazivanje sa zatvaranjem obaveze;
- izolaciju udruženja, obavezu dozvole koja se ne vidi među članarinama i HTTP sloj s CSRF-om.

PostgreSQL testovi rade runtime računom. Pokrivaju:

- tok kroz servise i izolaciju dva udruženja;
- istovremeno izdavanje istog zahtjeva, koje daje jedan broj;
- istovremena izdavanja različitih zahtjeva, koja daju različite brojeve;
- RLS za sve tri tabele;
- okidače i ograničenja u bazi: neispravan upis, izmjenu sadržaja, ponovno korištenu obavezu, preklopljenu dozvolu i brisanje.

Browser scenarij pokriva:

- izračun prije unosa i odbijen drugi zahtjev za isti dan;
- odobravanje, uplatu čiji se odgovor izgubio pa je ponovo poslana s istim ključem i izdavanje s brojem;
- zahtjev osobe bez provjerenog identiteta, provjeru u kartici „Osobe” i besplatnu godišnju dozvolu za sljedeću godinu;
- otkazivanje odobrenog i odbijanje podnesenog zahtjeva;
- filter stanja i mobilnu širinu.

Tok kroz stvarni Keycloak i pokrenut backend nije provjeren ručno. GitHub Actions za ovu izmjenu još nije pokrenut; CI koristi PostgreSQL 17.5.
