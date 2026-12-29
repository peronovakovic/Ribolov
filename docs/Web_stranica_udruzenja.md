# Administracija i web stranica udruženja

Od 16.12.2026. aplikacija poslije prijave ima više dijelova, kao tabove u traci na vrhu ekrana.

| Tab | Ko ga vidi | Šta sadrži |
| --- | --- | --- |
| „Početna” | Svaki prijavljeni korisnik; otvara se poslije prijave | Objave svih korisnika iz svih udruženja; vidi [Postovi](Postovi.md#početna-stranica). |
| „Administracija” | Administrator i operater udruženja, sistemski administrator | Sve evidencije izabrane uloge: organizacije, područja, članstvo, članarine, cjenovnik dozvola, izdate dozvole, zabrane i kontrole. Operater vidi samo svoje evidencije. |
| „Provjera dozvola” | Ribočuvar | Provjera dozvole na vodi, umjesto administracije. |
| „Moje dozvole” | Ribolovac | Vlastite dozvole s QR kodom i zahtjevi; vidi [Portal ribolovca](Portal_ribolovca.md). |
| „Web site” | Administrator udruženja | Stranica udruženja, samo za čitanje, uz [postove](Postovi.md) koje svako može objaviti. |

Od 17.12.2026. karticu „Web site” vidi samo korisnik koji je administrator bar jednog udruženja. Korisnik bez ijedne uloge vidi samo „Početna”. Korisnik s više uloga bira ulogu u meniju naloga, u gornjem desnom uglu; „Web site” se tada otvara na udruženju te uloge.

## Web stranica

Podaci udruženja se na stranici ne mijenjaju. Od 24.12.2026. ribolovac uz dozvolu u cjenovniku može [poslati zahtjev](Zahtjevi_za_dozvole.md#zahtjev-ribolovca). Sve što prikazuje mijenja se u administraciji udruženja. Stranica prikazuje aktivno udruženje:

- naziv, adresu e-pošte, telefon i grb;
- područja kojima udruženje upravlja sada ili će upravljati, sa zabranama ribolova koje nisu završene. Područje pod zabranom je označeno crveno;
- cjenovnik dozvola: svaku dozvolu u prodaji, s verzijom koja je danas u ponudi po istom pravilu kao zahtjev za dozvolu, a ako je nema, sa sljedećom najavljenom. Uz cijenu su trajanje, područja, uslovi, osnov besplatne dozvole i napomena kada je dozvola samo za članove;
- godišnju članarinu po kategoriji u upotrebi, s cijenom koja važi danas ili sljedećom. Članarina važi za kalendarsku godinu.

Korisnik bira udruženje sa spiska aktivnih udruženja. Stranica ne prikazuje osobe, članstva, uplate, izdate dozvole ni ko je šta promijenio.

## Pristup u bazi

Stranica se čita u posebnom načinu rada, uz identitet prijavljenog korisnika i bez izabrane uloge. Migracija V021 dodaje politike čitanja koje važe samo u tom načinu rada:

- `access.site_reader()` je tačno samo kada je transakcija u tom načinu rada, ima identitet i nema izabranu ulogu, i kada lokalni nalog nije deaktiviran;
- uloga u udruženju ne može se kombinovati s tim načinom rada. Administrator, operater, ribočuvar i ribolovac u svojoj ulozi zato čitaju tačno ono što su čitali i prije;
- u tom načinu rada ništa se ne upisuje. Nema politika za upis, a postojeće politike za upis traže ulogu.

Backend modul `site` samo čita. Cjenovnik dozvola dobija preko `permits :: api` (`PermitOffers`), zabrane preko `rules :: api`, a područja i članarinu čita iz modela modula `waters` i `membership`.

API: `GET /api/v1/site/associations`, `GET /api/v1/site/associations/{id}` i `GET /api/v1/site/associations/{id}/emblem`; vidi [OpenAPI ugovor](api/openapi.yaml).

## Provjera

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 98 |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 64, od toga 2 za web stranicu |
| UI testovi (`npm run test:ui`) | Prošli, uz scenarij web stranice i dva udruženja |
| Lokalna aplikacija | Provjereno kao demo administrator i demo ribolovac |

## Slijedi

- online plaćanje dozvole;
- potpuna stranica udruženja bez prijave. Posjetioci već mogu pretražiti [objavljene vode, pravila i dozvole](Portal_ribolovca.md#javne-vode).
