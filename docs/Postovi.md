# Postovi

Od 17.12.2026. svaki prijavljeni korisnik može objaviti post: administrator, operater, ribočuvar, ribolovac ili gost.

## Šta je post

Post se sastoji od:

- **slika, videa ili oboje:** najmanje jedan fajl, a najviše 10;
- **opisa:** obavezan, do 2000 znakova;
- **ribolovačkog udruženja:** obavezno. Korisnik ga bira iz padajuće liste aktivnih udruženja.

Post se ne može objaviti dok udruženje nije označeno. Lista ne nudi unaprijed izabrano udruženje, pa korisnik mora sam odabrati jedno. Dok udruženje, opis ili fajl nedostaju, dugme „Objavi post” je onemogućeno i forma kaže šta još treba. Server odbija isti zahtjev bez udruženja i za udruženje koje nije aktivno.

Dozvoljeni fajlovi:

| Vrsta | Formati | Najviše |
| --- | --- | --- |
| Slika | PNG, JPEG, WebP | 5 MB |
| Video | MP4, WebM, MOV | 50 MB |
| Ukupno u jednom postu | | 100 MB |

Vrstu fajla određuje njegov sadržaj, a ne ime ili ono što preglednik prijavi.

## Gdje se vidi

Post se prikazuje na **web stranici označenog udruženja**: kartica „Web site”, odjeljak „Postovi”, ispod članarine. Prikazuje se do 50 najnovijih postova, najnoviji prvi, s imenom autora i vremenom objave. Video se pušta na stranici.

Korisnik objavljuje post sa stranice bilo kojeg udruženja, dugmetom „Objavi post”. Ako označi drugo udruženje, poruka mu nudi da otvori stranicu tog udruženja.

## Uklanjanje

- **Autor** uklanja svoj post, bez izabrane uloge.
- **Administrator udruženja** uklanja post sa stranice svog udruženja, u ulozi administratora tog udruženja, i mora navesti razlog.

Uklonjen post se više ne prikazuje i njegovi fajlovi se ne šalju, ali ostaje zapisan: ko ga je i kada uklonio, i zbog čega. Postovi se ne brišu i ne mijenjaju.

## Čuvanje

Podaci o postu su u bazi, u šemi `posts` (migracija V023). Slike i video su u direktoriju medija, svaki fajl pod nasumičnim ključem, nikad pod imenom koje je dao korisnik:

- lokalno u `.cache/media`;
- na serveru u `/opt/ribolov/media`, izvan izdanja. Kopiju tog direktorija treba čuvati zajedno s kopijom baze.

Fajlovi se upisuju prije posta. Ako post ne bude objavljen, upisani fajlovi se brišu.

Pravila u bazi:

- post čita svaki prijavljeni korisnik dok post nije uklonjen i dok je udruženje aktivno;
- post upisuje samo autor kao svoj, bez uloge;
- post mijenjaju samo autor ili administrator označenog udruženja, i to samo da ga uklone;
- post bez ijedne slike ili videa baza odbija pri potvrdi transakcije;
- korisnik bez lokalnog naloga pri prvom postu dobija nalog bez uloge, kao i kod [ličnog profila](Licni_profil.md).

API: `GET /api/v1/posts?association=…`, `POST /api/v1/posts` (multipart), `POST /api/v1/posts/{id}/removal` i `GET /api/v1/posts/{id}/media/{mediaId}`. Vidi [OpenAPI ugovor](api/openapi.yaml).

## Provjera

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 98 |
| PostgreSQL integracijski testovi | Prošlo 69, od toga 3 za postove: objava i odbijanje bez udruženja, uklanjanje, pravila u bazi |
| UI testovi | Prošli, uz onemogućenu objavu bez udruženja, objavu slike i videa, uklanjanje od strane autora i administratora |
| Lokalna aplikacija | Demo ribolovac je objavio post za Demo udruženje Vrbas, a demo administrator ga je uklonio uz razlog |
