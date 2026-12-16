# Područja, nadležnost i teritorijalna ovlaštenja ribočuvara

Implementirano 4.12.2026. Ovim je zatvoren dio cjeline „Organizacije i pristup” koji određuje u kojim područjima ribočuvar smije raditi. Registar voda, granice, reviri i pravila još ne postoje, a zabrane ribolova opisuje [poseban dokument](Zabrane_ribolova.md); vidi [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Poslovni tok

1. Administrator sistema (SYS) evidentira ribolovno područje i dodjeljuje nadležnost nad njim jednom udruženju. Unosi osnov nadležnosti, npr. broj i datum rješenja, početak i opcioni kraj (ORG-02, POD-02).
2. Područjem u jednom trenutku upravlja najviše jedno udruženje. Nova nadležnost zatvara prethodnu na svom početku; prethodni period ostaje u historiji. Retroaktivni početak i druga zakazana promjena se odbijaju.
3. Administrator udruženja (ADM) dodjeljuje područje ribočuvaru svog udruženja. Na početku ovlaštenja moraju važiti uloga ribočuvara i nadležnost njegovog udruženja nad tim područjem. Početak i kraj su opcioni; prazan početak znači odmah.
4. Ribočuvar radi u području samo dok istovremeno važe njegova uloga, teritorijalno ovlaštenje i nadležnost njegovog udruženja nad područjem. To se provjerava pri svakom zahtjevu (IAM-01, IAM-05).
5. Opoziv ovlaštenja djeluje odmah i ne može se poništiti. Za ponovni rad u istom području kreira se novo ovlaštenje.
6. Ribočuvar u pregledu vlastitih ovlaštenja vidi područja u kojima trenutno smije raditi. Ista lista dostupna je i mobilnoj ruti.

SYS ne dodjeljuje područja ribočuvarima, a ADM ne može sebi dodijeliti nadležnost niti koristiti tuđe područje ili tuđeg ribočuvara.

### Kada ovlaštenje prestaje bez opoziva

Promjena nadležnosti ili opoziv uloge ne mijenjaju niti brišu zapis ovlaštenja. Ovlaštenje tada jednostavno više ne daje pristup, a pregled prikazuje razlog:

| Stanje | Značenje |
| --- | --- |
| `ACTIVE` | Važi u ovom trenutku |
| `SCHEDULED` | Početak je u budućnosti |
| `EXPIRED` | Prošao je uneseni kraj |
| `REVOKED` | Opozvao ga je administrator udruženja |
| `ROLE_INACTIVE` | Uloga ribočuvara, nalog ili udruženje nisu aktivni |
| `NO_JURISDICTION` | Udruženje ribočuvara nema nadležnost nad područjem |

Kraj prikazan ribočuvaru je najraniji od krajeva ovlaštenja, uloge i nadležnosti. Time je ispunjeno pravilo da kraće teritorijalno ovlaštenje skraćuje period rada (OFF-09).

## Model i granice modula

```mermaid
erDiagram
    FISHING_AREA ||--o{ AREA_JURISDICTION : podrucje
    ORGANIZATION ||--o{ AREA_JURISDICTION : udruzenje
    ROLE_ASSIGNMENT ||--o{ TERRITORIAL_AUTHORIZATION : ribocuvar
    FISHING_AREA ||--o{ TERRITORIAL_AUTHORIZATION : podrucje
    FISHING_AREA o|--o{ ADMINISTRATION_EVENT : podrucje
    AREA_JURISDICTION o|--o{ ADMINISTRATION_EVENT : nadleznost
    TERRITORIAL_AUTHORIZATION o|--o{ ADMINISTRATION_EVENT : ovlastenje
```

Područje i nadležnost pripadaju modulu `waters`. On izlaže `waters :: model` za JPA veze i `waters :: api` (`AreaManagement`) za mutacije, a sam zavisi samo od `organizations :: model`. Teritorijalno ovlaštenje pripada modulu `access` i referencira dodjelu uloge ribočuvara i područje. Autorizacija, HTTP rute i audit ovih radnji su u `access`, kao i za organizacije.

Sve veze su JPA relacije sa stranim ključevima. Nema kolone `code` niti skalarnih referenci u entitetima; UUID-i u zahtjevima razrješavaju se u entitete. Područje za sada ima samo naziv.

Svaka mutacija i njen audit zapis nastaju u istoj transakciji. Audit referencira područje, nadležnost i ovlaštenje. Historijski zapisi se ne brišu i nema kaskadnog brisanja.

## Baza i RLS

Migracija V005 dodaje `waters.fishing_area`, `waters.area_jurisdiction` i `access.territorial_authorization` te tri veze u `access.administration_event`.

- Exclusion ograničenja sprečavaju dvije nadležnosti nad istim područjem u istom trenutku i dva neopozvana ovlaštenja istog ribočuvara za isto područje u periodima koji se preklapaju.
- Triggeri odbijaju nadležnost organizacije koja nije udruženje i ovlaštenje za dodjelu koja nije uloga ribočuvara.
- Runtime račun ne može brisati ove zapise. Mijenjati može samo naziv područja, kraj nadležnosti i vrijeme opoziva. Kraj nadležnosti može samo skratiti, a opoziv ne može poništiti.
- SYS čita sva područja i nadležnosti, a upisuje ih uz svježu prijavu. ADM čita područja i periode nadležnosti vlastitog udruženja.
- Ovlaštenje upisuje i opoziva samo ADM udruženja kojem ribočuvar pripada, uz svježu prijavu. Upis se dodatno odbija ako na početku ne važe uloga ili nadležnost.
- Ribočuvar izvan administrativnog konteksta čita vlastita ovlaštenja, a područje i nadležnost samo dok ovlaštenje stvarno važi.
- Od migracije V011 administrator i operater udruženja u operativnom kontekstu čitaju područja nad kojima njihovo udruženje ima ili je imalo nadležnost i periode te nadležnosti. Tako katalog dozvola bira i prikazuje obuhvat; vidi [Katalog dozvola](Katalog_dozvola.md). Upis ostaje administratoru sistema.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`/api/v1/admin` sadrži:

- `GET/POST /areas`, `PUT /areas/{id}`;
- `GET /areas/{id}/jurisdictions`, `POST /areas/{id}/jurisdiction`;
- `GET /wardens`;
- `GET/POST /territories`, `POST /territories/{id}/revoke`.

`GET /api/v1/access-contexts` i `GET /api/mobile/v1/access-contexts` za ulogu ribočuvara vraćaju `areas`. Ostale uloge dobijaju praznu listu. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Pokušaj rada s tuđim ribočuvarom ili područjem daje 404, isto kao za nepostojeći zapis, kako odgovor ne bi potvrdio da zapis postoji. Preklapanje perioda i zastarjela verzija daju 409.

Na webu je sve u kartici „Područja”. SYS u njoj unosi područja i nadležnost. Kolona „Nadležni ribočuvari” prikazuje ribočuvare čija dodjela za područje nije opozvana ni istekla; jedno područje može imati više ribočuvara. ADM u istoj kartici dodaje ribočuvara („Dodaj ribočuvara”) i opoziva ga, a SYS kolonu samo čita. Pregled svih ovlaštenja, uključujući opozvana, i dalje daje `GET /api/v1/admin/territories`.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Vode, geometrija granica, reviri, objava područja i pravila (POD-01, POD-03 do POD-05, POD-07). Potpune zabrane (POD-06) su u [Zabranama ribolova](Zabrane_ribolova.md).
- Prekid nadležnosti bez novog upravljača kao zasebna radnja. Kraj se sada zadaje pri dodjeli ili nastaje dodjelom novom udruženju.
- Primjena teritorijalnog opsega na offline paket (OFF-05). Slijedi s terenskom aplikacijom. Opseg već ograničava [provjeru dozvole](Dokument_dozvole_i_provjera_na_terenu.md) i [zapis kontrole](Zapis_kontrole.md) (IAM-03).
- Registracija terenskih uređaja (OFF-04) i prijava u Android aplikaciji.

## Provjera

Lokalno, 4.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 43, od toga 5 novih |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 22, od toga 5 novih, na PostgreSQL-u 15.1 s odvojenim migracijskim i runtime računom |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser administrativni scenarij | Prošlo, s kontrolisanim API odgovorima |

Novi testovi pokrivaju historiju nadležnosti, izolaciju dva udruženja, zabranu tuđeg ribočuvara i područja, prestanak pristupa nakon prenosa nadležnosti, opoziva ovlaštenja i opoziva uloge, rollback kada audit nije ispravan te RLS politike i ograničenja u bazi.

GitHub Actions za ovu izmjenu još nije pokrenut. CI koristi PostgreSQL 17.5, a stvarni OIDC tok ovom izmjenom nije mijenjan.
