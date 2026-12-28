# Dokument dozvole i provjera na terenu

Implementirano 15.12.2026. kao prvi probni tok koji se može isprobati uživo: udruženje izda dozvolu, a ribočuvar je na vodi provjeri telefonom.

Ovaj korak uvodi dvije stvari:
- **Dokument dozvole s QR kodom**, koji štampa službenik udruženja (DOZ-13).
- **Provjeru koju radi ribočuvar** u web aplikaciji na telefonu, samo na područjima koja su mu dodijeljena (PRO-01, PRO-02, API-02).

Provjera je online. Terenska Android aplikacija, potpisani QR i rad bez mreže dolaze kasnije (korak 5 plana). Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno). Provjeru koju rade službenici opisuje [Opoziv i provjera dozvola](Opoziv_i_provjera_dozvola.md#provjera-dozvole).

## Dokument dozvole

1. U kartici „Izdate dozvole” detalji buduće ili važeće dozvole nude „Dokument za štampu”. Istekla i opozvana dozvola dokument nemaju.
2. Dokument prikazuje:
   - udruženje izdavaoca;
   - broj dozvole i QR kod;
   - ime i prezime nosioca u trenutku izdavanja;
   - dozvolu s trajanjem i područjima;
   - početak i kraj važenja;
   - iznos, vrijeme izdavanja i uslove korištenja.
3. Datum rođenja nije na dokumentu. Ribočuvar ga vidi tek u provjeri, uz prijavu (DOZ-13).
4. Napomena na dokumentu kaže:
   - dozvola važi samo uz lični dokument;
   - fotografija se još ne vodi;
   - važenje se provjerava skeniranjem QR koda;
   - papir sam ne dokazuje da dozvola nije opozvana.
5. „Štampaj” otvara štampu preglednika. Pri štampi se vidi samo dokument, širok najviše 17 cm.
6. Ponovna štampa daje isti broj i isti QR. Izgubljen papir ne stvara novu dozvolu.

## Sadržaj QR koda

QR sadrži samo vrstu dokumenta, verziju formata i broj dozvole:

```
RIBOLOV:DOZ:1:2026-000123
```

- QR nema ime, datum rođenja, kontakt ni web adresu (DOZ-13, OFF-01). Kamera telefona izvan aplikacije pokazuje samo taj tekst i ne otvara stranicu.
- Oznaka `RIBOLOV:DOZ` razlikuje dozvolu od budućeg QR-a članske kartice, koji tako ne prolazi kao dozvola (CLA-04, KP-21).
- Verzija `1` ostavlja mjesto za potpisani format terenske aplikacije (OFF-01), koji ga kasnije zamjenjuje.
- QR se crta u pregledniku iz broja dozvole, s ispravkom grešaka nivoa M.

## Provjera na terenu

1. Ribočuvar se prijavljuje u isti web portal. Uloga ribočuvara otvara ekran „Provjera dozvola”, bez evidencija udruženja.
2. Ribočuvar bira područje kontrole među područjima koja su mu sada dodijeljena. Kada ima jedno, ono je izabrano odmah, a uređaj pamti posljednji izbor.
3. „Skeniraj QR dozvole” otvara stražnju kameru. QR se čita s papira ili s ekrana telefona. Čim je pročitan, kamera se gasi i provjera se šalje.
4. Broj se može i ukucati, s crticom ili bez nje. QR drugog sadržaja web odbija s porukom i ne šalje ništa.
5. Rezultat su presuda i poruka iz [provjere dozvole](Opoziv_i_provjera_dozvola.md#provjera-dozvole), za izabrano područje i sadašnji trenutak. Ispod njih stoje:
   - nosilac s datumom rođenja i stanjem provjere identiteta, uz uputu da se uporedi s ličnim dokumentom;
   - sadašnje ime iz evidencije, ako se razlikuje od imena na dozvoli;
   - dozvola s periodom, a za opozvanu trenutak i razlog opoziva;
   - obuhvat dozvole i zabrane na području;
   - vrijeme podataka servera.
6. Samo „Važi” je zeleno, sa znakom ✓. Ostale presude su crvene, sa znakom ✕. Boja dopunjuje tekst, ali ga ne zamjenjuje (PRO-03).
7. Broj koji nije dozvola udruženja prikazuje se kao nalaz „Nije pronađena”, a ne kao greška stranice.
8. „Nova provjera” briše rezultat i ponovo otvara kameru.
9. Provjera ništa ne upisuje. Skeniranje nije sačuvana kontrola (PRO-03). Kontrolu ribočuvar čuva zasebno, ispod rezultata; vidi [Zapis kontrole](Zapis_kontrole.md).

Kamera radi samo na stranici sa sigurnom vezom. Probni server je na HTTPS-u s javno povjerljivim certifikatom. Ako preglednik ne da kameru, web nudi samo unos broja. Chrome na Androidu čita QR vlastitim detektorom. Ostali preglednici, kao Safari na iPhoneu, čitaju ga bibliotekom `jsQR`, koja se učitava tek tada.

Ko šta smije:

| Radnja | Administrator udruženja | Operater udruženja | Ribočuvar udruženja |
| --- | --- | --- | --- |
| Dokument dozvole za štampu | Da | Da | Ne |
| Provjera po broju ili QR-u | Da, na područjima udruženja i za bilo koji trenutak | Da, kao administrator | Da, samo na dodijeljenom području i sada |
| Lista, detalji i opoziv dozvola | Da | Lista i detalji | Ne |
| Ko je opozvao dozvolu | Da | Da | Ne, vidi samo trenutak i razlog |

<a id="odluke"></a>

## Odluke i pojednostavljenja

Ovo je dogovoreni najmanji tok koji se može isprobati. Sljedeće je namjerno pojednostavljeno:

- **QR bez potpisa.** Autentičnost potvrđuje online provjera na serveru, a ne QR. Kopija ili fotografija QR-a vodi na istu dozvolu i istog nosioca (OFF-03). Potpis, ključevi i offline paket (OFF-01, OFF-02) dolaze s terenskom aplikacijom.
- **QR sadrži prikazni broj.** Specifikacija razdvaja prikazni broj od QR sadržaja (poglavlje 5). Za online provjeru broj je dovoljan; potpisani format će nositi identifikator.
- **Web umjesto Android aplikacije.** Ribočuvar koristi isti portal na telefonu. Sesija ističe poslije 30 minuta neaktivnosti, pa se na vodi može tražiti nova prijava.
- **Samo online.** Bez mreže nema provjere. Web to ne prikriva: greška veze se prikazuje kao greška, a ne kao presuda.
- **Ribočuvar provjerava samo sada.** Provjera prošlog trenutka ostaje službenicima.
- **Područje se bira ručno.** GPS prijedlog lokacije (PRO-02) dolazi s terenskom aplikacijom. Izbor se pamti samo na uređaju.
- **Dozvole svog udruženja.** Ribočuvar vidi dozvolu svog udruženja i kada ne pokriva njegovo područje, pa dobija presudu „Ne pokriva područje”. Dozvola drugog udruženja prijavljuje se kao nepostojeća.
- **Bez ograničenja ručnog unosa.** Ograničenje broja upita protiv masovnog pretraživanja (API-02) još ne postoji. Ribočuvar bi nizom brojeva mogao vidjeti nosioce dozvola svog udruženja.
- **Bez fotografije.** Nosilac se upoređuje s ličnim dokumentom po imenu i datumu rođenja.
- **Kopije dozvole (DOZ-13).** Službenik i ribolovac mogu štampati dokument u pregledniku. Ribolovac u [portalu preuzima PDF](Portal_ribolovca.md#preuzimanje-pdf) s istim brojem i QR kodom. Kopija se može pokazati bez mreže, a važenje provjerava ribočuvar na serveru.

## Model i granice modula

- `access :: api` dobija `OperationalAccess.requireScope`, koja uz dodjelu uloge vraća područja na kojima ribočuvar sada radi. Područja su ista kao u `GET /api/v1/access-contexts`: ovlaštenje, uloga i nadležnost udruženja moraju važiti istovremeno.
- `IssuedPermits.check` u modulu `permits` prima i ulogu ribočuvara:
  - za ribočuvara traži područje koje mu je dodijeljeno i odbija trenutak;
  - u odgovoru izostavlja ko je opozvao dozvolu.
- Lista, detalji, područja, opoziv i zamjena i dalje traže administratora ili operatera.
- Nema novih entiteta ni zavisnosti među modulima.

## Baza i RLS

Migracija V016 dodaje kontekst ribočuvara i politike samo za čitanje.

- **Kontekst.** `access.warden_context()` vraća vlastitu dodjelu ribočuvara izabranu za transakciju. Isto podešavanje `ribolov.operation_assignment_id` postavlja i postojeći servis za pristup. Kontekst postoji samo dok važe korisnik, uloga, udruženje i barem jedno područje ribočuvara. Ribočuvar bez područja ne čita ništa.
- **Odvojenost.** Kontekst je odvojen od konteksta službenika (`access.operational_context()`). Zato ribočuvar ne dobija postojeće politike za evidencije udruženja.
- **Politike za čitanje.** Ribočuvar čita:
  - dozvole svog udruženja;
  - osobe koje su nosioci tih dozvola, a ne ostale osobe udruženja;
  - objavljene verzije proizvoda udruženja i njihova područja;
  - područja kojima udruženje upravlja ili je upravljalo;
  - zabrane udruženja.
- **Šta ostaje skriveno.** Ribočuvar ne vidi zahtjeve, obaveze, uplate, povrate, članstvo, registracije i provjere identiteta osoba, poslovni audit ni naloge službenika.
- **Bez upisa.** Ribočuvar nema politiku za upis ni izmjenu. Izmjena dozvole ili zabrane ne pogađa nijedan red, a upis se odbija.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`GET /api/v1/permits/check` prima i kontekst ribočuvara:

- `areaId` je obavezan i mora biti jedno od njegovih sadašnjih područja; drugo područje daje 403;
- `at` se ne šalje; ako ga ima, odgovor je 400;
- `revokedBy` je uvijek `null`.

Ostale operacije nad `/api/v1/permits` ribočuvaru daju 403. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

U webu:

- `WardenCheck` je ekran ribočuvara, napravljen za širinu telefona;
- `PermitDocument` je dokument za ekran i štampu;
- `shared/permitQr.ts` piše i čita sadržaj QR-a;
- `shared/qrScanner.ts` vodi kameru i čitanje.

Nove zavisnosti su `uqr` 0.1.3 (MIT) za crtanje QR-a i `jsqr` 1.4.0 (Apache-2.0) za čitanje. Nijedna nema svoje zavisnosti.

Demo podaci za probu ovog toka opisani su u [VPS uputstvu](../infra/vps/README.md#demo-podaci).

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Potpisani QR, ključevi, offline paket, sinhronizacija opoziva i terenska Android aplikacija (OFF-01 do OFF-11, SIN-04).
- Ograničenje ručnog unosa broja protiv masovnog pretraživanja (API-02).
- GPS prijedlog lokacije (PRO-02).
- Zapis kontrole i nalaza (PRO-03). Urađeno 15.12.2026. kao [zapis kontrole](Zapis_kontrole.md).
- Fotografija nosioca (PRO-01, DOZ-13).
- Obavještenje o izdatoj dozvoli e-poštom s vezom za prijavu (API-05, KP-34).
- Ribolovac koji sam vidi i pokazuje svoju dozvolu u portalu. Urađeno 15.12.2026. kao [portal ribolovca](Portal_ribolovca.md).

## Provjera

Lokalno, 15.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 87, od toga 1 nov za provjeru ribočuvara |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 56, od toga 1 nov za provjeru ribočuvara kroz RLS, na PostgreSQL-u 15 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima i lažnom kamerom Chromea |

Testovi bez PostgreSQL-a pokrivaju:

- provjeru ribočuvara na njegovom području: važeća dozvola, nosilac s datumom rođenja i cijeli obuhvat;
- presudu „Ne pokriva područje”, zabranu na području i opozvanu dozvolu bez autora opoziva;
- odbijeno područje koje mu nije dodijeljeno, provjeru bez područja i provjeru za zadati trenutak;
- dozvolu drugog udruženja i ribočuvara bez područja;
- odbijenu listu, detalje, područja i opoziv;
- HTTP odgovore 200, 400 i 403.

PostgreSQL test radi runtime računom. Pokriva:

- ribočuvara bez područja, koji ne vidi ništa;
- provjeru kroz politike ribočuvara: nosilac, obuhvat sa svim područjima, zabrana i opoziv;
- šta runtime račun ribočuvaru pokazuje:
  - samo dozvole, njihove nosioce, objavljene verzije, područja i zabrane njegovog udruženja;
  - nijedan zahtjev, proizvod, broj, obavezu, uplatu, povrat, registraciju, provjeru identiteta, događaj osobe, članstvo ni tuđi nalog;
- izmjenu dozvole i zabrane, koja ne pogađa nijedan red, i odbijen upis.

Browser scenarij pokriva:

- dokument za štampu: broj, nosilac i područje, bez datuma rođenja;
- QR na ekranu, koji se čita kao `RIBOLOV:DOZ:1:<broj>`;
- štampu, pri kojoj se vidi samo dokument;
- ekran ribočuvara na širini telefona s jednim područjem izabranim odmah;
- provjeru ukucanog broja bez crtice, nalaz „Nije pronađena” i tekst koji nije broj, a ne šalje se;
- skeniranje QR-a lažnom kamerom Chromea: čita se bibliotekom `jsQR`, kamera se gasi i provjera se šalje sama.

Na pravom telefonu i kroz stvarni Keycloak tok još nije isproban. GitHub Actions za ovu izmjenu još nije pokrenut.
