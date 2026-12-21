# Administracija organizacija i pristupa

Status: implementirani JPA model, administrativni API i web ekrani, 23.11.2026. Ovo je prva razvojna cjelina; kompletna operativna verzija iz specifikacije još nije završena.

## Model i granice modula

```mermaid
erDiagram
    ORGANIZATION ||--o{ ORGANIZATION_AFFILIATION : podredjena
    ORGANIZATION ||--o{ ORGANIZATION_AFFILIATION : nadredjena
    APPLICATION_USER ||--o{ ROLE_ASSIGNMENT : korisnik
    ORGANIZATION o|--o{ ROLE_ASSIGNMENT : opseg
    APPLICATION_USER ||--o{ ADMINISTRATION_EVENT : autor
    APPLICATION_USER o|--o{ ADMINISTRATION_EVENT : ciljni_korisnik
    ORGANIZATION o|--o{ ADMINISTRATION_EVENT : organizacija
    ROLE_ASSIGNMENT o|--o{ ADMINISTRATION_EVENT : dodjela
    ORGANIZATION_AFFILIATION o|--o{ ADMINISTRATION_EVENT : pripadnost
```

Veze su stvarne JPA relacije i strani ključevi. Entiteti nemaju paralelne skalarne reference niti kolonu `code`. UUID-i u API zahtjevima su DTO identifikatori koji se razrješavaju u entitete. Jedinstveni OIDC par issuer/subject predstavlja identitet u vanjskom sistemu.

Organizacije i historijske pripadnosti pripadaju modulu `organizations`. Modul `access` koristi `organizations :: model` za relacije, a `organizations :: api` za mutacije koje izvršava vlasnički modul. Administrativni audit pripada istom slučaju upotrebe u modulu `access`; time nema kružne zavisnosti prema budućem opštem modulu `audit`.

Sve mutacije i njihov audit izvršavaju se u istoj transakciji. Audit ima autora, vrijeme, radnju, razlog i relacije prema pogođenim zapisima. Runtime račun ga ne može mijenjati niti brisati. Ovo još nije opšti audit svih modula niti snimak starih i novih vrijednosti svakog polja; imena u pregledu razrješavaju se iz trenutnih povezanih zapisa.

`@Version` sprečava prepisivanje zastarjelih podataka. Hibernate ažurira samo promijenjene kolone, usklađeno s pravima runtime računa. Nema kaskadnog brisanja historije, a DTO nastaje unutar transakcije uz isključen `open-in-view`.

## Dostupne radnje

| Radnja | Administrator sistema | Administrator udruženja |
| --- | --- | --- |
| Pregled organizacija | Sve organizacije | Samo aktivno izabrano udruženje |
| Kreiranje organizacije | Ministarstvo, Savez, udruženje | Nije dostupno |
| Naziv i kontakti | Sve aktivne organizacije | Vlastito udruženje |
| Grb | Sve aktivne organizacije | Vlastito udruženje |
| Pripadnost i njena historija | Da | Nije dostupno |
| Pozivanje korisnika | Analitičar/administrator | Operater/ribočuvar svog udruženja |
| Ime i aktivnost lokalnog korisnika | Da, uz zaštitu sistemskih administratora | Nije dostupno |
| Pregled korisnika | Svi lokalni nalozi | Korisnici s dodjelom u izabranom udruženju |
| Poziv i opoziv uloge | Analitičar Ministarstva/Saveza, administrator udruženja | Operater i ribočuvar vlastitog udruženja |
| Područja i nadležnost udruženja | Unos, izmjena naziva i dodjela nadležnosti | Pregled za vlastito udruženje |
| Teritorijalna ovlaštenja ribočuvara | Pregled | Dodjela i opoziv za vlastite ribočuvare i područja |
| Historija administrativnih radnji | Sistemski pregled | Samo izabrano udruženje |

Sistemska uloga i uloga ribolovca nisu dostupne za dodjelu kroz ovaj API. Uloga ribočuvara sama ne daje pristup području: područja mu dodjeljuje administrator udruženja kroz [teritorijalna ovlaštenja](Teritorijalna_ovlastenja.md). Primjena tog opsega na provjeru dozvola i kontrole slijedi s tim modulima.

Svaki zahtjev bira tačno jednu vlastitu važeću dodjelu kroz `X-Access-Context`. Privilegije različitih uloga se ne sabiraju. Web pri promjeni konteksta uklanja prethodne podatke i obrazac. Aktivnost naloga, organizacije i dodjele provjerava se pri svakom zahtjevu.

Promjena pripadnosti zatvara prethodni period i kreira novu JPA vezu. Dopušteni su Savez → Ministarstvo, udruženje → Savez i udruženje → Ministarstvo (kad udruženje ne pripada savezu, V032), s najviše jednim roditeljem u trenutku. Može početi odmah ili u budućnosti; retroaktivni upis i druga paralelna zakazana promjena se odbijaju. Tip organizacije se ne mijenja.

Prvi SYS nalog postavlja se kontrolisanim [bootstrap postupkom](Razvoj.md#prvi-administrator). Ostali nalozi i nove uloge nastaju kroz [jednokratne pozive](Pozivi_i_prijava.md), nakon potvrđene adrese i prihvatanja. Ručni unos OIDC subject-a i dodjela preko korisničkog UUID-a više nisu dostupni kroz HTTP/web.

## Kao ko korisnik djeluje

Meni u gornjem desnom uglu pokazuje kao ko korisnik trenutno djeluje: kao organizacija svoje uloge (naziv i grb, npr. „Demo udruženje Drina”) ili privatno (ime i slika). U padajućoj listi, pod „Djelujete kao”, bira privatni profil ili neku od svojih uloga; izabrana je označena kvačicom. Privatno nema zaglavlja organizacije, kartica „Administracija” i „Web site” ni uklanjanja tuđih objava kao administrator; vide se početna strana i vlastite dozvole. Nakon prijave korisnik uvijek djeluje privatno; izabrana uloga ostaje pri ponovnom učitavanju stranice dok traje i do odjave. Plutajući panel prati izbor: dok korisnik djeluje kao udruženje, posljednje dugme pokazuje grb i otvara stranicu udruženja („Profil udruženja”), a privatno ili na sistemskom nivou pokazuje korisnikovu sliku i otvara „Moj profil”. Ova lista zamjenjuje raniji izbor „Aktivna uloga” ispod naziva organizacije.

## Administrator udruženja iz formulara „Uredi”

Kada administrator sistema otvori „Uredi” na udruženju, ispod podataka udruženja vidi dio **„Administrator udruženja”**: trenutne administratore udruženja (ime i od kada) i polje za adresu e-pošte novog administratora i opcioni razlog. Dugme „Pozovi administratora” šalje poziv za ulogu administratora tog udruženja, isto kao kartica „Pozivi”. Uloga se nikad ne dodjeljuje direktno: korisnik postaje administrator tek kada prihvati poziv (važi 48 sati) uz potvrđenu adresu i svježu prijavu. Poziv se prati i opoziva u kartici „Pozivi”.

## Administrator udruženja postavlja administratore i ribočuvare iz „Članstva”

Kada administrator udruženja otvori odobreno članstvo u kartici „Članstvo”, ispod podataka vidi dio **„Uloga u udruženju”** s dugmadima „Postavi za: administrator udruženja” i „Postavi za: ribočuvar”. Upiše adresu e-pošte (predložena je adresa iz podataka o osobi) i, po želji, razlog, pa „Pošalji poziv”. Član dobija ulogu tek kada prihvati poziv svojim nalogom (važi 48 sati). Ribočuvaru se područja kontrole dodjeljuju u kartici „Područja” („Dodaj ribočuvara”). Ispod je spisak **„Pozivi na čekanju”** udruženja (adresa, uloga, rok važenja); svaki poziv administrator može opozvati, uz opcioni razlog, npr. kada je poslan na pogrešnu adresu. Opozvan poziv odmah prestaje važiti.

Administrator udruženja tako smije pozvati i drugog administratora **svog** udruženja (migracija V029: `access.admin_can_invite_role`, politike `invitation_insert` i `invitation_update`, `access.invitation_author_valid`). Direktna dodjela ili opoziv uloge administratora udruženja i dalje ostaju sistemskom nivou.

## Sigurnost i migracije

- Web koristi serversku OIDC sesiju i CSRF token. Administracija nije izložena mobilnim bearer rutama.
- `auth_time` se čita iz verifikovanog ID tokena. Za upis je potrebna prijava najviše pet minuta stara; korisnik inače dobija 403 i zahtjev za obnovu prijave. Browser ne može dostaviti te tvrdnje kroz poslovna zaglavlja.
- Keycloak razvojni realm koristi ugrađeni tok prijave lozinkom, bez drugog faktora. Promjena JSON-a ne mijenja ranije uvezeni realm; vidi razvojni vodič.
- Transakcijski PostgreSQL kontekst koristi `set_config(..., true)`. RLS nezavisno ograničava izabrano udruženje, dozvoljene uloge i svježinu prijave.
- Primalac poziva dobija pristup samo svom pozivu i potrebnim povezanim zapisima; ne otvara se globalna pretraga korisnika.
- V002 uvodi organizacije, korisnike, pripadnosti i dodjele, FK i exclusion ograničenja. V003 uvodi administrativni audit, ime za prikaz, uske write politike i prava ažuriranja pojedinih kolona. V004 dodaje pozive i njihove politike. V005 dodaje područja, nadležnost udruženja i teritorijalna ovlaštenja ribočuvara.
- Runtime `ribolov_app` nije vlasnik tabela niti ima `BYPASSRLS`. Migracije i jednokratni bootstrap koristi zaseban vlasnik.
- Odgovori su DTO objekti s `Cache-Control: no-store`. Zastarjele verzije i konflikt perioda daju 409; odbijeni upisi ne ponavljaju se automatski.

## API i web

[OpenAPI](api/openapi.yaml) opisuje session, CSRF, access-context i administrativne rute.

`/api/v1/admin` sadrži:
- `GET/POST /organizations`, `PUT /organizations/{id}`;
- `GET /organizations/{id}/history`, `POST /organizations/{id}/parent`;
- `GET /users`, `PUT /users/{id}`;
- `GET /roles`, `POST /roles/{id}/revoke`;
- `GET /events`;
- `GET/POST /invitations`, `POST /invitations/{id}/revoke` i `POST /invitations/{id}/retry`;
- rute za područja, nadležnost i ovlaštenja ribočuvara, opisane u [zasebnom dokumentu](Teritorijalna_ovlastenja.md#api-i-web).

Primalac koristi `POST /api/v1/invitations/preview` i `POST /api/v1/invitations/accept`.

Sve liste imaju stranice od 50 zapisa, indeks od nule i `hasNext`; historija pripadnosti ima limit od 1000 zapisa. Organizacije i korisnici podržavaju pretragu naziva/imena. Svaki upis traži razlog, osim poziva za ulogu, njegovog opoziva i ponovnog slanja: bez razloga historija promjena bilježi „Razlog nije naveden.” Vrijeme se prenosi kao UTC instant; obrazac jasno prikazuje lokalnu vremensku zonu uređaja.

Grb organizacije je jedna PNG, JPEG ili WebP slika do 256 KB. Tip se određuje iz sadržaja slike, a ne iz naziva datoteke ili zaglavlja zahtjeva, pa SVG i druge datoteke nisu dozvoljene. Postavlja se, mijenja i uklanja u obrascu „Uredi organizaciju” (`PUT /api/v1/admin/organizations/{id}/emblem`), uz isti razlog i svježu prijavu kao ostale izmjene. Svaka promjena povećava verziju organizacije i bilježi se kao „Promjena grba”. Slika se čuva u tabeli `organizations.organization_emblem` (migracija V019), odvojeno od organizacije, s RLS pravilima istim kao za izmjenu organizacije. Svako ovlaštenje u organizaciji vidi njen grb uz naziv (`GET /api/v1/access-contexts/{id}/emblem`). Organizacija bez grba prikazuje inicijale naziva.

Web prikazuje aktivnu ulogu, organizacije, korisnike, dodjele i historiju promjena. Obrasci podržavaju kreiranje, izmjenu, promjenu pripadnosti i opoziv; istovremeni upis zaključava izbor konteksta. Konflikt traži osvježavanje i ponovno otvaranje obrasca, a zastarjela prijava vodi na ponovnu prijavu.

## Provjera i preostali posao

U CI provjeri 24.11.2026. prošlo je 55 backend testova: 38 bez PostgreSQL-a i 17 na stvarnom PostgreSQL-u 17.5. Pokriveni su mapiranje, hijerarhija, historija, verzije, transakcijski rollback audita, dozvoljene i zabranjene dodjele, MFA, CSRF i izolacija dva udruženja čak i kada isti korisnik ima administratorsku ulogu u oba. Jednokratni bootstrap je provjeren zajedno s odbijanjem ponovnog pokretanja.

TypeScript provjera i produkcijski web build prolaze. Browser test u `frontend/tests/admin-ui.mjs` koristi kontrolisane API odgovore za provjeru korisničkih tokova; nije zamjena za integraciju sa stvarnim backendom i Keycloakom. Detaljan rezultat lokalne provjere nalazi se u [razvojnom vodiču](Razvoj.md#zabiljezena-provjera).

[CI provjera](https://github.com/peronovakovic/Ribolov/actions/runs/45369955061) potvrdila je puni `mvn -Ppostgres-it verify`, stvarni Keycloak OIDC/OTP tok s obnovom prijave i odjavom te Android unit testove i debug APK. Novi sigurnosni test provjerava stvarno izdati CSRF token i odbija nedostajući ili neispravan token. Lokalno ograničenje javac arhiva ostaje specifično za ograničeni Windows izvršni prostor.

Teritorijalna ovlaštenja ribočuvara te [evidencija osoba i povezivanje naloga](Osobe.md) implementirani su 4.12.2026., a [članstvo s kategorijama i cjenovnikom](Clanstvo.md) 5.12.2026. Naredne cjeline su članarina i arhiviranje uz provjeru obaveza. Pozivni tok iz IAM-06 je implementiran, a stvarna Keycloak prijava potvrđena u CI-ju. Samostalna registracija i klik na verifikacijsku e-poruku ostaju zaseban scenarij prihvatanja. Opšti audit, dozvole, naplata i terenske kontrole još nisu završeni.
