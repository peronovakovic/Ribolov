# Evidencija osoba

Implementirano 4.12.2026. Ovo je prvi dio cjeline „Osobe i članstvo”: evidencija osoba koju vode službenici udruženja. Povezivanje osobe s korisničkim nalogom, samostalna registracija i članstvo nisu dio ove izmjene; vidi [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Poslovni tok

1. Administrator ili operater udruženja evidentira osobu: ime, prezime, datum rođenja i državu prebivališta, a po želji adresu e-pošte i telefon. Osobi nije potreban korisnički nalog ni e-pošta (OSO-01, OSO-03). JMBG i broj ličnog dokumenta se ne unose.
2. Pri unosu sistem traži osobe istog udruženja s istim imenom, prezimenom i datumom rođenja. Poređenje ne razlikuje velika i mala slova, dijakritike ni interpunkciju. Ako takve osobe postoje, unos se zaustavlja i prikazuju se kandidati. Službenik otvara postojeću osobu ili potvrđuje da je riječ o drugoj osobi. Sistem ništa ne spaja sam (OSO-05).
3. Službenik lično provjerava identitet i bilježi način provjere: lična karta, pasoš, vozačka dozvola ili drugi način uz opis. Čuvaju se vrijeme i nalog službenika; broj i kopija dokumenta se ne čuvaju (OSO-04).
4. Svaka izmjena podataka traži razlog. Promjena imena, prezimena ili datuma rođenja vraća identitet u stanje „nije potvrđen”, jer se ranija provjera odnosila na prethodne podatke. Prethodne vrijednosti ostaju u historiji.
5. Udruženje vidi i mijenja samo osobe koje je samo evidentiralo (OSO-06). Historiju promjena pregleda administrator udruženja; operater je ne vidi.

Pravila unosa:

- Datum rođenja ne može biti u budućnosti, a osoba mora imati najmanje 18 navršenih godina na dan unosa po vremenu Europe/Sarajevo. To je predloženi pilot prag iz ODL-12.
- Država prebivališta je ISO 3166-1 oznaka države i nije državljanstvo. Dozvoljena je i vrijednost „nepoznato”.
- Administrator sistema i ribočuvar nemaju pristup ovoj evidenciji (IAM-04).

## Veza osobe i udruženja

Po specifikaciji operater pretražuje osobe „vezane za svoje udruženje”. Dok članstvo ne postoji, tu vezu čini zapis da je udruženje evidentiralo osobu. Članstvo će kasnije dodati svoju vezu.

Posljedica je da drugo udruženje ne može saznati da osoba postoji. Ako dva udruženja evidentiraju istu osobu, nastaju dva zapisa. Kandidati za duplikat se zato traže samo unutar udruženja. Povezivanje preko jednokratnog postupka (OSO-06) i kontrolisano spajanje (OSO-08) tek slijede.

## Pristup operativnim evidencijama

Ovo je prvi modul u kojem radi operater, pa su uvedena dva pravila koja će koristiti i članstvo, dozvole i uplate.

- Modul `access` izlaže `OperationalAccess`. On pri svakom zahtjevu traži vlastitu aktivnu dodjelu administratora ili operatera udruženja i sesiju s drugim faktorom (`acr=2`).
- Za svakodnevni rad se ne traži prijava ponovljena u posljednjih pet minuta. To pravilo ostaje za administraciju organizacija, uloga, područja i ovlaštenja.

Operativni rad ima zaseban transakcijski kontekst u bazi. Zato administrator udruženja u evidenciji osoba ne dobija administrativne RLS politike, a administrativni kontekst ne otvara lične podatke.

## Model i granice modula

```mermaid
erDiagram
    PERSON ||--o{ PERSON_REGISTRATION : osoba
    ORGANIZATION ||--o{ PERSON_REGISTRATION : udruzenje
    ROLE_ASSIGNMENT ||--o{ PERSON_REGISTRATION : evidentirao
    PERSON ||--o{ IDENTITY_VERIFICATION : osoba
    ROLE_ASSIGNMENT ||--o{ IDENTITY_VERIFICATION : provjerio
    PERSON ||--o{ PERSON_EVENT : osoba
    ROLE_ASSIGNMENT ||--o{ PERSON_EVENT : autor
    IDENTITY_VERIFICATION o|--o{ PERSON_EVENT : provjera
```

Osoba, veza s udruženjem i provjere identiteta pripadaju modulu `people`, koji ima i vlastite HTTP rute i audit. Izlaže `people :: model` za buduće veze članstva i dozvola. Zavisi od `access :: api`, `access :: model` i `organizations :: model`; `access` ne zavisi od `people`.

Da bi autor zapisa bio stvarna JPA veza, nalog i dodjela uloge premješteni su u izloženi paket `access :: model`. Autor je dodjela uloge, pa audit nosi korisnika, aktivnu ulogu i udruženje. Nema kolone `code` ni skalarnih referenci u entitetima.

Mutacija i njen audit zapis nastaju u istoj transakciji. Ako zahtjev nije ispravan, ne ostaje djelimična promjena.

## Baza i RLS

Migracija V006 dodaje `people.person`, `people.person_registration`, `people.identity_verification` i `people.person_event`.

- Službenik čita i mijenja samo osobe koje je evidentiralo njegovo udruženje. Bez provjerenog identiteta, drugog faktora i operativnog konteksta nije vidljiv nijedan red.
- Veza s udruženjem može se upisati samo za osobu koja još nema nijednu vezu. Poznavanje identifikatora tuđe osobe zato nije dovoljno da se ona prisvoji.
- Kao autor provjere ili audit zapisa može se navesti samo vlastita dodjela.
- Runtime račun ne može brisati ove zapise niti mijenjati historiju provjera i audit.
- Audit čita samo administrator udruženja.
- Službenici vide naloge i dodjele uloga samo vlastitog udruženja, koliko je potrebno da se prikaže ko je unio ili provjerio podatak.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`/api/v1/people` sadrži:

- `GET /` za pretragu i `POST /` za unos;
- `GET /{id}` i `PUT /{id}`;
- `POST /{id}/identity-verifications`;
- `GET /{id}/events`.

Mogući duplikat daje 409 s listom `candidates`; osoba se čuva tek uz `confirmedDistinct=true`. Tuđa osoba daje 404, isto kao nepostojeća. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Web ima karticu „Osobe” za administratora i operatera udruženja. Operater sada bira svoju ulogu u radnom prostoru i vidi samo tu karticu.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Povezivanje osobe s korisničkim nalogom jednokratnim pozivom operatera (OSO-07). Traži i kreiranje naloga i uloge ribolovca u modulu `access`, pa ide kao zasebna izmjena.
- Samostalna registracija (OSO-02) i izmjene iz korisničkog portala (OSO-09).
- Fotografija osobe (OSO-01, OSO-04), jer privatna pohrana dokumenata još ne postoji.
- Povezivanje osobe s drugim udruženjem (OSO-06), spajanje duplikata (OSO-08) i uvoz postojećih evidencija.
- Privremeni pristup podrške ličnim podacima (IAM-04).
- Članstvo i članarina.

## Provjera

Lokalno, 4.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 48, od toga 5 novih |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 26, od toga 4 nova, na PostgreSQL-u 15.1 s migracijama V001–V006 na praznoj bazi |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Novi testovi pokrivaju izolaciju dva udruženja, zabranu pristupa administratoru sistema i ribočuvaru, kandidate za duplikat, provjeru identiteta i njeno poništavanje pri promjeni podataka, pravilo punoljetnosti, rollback neispravnog zahtjeva te RLS politike i ograničenja u bazi. Premještanje entiteta u `access :: model` potvrđeno je postojećim testovima.

GitHub Actions za ovu izmjenu još nije pokrenut; CI koristi PostgreSQL 17.5.
