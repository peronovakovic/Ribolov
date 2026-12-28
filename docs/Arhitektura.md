# Arhitektura projekta

Status: početna implementacijska osnova, 23.11.2026.

Poslovni obuhvat definira [specifikacija prve operativne verzije](Specifikacija_prve_operativne_verzije.md). Ovaj dokument opisuje tehničke granice sistema i razlikuje postojeći kod od sljedećih koraka.

## Komponente

```mermaid
flowchart LR
    W["Vue web"] -->|"HTTPS, sesijski kolačić + CSRF"| B["Spring Boot modularni backend / BFF"]
    A["Kotlin Android"] -->|"HTTPS, OIDC access token"| B
    W -->|"Preusmjeravanje pri prijavi"| K["Keycloak"]
    A -->|"Planirano: Authorization Code + PKCE"| K
    B -->|"OIDC, JWK"| K
    B --> P[("PostgreSQL + PostGIS")]
    B -.->|"Planirano: privatni objekti"| S[("S3 kompatibilna pohrana")]
    A -.-> L[("Planirano: šifrirana lokalna baza")]
```

Jedan backend proces obuhvata sve domenske module. Jedna PostgreSQL baza ima odvojene šeme modula; Keycloak koristi zasebnu bazu i račun. Vue se u produkciji posluži iza istog HTTPS origin-a kao web API. Android koristi zasebne bearer-token rute.

S3 i šifrirana mobilna pohrana prikazuju ciljnu arhitekturu; adapteri još nisu implementirani.

## Tehnološka osnova

| Dio | Odabir |
| --- | --- |
| Backend | Java 21; Spring Boot 4.1.0; Spring Modulith 2.1.0 |
| Podaci | PostgreSQL 17 / PostGIS 3.5; Flyway; JPA/Hibernate |
| Web | Vue 3.5; TypeScript 5.9; Vite 8.3 |
| Identitet | Keycloak 26.7, OIDC |
| Android | Kotlin 2.1.21; Compose; AGP 8.9.2; Gradle 8.11.1; min SDK 28, target/compile SDK 35 |
| Automatizacija | GitHub Actions; odvojene provjere backenda, weba i Androida |

Tačne verzije su u Maven/Gradle konfiguraciji, `frontend/package-lock.json` i Compose fajlu. Nadogradnje idu kroz zasebne izmjene s provjerama kompatibilnosti.

## Domenski moduli

| Modul / šema | Vlasništvo nad podacima i pravilima |
| --- | --- |
| `organizations` | Organizacije, kontakti i vremenska historija hijerarhije |
| `access` | Korisnički pristup, dodjele uloga, teritorijalna ovlaštenja ribočuvara i veze na OIDC identitete |
| `people` | Osobe, veza s udruženjem koje ih vodi, provjere identiteta i veza osobe s korisničkim nalogom; spajanje duplikata tek slijedi |
| `membership` | Kategorije s cjenovnikom, stalni broj osobe u udruženju i članstva po periodima s historijom stanja. Pregled kartice u modulu `billing` uključuje stanje članstva prema članarini. |
| `waters` | Ribolovna područja i nadležnost udruženja; vode, prostorne granice i režimi tek slijede |
| `billing` | Obaveze članarine i dozvola, uplata, storno uplate članarine, puni povrat uplate za dozvolu i odluka o oslobađanju ili zatvaranju; raspodjele, povrat članarine i finansijske reference tek slijede |
| `permits` | Katalog dozvola s verzijama ponude i obuhvatom područja, zahtjevi za dozvole, izdavanje s jedinstvenim brojem, opoziv, zamjena i provjera dozvola za područje i vrijeme, tok povrata sa zatvaranjem bez izdavanja, dokument dozvole s QR kodom, online provjera ribočuvara na dodijeljenim područjima i vlastite dozvole ribolovca u portalu |
| `rules` | Potpune zabrane ribolova koje udruženje objavljuje za područja kojima upravlja; verzije pravila i reviri tek slijede |
| `site` | Web stranica udruženja za sve prijavljene korisnike: naziv, kontakt, grb, područja sa zabranama, cjenovnik dozvola i članarina; samo čita |
| `profile` | Lični profil prijavljenog korisnika: slika, ime i udruženja čiji je član, ili gost; slika se čuva uz nalog u modulu `access` |
| `posts` | Postovi sa slikama i videom: objavljuje svaki korisnik uz obavezno označeno udruženje, prikazuju se na stranici tog udruženja; fajlovi u direktoriju medija |
| `fieldwork` | Zapisi kontrola ribočuvara s nalazom i dopunama; uređaji, offline paketi i prijem sinhronizacije tek slijede |
| `reporting` | Izvještajni upiti i projekcije s ograničenjem pristupa |
| `documents` | Metapodaci priloga i pristup privatnim objektima |
| `notifications` | SMTP transport za slanje e-pošte |
| `inbox` | [Obavještenja ribolovca](Portal_ribolovca.md#obavještenja) i potvrde čitanja u šemi `notifications` |
| `audit` | Evidencija poslovnih i sigurnosnih promjena |

Postoji 17 modula. `organizations` i `access` sadrže JPA entitete, migracije, pregled vlastitih ovlaštenja i administrativne API/web tokove s auditom. Detalji i granice ovog koraka su u [Organizacije i pristup](Organizacije_i_pristup.md). `waters` sadrži područja i nadležnost udruženja, a `access` teritorijalna ovlaštenja ribočuvara; vidi [Teritorijalna ovlaštenja](Teritorijalna_ovlastenja.md). `people` sadrži evidenciju osoba i povezivanje naloga, s vlastitim rutama, auditom i redom poziva; vidi [Osobe](Osobe.md). `membership` sadrži kategorije, cjenovnik i članstva, s vlastitim rutama i historijom promjena; vidi [Članstvo](Clanstvo.md). `billing` sadrži obaveze članarine i dozvola i uplate, s vlastitim rutama za članarinu; vidi [Članarina](Clanarina.md). `permits` sadrži katalog dozvola, zahtjeve i izdate dozvole, s vlastitim rutama; vidi [Katalog dozvola](Katalog_dozvola.md), [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md), [Opoziv i provjera dozvola](Opoziv_i_provjera_dozvola.md), [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md) i [Portal ribolovca](Portal_ribolovca.md). `rules` sadrži zabrane ribolova, s vlastitim rutama; vidi [Zabrane ribolova](Zabrane_ribolova.md). `fieldwork` sadrži kontrole ribočuvara i njihove dopune, s vlastitim rutama; vidi [Zapis kontrole](Zapis_kontrole.md). Modul notifications pruža SMTP transport; red poziva i retry podaci ostaju u vlasništvu access modula. Modul `inbox` čita vlastite podatke ribolovca o članstvu, zahtjevima, uplatama i dozvolama. Zavisnosti prema modelima tih modula ostaju odvojene od SMTP transporta koji koriste `access` i `people`.

Moduli izlažu DTO-ove i servisne ugovore kroz named interface `api`. Za stvarne međumodulske JPA veze organizacije izlažu `organizations :: model`, područja `waters :: model`, nalozi i dodjele uloga `access :: model`, osobe `people :: model`, članstvo `membership :: model`, obaveze i uplate `billing :: model`, a zahtjeve i izdate dozvole `permits :: model`; to ne otvara pravo tuđeg upisa. `membership :: api` sadrži i događaj `MembershipApproved`, koji `billing` prima sinhrono, u transakciji odobravanja. `rules :: api` izlaže `FishingBans`, kojim zahtjev za dozvolu u svojoj transakciji provjerava zabrane u obuhvatu. `billing :: api` izlaže `PermitCharges` i `MembershipStanding`: kroz njih zahtjev za dozvolu otvara, zaključava i zatvara obavezu, evidentira uplatu i provjerava aktivno članstvo, uvijek unutar svoje transakcije. `permits :: api` izlaže `PermitChecks`, kojim zapis kontrole u svojoj transakciji računa presudu za područje i trenutak provjere. Pri dodavanju funkcionalnosti struktura je:

```text
ba.ribolov.<modul>
├── api/                  javni ugovori, komande, rezultati i događaji
└── internal/
    ├── application/      slučajevi upotrebe i transakcije
    ├── domain/           poslovna pravila
    ├── infrastructure/   JPA repozitoriji, vanjski servisi i pohrana
    └── web/              HTTP adapteri
```

Prazne slojeve ne dodajemo unaprijed. Postojeći mali sigurnosni adapteri nalaze se neposredno u `access.internal`; razdvajanje slijedi kada se uvedu poslovni slučajevi.

Pravila razvoja:

1. Modul koristi drugi modul preko odobrenog named interface-a (`api`, odnosno `model` za JPA reference). Ne koristi tuđi repozitorij, internu klasu ili SQL tabelu za upis.
2. Svaka nova zavisnost eksplicitno se dodaje u `@ApplicationModule(allowedDependencies = ...)`, npr. `people :: api`. Postojeće zavisnosti su `access` → `organizations :: model`, `organizations :: api`, `waters :: model`, `waters :: api` i `notifications :: api`, `waters` → `organizations :: model`, `people` → `access :: api`, `access :: model`, `organizations :: model` i `notifications :: api` , `membership` → `access :: api`, `access :: model`, `organizations :: model` i `people :: model` , `billing` → `access :: api`, `access :: model`, `organizations :: model`, `people :: model`, `membership :: api` i `membership :: model`, `rules` → `access :: api`, `access :: model`, `organizations :: model` i `waters :: model`, `permits` → iste četiri, `people :: model`, `billing :: api`, `billing :: model` i `rules :: api`, te `fieldwork` → iste četiri, `permits :: api` i `permits :: model`. Zabrane nisu u modulu `waters`, jer im treba veza na dodjelu uloge autora, a `access` već zavisi od `waters`.
3. Transakciju započinje aplikacijski slučaj upotrebe. U istoj bazi dozvoljeno je pozvati drugi javni ugovor u istoj transakciji kada poslovni invariant to traži.
4. Slanje poruka, izrada dokumenata i obavještavanje idu poslije potvrde transakcije preko trajnog outbox-a. Trajni red poziva je implementiran; opšti outbox drugih slučajeva tek slijedi.
5. Arhitektonski test provjerava postojanje svih modula, cikluse i neovlaštene zavisnosti. Novi poslovni slučaj dobija test koji provjerava njegovo pravilo, a ne samo strukturu metoda.

## Identitet i pristup

Keycloak upravlja prijavom i lozinkama; prijava ne koristi drugi faktor. Backend upravlja poslovnim ovlaštenjima, organizacionim opsegom i teritorijalnim opsegom ribočuvara; teritorijalni opseg od V016 ograničava online provjeru dozvole koju radi ribočuvar (vidi [Dokument dozvole i provjera na terenu](Dokument_dozvole_i_provjera_na_terenu.md)), a od V018 i zapis kontrole (vidi [Zapis kontrole](Zapis_kontrole.md)). OIDC identitet se trajno povezuje preko para `issuer + subject`; email ili prikazano ime nisu identifikatori ovlaštenja.

Postoje dva odvojena sigurnosna lanca:

- Web `/api/v1/**`: backend je OIDC klijent; preglednik dobija HttpOnly sesijski kolačić, bez pohrane access/refresh tokena u JavaScriptu. Mutacije zahtijevaju CSRF token. Prijava počinje na `/oauth2/authorization/keycloak`, a odjava je POST `/logout` uz CSRF.
- Android `/api/mobile/**`: stateless bearer autentikacija; provjeravaju se potpis, issuer, vrijeme važenja i audience `ribolov-api`. CSRF je isključen samo za ovaj lanac. Klijent je public s obaveznim PKCE S256; mobilni login još nije povezan.

Dostupni su identitet sesije, pregled vlastitih aktivnih ovlaštenja, CSRF token, administracija organizacija/korisnika/uloga, područja i teritorijalnih ovlaštenja te zdravstvene provjere. Administrativne rute zahtijevaju tačno jednu aktivnu dodjelu, a upis i prijavu ne stariju od pet minuta. Rute `/api/v1/people/**` pripadaju modulu `people`, a `/api/v1/memberships/**` i `/api/v1/membership-categories/**` modulu `membership`, `/api/v1/obligations/**` modulu `billing`, `/api/v1/permit-products/**`, `/api/v1/permit-requests/**` i `/api/v1/permits/**` modulu `permits`, `/api/v1/fishing-bans/**` modulu `rules`, a `/api/v1/inspections/**` modulu `fieldwork`. Svih šest modula preko `access :: api` (`OperationalAccess`) pri svakom zahtjevu traže vlastitu aktivnu dodjelu administratora ili operatera udruženja, a za provjeru dozvole i kontrole i ribočuvara; za svakodnevni rad se ne traži prijava ponovljena u posljednjih pet minuta. Izuzetak su `GET /api/v1/portal/permits` i `/api/v1/portal/permit-requests/**` modula `permits`, koje preko `PortalAccounts.requireAngler` traže vlastitu ulogu ribolovca, i `POST /api/v1/portal/profile` modula `people`, kojim prijavljen korisnik s potvrđenom adresom otvara profil ribolovca. Operativni rad ima zaseban transakcijski kontekst baze, odvojen od administrativnog. Ostale poslovne rute imaju `denyAll` dok se ne uvedu ovlaštenja. Prijavljen korisnik ne dobija automatski pravo pristupa osobama, članovima ili dozvolama.

Web sesije su trenutno u memoriji jednog procesa. Prije više backend instanci potreban je zajednički session store, npr. Spring Session JDBC, uz definisanu politiku opoziva. Razvojni realm koristi ugrađeni tok prijave lozinkom; postojeći lokalni realm usklađuje `scripts/Set-LocalLoginTheme.ps1`. Stvarna OIDC integracija, obnova prijave i odjava potvrđene su u [CI provjeri od 24.11.2026.](https://github.com/peronovakovic/Ribolov/actions/runs/45369955061), tada još s OTP-om; prijava bez OTP-a još nije provjerena na stvarnom Keycloaku. Web klijent mora imati podrazumijevani `basic` scope za potpisani `auth_time`.

## Baza i migracije

Po zahtjevu korisnika ne uvodimo kolonu `code`. Veze između lokalnih entiteta su JPA relacije sa stranim ključevima; skalarni identifikatori koriste se na DTO/API granici. Odluka je zabilježena u [ADR 0002](adr/0002-jpa-relacije-bez-poslovnih-sifara.md).

`platform` sadrži Flyway historiju, a domenske šeme odgovaraju modulima. Runtime račun `ribolov_app` nema vlasništvo nad šemama, CREATE, superuser ili BYPASSRLS. Migracije koriste zaseban račun. U lokalnom Compose okruženju bootstrap/migration račun `ribolov_owner` ima administratorska prava radi inicijalizacije; produkcijski bootstrap i migrator moraju se razdvojiti.

Prva migracija kreira šeme i dodjeljuje runtime računu prava za buduće tabele/sekvence. Integracijski test na stvarnom PostgreSQL-u provjerava ponovljeno pokretanje migracija, šeme i zabranu DDL-a runtime računu.

Pri kreiranju prvih domenskih tabela uvode se:

- UUID identifikatori, vremenske oznake u UTC i eksplicitne poslovne vremenske zone.
- Globalna osoba, a članstvo odvojeno po organizaciji i sezoni.
- Provjera pristupa na aplikacijskom sloju te PostgreSQL RLS za podatke s organizacijskim/teritorijalnim opsegom.
- Transakcijski kontekst ovlaštenja kroz `SET LOCAL` ili ekvivalent, tako da ne ostane na pooled konekciji.
- Optimističko zaključavanje promjenjivih zapisa, jedinstveni indeksi i strani ključevi za ključne invariante.
- Iznosi kao decimalni novčani tipovi s valutom; bez floating-point računanja.

RLS je implementiran za pregled vlastitih ovlaštenja i administrativne slučajeve. V003 dodaje upis samo dozvoljenih uloga/organizacija uz svježu prijavu, pregled historije za SYS i audit u opsegu aktivne dodjele. Runtime prava ažuriranja ograničena su na promjenjive kolone; audit se ne može mijenjati ili brisati. V005 dodaje područja, nadležnost i teritorijalna ovlaštenja: politike su ograničene na udruženje aktivne dodjele, a ribočuvar čita samo područja u kojima njegovo ovlaštenje trenutno važi. V006 dodaje evidenciju osoba: službenik vidi samo osobe koje je evidentiralo njegovo udruženje, a administrator sistema nijednu. V007 dodaje pozive za povezivanje naloga i vezu osobe s nalogom: primalac vidi samo svoj poziv i pozvanu osobu, a vlastiti nalog i ulogu ribolovca može kreirati samo dok ima važeći poziv. V008 dodaje kategorije članstva, cjenovnik, članstva i njihovu historiju: službenik vidi samo evidenciju svog udruženja, cjenovnik mijenja samo administrator udruženja, prelaze stanja provjerava okidač, a preklapanje odobrenih i suspendovanih perioda iste osobe u istom udruženju sprečava ograničenje isključenja. V009 uklanja zahtjev za drugim faktorom iz politika i dodaje jednokratne kodove: osoba se s nalogom povezuje tek uz kod poslan na adresu iz poziva. V010 dodaje obavezu članarine i uplate. V011 dodaje katalog dozvola: službenik vidi samo proizvode svog udruženja, operater samo objavljene verzije, objavljena verzija se ne mijenja, a okidač pri objavi provjerava nadležnost udruženja nad svim područjima za cijelu ponudu; službenik udruženja čita i područja u nadležnosti svog udruženja. V012 dodaje zabrane ribolova: službenik vidi samo zabrane svog udruženja, objavljuje ih i ukida samo administrator udruženja, okidač pri objavi provjerava nadležnost na početku zabrane, a jedina izmjena je jednokratno ukidanje. V013 dodaje zahtjeve za dozvole, izdate dozvole i brojač brojeva, a obavezi vrstu i osobu: službenik vidi samo zahtjeve i dozvole svog udruženja, okidači provjeravaju prelaze stanja zahtjeva, a pri izdavanju ponovo provjeravaju uplatu, nadležnost, zabrane i članstvo. Izdata dozvola se ne mijenja, a ograničenje isključenja ne dopušta dvije dozvole istog proizvoda iste osobe s preklopljenim periodom. V014 dodaje opoziv dozvole: jedina izmjena dozvole je jednokratan opoziv bez promjene sadržaja, u trenutku upisa, koji radi administrator udruženja izdavaoca u vlastito ime, a opozvana dozvola više ne učestvuje u ograničenju isključenja. V015 dodaje zamjenu dozvole i povrat: zahtjev ima najviše jednu neopozvanu dozvolu, a zamjenska dozvola nastaje samo uz opoziv stare u istom trenutku, od istog administratora, s istim proizvodom, krajem i iznosom i ispravljenim imenom. Povrate čitaju službenici udruženja, a upisuje i mijenja ih samo administrator udruženja u svoje ime. Okidač dopušta samo puni povrat neponištene uplate, jedan povrat uplate koji nije odbijen i odobravanje tek kada nijedna dozvola zahtjeva ne važi; izvršen povrat je uslov za zatvaranje plaćene obaveze dozvole i zahtjeva bez izdavanja. V016 dodaje kontekst ribočuvara, odvojen od konteksta službenika: ribočuvar s barem jednim važećim područjem čita samo dozvole svog udruženja, njihove nosioce, objavljene verzije s područjima, područja i zabrane udruženja, bez prava upisa. V017 dodaje kontekst ribolovca: uz vlastitu ulogu ribolovca i aktivnu vezu naloga s osobom ribolovac čita samo svoju osobu i svoje dozvole, njihove verzije s područjima, udruženja izdavaoce te njihove zabrane i nadležnost na tim područjima, bez prava upisa. V018 dodaje kontrole i dopune: ribočuvar čita samo vlastite, administrator udruženja sve kontrole udruženja, a operater nijednu. Okidač dopušta upis samo sada, ribočuvaru s ovlaštenjem koje važi za to područje, a dopunu samo autoru kontrole ili administratoru udruženja. Kontrole i dopune se ne mijenjaju i ne brišu. V033 dodaje samostalno otvaranje profila: u posebnom načinu rada korisnik upisuje samo vlastiti nalog, ulogu ribolovca i neprovjerenu osobu s vlastitom potvrđenom adresom. V034 dodaje zahtjeve ribolovca i istek: ribolovac čita vlastite zahtjeve, obaveze i uplate, upisuje i povlači samo vlastiti zahtjev, a pozadinski posao bez korisnika mijenja samo odobrene zahtjeve kojima je rok uplate prošao. Ostale domenske tabele još ne postoje i dobit će zasebne politike uz implementaciju; odvojene šeme same ne pružaju izolaciju.

## Uplate, dozvole i događaji

Uplata i dozvola imaju različite životne cikluse. Evidentirana uplata nije izdata dozvola. Izdavanje zasebno provjerava članstvo, područje, ovlaštenje izdavaoca, raspoloživu uplatu i idempotency ključ.

Ponavljanje zahtjeva mora vratiti isti rezultat; djelimičan kvar ne smije proizvesti duple dozvole ili dvostruko trošenje iste uplate. Potrebni su transakcijski invariant, jedinstveni ključ i zaključavanje relevantnog salda/raspodjele. Korekcije ostavljaju trag; finansijski i audit podaci se ne prepisuju bez historije.

Pozivi za poslovne uloge koriste trajni red u access modulu, a pozivi za povezivanje naloga u people modulu, oba uz SMTP adapter u notifications. Opšti outbox poslovnih događaja tek slijedi. Retry obrada mora biti idempotentna, s brojem pokušaja i pregledom trajno neuspjelih poruka.

## Android i offline rad

Postoji Compose početni ekran, interfejsi za outbox/sinhronizaciju i čista Kotlin politika offline važenja. Android još ne prijavljuje korisnika, ne skenira QR kodove i ne sprema kontrole.

Početna politika prati prijedlog iz specifikacije:

| Uslov | Status |
| --- | --- |
| Nema sinhronizacije, nepouzdan sat ili negativno proteklo vrijeme | Potrebna sinhronizacija |
| Manje od 24 sata, ovlaštenje važi | Svježi podaci |
| Od 24 sata do isteka ovlaštenja, najviše 72 sata | Zastarjeli podaci |
| Ovlaštenje isteklo ili proteklo najmanje 72 sata | Offline pristup istekao |

Kraće teritorijalno ovlaštenje uvijek skraćuje period rada. Politika prima pouzdano proteklo trajanje; ne oslanja se direktno na korisnički podesiv sat. Adapter za monotono vrijeme, promjenu uređaja i restart tek slijedi.

Sljedeći koraci su šifrirana Room baza izolovana po nalogu/uređaju, ključevi u Android Keystore-u, registracija uređaja, potpisan offline paket i QR provjera. WorkManager šalje trajni outbox s UUID-om zahtjeva; server mora deduplicirati zahtjeve i primijeniti eksplicitna pravila konflikta. Dostupnost mreže sama ne znači uspješnu sinhronizaciju.

## API i operativni rad

Početni ugovor je u [OpenAPI dokumentu](api/openapi.yaml). Nove poslovne rute koriste verzionisani API, validirane ulaze i strukturisane greške; ne izlažu persistence objekte.

Actuator javno izlaže samo zdravstvene provjere bez detalja. Readiness treba proširiti bazom kada backend počne služiti domenske upite; liveness ostaje nezavisan od vanjskih servisa. Ne treba dodavati identifikacijske podatke, tokene ili sadržaj priloga u logove.

Pozivi i njihova potvrda opisani su u [posebnom dokumentu](Pozivi_i_prijava.md).

Prije produkcije slijede HTTPS i reverse proxy, produkcijska Keycloak konfiguracija, zaseban migrator, tajne iz odgovarajuće pohrane, ograničenja saobraćaja, backup i provjera povrata, nadzor, privatna objektna pohrana i testovi izolacije organizacija.

## Redoslijed razvoja

1. Organizacije, veza korisnika s identitetom i teritorijalna ovlaštenja; prve tabele/RLS i testovi izolacije.
2. Osobe i članstvo, uz kontrolu duplikata i audit.
3. Područja, vrste dozvola i pravila važenja.
4. Uplata → izdavanje → provjera dozvole, uz idempotenciju.
5. Registracija uređaja, offline paketi i sinhronizacija terenskih kontrola.
6. Izvještaji, dokumenti, obavještavanje i operativno očvršćavanje.

Svaki korak isporučuje funkcionalan tok kroz bazu, backend i odgovarajući klijent, uz testove poslovnih pravila i pristupa.
