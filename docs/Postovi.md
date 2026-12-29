# Postovi

Od 17.12.2026. svaki prijavljeni korisnik može objaviti post: administrator, operater, ribočuvar, ribolovac ili gost.

## Šta je post

Post se sastoji od:

- **slika, videa ili oboje:** najmanje jedan fajl, a najviše 10;
- **opisa:** obavezan, do 2000 znakova;
- **ribolovačkog udruženja:** obavezno. Korisnik ga bira iz liste aktivnih udruženja:
  - klik u polje pokaže sva udruženja;
  - kucanjem se lista sužava na udruženja čiji naziv sadrži upisani tekst, bilo gdje u nazivu, bez obzira na velika i mala slova i na kvačice (`vr` nađe „Vrbas”, a `drina` nađe i „Drina” i „DRINA”);
  - udruženje se bira klikom ili strelicama i tipkom Enter. Samo upisan tekst, bez izbora iz liste, ne označava udruženje.

Post se ne može objaviti dok udruženje nije označeno. Polje je na početku prazno, pa korisnik mora sam odabrati udruženje. Dok udruženje, opis ili fajl nedostaju, dugme „Objavi post” je onemogućeno i forma kaže šta još treba. Server odbija isti zahtjev bez udruženja i za udruženje koje nije aktivno.

Dozvoljeni fajlovi:

| Vrsta | Formati | Najviše |
| --- | --- | --- |
| Slika | PNG, JPEG, WebP | 5 MB |
| Video | MP4, WebM, MOV | 50 MB |
| Ukupno u jednom postu | | 100 MB |

Vrstu fajla određuje njegov sadržaj, a ne ime ili ono što preglednik prijavi.

## Kako se objavljuje

Dugme **„Dodaj post”** (kvadrat sa znakom plus) stoji u plutajućem panelu na dnu ekrana, desno od kućice za Početnu, kao na Instagramu. Na prelaz mišem piše „Dodaj post”. Desno od njega je dugme **„Moj profil”**, s malom profilnom slikom korisnika (ili inicijalima), koje otvara vlastiti profil; dok je profil otvoren, slika je zaokružena. Vidi se u svim dijelovima aplikacije, pa korisnik post dodaje odakle god da je.

Dugme otvara prozor „Novi post”. Poslije objavljivanja prozor se zatvara i novi post se prikazuje na vrhu početne stranice.

Ribolovac može napraviti post i iz [privatnog dnevnika ulova](Portal_ribolovca.md#dijeljenje-ulova). Tek poslije pregleda i potvrde preglednik šalje udruženje, tekst i kopije odabranih fotografija ili ilustriranu PNG karticu postojećim pozivom `POST /api/v1/posts`. Privatni identifikatori zapisa i fotografija, bilješka i uloga ribolovca ne šalju se s postom. Lokacija je inicijalno skrivena. Uklanjanje posta i brisanje ulova su nezavisni.

## Početna stranica

Poslije prijave svaki korisnik dolazi na karticu **„Početna”**, prvu u aplikaciji. Ona pokazuje objave svih korisnika sistema, iz svih aktivnih udruženja, najnovije prve:

- dugme u obliku kućice pluta na dnu ekrana, kao na Instagramu, i iz bilo kog dijela aplikacije (profil, profil autora, druge kartice) vraća na Početnu; ispunjeno je dok je Početna otvorena;
- odjednom se učita 50 objava, a dugme „Učitaj starije objave” dodaje sljedećih 50;
- za administratora udruženja naziv udruženja na objavi je link koji otvara web stranicu tog udruženja; ostali korisnici nemaju karticu „Web site”, pa im naziv nije link;
- nova objava se pojavi prva na početnoj stranici, s porukom „Post je objavljen.”;
- autor uklanja svoju objavu i ovdje, a administrator udruženja objave svog udruženja.

Od 23.12.2026. Početna je raspoređena kao na društvenim mrežama, u tri kolone:

- **lijevo** su prečice: vlastiti profil, „Moje dozvole” (samo ribolovac), „Moje objave”, „Pronađi udruženje” (otvara pretragu) i udruženja čiji je korisnik član;
- **u sredini** je polje „Šta ima novo na vodi?” s dugmadima „Fotografija”, „Video” i „Udruženje”, a ispod njega objave. Polje i sva tri dugmeta otvaraju isti prozor „Novi post”. Na Početnoj su autor, udruženje i opis iznad slike, a ispod nje sviđanja i komentari;
- **desno** ribolovac vidi svaku svoju važeću dozvolu, s dugmetom „Prikaži QR”, i zabrane ribolova na njenim vodama. Svi korisnici vide do četiri udruženja kojih nisu članovi. Klik na udruženje u lijevoj ili desnoj koloni otvara njegovu stranicu, i korisniku bez kartice „Web site”.

Kartica bez podataka se ne prikazuje. Na telefonu su važeća dozvola i zabrane iznad polja za objavu, a plutajući panel je traka preko cijele širine na dnu ekrana.

Kartice (Početna, Administracija, Provjera dozvola, Moje dozvole, Web site) su u traci na vrhu ekrana, uz pretragu i meni naloga. Na telefonu se kartice ne prikazuju ako korisnik ima samo Početnu. Obavještenja i dijeljenje objava ne postoje.

## Moje objave na profilu

Na ličnom profilu (meni na imenu → „Moj profil”), ispod slike, imena i članstva, korisnik vidi odjeljak **„Moje objave”**. Tu su samo objave koje je on objavio, najnovije prve, i odatle ih može ukloniti. Tuđe objave se na profilu ne prikazuju.

## Gdje se vidi

Post se prikazuje na **web stranici označenog udruženja**: kartica „Web site”, odjeljak „Postovi”, prvi na stranici, odmah ispod naziva udruženja. Prikazuje se do 50 najnovijih postova, najnoviji prvi.

Svaki post na toj stranici i na profilima redom prikazuje:

1. slike i video, a video se pušta na stranici. Preko gornjeg dijela slike, kao na Instagramu, stoje mala okrugla profilna slika autora, njegovo ime i, desno, vrijeme objave. Bez profilne slike prikazuju se inicijali;
2. ispod slike srce („Sviđa mi se”), odmah pored njega broj sviđanja, i oblačić za komentare s brojem komentara pored, kao na Instagramu. Klik na oblačić ili na taj broj otvara komentare i polje za novi; broj se mijenja čim se komentar doda ili ukloni. Klik na broj otvara prozor „Sviđanja” s profilnim slikama i imenima svih kojima se post sviđa, najnoviji prvi; klik na ime otvara profil te osobe;
3. udruženje, s oznakom lokacije (crvena „igla”, kao na Google mapama) ispred naziva;
4. opis;
5. komentari: „Pogledaj komentare (n)” ih otvara, od najstarijeg, a polje „Dodajte komentar…” dodaje novi (do 1000 znakova).

## Plutajući panel i pretraga

Na dnu ekrana, u svim dijelovima aplikacije, pluta panel s četiri dugmeta, kao na Instagramu: **Početna** (kućica), **Pretraga** (lupa), **Dodaj post** i **Moj profil**. Profili nemaju dugme „Nazad”; panel vodi svuda.

Lupa, kao i polje za pretragu u traci na vrhu, otvara polje „Pretražite udruženja i korisnike”. Rezultati se pojavljuju dok se kuca, u dvije grupe:

- **Udruženja** – aktivna udruženja čiji naziv sadrži upisani tekst; klik otvara web stranicu udruženja, i korisniku koji nema karticu „Web site”;
- **Korisnici** – svi aktivni korisnici čije ime sadrži upisani tekst, najviše 20, sa slikom i brojem objava; klik otvara profil. Deaktivirani nalozi se ne nalaze.

Velika i mala slova i kvačice se ne razlikuju: „trebisnjica” nalazi „Trebišnjica”, a „dj” nalazi „đ”.

## Profil autora

Klik na ime ili profilnu sliku autora objave, ili na ime autora komentara, otvara njegov javni profil, složen kao vlastiti: profilna slika lijevo, desno ime, ispod broj objava, ispod toga udruženje čiji je član danas ili „Gost”, a ispod njegove prikazane objave, od najnovije. Ostali podaci naloga (dozvole, e-mail, pojedinosti članstva) nisu javni; članstvo se pokazuje za svakog aktivnog korisnika (migracije V027 i V028). Svaki aktivni korisnik ima javni profil, i bez objava (migracija V028). Klik na svoje ime otvara vlastiti profil.

## Sviđanja i komentari

Svaki prijavljeni korisnik, i bez uloge, jednom označava da mu se prikazani post sviđa i to može povući. Svi vide broj sviđanja, a srce je ispunjeno ako se post sviđa i njemu. Komentar uklanja njegov autor, a administrator udruženja označenog na postu uklanja svaki komentar na tom postu. Uklonjen komentar ostaje zabilježen u bazi, ali se više ne prikazuje. Uklonjen post ne prima ni sviđanja ni komentare. Sviđanje pamti ime korisnika iz trenutka kad ga je dao, kao i post i komentar (migracija V026). Ko god da lajkuje prikazani post, njegova profilna slika i javni profil (bez objava, ako ih nema) vidljivi su drugima. Pravila su provedena i u bazi (migracija V025): sviđanje ili komentar ne može se upisati u ime drugog korisnika.

Profilnu sliku svakog aktivnog korisnika vidi svaki prijavljeni korisnik, uz objave, komentare, sviđanja, pretragu i javni profil (migracije V024 i V028).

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
| UI testovi | Prošli, uz dugme „Dodaj post” u plutajućem panelu, postove na vrhu stranice i redoslijed slika, udruženje, opis, onemogućenu objavu bez udruženja, objavu slike i videa, uklanjanje od strane autora i administratora |
| Lokalna aplikacija | Demo ribolovac je objavio post za Demo udruženje Vrbas, a demo administrator ga je uklonio uz razlog |
