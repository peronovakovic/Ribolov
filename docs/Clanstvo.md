# Članstvo, kategorije i cjenovnik

Udruženje vodi članstva osoba iz [evidencije osoba](Osobe.md) po sezonama i kategorijama. Obaveza i uplata članarine opisane su u dokumentu [Evidencija članarine](Clanarina.md). Ribolovac za odobrenu sezonu može prikazati [člansku karticu](Portal_ribolovca.md#clanska-kartica), preuzeti je kao PDF ili je štampati.

## Član i osoba

Od 16.12.2026. razlikuju se osoba i član. Osoba je svako koga sistem poznaje, i ne mora biti član nijednog udruženja. Član je osoba koju udruženje vodi kroz članstvo, s nalogom na sistemu ili bez njega.

- Web više nema karticu „Osobe”, jer administrator udruženja ne treba pregled osoba kao takvih. Član se unosi u kartici „Članstvo” dugmetom „Novi član”. Prvo se pretražuju osobe koje vodi udruženje. Ako osobe nema, njeni podaci se upisuju u isti obrazac i ona se sačuva prije članstva, uz istu provjeru mogućih duplikata kao ranije.
- JMBG i broj lične karte su podaci člana, pa se čuvaju uz članstvo, a ne uz osobu (migracija V020). Oba su opciona, jer ih član iz inostranstva možda nema. JMBG mora imati 13 cifara, ispravnu kontrolnu cifru i datum koji odgovara datumu rođenja osobe. Brojevi se upisuju sa zahtjevom i ne mijenjaju se; za novu godinu obrazac nudi brojeve iz posljednjeg članstva iste osobe. Vraćaju se samo u pregledu jednog članstva, nikada u listi.
- Članarina je godišnja i važi za kalendarsku godinu, od 1. januara do 31. decembra. Web zato traži godinu, a ne prvi i posljednji dan, i šalje period `[1.1., 1.1. naredne godine)`. API i dalje prima proizvoljan period.
- Lista članstava prikazuje jednu godinu (podrazumijevano tekuću) i kolonu „Plaćena članarina”. Red je blago zelen kada je članarina izmirena ili je član oslobođen plaćanja. Blago crven je kada članarina nije plaćena, kada je obaveza zatvorena ili zahtjev još nije odobren. Odbijen i otkazan zahtjev nemaju boju. Stanje dolazi iz modula `billing` jednim pozivom za cijelu stranicu.
- Potvrda identiteta, poziv za povezivanje naloga i izmjena podataka osobe otvaraju se dugmetom „Podaci o osobi” u pregledu članstva i u pregledu zahtjeva za dozvolu.

## Kategorije i cjenovnik

1. Svako udruženje ima kategoriju **„Redovni član”** od trenutka kada je udruženje napravljeno. Ona se ne povlači i prva je u spisku; pri upisu novog člana unaprijed je izabrana. Administrator joj samo određuje cijenu; dok cijene nema, članovi se ne mogu upisati. Administratori i ribočuvari nisu kategorije: redovni članovi se na te uloge pozivaju iz zapisa članstva (vidi Organizacije_i_pristup.md).
2. Pored nje, administrator udruženja može unijeti i druge kategorije članstva svog udruženja (npr. Penzioner). Naziv je jedinstven među kategorijama koje nisu povučene, bez obzira na velika i mala slova, i poslije unosa se ne mijenja.
3. Cjenovnik kategorije čine cijene s početkom važenja. Cijena se primjenjuje na članstva čiji period počinje tog dana ili kasnije, sve do početka sljedeće cijene. Iznos je u konvertibilnim markama, veći od nule, s najviše dvije decimale.
4. Promjena cijene je nova cijena s kasnijim početkom. Ranije uneseni zahtjevi zadržavaju cijenu pod kojom su uneseni (CLA-03, KP-12).
5. Pogrešno unesen iznos može se ispraviti, uz razlog, samo dok se nijedno članstvo ne poziva na tu cijenu. Poslije prvog zahtjeva iznos je konačan.
6. Povučena kategorija ne prima nove zahtjeve ni nove cijene. Postojeća članstva ostaju kakva jesu. Povlačenje je konačno, a isti naziv može se upotrijebiti za novu kategoriju.
7. Operater čita kategorije i cjenovnik, ali ih ne mijenja.

## Članstvo

1. Administrator ili operater unosi zahtjev za osobu iz evidencije svog udruženja: kategoriju, period i po želji napomenu (CLA-01).
2. Period je `[početak, kraj)`: kraj je prvi dan koji period više ne obuhvata. Web prikazuje i traži prvi i posljednji dan, a API prima kraj kao naredni dan.
3. Zahtjev trajno nosi vezu na cijenu koja važi na prvi dan perioda. Ako kategorija tog dana još nema cijenu, važi prva cijena uvedena tokom perioda; tako udruženje koje prvu cijenu unese u decembru i dalje upisuje članove za tekuću godinu. Ako cijene nema ni tokom perioda, zahtjev se odbija.
4. Nova sezona je novo članstvo. Ranije članstvo se ne prepisuje (CLA-03).

Stanja i dozvoljene promjene:

| Stanje | Naredno stanje | Ko mijenja | Razlog |
| --- | --- | --- | --- |
| Zahtjev | Odobreno | Administrator ili operater | Nije potreban |
| Zahtjev | Odbijeno | Administrator ili operater | Obavezan |
| Zahtjev | Otkazano | Administrator ili operater | Nije potreban |
| Odobreno | Suspendovano ili Prekinuto | Administrator | Obavezan |
| Suspendovano | Odobreno ili Prekinuto | Administrator | Obavezan |
| Odbijeno, Otkazano, Prekinuto | Nema; unosi se novi zahtjev | — | — |

Odobrena i suspendovana članstva iste osobe u istom udruženju ne mogu dijeliti nijedan dan. Na to se upozorava već pri unosu zahtjeva, a provjerava se pri odobravanju. Od dva istovremena odobravanja zahtjeva koji se preklapaju uspijeva jedno (KP-06). Članstva iste osobe u različitim udruženjima mogu se preklapati (ODL-02).

Da li period tek predstoji, traje ili je istekao izvodi se iz datuma po vremenu Europe/Sarajevo. To nije stanje koje se ručno mijenja i isteklo članstvo se ne zatvara posebnom radnjom.

Svaka promjena stanja čuva prethodno i novo stanje, vrijeme, razlog i dodjelu uloge službenika. Tu historiju vide i administrator i operater, jer je dio samog članstva.

<a id="odluke"></a>

## Odluke i pojednostavljenja

Odluka je donesena bez posebne potvrde i lako se mijenja prije nastavka:

- **Stalni članski broj (CLA-04).** Prvo odobrenje u udruženju dodjeljuje broj u istoj transakciji u kojoj se otvara obaveza. Broj ostaje isti pri obnovi, promjeni kategorije, suspenziji i ponovnom učlanjenju. Ista osoba u drugom udruženju dobija drugi broj. Službenik ga vidi u detaljima članstva.
- V036 povezuje `membership.association_member` relacijom jedan prema jedan s postojećom registracijom osobe u udruženju. Za već odobrena, suspendovana i prekinuta članstva migracija stvara po jedan zapis za svaku registraciju, bez promjene sezona. Baza dodjeljuje brojeve iz zajedničkog niza. Prikaz ima najmanje osam cifara s vodećim nulama. Broj služi samo za prikaz. Sve veze ostaju preko stranih ključeva, a broj ne daje pristup kartici ili nalogu.

Pojednostavljenja u odnosu na specifikaciju:

- Suspenzija, ukidanje suspenzije i prekid važe od trenutka upisa. Suspenzija s kasnijim efektivnim trenutkom nije podržana; uslov iz CLA-01 da trenutak ne bude prije unosa time je ispunjen.
- Od V035 ribolovac kroz [Moja članstva](Portal_ribolovca.md#moja-clanstva) može poslati zahtjev za tekuću ili sljedeću kalendarsku godinu i povući ga do odluke udruženja. Službenik odlučuje o prijemu. Portal ne upisuje brojeve ličnih dokumenata.
- Članstvo se unosi samo za osobu koju je evidentiralo isto udruženje. Osoba koju vodi drugo udruženje prvo se evidentira i ovdje, što daje dva zapisa osobe dok ne postoji povezivanje iz OSO-06.
- Kategorija se ne preimenuje. Oznaku da kategorija dopušta oslobađanje od plaćanja administrator zadaje pri unosu i može je promijeniti; vidi [Evidencija članarine](Clanarina.md).
- Historija kategorija i cjenovnika se čuva, ali još nema svoj ekran. Cjenovnik sam prikazuje ko je i kada unio svaku cijenu.

## Model i granice modula

```mermaid
erDiagram
    ORGANIZATION ||--o{ MEMBERSHIP_CATEGORY : udruzenje
    MEMBERSHIP_CATEGORY ||--o{ MEMBERSHIP_FEE : cjenovnik
    ROLE_ASSIGNMENT ||--o{ MEMBERSHIP_FEE : unio
    PERSON ||--o{ MEMBERSHIP : osoba
    ORGANIZATION ||--o{ MEMBERSHIP : udruzenje
    MEMBERSHIP_CATEGORY ||--o{ MEMBERSHIP : kategorija
    MEMBERSHIP_FEE ||--o{ MEMBERSHIP : cijena
    ROLE_ASSIGNMENT ||--o{ MEMBERSHIP : unio
    MEMBERSHIP ||--o{ MEMBERSHIP_EVENT : clanstvo
    MEMBERSHIP_CATEGORY ||--o{ MEMBERSHIP_EVENT : kategorija
    ROLE_ASSIGNMENT ||--o{ MEMBERSHIP_EVENT : autor
```

Sve pripada modulu `membership`, koji ima vlastite HTTP rute i historiju promjena. Zavisi od `access :: api`, `access :: model`, `organizations :: model` i `people :: model`. Izlaže `membership :: model` za veze naplate; to drugim modulima ne daje pravo upisa. Pri odobravanju zahtjeva objavljuje događaj `MembershipApproved` iz `membership :: api`, na koji modul `billing` u istoj transakciji otvara obavezu članarine.

Veze su JPA relacije sa stranim ključevima. Nema kolone `code` ni skalarnih referenci u entitetima. Stanje članstva je enum. Autor zahtjeva, cijene i svake promjene je dodjela uloge, pa historija nosi i korisnika i ulogu u kojoj je radio.

Promjena i njen zapis u historiji nastaju u istoj transakciji. Odobravanje prije čitanja zaključava sva članstva te osobe u udruženju, uvijek istim redoslijedom, pa se dva odobravanja odlučuju jedno za drugim.

## Baza i RLS

Migracija V008 dodaje `membership.membership_category`, `membership.membership_fee`, `membership.membership` i `membership.membership_event`.

- Službenik čita kategorije, cijene, članstva i historiju samo svog udruženja. Bez provjerenog identiteta i operativnog konteksta nije vidljiv nijedan red. Administrator sistema, ribočuvar i administrativni kontekst ne vide ništa.
- Kategorije i cijene upisuje i mijenja samo administrator udruženja. Runtime račun može promijeniti samo povlačenje kategorije, iznos cijene i stanje članstva.
- Okidač odbija promjenu iznosa cijene na koju se poziva neko članstvo, čak i administratoru. Upis članstva zaključava red cijene, pa se ispravka i novi zahtjev ne mogu mimoići.
- Okidač pri upisu članstva provjerava da kategorija, cijena, autor i evidencija osobe pripadaju istom udruženju i da je cijena upravo ona koja važi na prvi dan perioda, odnosno, bez nje, prva uvedena tokom perioda (V031). Runtime račun upisuje samo zahtjev, u svoje ime.
- Okidač dopušta samo prelaze iz tabele stanja, a odobreno ili suspendovano članstvo mijenja samo administrator udruženja.
- Ograničenje isključenja nad osobom, udruženjem i periodom sprečava preklapanje odobrenih i suspendovanih članstava i kada bi aplikacijska provjera bila zaobiđena.
- Runtime račun ne može brisati ove zapise niti mijenjati historiju.

Migracija V030 dodaje kolonu `regular`: postojeća kategorija „Redovni član” svakog udruženja postaje osnovna, a udruženje bez nje je dobija. Okidač na `organizations.organization` pravi je za svako novo udruženje. Jedinstveni indeks dopušta jednu osnovnu kategoriju po udruženju, ograničenje provjere zabranjuje njeno povlačenje, a runtime račun ne može sam označiti kategoriju kao osnovnu niti mijenjati tu kolonu. Strani ključ kategorije prema udruženju briše se kaskadno kako bi testovi mogli ukloniti svoja udruženja; aplikacija organizacije ne briše, a kategorija s cijenama ili članstvima i dalje sprečava brisanje.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a. Poređenje naziva kategorija radi se u aplikaciji, jer `lower()` u bazi ne ujednačava slova s dijakriticima u svakoj kolaciji; jedinstveni indeks u bazi je dodatna zaštita.

## API i web

`/api/v1/membership-categories` sadrži:

- `GET /` za kategorije s cjenovnikom i `POST /` za novu kategoriju;
- `POST /{id}/retire`;
- `PUT /{id}/exemption` za oznaku da kategorija dopušta oslobađanje od plaćanja;
- `POST /{id}/fees` za novu cijenu i `PUT /{id}/fees/{feeId}` za ispravku iznosa.

`/api/v1/memberships` sadrži:

- `GET /` za pretragu po imenu i prezimenu, stanju i osobi i `POST /` za zahtjev;
- `GET /{id}` s historijom;
- `POST /{id}/status` za promjenu stanja.

Iznosi se razmjenjuju kao tekst s decimalnom tačkom, na primjer `120.50`, a datumi kao kalendarski datumi. Nedozvoljen prelaz, preklapanje, povučena kategorija i zastarjela verzija daju 409. Tuđe članstvo, kategorija ili osoba daju 404, isto kao nepostojeći zapis. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Web ima karticu „Članstvo” za administratora i operatera udruženja. Lista se pretražuje po imenu i stanju. Uz članstvo se vide period, cijena po cjenovniku, stanje članarine, historija i radnje dostupne izabranoj ulozi. Pregled „Kategorije i cjenovnik” administrator uređuje, a operater samo čita. Novi zahtjev pamti period i kategoriju prethodnog, jer se članovi obično unose jedan za drugim. Iznos se može upisati s decimalnim zarezom.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Lista povezanih dozvola pri suspenziji ili prekidu (CLA-05). Dozvole postoje od V013, ali ih suspenzija i prekid članstva još ne prikazuju.
- Članstvo osobe koju vodi samo drugo udruženje (OSO-06) i uvoz postojećih članstava.
- Suspenzija s odgođenim početkom, preimenovanje kategorije i ekran historije cjenovnika.

## Provjera

Lokalno, 5.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 62, od toga 6 za članstvo |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 35, od toga 4 za članstvo, na PostgreSQL-u 15.1 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |
| OpenAPI ugovor | Sve reference se razrješavaju; 44 putanje, 52 operacije |

Testovi bez PostgreSQL-a pokrivaju kategorije i cjenovnik, cijenu prvog dana perioda i njenu nepromjenjivost poslije zahtjeva, prelaze stanja po ulozi, obavezan razlog, zabranu preklapanja, neispravne periode i iznose te HTTP sloj s CSRF-om.

PostgreSQL testovi rade runtime računom. Pokrivaju tok kroz servise, izolaciju dva udruženja, RLS za sve četiri tabele, zabranjene upise i brisanja, okidače i ograničenja u bazi te dva istovremena odobravanja zahtjeva koji se preklapaju, od kojih uspijeva jedno.

Browser scenarij pokriva unos kategorije i cijene, ispravku iznosa, zahtjev, odobravanje, suspenziju, ono što operater smije i ne smije te mobilnu širinu.

Tok kroz stvarni Keycloak i pokrenut backend nije provjeren ručno. GitHub Actions za ovu izmjenu još nije pokrenut; CI koristi PostgreSQL 17.5.
