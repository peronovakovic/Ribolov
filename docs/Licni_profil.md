# Lični profil

Od 17.12.2026. svaki prijavljeni korisnik ima lični profil, kao osoba, odvojeno od svojih uloga u udruženju.

## Meni naloga

Ime prijavljenog korisnika u zaglavlju je dugme s padajućim menijem:

- **Moj profil** otvara lični profil umjesto administracije ili web stranice. „Nazad” vraća na isto mjesto; otvorene evidencije ostaju kakve su bile.
- **Promjena lozinke** otvara stranicu naloga u Keycloaku, u novom prozoru.
- **Odjava**.

Meni se zatvara tipkom Escape ili klikom van njega, a stavke se biraju strelicama.

## Šta profil prikazuje

Profil je složen kao na Instagramu: profilna slika je lijevo, desno od nje ime i prezime, ispod imena broj objava, a ispod toga udruženje čiji je korisnik član ili „Gost”. Profil ima ove podatke:

1. **Sliku.** Korisnik je sam postavlja, mijenja i uklanja. Slika je PNG, JPEG ili WebP do 256 KB; vrstu određuje sadržaj fajla, a ne ono što preglednik prijavi. Bez slike se prikazuju inicijali.
2. **Ime i prezime.** Ako je nalog povezan s osobom (vidi [povezivanje naloga](Osobe.md#povezivanje-naloga)), to je ime osobe kako ga vodi udruženje. Inače je to ime iz prijave.
3. **Broj objava.** Koliko korisnikovih objava se trenutno prikazuje, npr. „2 objave”.
4. **Članstvo.** „Odobreno članstvo · …” za svako udruženje u kojem osoba danas ima odobreno članstvo. U suprotnom piše „Gost”. Stanje članarine i aktivnost članstva ribolovac vidi u privatnom pregledu [Moja članstva](Portal_ribolovca.md#moja-clanstva).

Ime i članstvo se ne mijenjaju na profilu, jer ih vodi udruženje.

Ispod toga profil prikazuje **„Moje objave”**: samo objave koje je korisnik sam objavio. Vidi [Postovi](Postovi.md#moje-objave-na-profilu).

## Pristup u bazi

Profil se čita i mijenja samo s identitetom prijavljenog korisnika, bez izabrane uloge (`ribolov.own_account = on`). Migracija V022 dodaje sljedeće:

- tabelu `access.account_photo`, jednu sliku po nalogu. Sliku vidi i mijenja samo njen vlasnik;
- pravila čitanja osobe koju nalog predstavlja, njenih članstava i naziva tih udruženja. Pravila važe samo u tom načinu rada i ne kombinuju se s ulogom;
- korisnik koji se prijavio, a još nema lokalni nalog, dobija nalog bez ijedne uloge kada prvi put postavi sliku. Deaktiviran nalog se nikad ne otvara ponovo.

Slika pripada nalogu, pa je čuva modul `access` (`OwnAccounts`). Profil sklapa modul `profile`.

API: `GET /api/v1/me/profile`, `GET /api/v1/me/photo` i `PUT /api/v1/me/photo`. Sesija (`GET /api/v1/session`) vraća i `accountUrl` za promjenu lozinke. Vidi [OpenAPI ugovor](api/openapi.yaml).

## Provjera

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 98 |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 66, od toga 2 za profil |
| UI testovi (`npm run test:ui`) | Prošli, uz meni naloga, sliku i prikaz „Gost” i člana |
| Lokalna aplikacija | Provjereno kao demo administrator (gost, slika postavljena pa uklonjena) i demo ribolovac (Jelena Kovačević, gost) |
