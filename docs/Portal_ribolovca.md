# Portal ribolovca

Implementirano 15.12.2026. Ribolovac se prijavi u portal i na telefonu vidi svoje dozvole s QR kodom. Ribočuvar QR skenira s ekrana, kao s papira, pa ribolovac na vodi ne treba odštampan dokument (DOZ-13).

Ovo nastavlja [dokument dozvole i provjeru na terenu](Dokument_dozvole_i_provjera_na_terenu.md): isti QR i ista provjera ribočuvara, samo što ga ribolovac pokazuje sam. Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Ko dolazi do portala

Do portala dolazi osoba koja je svoj nalog povezala s evidencijom udruženja jednokratnim pozivom (OSO-07). Povezivanje opisuje [evidencija osoba](Osobe.md#povezivanje-naloga).

- Povezivanje nalogu dodjeljuje ulogu ribolovca. Ta uloga ne pripada nijednom udruženju.
- Ribolovac ne bira ulogu. Portal mu odmah prikazuje „Moje dozvole”, bez evidencija udruženja.
- Ako nalog ima i ulogu u udruženju, „Moje dozvole” stoje iznad izbora uloge i radnog prostora.
- Nalog s ulogom ribolovca koji ne predstavlja nijednu osobu dobija poruku da ga udruženje povezuje pozivom. Isto vidi i poslije prekida veze.

## Moje dozvole

1. Iznad dozvola stoje ime, prezime i datum rođenja osobe, kako ih udruženje sada vodi.
2. Svaka važeća i buduća dozvola je zasebna kartica sa:
   - stanjem, nazivom dozvole i udruženjem koje ju je izdalo;
   - QR kodom i brojem dozvole, krupno;
   - imenom nosioca u trenutku izdavanja;
   - područjima, početkom i krajem važenja i trajanjem;
   - zabranama ribolova na njenim područjima;
   - uslovima korištenja;
   - dugmetom „Štampaj dokument”.
3. Zabrana se prikazuje ako djeluje od sada, odnosno od početka buduće dozvole, do kraja njenog važenja. Kartica tada kaže da se na tom području ne lovi ni s ovom dozvolom.
4. Istekle i opozvane dozvole su sklopljene pod „Ranije dozvole”, bez QR koda. Opozvana nosi trenutak i razlog opoziva, a zamijenjena i broj dozvole koja ju je zamijenila (DOZ-12).
5. „Štampaj dokument” štampa isti [dokument dozvole](Dokument_dozvole_i_provjera_na_terenu.md#dokument-dozvole) koji štampa službenik.
6. Ispod dozvola piše da QR sadrži samo broj, da važenje provjerava ribočuvar u sistemu i od kada su podaci servera. „Osvježi” ih ponovo učitava.

Ribolovac vidi dozvole svih udruženja koja su mu ih izdala, najnovije prvo, najviše 100.

Ko šta vidi:

| Podatak | Ribolovac | Ribočuvar u provjeri | Službenik udruženja |
| --- | --- | --- | --- |
| Vlastite dozvole svih udruženja | Da | Ne, samo dozvole svog udruženja | Ne, samo dozvole svog udruženja |
| QR i dokument dozvole | Da, za važeće i buduće | Ne | Da |
| Datum rođenja i stanje provjere identiteta | Vlastite | Nosioca provjerene dozvole | Osoba udruženja |
| Ko je izdao ili opozvao dozvolu | Ne, samo udruženje, trenutak i razlog | Ne | Da |
| Zahtjev, obaveza i uplata | Ne | Ne | Da |

<a id="odluke"></a>

## Odluke i pojednostavljenja

- **Samo online.** Portal prikazuje ono što server kaže u trenutku učitavanja. Kopija za rad bez mreže (UI-02) dolazi kasnije. Bez mreže ribolovac pokazuje štampani dokument.
- **QR bez potpisa, kao na papiru.** Snimak ekrana vodi na istu dozvolu i istog nosioca. Autentičnost potvrđuje provjera ribočuvara, a ne QR (OFF-03).
- **Stanje se ne ažurira samo.** Stanje je ono iz vremena prikazanog ispod dozvola. Opoziv poslije učitavanja vidi tek „Osvježi”, a ribočuvar ga vidi odmah.
- **Bez obavještenja.** Portal ne javlja kada dozvola počne, istekne ili bude opozvana (DOZ-11).
- **Ribolovac samo gleda.** Ne podnosi zahtjeve, ne plaća i ne mijenja podatke u portalu (OSO-09, DOZ-01).
- **Svježa prijava se ne traži.** Pregled ništa ne mijenja, a ribolovac ga otvara na vodi.

## Model i granice modula

- `access :: api` dobija `PortalAccounts.requireAngler`. Traži vlastitu važeću ulogu ribolovca izabranu kao kontekst i za tu transakciju je postavlja u bazi.
- `AnglerPermits` u modulu `permits`:
  1. osobu nalazi kroz aktivnu vezu `PersonAccount` iz `people :: model`;
  2. čita njene dozvole s verzijama proizvoda, područjima i udruženjem;
  3. čita zamjene i zabrane kroz `rules :: api`.
- Prikaz dozvole, područja i veze zamjene isti je kao u listi izdatih dozvola.
- Nema novih entiteta ni zavisnosti među modulima.

## Baza i RLS

Migracija V017 dodaje kontekst ribolovca i politike samo za čitanje.

- **Kontekst.** `people.angler_person()` vraća osobu koju predstavlja nalog prijavljenog korisnika. Vraća je samo dok važe korisnik, izabrana uloga ribolovca i veza naloga s osobom. Uloga se bira istim podešavanjem `ribolov.operation_assignment_id` kao kod službenika i ribočuvara.
- **Politike za čitanje.** Ribolovac čita:
  - svoju osobu;
  - svoje dozvole;
  - verzije proizvoda tih dozvola i njihova područja;
  - udruženja koja su ih izdala;
  - zabrane i nadležnost tih udruženja na područjima njegovih dozvola.
- **Šta ostaje skriveno.** Ribolovac ne vidi tuđe osobe i dozvole, zahtjeve, proizvode, brojače, obaveze, uplate, povrate, registracije, provjere identiteta, događaje osobe, članstva ni ovlaštenja ribočuvara.
- **Bez upisa.** Izmjena dozvole ili osobe ne pogađa nijedan red, a upis se odbija.
- **Odvojenost.** Kontekst druge uloge, kao operatera, i prekinuta veza naloga ne daju nijednu dozvolu ni osobu.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`GET /api/v1/portal/permits` traži zaglavlje `X-Access-Context` s ID-jem vlastite uloge ribolovca. Vraća osobu, dozvole i trenutak podataka, bez keširanja. Bez uloge odgovor je 400, a s drugom ulogom 403. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

U webu:

- `AnglerPermits` je ekran „Moje dozvole”, napravljen za širinu telefona;
- `PermitDocument` je premješten iz administracije, jer ga koriste i službenik i ribolovac;
- `shared/api/portal.ts` čita dozvole.

## Demo

Demo podaci prave nalog `demo.ribolovac@ribolov.local`, povezan s osobom Jelena Kovačević. Ona ima godišnju dozvolu za Vrbas, Ukrinu i Bočac, a na Bočcu važi zabrana. Vidi [VPS uputstvo](../infra/vps/README.md#demo-podaci).

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Kopija dozvole za rad bez mreže (UI-02) i potpisani QR (OFF-01).
- PDF dozvole za preuzimanje i slanje e-poštom (DOZ-13, KP-34).
- Obavještenja o početku, isteku i opozivu dozvole (DOZ-11).
- Članstvo, članska kartica, obaveze i uputstva za plaćanje u portalu.
- Zahtjev za dozvolu i plaćanje iz portala (DOZ-01).
- Izmjena vlastitih podataka i samostalna registracija (OSO-02, OSO-09).

## Provjera

Lokalno, 15.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 88, od toga 1 nov za portal ribolovca |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 57, od toga 1 nov za portal ribolovca kroz RLS, na PostgreSQL-u 15 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |
| Demo podaci | Dva pokretanja na PostgreSQL-u 15 sa svim migracijama, uz čitanje runtime računom demo ribolovca |

Testovi bez PostgreSQL-a pokrivaju:

- nalog bez veze, koji ne vidi osobu ni dozvole;
- vlastite dozvole, najnovije prvo: zamjenu poslije ispravke prezimena, buduću dozvolu sa zabranom u svom periodu i zamijenjenu dozvolu s razlogom i vezom zamjene;
- udruženje izdavaoca, područja i uslove;
- dozvole druge osobe, koje se ne vide;
- tuđi kontekst i kontekst operatera, koji se odbijaju;
- prekinutu vezu, poslije koje se ništa ne vidi;
- HTTP odgovore 200, 400 i 403, bez autora opoziva i bez keširanja.

PostgreSQL test radi runtime računom. Pokriva:

- pregled kroz politike ribolovca: udruženje izdavaoca i zabranu na području dozvole, bez zabrane drugog udruženja;
- šta runtime račun ribolovcu pokazuje:
  - samo njegovu dozvolu i osobu, verziju proizvoda s područjima, udruženje izdavaoca, njegovu zabranu i nadležnost;
  - nijedan zahtjev, proizvod, broj, obavezu, uplatu, povrat, registraciju, provjeru identiteta, događaj osobe, članstvo, ovlaštenje ni tuđi nalog;
- izmjenu dozvole i osobe, koja ne pogađa nijedan red, i odbijen upis;
- kontekst operatera i prekinutu vezu, s kojima se ne vidi ništa.

Browser scenarij, na širini telefona, pokriva:

- nalog bez veze, s porukom o povezivanju i bez izbora uloge;
- važeću dozvolu čiji QR se čita kao `RIBOLOV:DOZ:1:<broj>`, s nosiocem, područjem i zabranom;
- sklopljene ranije dozvole, s razlogom opoziva i brojem zamjene, bez QR koda;
- štampu, pri kojoj se vidi samo dokument;
- širinu stranice, koja ne prelazi širinu ekrana.

Na pravom telefonu i kroz stvarni Keycloak tok još nije isproban. GitHub Actions za ovu izmjenu još nije pokrenut.
