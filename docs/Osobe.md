# Evidencija osoba i povezivanje naloga

Implementirano 4.12.2026. Ovo je dio cjeline „Osobe i članstvo”: evidencija osoba koju vode službenici udruženja i povezivanje osobe s njenim korisničkim nalogom. Članstvo je opisano u [zasebnom dokumentu](Clanstvo.md). Od 24.12.2026. ribolovac može i sam otvoriti profil; vidi [Portal ribolovca](Portal_ribolovca.md#profil).

## Evidencija osoba

1. Administrator ili operater udruženja evidentira osobu: ime, prezime, datum rođenja i državu prebivališta, a po želji adresu e-pošte i telefon. Osobi nije potreban korisnički nalog ni e-pošta (OSO-01, OSO-03). JMBG i broj ličnog dokumenta se ne unose.
2. Pri unosu sistem traži osobe istog udruženja s istim imenom, prezimenom i datumom rođenja. Poređenje ne razlikuje velika i mala slova, dijakritike ni interpunkciju. Ako takve osobe postoje, unos se zaustavlja i prikazuju se kandidati. Službenik otvara postojeću osobu ili potvrđuje da je riječ o drugoj osobi. Sistem ništa ne spaja sam (OSO-05).
3. Službenik lično provjerava identitet i bilježi način provjere: lična karta, pasoš, vozačka dozvola ili drugi način uz opis. Čuvaju se vrijeme i nalog službenika; broj i kopija dokumenta se ne čuvaju (OSO-04).
4. Svaka izmjena podataka traži razlog. Promjena imena, prezimena ili datuma rođenja vraća identitet u stanje „nije potvrđen”, jer se ranija provjera odnosila na prethodne podatke. Prethodne vrijednosti ostaju u historiji.
5. Udruženje vidi i mijenja samo osobe koje je samo evidentiralo, ili koje su mu se same predstavile prvim zahtjevom za dozvolu (OSO-06). Historiju promjena pregleda administrator udruženja; operater je ne vidi.

Pravila unosa:

- Datum rođenja ne može biti u budućnosti, a osoba mora imati najmanje 18 navršenih godina na dan unosa po vremenu Europe/Sarajevo. To je predloženi pilot prag iz ODL-12.
- Država prebivališta je ISO 3166-1 oznaka države i nije državljanstvo. Dozvoljena je i vrijednost „nepoznato”.
- Administrator sistema i ribočuvar nemaju pristup ovoj evidenciji (IAM-04).

## Veza osobe i udruženja

Po specifikaciji operater pretražuje osobe „vezane za svoje udruženje”. Tu vezu čini zapis da je udruženje evidentiralo osobu. [Članstvo](Clanstvo.md) se unosi samo za osobu s takvim zapisom i ne zamjenjuje ga: osoba ostaje u evidenciji udruženja i kada nema nijedno članstvo.

Posljedica je da drugo udruženje ne može saznati da osoba postoji. Ako dva udruženja evidentiraju istu osobu, nastaju dva zapisa. Kandidati za duplikat se zato traže samo unutar udruženja. Povezivanje preko jednokratnog postupka (OSO-06) i kontrolisano spajanje (OSO-08) tek slijede.

<a id="povezivanje-naloga"></a>

## Povezivanje s korisničkim nalogom

Osoba svoj nalog povezuje jednokratnim pozivom službenika (OSO-07). Poznavanje datuma rođenja ili članskog broja nije dovoljno.

1. Službenik šalje poziv na adresu e-pošte osobe čiji je identitet potvrđen. Osoba ne smije već imati povezan nalog ni poziv koji još važi.
2. Poziv važi 48 sati. Poruka se šalje u pozadini i navodi samo naziv udruženja; lični podaci se u njoj ne nalaze.
3. Osoba otvara vezu, prijavljuje se ili pravi nalog s tom adresom i potvrđuje adresu.
4. Portal prikazuje udruženje i osobu s čijom evidencijom se nalog povezuje. Otvaranje veze ništa ne mijenja.
5. Na zahtjev osobe portal šalje šestocifreni kod na adresu iz poziva. Kod važi 10 minuta i dopušta pet pokušaja. Novi kod može se zatražiti nakon jedne minute i poništava prethodni.
6. Tek unos koda i dugme „Poveži moj nalog” u jednoj transakciji kreira lokalni nalog ako ne postoji, dodjeljuje ulogu ribolovca, povezuje nalog s osobom, označava poziv iskorištenim i upisuje audit.

Povezivanje se odbija kada adresa prijavljenog naloga nije potvrđena ili ne odgovara pozivu, kada kod nije ispravan, istekao je, iskorišten je ili je potrošeno pet pokušaja, kada je poziv istekao, opozvan ili iskorišten i kada je lokalni nalog deaktiviran. Poziv prestaje važiti i ako službenik koji ga je poslao više nema ulogu u udruženju ili ako su poslije poziva promijenjeni ime, prezime ili datum rođenja osobe.

Jedna osoba ima najviše jedan povezan nalog, a jedan nalog predstavlja najviše jednu osobu (PODACI-01). Zaposleni u drugom udruženju koji je i sam ribolovac zadržava jedan nalog za obje uloge.

Službenik vidi da je nalog povezan i kada, ali ne i koji je to nalog. Pogrešno povezan nalog prekida administrator udruženja, uz razlog. Nalog time ne nestaje, samo više ne predstavlja tu osobu, a osoba se može ponovo pozvati. Prekid se ne može poništiti.

Neuspjelo slanje poruke se ponavlja najviše pet puta s rastućim razmakom. Ako ne uspije, službenik opoziva poziv i šalje novi.

## Pristup operativnim evidencijama

Ovo je prvi modul u kojem radi operater, pa su uvedena dva pravila koja koristi i članstvo, a koristit će ih dozvole i uplate.

- Modul `access` izlaže `OperationalAccess`. On pri svakom zahtjevu traži vlastitu aktivnu dodjelu administratora ili operatera udruženja.
- Za svakodnevni rad se ne traži prijava ponovljena u posljednjih pet minuta. To pravilo ostaje za administraciju organizacija, uloga, područja i ovlaštenja te za prihvatanje poziva za poslovnu ulogu.

Operativni rad ima zaseban transakcijski kontekst u bazi. Zato administrator udruženja u evidenciji osoba ne dobija administrativne RLS politike, a administrativni kontekst ne otvara lične podatke.

Za pozvanu osobu, koja još nema izabranu ulogu, `access` izlaže `PortalAccounts`. On provjerava potvrđenu adresu, a lokalni nalog i ulogu ribolovca kreira samo na zahtjev slučaja upotrebe koji je provjerio poziv i kod poslan na tu adresu. Jednokratne veze izvode se iz serverskog ključa kroz `OneTimeLinks`; namjena veze je dio potpisanog teksta, pa veza za poslovnu ulogu ne može otvoriti poziv za povezivanje naloga i obrnuto.

## Model i granice modula

```mermaid
erDiagram
    PERSON ||--o{ PERSON_REGISTRATION : osoba
    ORGANIZATION ||--o{ PERSON_REGISTRATION : udruzenje
    ROLE_ASSIGNMENT ||--o{ PERSON_REGISTRATION : evidentirao
    PERSON ||--o{ IDENTITY_VERIFICATION : osoba
    ROLE_ASSIGNMENT ||--o{ IDENTITY_VERIFICATION : provjerio
    PERSON ||--o{ ACCOUNT_INVITATION : osoba
    ROLE_ASSIGNMENT ||--o{ ACCOUNT_INVITATION : pozvao
    PERSON ||--o{ PERSON_ACCOUNT : osoba
    APPLICATION_USER ||--o{ PERSON_ACCOUNT : nalog
    PERSON_ACCOUNT o|--o| ACCOUNT_INVITATION : prihvacen
    PERSON ||--o{ PERSON_EVENT : osoba
    ROLE_ASSIGNMENT ||--o{ PERSON_EVENT : autor
```

Osoba, veza s udruženjem, provjere identiteta, pozivi i veza s nalogom pripadaju modulu `people`, koji ima i vlastite HTTP rute i audit. Izlaže `people :: model` za veze članstva, obaveza i dozvola. Zavisi od `access :: api`, `access :: model`, `organizations :: model` i `notifications :: api`; `access` ne zavisi od `people`.

Da bi autor zapisa bio stvarna JPA veza, nalog i dodjela uloge premješteni su u izloženi paket `access :: model`. Autor je dodjela uloge, pa audit nosi korisnika i aktivnu ulogu. Nema kolone `code` ni skalarnih referenci u entitetima.

Mutacija i njen audit zapis nastaju u istoj transakciji. Ako zahtjev nije ispravan, ne ostaje djelimična promjena.

## Baza i RLS

Migracija V006 dodaje `people.person`, `people.person_registration`, `people.identity_verification` i `people.person_event`.

- Službenik čita i mijenja samo osobe koje je evidentiralo njegovo udruženje. Bez provjerenog identiteta i operativnog konteksta nije vidljiv nijedan red.
- Veza s udruženjem može se upisati samo za osobu koja još nema nijednu vezu. Poznavanje identifikatora tuđe osobe zato nije dovoljno da se ona prisvoji.
- Kao autor provjere ili audit zapisa može se navesti samo vlastita dodjela.
- Runtime račun ne može brisati ove zapise niti mijenjati historiju provjera i audit.
- Audit čita samo administrator udruženja.
- Službenici vide naloge i dodjele uloga samo vlastitog udruženja, koliko je potrebno da se prikaže ko je unio ili provjerio podatak.

Migracija V007 dodaje `people.account_invitation` i `people.person_account`.

- U bazi je samo SHA-256 sažetak veze. Administrativni odgovori i audit nikada ne vraćaju samu vezu.
- Primalac vidi isključivo svoj poziv, pozvanu osobu i udruženje, i to samo uz potvrđenu adresu iz poziva.
- Vlastiti nalog i ulogu ribolovca primalac može kreirati samo dok ima važeći poziv. Ne može dodijeliti drugu ulogu, tuđi nalog ni drugu osobu.
- Službenik ne može povezati nalog umjesto osobe niti označiti poziv prihvaćenim. Vezu prekida samo administrator udruženja, a prekinuta veza se ne može vratiti.
- Pozadinsko slanje čita red poziva, ali ne može prihvatiti ni opozvati poziv, a osobu vidi samo za poziv koji upravo šalje.
- Jedinstveni indeksi sprečavaju dva otvorena poziva za istu osobu, dva trenutna naloga iste osobe i dvije osobe na istom nalogu.

Migracija V009 uklanja zahtjev za drugim faktorom iz politika i dodaje `people.account_link_code`.

- U bazi je samo SHA-256 sažetak koda, vezan za poziv i identitet primaoca.
- Kod upisuje samo primalac, za vlastiti identitet, najviše jedan u minuti i samo dok poziv važi.
- Runtime račun mijenja samo broj pokušaja, i to za jedan, i trenutak iskorištenja, i to samo uz sažetak upravo unesenog koda. Kod se ne briše.
- Vlastiti nalog, uloga ribolovca, veza s osobom i prihvatanje poziva traže iskorišten kod koji još nije istekao.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`/api/v1/people` sadrži:

- `GET /` za pretragu i `POST /` za unos;
- `GET /{id}` i `PUT /{id}`;
- `POST /{id}/identity-verifications`;
- `GET /{id}/events`;
- `POST /{id}/account-invitations` i `POST /{id}/account-invitations/{invitationId}/revoke`;
- `POST /{id}/account/unlink`.

Pozvana osoba koristi `POST /api/v1/account-invitations/preview`, `POST /api/v1/account-invitations/code` i `POST /api/v1/account-invitations/accept`. Veza i kod se šalju u tijelu zahtjeva uz CSRF. Pogrešan kod daje 400 s brojem preostalih pokušaja.

Mogući duplikat daje 409 s listom `candidates`; osoba se čuva tek uz `confirmedDistinct=true`. Tuđa osoba i poziv otvoren drugom adresom daju 404, isto kao nepostojeći zapis. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Od 16.12.2026. web nema karticu „Osobe”. Osoba se unosi kao član u kartici „Članstvo”, a njen ekran (identitet, nalog, izmjena podataka i historija) otvara se dugmetom „Podaci o osobi” iz članstva ili iz zahtjeva za dozvolu; vidi [Članstvo](Clanstvo.md#član-i-osoba). API `/api/v1/people` je nepromijenjen. Na ekranu osobe prikazano je stanje naloga, s pozivom, opozivom i prekidom veze.

Veza iz poruke koristi dio adrese `#account=...`, koji se ne šalje serveru kao URL. Web ga odmah uklanja iz adresne trake i privremeno čuva u `sessionStorage` istog taba, da bi povezivanje moglo nastaviti poslije prijave. Uspješno povezivanje ili zatvaranje poziva ga uklanjaju.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Prikaz vlastitog profila i članstava ribolovcu u portalu. Vlastite dozvole ribolovac vidi od 15.12.2026., kroz [portal ribolovca](Portal_ribolovca.md).
- Izmjene iz korisničkog portala (OSO-09).
- Fotografija osobe (OSO-01, OSO-04), jer privatna pohrana dokumenata još ne postoji.
- Povezivanje osobe s drugim udruženjem (OSO-06), spajanje duplikata (OSO-08) i uvoz postojećih evidencija.
- Privremeni pristup podrške ličnim podacima (IAM-04).
- Članarina. Članstvo je naknadno implementirano; vidi [Članstvo](Clanstvo.md).

## Provjera

Lokalno, 4.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 56, od toga 13 za osobe i povezivanje naloga |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 31, od toga 9 za osobe i povezivanje naloga, na PostgreSQL-u 15.1 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Testovi evidencije pokrivaju izolaciju dva udruženja, zabranu pristupa administratoru sistema i ribočuvaru, kandidate za duplikat, provjeru identiteta i njeno poništavanje pri promjeni podataka, pravilo punoljetnosti i rollback neispravnog zahtjeva.

Testovi povezivanja pokrivaju prihvatanje s novim i s postojećim nalogom, pogrešnu i nepotvrđenu adresu, zastarjelu prijavu, istek, opoziv, povučenog autora, promjenu identiteta poslije poziva, deaktiviran nalog, jedan nalog za jednu osobu, prekid veze, ponavljanje slanja bez ličnih podataka u poruci i dva istovremena prihvatanja, od kojih uspijeva jedno. RLS test potvrđuje da primalac, službenik i pozadinsko slanje ne mogu izaći iz svojih prava.

Stvarni tok kroz Keycloak, sa samostalnom registracijom i klikom na verifikacijsku poruku, nije provjeren. Slanje poruke provjereno je s lažnim mail transportom, ne kroz Mailpit. GitHub Actions za ovu izmjenu još nije pokrenut; CI koristi PostgreSQL 17.5.
