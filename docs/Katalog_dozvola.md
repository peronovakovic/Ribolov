# Katalog dozvola

Implementirano 10.12.2026. Ovo je prvi dio cjeline „Dozvole” (korak 3 plana): proizvodi dozvola koje udruženje izdaje i verzije njihove ponude, s cijenom, namjenom, uslovom članstva, trajanjem, periodom ponude i obuhvatom područja (DOZ-01 do DOZ-03). Zahtjevi i izdavanje opisani su u dokumentu [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md), a provjera dozvole tek slijedi. Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Proizvod i verzija

1. Proizvod pripada jednom udruženju, koje je izdavalac (ODL-07). Podaci o ponudi nisu na proizvodu, nego na njegovim verzijama.
2. Verzija ima naziv, namjenu (standardna ili turistička), uslov članstva, cijenu, način trajanja, period ponude, uslove korištenja i fiksni skup područja (DOZ-01).
3. Načini trajanja su jedan kalendarski dan, raspon datuma od najviše 2 do 365 dana i kalendarska godina (DOZ-02). Tačan početak i kraj pojedinačne dozvole računaju se pri zahtjevu i izdavanju.
4. Cijena je u KM, s najviše dvije decimale. Cijena 0 znači besplatnu dozvolu i traži osnov oslobađanja, na primjer odluku skupštine. Osnov se ne unosi uz drugu cijenu (DOZ-03, KP-43).
5. Uslov članstva znači da dozvolu kupuju samo članovi udruženja koje je izdaje. Proizvod bez tog uslova dostupan je i nečlanovima.
6. Ponuda traje od prvog do posljednjeg dana, ili bez krajnjeg roka. Datumi su poslovni datumi po vremenu Europe/Sarajevo. Web prikazuje i unosi posljednji dan, a API čuva prvi dan koji više nije u ponudi.

## Nacrt, objava i nova verzija

1. Administrator udruženja unosi proizvod kao nacrt. Operateri ne vide nacrt; proizvod vide tek kada ima objavljenu verziju.
2. Proizvod ima najviše jedan nacrt, koji se mijenja do objave.
3. Pri objavi se provjerava:
   - prvi dan ponude nije prije današnjeg;
   - nijedna objavljena verzija istog proizvoda ne počinje istog dana;
   - svako područje je u nadležnosti udruženja od ponoći prvog dana do ponoći poslije posljednjeg dana, odnosno trajno kada ponuda nema kraj (DOZ-01). Uzastopni periodi nadležnosti računaju se kao jedan. Poruka imenuje područje i, kada je moguće, posljednji dan do kojeg ponuda smije trajati.
4. Objavljena verzija se ne mijenja (DOZ-03). Promjena cijene, uslova ili obuhvata je nova verzija. Radnja „Nova verzija” kopira posljednju objavljenu verziju u nacrt. Prvi dan nacrta je današnji dan ili, ako ta verzija počinje danas ili kasnije, dan poslije njenog prvog dana.
5. Verzija važi do svog posljednjeg dana ili do dana prije prvog dana naredne objavljene verzije, šta nastupi ranije. Tako nova cijena zamjenjuje staru od dana koji je administrator izabrao.
6. Stanje se izvodi na današnji dan:

| Verzija | Kada |
| --- | --- |
| Nacrt | Nije objavljena; vidi je samo administrator |
| Najavljena | Objavljena, a ponuda počinje kasnije |
| Važi danas | Ponuda obuhvata današnji dan |
| Istekla | Ponuda je završila ili ju je zamijenila naredna verzija |

| Proizvod | Kada |
| --- | --- |
| Nacrt | Nijedna verzija nije objavljena |
| Najavljen | Nijedna verzija ne važi danas, ali jedna počinje kasnije |
| U prodaji | Jedna verzija važi danas |
| Nije u ponudi | Objavljene verzije su istekle |
| Povučen iz prodaje | Administrator je povukao proizvod |

7. Povlačenje iz prodaje je konačno. Povučen proizvod ne dobija novu verziju, a nacrt mu se ne može mijenjati ni objaviti. Objavljene verzije i nacrt ostaju u historiji.

Ko šta smije:

| Radnja | Administrator udruženja | Operater udruženja |
| --- | --- | --- |
| Pregled objavljenih verzija | Da | Da |
| Pregled nacrta | Da | Ne |
| Novi proizvod, nacrt, objava, nova verzija, povlačenje | Da | Ne |

Administrator sistema, ribočuvar i analitičari ne vide katalog. Javni katalog za ribolovce slijedi s portalom.

<a id="odluke"></a>

## Odluke i pojednostavljenja

Sljedeće odluke su donesene bez posebne potvrde i lako se mijenjaju prije nastavka:

- **Jedan period ponude.** Specifikacija pominje period prodaje i period ponuđenog važenja. Ovdje je to jedan period, a nadležnost se provjerava za njega. Uz zahtjeve je odlučeno da dozvola ne važi poslije posljednjeg dana ponude verzije pod kojom je kupljena, a nadležnost se provjerava za cijeli period dozvole; vidi [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md#odluke).
- **Naredna verzija skraćuje prethodnu.** Verzija ne mora imati krajnji rok; zamjenjuje je prva kasnije objavljena verzija.
- **Uslov članstva je da ili ne** i odnosi se na članstvo u udruženju koje izdaje dozvolu. Kategorije članstva kao uslov nisu podržane. Aktivno članstvo provjerava zahtjev za dozvolu.
- **Obuhvat čine samo područja.** Reviri još ne postoje (DOZ-01 ih dopušta).
- **Uslovi korištenja su slobodan tekst verzije proizvoda.** Verzije pravila i uslova (POD-04) još ne postoje, pa verzija proizvoda ne upućuje na njih.
- **Nacrt vidi samo administrator.** Operater radi s objavljenom ponudom.
- **Naziv nije jedinstven** i može se razlikovati između verzija istog proizvoda.
- **Nema retroaktivne ponude.** Prvi dan objavljene verzije nije prije dana objave.
- **Nadležnost se provjerava pri objavi.** Kasnije skraćenje nadležnosti ne mijenja objavljenu verziju. Zahtjev i izdavanje ponovo provjeravaju obuhvat.
- **Zabrane ne sprečavaju objavu.** Potpuna zabrana u obuhvatu (ODL-07, POD-06) blokira zahtjeve i izdavanje dozvola, a ne ponudu; vidi [Zabrane ribolova](Zabrane_ribolova.md).
- **Autor i vrijeme su na zapisima.** Ko je proizvod unio i povukao i ko je verziju pripremio i objavio vidi se u katalogu. Katalog ne upisuje događaje u administrativni audit.

## Model i granice modula

```mermaid
erDiagram
    ORGANIZATION ||--o{ PERMIT_PRODUCT : izdavalac
    PERMIT_PRODUCT ||--o{ PRODUCT_VERSION : verzije
    PRODUCT_VERSION }o--o{ FISHING_AREA : obuhvat
    ROLE_ASSIGNMENT ||--o{ PERMIT_PRODUCT : unio
    ROLE_ASSIGNMENT ||--o{ PERMIT_PRODUCT : povukao
    ROLE_ASSIGNMENT ||--o{ PRODUCT_VERSION : pripremio
    ROLE_ASSIGNMENT ||--o{ PRODUCT_VERSION : objavio
```

Proizvod i verzija pripadaju modulu `permits`. Zavisi od `access :: api`, `access :: model`, `organizations :: model` i `waters :: model`; zahtjevi za dozvole dodali su `people :: model`, `billing :: api`, `billing :: model` i `rules :: api`. Područja i nadležnost samo čita; mijenja ih modul `waters` kroz administraciju sistema.

Veze su JPA relacije sa stranim ključevima. Obuhvat je `@ManyToMany` prema području preko tabele `permits.product_version_area`. Nema kolone `code` ni skalarnih referenci u entitetima. Namjena, trajanje i stanja su enum-i.

Izmjena nacrta, objava, nova verzija i povlačenje prvo zaključavaju proizvod. Zato se istovremeno povlačenje i objava istog proizvoda odlučuju jedno za drugim: povučen proizvod ne dobija objavu.

## Baza i RLS

Migracija V011 dodaje `permits.permit_product`, `permits.product_version` i `permits.product_version_area`.

- Službenik udruženja čita proizvode svog udruženja. Operater čita samo objavljene verzije i njihov obuhvat, a administrator i nacrt. Bez provjerenog identiteta i operativnog konteksta nije vidljiv nijedan red. Administrator sistema, ribočuvar i administrativni kontekst ne vide ništa.
- Proizvod i verziju upisuje samo administrator udruženja izdavaoca, u svoje ime. Okidač odbija proizvod organizacije koja nije udruženje.
- Verzija nastaje samo kao nacrt proizvoda koji nije povučen. Objavljena verzija se ne mijenja ni migracijskim računom. Nacrt povučenog proizvoda se ne mijenja.
- Okidač pri objavi zaključava proizvod, pa objava čeka povlačenje koje je u toku i obrnuto. Zatim provjerava objavu u ime administratora koji radi, proizvod koji nije povučen, prvi dan koji nije prije današnjeg, bar jedno područje i nadležnost nad svakim područjem za cijelu ponudu.
- Obuhvat se mijenja samo dok je verzija nacrt. Okidač zaključava verziju, pa izmjena obuhvata čeka objavu koja je u toku. Dodati se može samo područje nad kojim udruženje ima ili će imati nadležnost.
- Jedinstveni indeksi dopuštaju jedan nacrt po proizvodu i jednu objavljenu verziju po prvom danu ponude.
- Ograničenja provjeravaju cijenu, osnov oslobađanja samo uz cijenu 0, broj dana samo uz raspon datuma, kraj poslije početka i potpune podatke objave i povlačenja.
- Runtime račun ne briše proizvode ni verzije. Briše samo područje iz nacrta. Povlačenje je konačno.

V011 dodaje i čitanje područja u operativnom kontekstu. Službenik udruženja čita područja nad kojima njegovo udruženje ima ili je imalo nadležnost i periode te nadležnosti. Upis područja i nadležnosti ostaje administratoru sistema.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`/api/v1/permit-products` sadrži:

- `GET /` za proizvode udruženja, najviše 200, po vremenu unosa;
- `GET /areas` za područja koja administrator može izabrati, s periodima nadležnosti;
- `POST /` za novi proizvod s nacrtom prve verzije;
- `GET /{id}` za proizvod s verzijama;
- `POST /{id}/draft` za nacrt nove verzije iz posljednje objavljene;
- `PUT /{id}/draft` za izmjenu nacrta;
- `POST /{id}/draft/publication` za objavu nacrta;
- `POST /{id}/retire` za povlačenje iz prodaje.

Cijena se razmjenjuje kao tekst s decimalnom tačkom, a datumi ponude kao kalendarski datumi. Izmjena, objava i povlačenje nose verziju iz posljednjeg pregleda. Zastarjela verzija, postojeći nacrt, povučen proizvod, isti prvi dan i nedostatak nadležnosti daju 409. Radnja rezervisana za administratora daje 403. Tuđi proizvod, proizvod bez objavljene verzije kada ga traži operater i područje izvan nadležnosti daju 404, isto kao nepostojeći zapis. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Web ima karticu „Cjenovnik dozvola” za administratora i operatera udruženja. Lista prikazuje stanje proizvoda i verziju koja važi danas ili sljedeća. Detalji prikazuju sve vidljive verzije s periodom, cijenom, trajanjem, obuhvatom i autorom. Administrator u obrascu bira područja iz liste s periodima nadležnosti udruženja, priprema i objavljuje verzije i povlači proizvod iz prodaje. Izbor područja je opcion: udruženje s jednim područjem ga ne bira. Bez izbora server u verziju upisuje sva područja nad kojima udruženje ima nadležnost za cijelu ponudu, pa provjere, zabrane i kontrola rade kao s izabranim područjima. Ako takvog područja nema, nacrt se ne čuva.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- QR, opoziv, zamjena i provjera dozvole (DOZ-10 do DOZ-13). Zahtjev i izdavanje opisani su u dokumentu [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md).
- Reviri i verzije pravila i uslova (POD-04). Zabrane (POD-06) postoje od V012 i blokiraju zahtjeve za dozvole.
- Javni katalog, portal ribolovca i pregled kataloga za savez i ministarstvo.
- Kategorije članstva kao uslov za kupovinu.
- Događaji kataloga u administrativnom auditu.

## Provjera

Lokalno, 10.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 71, od toga 4 za katalog dozvola |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 43, od toga 4 za katalog dozvola, na PostgreSQL-u 15.1 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Testovi bez PostgreSQL-a pokrivaju unos i provjeru podataka verzije, objavu, vidljivost nacrta, nadležnost koja prestaje prije kraja ponude i uzastopne periode nadležnosti, besplatnu dozvolu s osnovom, novu verziju i periode koji se smjenjuju, isti prvi dan, povlačenje, izolaciju udruženja te HTTP sloj s CSRF-om.

PostgreSQL testovi rade runtime računom. Pokrivaju tok kroz servise, izolaciju dva udruženja, RLS za sve tri tabele i čitanje područja, okidače i ograničenja u bazi, nepromjenjivost objavljene verzije i istovremenu objavu i povlačenje istog proizvoda.

Browser scenarij pokriva nacrt, odbijenu objavu zbog nadležnosti, ispravku posljednjeg dana i objavu, novu verziju s drugom cijenom, pregled operatera bez nacrta, povlačenje i mobilnu širinu.

Tok kroz stvarni Keycloak i pokrenut backend nije provjeren ručno. GitHub Actions za ovu izmjenu još nije pokrenut; CI koristi PostgreSQL 17.5.
