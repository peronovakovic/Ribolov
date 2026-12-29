# Zamjena dozvole i povrat

Implementirano 14.12.2026. Ovo je četvrti dio cjeline „Dozvole” (korak 3 plana). Administrator udruženja izdavaoca zamjenjuje dozvolu kada se ime nosioca ispravi u evidenciji (DOZ-12, KP-17). Administrator vodi i puni povrat uplate za dozvolu: zahtjev, odluku i evidenciju isplate (UPL-07, KP-18, ODL-14). Plaćen zahtjev bez izdate dozvole poslije povrata završava kao zatvoren bez izdavanja (DOZ-05, KP-44). Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Zamjena dozvole

1. Dozvolu zamjenjuje samo administrator udruženja izdavaoca. Operater vidi zamjene, ali nema tu radnju, a server je odbija s 403.
2. Zamjena prenosi na dozvolu ime i prezime ispravljeno u evidenciji osoba (OSO-09). Zato traži dvije stvari:
   - ime ili prezime u evidenciji razlikuje se od imena na dozvoli;
   - identitet osobe je ponovo provjeren. Ispravka imena u kartici „Osobe” vraća identitet u neprovjeren, pa ga službenik ponovo provjerava.
3. Zamjenjuje se buduća ili važeća dozvola. Opozvana i istekla dozvola se ne zamjenjuju, a pokušaj daje 409.
4. Osnov naplate i dalje mora važiti: obaveza je plaćena ili oslobođena, a za uplatu nije zatražen niti izvršen povrat.
5. Razlog je obavezan, do 1000 znakova. Upisuje se kao razlog opoziva stare dozvole i vidljiv je u njenoj provjeri.
6. Zamjena je jedan korak, u jednoj transakciji:
   - stara dozvola se opoziva u trenutku zamjene, u ime administratora;
   - u istom trenutku izdaje se nova dozvola s novim brojem iz istog brojača;
   - nova dozvola pripada istom zahtjevu i istoj obavezi i uplati, pa ne nastaje nova naplata;
   - nova dozvola navodi koju dozvolu zamjenjuje.
7. Nova dozvola ima istu verziju proizvoda, isti obuhvat, isti kraj i isti iznos. Počinje kada je počinjala stara, a ako je to prošlo, u trenutku zamjene. Tako nikad ne važe dva dokumenta (DOZ-12).
8. Svaka dozvola se zamjenjuje najviše jednom, a zahtjev ima najviše jednu neopozvanu dozvolu (PODACI-02). Zamjena se može ponoviti nad novom dozvolom i tako nastaje lanac.
9. Pri zamjeni se ponovo ne provjeravaju nadležnost, zabrane ni članstvo. Ista plaćena usluga samo dobija ispravljen dokument.
10. Prije zamjene web traži potvrdu (UI-03). Potvrda navodi ime na dozvoli i ime koje dolazi na novu dozvolu, uz stanje provjere identiteta. Navodi i posljedice: stara dozvola se odmah opoziva, a nova dobija novi broj i važi od navedenog trenutka. Zamjena se ne može poništiti.
11. Provjera stare dozvole daje presudu „Opozvana” i dodaje „Zamijenjena je dozvolom …”.

## Povrat

Povrat je puni povrat jedne uplate za dozvolu. Sistem ne prenosi novac: administrator evidentira zahtjev, odluku i isplatu koja je stvarno izvršena (UPL-07).

| Stanje | Značenje | Mogući prelazi |
| --- | --- | --- |
| Zatražen | Povrat je zatražen uz razlog | Odobren, Odbijen |
| Odobren | Dozvola koja je važila je opozvana | Izvršen |
| Izvršen | Isplata je evidentirana i obaveza je zatvorena | — |
| Odbijen | Odbijen uz razlog; uplata ostaje kakva je bila | — |

1. Povrat se traži za odobren i plaćen zahtjev, prije ili poslije izdavanja dozvole, a od V034 i za istekao zahtjev s uplatom. Iznos je uvijek puni iznos uplate.
2. Uplata može imati najviše jedan povrat koji nije odbijen (KP-18). Poslije odbijanja može se zatražiti novi povrat.
3. Dok povrat nije odbijen:
   - dozvola se ne izdaje, a detalji zahtjeva navode taj razlog;
   - dozvola se ne zamjenjuje;
   - uplata se ne stornira.
4. Ako zahtjev ima dozvolu koja je istekla bez opoziva, povrat se odbija. Povrat se evidentira uz opoziv dozvole, a istekla dozvola se više ne opoziva (ODL-14).
5. **Odobravanje** opoziva dozvolu zahtjeva koja još nije opozvana, u istoj transakciji i s razlogom povrata. Tako ne ostaje dokument koji važi bez novca koji ga je platio (UPL-07, UPL-08). Ako je dozvola već opozvana ili nije izdata, ništa se ne opoziva.
6. **Odbijanje** traži razlog. Odbija se samo zatražen povrat.
7. **Isplata** se evidentira za odobren povrat:
   - način: gotovina uz broj isplatnice ili bankovni prenos uz referencu s izvoda;
   - datum isplate nije poslije današnjeg ni prije dana naplate;
   - pravila jedinstvenosti su ista kao kod uplate: isti broj isplatnice u istoj godini ili ista referenca prenosa se odbijaju.
8. Isplata zatvara obavezu, s razlogom povrata, pa vraćen novac ne ostaje kao dug. Uplata ostaje zapisana kakva je bila: povrat je zaseban zapis, a ne storno.
9. Zahtjev bez dozvole poslije isplate prelazi u stanje „Zatvoren bez izdavanja” (DOZ-05, KP-44). Autor i razlog su autor i razlog povrata. Zahtjev s izdatom dozvolom ostaje „Dozvola izdata”, a lista uz broj dozvole navodi i stanje povrata.
10. Razlog povrata i razlog odbijanja su obavezni, do 1000 znakova. Svaki korak nosi verziju iz posljednjeg pregleda: zahtjev za povrat verziju zahtjeva, a odluka i isplata verziju povrata. Zastarjeli ili ponovljeni korak daje 409.
11. Svaki korak zaključava zahtjev, a zatim obavezu, pa se istovremeni koraci nad istim zahtjevom odlučuju jedan za drugim. Od dva istovremena zahtjeva za povrat iste uplate jedan uspije, a drugi dobija 409.
12. Prije odobravanja web traži potvrdu koja imenuje dozvolu koja se opoziva i njenog nosioca (UI-03).

Ko šta smije:

| Radnja | Administrator udruženja | Operater udruženja |
| --- | --- | --- |
| Pregled zamjena i povrata | Da | Da |
| Zamjena dozvole | Da | Ne |
| Zahtjev, odobravanje, odbijanje i isplata povrata | Da | Ne |

Opoziv i finansijske korekcije su samo administratorove (matrica ovlaštenja, „Samo ADM”). Administrator sistema, ribočuvar i analitičari ne vide zahtjeve, dozvole ni povrate.

<a id="odluke"></a>

## Odluke i pojednostavljenja

Sljedeće odluke su donesene bez posebne potvrde i lako se mijenjaju prije nastavka:

- **Zamjena služi samo ispravci imena.** Pogrešan proizvod, period ili obuhvat ispravlja se opozivom, povratom i novim zahtjevom. Zamjena tako ne može povećati trajanje ni obuhvat (DOZ-12).
- **Zamjena je jedan korak.** Opoziv stare i izdavanje nove dozvole su u istoj transakciji, s istim trenutkom, autorom i razlogom. Zasebna veza „stara → nova” je kolona nove dozvole, a ne posebna tabela.
- **Zamjena traži provjeren identitet.** Ispravka imena vraća identitet u neprovjeren (OSO-09), pa službenik ponovo provjerava dokument prije nego što ime dođe na dozvolu.
- **Nadležnost, zabrane i članstvo se pri zamjeni ne provjeravaju.** Ista plaćena usluga ne gubi pravo na dokument zbog kasnije promjene uslova. Zabrana i dalje djeluje u provjeri na lokaciji.
- **Povrat samo za uplatu dozvole.** Povrat članarine, storno uplate za dozvolu i korektivni zapis s iznosom (UPL-06, UPL-08) nisu dio ovog koraka.
- **Samo puni povrat** (ODL-14). Iznos se ne unosi; uvijek je iznos uplate.
- **Povrat se traži bez opoziva.** Dozvola važi dok se povrat ne odobri. Tako se odbijen povrat ne završava opozvanom dozvolom.
- **Istekla dozvola se ne vraća.** Povrat traži opoziv, a istekla dozvola se ne opoziva. Takav slučaj ostaje izvan aplikacije.
- **Povrat se ne preusmjerava.** Preraspodjela uplate na drugi zahtjev (UPL-05) ne postoji, pa je povrat jedini način da se plaćen zahtjev bez dozvole zatvori.
- **Koraci povrata koriste verziju, a ne ključ operacije.** Ponovljeno slanje istog koraka dobija 409 i ne upisuje ništa dva puta.
- **Rijetka utrka oko reference isplate.** Kada dvije isplate istovremeno upisuju istu referencu, baza odbija drugu, a odgovor je opšti 409 umjesto imenovane reference.
- **Autor i vrijeme su na zapisima.** Zamjene i povrati se ne upisuju u administrativni audit.
- **Obavještenja ribolovcu.** Zamjena uključuje opoziv starog i izdavanje novog dokumenta. Za te događaje važe [pravila obavještavanja](Portal_ribolovca.md#e-posta). Isto važi za opoziv pri odobrenju povrata.

## Model i granice modula

```mermaid
erDiagram
    PERMIT_REQUEST ||--o{ PERMIT : "lanac dozvola"
    PERMIT |o--o| PERMIT : zamjenjuje
    PERMIT_REQUEST |o--o| OBLIGATION : "obaveza plaćanja"
    OBLIGATION ||--o{ PAYMENT : uplate
    PAYMENT ||--o{ REFUND : povrati
    ROLE_ASSIGNMENT ||--o{ REFUND : "zatražio, odlučio, isplatio"
```

- `Permit` dobija vezu `replaces` na dozvolu koju zamjenjuje. Zahtjev sada može imati više dozvola, od kojih je najviše jedna neopozvana.
- `PermitRequest` dobija stanje `CLOSED_WITHOUT_ISSUE`.
- Novi entitet `Refund` u `billing :: model` ima JPA veze na uplatu, udruženje i dodjele uloga autora koraka. Stanje povrata i način isplate su enum-i.
- `billing` ostaje jedini koji upisuje obavezu, uplatu i povrat. `permits` ga poziva preko `PermitCharges`, koji dobija zahtjev, odobravanje, odbijanje i isplatu povrata, a isplata sam zatvara obavezu.
- Novi servis `PermitRefunds` u modulu `permits` vodi korake povrata, opoziva dozvolu pri odobravanju i zatvara zahtjev bez dozvole. Zamjena je dio servisa `IssuedPermits`. Brojač brojeva dozvola izdvojen je u `PermitNumbers`, koji koriste izdavanje i zamjena.
- Nema novih zavisnosti među modulima. Veze su JPA relacije sa stranim ključevima. Nema kolone `code` ni skalarnih referenci u entitetima.

## Baza i RLS

Migracija V015 mijenja `permits.permit` i `permits.permit_request` i dodaje `billing.refund`.

- **Dozvola.**
  - Ograničenje da zahtjev ima jednu dozvolu zamjenjuje djelimični jedinstveni indeks: zahtjev ima najviše jednu neopozvanu dozvolu.
  - Nova kolona `replaces_id` ima strani ključ na dozvolu i jedinstvena je, pa se dozvola zamjenjuje najviše jednom.
  - Okidač pri upisu provjerava ono što važi za svaku dozvolu: neopozvana je, izdata sada i u vlastitom kontekstu, nosilac ima provjeren identitet i današnje ime, a obaveza je oslobođena ili plaćena uplatom bez povrata.
  - Za zamjenu dodatno provjerava da je zahtjev izdat i da je zamijenjena dozvola istog zahtjeva. Ta dozvola mora biti opozvana u istom trenutku i od istog administratora. Proizvod, verzija, kraj i iznos su isti, početak je kasniji od starog početka i trenutka zamjene, a ime je promijenjeno.
  - Prvu dozvolu zahtjeva okidač provjerava kao i do sada.
- **Zahtjev.** Novo stanje `CLOSED_WITHOUT_ISSUE` dozvoljeno je samo iz odobrenog. Traži administratora, zatvorenu obavezu i izvršen povrat neponištene uplate. Otkazivanje odobrenog zahtjeva i dalje traži da uplate nema.
- **Povrat.**
  - Ograničenja: iznos veći od nule, poznata stanja i načini, popunjeni podaci svakog koraka i redoslijed trenutaka.
  - Uplata ima najviše jedan povrat koji nije odbijen. Referenca isplate je jedinstvena kao referenca uplate: broj isplatnice po udruženju i godini, referenca prenosa po udruženju.
  - Okidač pri upisu zaključava uplatu i traži:
    - stanje „Zatražen”;
    - puni iznos uplate koja nije stornirana;
    - neodlučenu obavezu dozvole;
    - sadašnji trenutak;
    - administratora udruženja kao autora, a za runtime račun dodjelu iz vlastitog konteksta.
  - Okidač pri izmjeni:
    - ne dopušta promjenu sadržaja zahtjeva za povrat;
    - dopušta samo prelaze zatražen → odobren ili odbijen i odobren → izvršen, sadašnjim trenutkom, od administratora u vlastito ime;
    - za izvršenje traži datum isplate između dana naplate i današnjeg dana;
    - za odobravanje traži da nijedna dozvola zahtjeva te obaveze ne važi.
- **Obaveza i uplata.**
  - Obaveza dozvole s uplatom zatvara se samo poslije izvršenog povrata te uplate, i to u ime administratora.
  - Uplata s povratom koji nije odbijen ne stornira se. Uplata za dozvolu se i inače ne stornira.
- **Prava.** Runtime račun ne briše povrate. Mijenja samo stanje i kolone koraka: odluku, razlog odbijanja, način, datum, referencu, izvršioca i verziju.
- **RLS.** Administrator i operater udruženja čitaju povrate svog udruženja. Upisuje ih samo administrator u svoje ime, a mijenja samo administrator tog udruženja. Okidač se izvršava prije provjere politike pri upisu, pa upis koji ne pripada administratoru baza odbija kao neispravan.

Okidači važe i za vlasnika šeme. Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`/api/v1/permits` dobija:

- `POST /{id}/replacement` s razlogom; odgovor su detalji nove dozvole;
- u detaljima dozvole polja `replaces` i `replacedBy` s brojem i identifikatorom susjedne dozvole u lancu.

`/api/v1/permit-requests` dobija:

- `POST /{id}/refunds` s verzijom zahtjeva i razlogom;
- `POST /{id}/refunds/{refundId}/approval` s verzijom povrata;
- `POST /{id}/refunds/{refundId}/rejection` s verzijom povrata i razlogom;
- `POST /{id}/refunds/{refundId}/execution` s verzijom povrata, načinom, datumom isplate i referencom.

Svi koraci povrata vraćaju detalje zahtjeva.

- Obračun zahtjeva dobija listu povrata.
- Detalji dobijaju `earlierPermits`, zamijenjene i opozvane dozvole zahtjeva od posljednje. `permit` je posljednja dozvola.
- Stavka liste dobija `refund`, stanje posljednjeg povrata.
- Stanje zahtjeva može biti `CLOSED_WITHOUT_ISSUE`.

Odgovori za greške:

- Prazan razlog, nedostatak načina ili reference, datum isplate u budućnosti ili prije naplate i neispravan datum daju 400.
- Radnja koju pokuša operater i upis bez CSRF tokena daju 403.
- Tuđa dozvola, tuđi zahtjev i nepoznat povrat daju 404, isto kao nepostojeći zapis.
- Daju 409:
  - zastarjela verzija i ponovljen korak;
  - zamjena opozvane ili istekle dozvole, zamjena bez ispravljenog imena ili bez provjerenog identiteta, zamjena dok traje povrat;
  - drugi povrat iste uplate, povrat neplaćenog zahtjeva ili zahtjeva s isteklom dozvolom;
  - isplata prije odobravanja i već upotrijebljena referenca.

Svi odgovori imaju `Cache-Control: no-store`. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Web:

- U kartici „Izdate dozvole” detalji dozvole čije je ime ispravljeno u evidenciji nude administratoru „Zamijeni dozvolu”. Dok identitet nije ponovo provjeren, dugme je onemogućeno uz objašnjenje. Potvrda prikazuje ime na dozvoli i ime na novoj dozvoli, a detalji povezuju staru i novu dozvolu.
- U kartici „Zahtjevi za dozvole” detalji prikazuju povrate s autorima i isplatom te ranije dozvole zahtjeva. Administrator ima radnje „Zatraži povrat”, „Odobri povrat”, „Odbij povrat” i „Evidentiraj isplatu”, zavisno od stanja. Operateru web navodi da povrat vodi administrator.
- Lista zahtjeva uz stanje navodi stanje povrata, a filter stanja nudi „Zatvoren bez izdavanja”.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Zamjena zbog pogrešnog proizvoda, perioda ili obuhvata; ide preko opoziva, povrata i novog zahtjeva (DOZ-12).
- Djelimičan povrat i povrat više uplata jedne obaveze (ODL-14).
- Povrat i korektivni zapis članarine, storno uplate za dozvolu i pregled dozvola pri stornu ili povratu članarine (UPL-06, UPL-08).
- Preraspodjela uplate na drugi zahtjev (UPL-05). Lista plaćenih zahtjeva bez dozvole uvedena je naknadno; vidi [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md#plaćeno-a-dozvola-nije-izdata).
- Izvještaji o naplatama, povratima, zamjenama i opozivima (UPL-09, IZV-01).
- Zasebno obavještenje ribolovcu o odluci i isplati povrata.
- Dokument dozvole, kopije i ponovno slanje (DOZ-13).
- Zamjene i povrati u administrativnom auditu.

## Provjera

Lokalno, 14.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 86, od toga 4 za zamjenu i povrat |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 55, od toga 2 nova za zamjenu i povrat, na PostgreSQL-u 15 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Testovi bez PostgreSQL-a pokrivaju:

- zamjenu: odbijenog operatera, drugo udruženje, neispravljeno ime, neprovjeren identitet i prazan razlog;
- zamjenu važeće dozvole s novim brojem, istim krajem i uplatom, opozivom stare i vezom u oba smjera;
- zamjenu buduće dozvole, koja zadržava početak, i odbijenu zamjenu opozvane dozvole;
- provjeru stare dozvole s brojem nove i zahtjev s ranijim dozvolama;
- povrat izdate dozvole: odbijenog operatera, zastarjelu verziju, ponovljen zahtjev, zamjenu i isplatu prije odobravanja, opoziv pri odobravanju, neispravan datum isplate i zatvaranje obaveze;
- povrat plaćenog zahtjeva bez dozvole: blokirano izdavanje, odbijanje, novi povrat, zatvaranje bez izdavanja i ponovljenu referencu isplate;
- odbijen povrat za dozvolu koja je istekla;
- HTTP sloj s CSRF-om i odgovorima 400, 403, 404 i 409.

PostgreSQL testovi rade runtime računom. Pokrivaju:

- zamjenu kroz servis i vezu stare i nove dozvole u bazi;
- dva istovremena zahtjeva za povrat iste uplate, od kojih uspije jedan;
- odobravanje koje opoziva zamjensku dozvolu, isplatu i zatvorenu obavezu;
- zatvaranje bez izdavanja, ponovljenu referencu isplate i izolaciju drugog udruženja;
- okidače i RLS:
  - upis povrata koji pokuša operater ili drugo udruženje i pogrešan iznos;
  - drugi povrat iste uplate, izmjenu iznosa i razloga i brisanje;
  - storno uplate i izdavanje dok traje povrat;
  - odobravanje dok dozvola važi, odobravanje u tuđe ime i odobravanje koje pokuša operater;
  - isplatu prije odobravanja, s datumom u budućnosti ili prije naplate i ponovljenu isplatu;
  - zatvaranje obaveze bez izvršenog povrata i zatvaranje koje pokuša operater;
  - zatvaranje zahtjeva bez povrata;
- zamjenu u bazi: bez opoziva, s istim imenom, od operatera, s drugim krajem ili početkom, drugu prvu dozvolu izdatog zahtjeva i drugu zamjenu iste dozvole.

Browser scenarij pokriva:

- zamjenu dozvole poslije ispravke prezimena i ponovne provjere identiteta, s potvrdom, vezom stare i nove dozvole i provjerom stare dozvole;
- povrat za opozvanu dozvolu, od zahtjeva preko odobravanja do isplate gotovinom;
- povrat plaćenog zahtjeva bez dozvole: blokirano izdavanje, odbijen povrat, novi povrat i isplatu prenosom, poslije koje je zahtjev zatvoren bez izdavanja.

Naknadna [CI provjera od 14.12.2026.](https://github.com/peronovakovic/Ribolov/actions/runs/49403224026) na `main` prošla je za backend, web i Android, s PostgreSQL-om 17.5. Izmjena je istog dana objavljena na probnom serveru, gdje su migracije V012–V015 primijenjene bez greške. Zamjena i povrat kroz stvarni Keycloak još nisu ručno isprobani.
