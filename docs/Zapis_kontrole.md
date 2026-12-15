# Zapis kontrole

Implementirano 15.12.2026. Ribočuvar poslije provjere dozvole bira „Sačuvaj kontrolu” i bilježi nalaz (KON-01, KON-02). Kontrolu može sačuvati i kada dozvola nije predočena (KON-03). Administrator udruženja vidi sve kontrole svog udruženja.

Ovo nastavlja [provjeru na terenu](Dokument_dozvole_i_provjera_na_terenu.md#provjera-na-terenu): provjera i dalje ništa ne upisuje, a zapis nastaje tek kada ga ribočuvar potvrdi. Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Kako se kontrola čuva

1. Ispod rezultata provjere stoji obrazac „Zapis kontrole”.
2. Ribočuvar bira nalaz:
   - **Bez nepravilnosti**;
   - **Uočena nepravilnost**, uz vrstu i opis;
   - **Nije moguće potvrditi**, uz razlog.
3. Za presudu „Važi” nalaz „Bez nepravilnosti” je izabran odmah, pa je dovoljan jedan dodir (UI-03). Svaki drugi slučaj traži napomenu, i „Bez nepravilnosti” kada dozvola ne važi ili nije provjerena.
4. Broj koji nije pronađen čuva se kao „Broj nije pronađen u evidenciji”, s tim brojem.
5. „Kontrola bez dozvole ili sa starim dokumentom” otvara isti obrazac bez provjere, za dozvolu koja nije predočena i za stari papirni dokument.
6. Uz kontrolu bez dozvole iz evidencije obrazac upozorava da se ne upisuju ime, broj ličnog dokumenta ni drugi lični podaci (KON-03).

Vrste nepravilnosti:

- ribolov bez važeće dozvole;
- tuđa ili izmijenjena dozvola;
- ribolov u zabrani ili van područja dozvole;
- nedozvoljen pribor ili način ribolova;
- ulov: vrsta, mjera ili količina;
- drugo.

Nepravilnost je nalaz ribočuvara, a ne utvrđen prekršaj (KON-02). To piše i u obrascu i u pregledu administratora.

## Šta kontrola sadrži

| Podatak | Izvor |
| --- | --- |
| Identifikator | Bira ga web prije prvog slanja |
| Ribočuvar, udruženje i ovlaštenje za područje | Prijava i važeće teritorijalno ovlaštenje |
| Područje i način izbora | Ribočuvar; za sada samo ručni izbor |
| Šta je predočeno i način čitanja broja | QR ili ukucan broj |
| Dozvola, presuda i trenutak podataka servera | Provjera; server presudu računa ponovo |
| Nalaz, vrsta nepravilnosti i napomena | Ribočuvar |
| Vrijeme nastanka | Server |

Osoba se ne upisuje. Jedina veza s njom je dozvola koja je provjerena.

## Dopune

Sačuvana kontrola se ne mijenja i ne briše (KON-04). Ispravka se dodaje kao dopuna s autorom i vremenom:

- ribočuvar dopunjuje vlastitu kontrolu i navodi šta ispravlja i zašto;
- administrator udruženja dodaje administrativnu napomenu.

Izvorni nalaz ostaje prikazan, a dopune stoje ispod njega.

## Ko šta smije

| Radnja | Administrator udruženja | Operater udruženja | Ribočuvar udruženja |
| --- | --- | --- | --- |
| Čuvanje kontrole | Ne | Ne | Da, sada i na dodijeljenom području |
| Pregled kontrola | Sve kontrole udruženja | Ne (IZV-01) | Samo vlastite |
| Dopuna | Administrativna napomena | Ne | Samo uz vlastitu kontrolu |
| Ime autora administrativne napomene | Da | Ne | Ne |

Administrator sistema i ribolovac nemaju pristup kontrolama. Ribočuvar bez ijednog važećeg područja ne vidi ni vlastite kontrole.

## Ponovljeno slanje

Veza na vodi može pući poslije upisa, a prije odgovora. Zato web isti obrazac uvijek šalje s istim identifikatorom (SIN-02, API-01):

- isti identifikator s istim sadržajem vraća već sačuvanu kontrolu;
- isti identifikator s drugim sadržajem daje 409, a ispravka se dodaje kao dopuna.

Isto važi za dopune.

## Veza s provjerom

Web uz kontrolu šalje presudu i trenutak provjere koje je ribočuvar vidio. Server presudu za taj trenutak računa ponovo:

- ako se presude razlikuju, kontrola se ne čuva i traži se nova provjera;
- provjera smije biti stara najviše jedan sat;
- opoziv poslije provjere ne mijenja ono što je ribočuvar vidio;
- broj sačuvan kao nepoznat ne smije u međuvremenu postojati u evidenciji udruženja.

<a id="odluke"></a>

## Odluke i pojednostavljenja

- **Vrste nepravilnosti su privremene.** Specifikacija traži kategoriju, ali ne daje listu. Listu treba potvrditi s udruženjem prije pilota.
- **Samo online.** Bez mreže se kontrola ne čuva. Obrazac ostaje popunjen dok je stranica otvorena, pa se slanje može ponoviti.
- **Bez uređaja.** KON-01 traži i uređaj, a registracija uređaja (OFF-04) dolazi s terenskom aplikacijom.
- **Područje se bira ručno.** Kontrola to bilježi kao način izbora. GPS dolazi s terenskom aplikacijom.
- **Razlog dopune je u tekstu.** Nema zasebnog polja za razlog.
- **Svježa prijava se ne traži,** kao ni za provjeru, jer ribočuvar radi na vodi.

## Model i granice modula

- Modul `fieldwork` dobija entitete `Inspection` i `InspectionSupplement`. Veze su JPA relacije na udruženje, korisnika, teritorijalno ovlaštenje, područje i dozvolu, a za dopunu na dodjelu uloge autora.
- `TerritorialAuthorization` je premješten u `access :: model`, a `Permit` u novi `permits :: model`, da bi ih kontrola mogla referencirati. To ne daje pravo izmjene tih podataka.
- `access :: api` dobija `OperationalAccess.requireArea`, koja vraća ovlaštenje ribočuvara koje sada važi za područje.
- `permits :: api` dobija `PermitChecks`. Presudu za područje i trenutak računa isti kod kao u provjeri.

## Baza i RLS

Migracija V018 dodaje tabele `fieldwork.inspection` i `fieldwork.inspection_supplement`.

- **Čitanje.** Ribočuvar čita vlastite kontrole u svom udruženju, a administrator sve kontrole udruženja. Dopuna se vidi uz svoju kontrolu.
- **Upis.** Okidač provjerava:
  - da je autor ribočuvar čije ovlaštenje, uloga i nadležnost udruženja važe za to područje u vrijeme kontrole;
  - da kontrola nosi sadašnje vrijeme;
  - da dozvola pripada udruženju i da je provjerena u posljednjih sat vremena.
- **Bez izmjene.** Runtime račun nema pravo izmjene ni brisanja kontrola i dopuna.
- **Ograničenja.** Baza provjerava i da presudu ima samo poznata dozvola, vrstu samo nepravilnost, a da napomena ne nedostaje.

Presudu računa samo aplikacija. Baza ne provjerava da li odgovara dozvoli.

## API i web

- `GET /api/v1/inspections`: kontrole s dopunama, najnovije prvo, po 50, s filterom nalaza;
- `POST /api/v1/inspections`: čuvanje kontrole; 201 za novu, 200 za već sačuvanu;
- `POST /api/v1/inspections/{id}/supplements`: dopuna ili napomena.

Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

U webu su `InspectionForm` (obrazac) i `InspectionList` (pregled). Ribočuvar pregled otvara pod „Moje kontrole”, a administrator u kartici „Kontrole”.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Čuvanje bez mreže, red slanja i naknadna ocjena poslije sinhronizacije (OFF, SIN-03 i dalje, KP-29).
- Registrovani uređaj i GPS s tačnošću (KON-01, PRO-02, OFF-04).
- Naknadno povezivanje kontrole s dozvolom ili osobom kroz strukturisanu dopunu (KON-03).
- Oznaka opravdanog isključenja iz izvještaja (KON-04) i izvještaji o kontrolama (IZV-01).
- Fotografije dokaza (KON-02).
- Pretraga kontrola po ribočuvaru, području i periodu.

## Provjera

Lokalno, 15.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 92, od toga 4 nova za zapis kontrole |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 60, od toga 3 nova za zapis kontrole kroz RLS, na PostgreSQL-u 15 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Testovi bez PostgreSQL-a pokrivaju:

- kontrolu važeće dozvole, ponovljeno slanje i isti identifikator s drugim sadržajem;
- opoziv poslije provjere, promijenjenu presudu i prestaru provjeru;
- kontrolu bez dozvole, sa starim dokumentom i s nepoznatim brojem, i obaveznu napomenu;
- područje koje nije dodijeljeno, ribočuvara bez područja, operatera i drugo udruženje;
- dopune ribočuvara i administratora, i tuđu kontrolu;
- HTTP odgovore 200, 201, 400, 401 i 403.

PostgreSQL test radi runtime računom. Pokriva:

- isti tok kroz RLS, i poslije prestanka i obnove uloge ribočuvara;
- odbijen upis u tuđe ime, s tuđim ovlaštenjem, na drugom području, u drugom udruženju, s ranijim vremenom i bez napomene;
- odbijenu izmjenu i brisanje;
- dva istovremena slanja iste kontrole, od kojih ostaje jedna.

Browser scenarij, na širini telefona, pokriva:

- čuvanje jednim dodirom poslije skeniranja, i ponovljeno slanje kada se odgovor izgubi;
- kontrolu nepoznatog broja i kontrolu bez dozvole;
- „Moje kontrole” s dopunom;
- karticu „Kontrole” administratora, koju operater i administrator sistema nemaju.

Na pravom telefonu i kroz stvarni Keycloak tok još nije isproban. GitHub Actions za ovu izmjenu još nije pokrenut.
