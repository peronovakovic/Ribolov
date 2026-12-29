# Opoziv i provjera dozvola

Implementirano 14.12.2026. Ovo je treći dio cjeline „Dozvole” (korak 3 plana). Administrator udruženja koje je izdalo dozvolu opoziva je uz razlog (DOZ-10, DOZ-11, KP-16). Administrator i operater tog udruženja provjeravaju dozvolu po broju, za izabrano područje i trenutak (PRO-01, API-02). Zamjena dozvole i povrat novca, uvedeni naknadno, opisani su u [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md). Dokument dozvole s QR kodom i provjera koju ribočuvar radi telefonom opisani su u [Dokument dozvole i provjera na terenu](Dokument_dozvole_i_provjera_na_terenu.md). Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Stanja dozvole

Trajno stanje dozvole je izdata ili opozvana. Prikazno stanje server izvodi za trenutak u kojem se gleda (DOZ-10):

| Stanje | Kada |
| --- | --- |
| Opozvana | Opoziv je evidentiran do tog trenutka, bez obzira na period |
| Buduća | Neopozvana dozvola prije početka |
| Važeća | Neopozvana dozvola od početka do kraja |
| Istekla | Neopozvana dozvola od kraja |

Period je poluotvoren: dozvola važi od početka, a kraj više ne pripada periodu. Opozvana ima prednost nad vremenskim prikazom.

## Opoziv

1. Dozvolu opoziva samo administrator udruženja izdavaoca (DOZ-11). Operater vidi dozvole, ali nema tu radnju, a server je odbija s 403.
2. Razlog je obavezan, do 1000 znakova. Vidljiv je u detaljima dozvole, u provjeri i uz zahtjev na kojem je dozvola izdata.
3. Opoziv djeluje od trenutka kada ga server evidentira. Ne može se zadati unaprijed ni unazad i ne može se poništiti. Ponovljen opoziv daje 409.
4. Opoziva se buduća ili važeća dozvola. Istekla dozvola ostaje kakva je bila, a pokušaj daje 409.
5. Sadržaj dozvole se ne mijenja: broj, nosilac, proizvod, period, iznos, izdavalac i vrijeme izdavanja ostaju. Uz njih se upisuju autor, trenutak i razlog opoziva.
6. Zahtjev ostaje u stanju „Dozvola izdata”, a obaveza i uplata ostaju kakve jesu. Lista zahtjeva uz broj dozvole navodi da je opozvana.
7. Opozvana dozvola ne sprečava novu dozvolu istog proizvoda za istu osobu (DOZ-09). Nova dozvola se izdaje kroz novi zahtjev, s novim brojem i novom obavezom plaćanja.
8. Prije opoziva web traži potvrdu (UI-03). Potvrda navodi broj, nosioca, proizvod, period i iznos. Dozvola odmah prestaje da važi na svim područjima, opoziv se ne poništava i novac se samim opozivom ne vraća. Ribolovac s povezanim nalogom vidi opoziv u portalu, a sistem pokušava poslati i [obavještenje e-poštom](Portal_ribolovca.md#e-posta). Za ispravljeno ime potvrda upućuje na zamjenu, a za vraćanje novca na povrat.
9. Opoziv ne traži prijavu ponovljenu u posljednjih pet minuta, kao ni ostali svakodnevni rad udruženja (IAM-06).
10. Opoziv zaključava dozvolu. Od dva istovremena opoziva jedan uspije, a drugi dobija 409.

## Provjera dozvole

1. Provjeravaju administrator i operater udruženja koje je izdalo dozvolu. Dozvola drugog udruženja prijavljuje se isto kao nepostojeća.
2. Broj se unosi u obliku `GGGG-NNNNNN`; razmaci oko broja se zanemaruju.
3. Područje je opciono. Bira se među područjima kojima udruženje upravlja ili je upravljalo, jer se provjerava i prošli trenutak.
4. Trenutak je opcion; bez njega se provjerava trenutno stanje. Web ga unosi u vremenskoj zoni uređaja i šalje kao UTC trenutak, a poruke navode vrijeme po zoni Europe/Sarajevo.
5. Odgovor odvaja dimenzije (PRO-01, API-02):
   - dokument: broj, stanje sada, proizvod, period, iznos i opoziv s autorom i razlogom;
   - nosilac: ime i prezime u trenutku izdavanja, datum rođenja i stanje provjere identiteta;
   - obuhvat: da li dozvola pokriva izabrano područje, uz sva područja dozvole;
   - zabrane: potpune zabrane udruženja koje djeluju u tom trenutku na izabranom području, a bez izbora na svim područjima dozvole;
   - svježina: trenutak za koji se provjerava i vrijeme podataka servera.
6. Izdavalac je uvijek udruženje izabrane uloge. Provjera je uvijek online.
7. Presuda se određuje ovim redom; prva primjenjiva odlučuje:

| Presuda | Kada | Poruka |
| --- | --- | --- |
| Opozvana | Dozvola je opozvana do tog trenutka | „Dozvola je opozvana … Razlog: …” |
| Još ne važi | Trenutak je prije početka | „Dozvola još ne važi. Važi od … do ….” |
| Istekla | Trenutak je od kraja | „Dozvola je istekla ….” |
| Ne pokriva područje | Izabrano područje nije u obuhvatu | „Dozvola ne pokriva izabrano područje „…”.” |
| Ribolov zabranjen | Na izabranom području djeluje zabrana | „Ribolov je zabranjen na ovoj lokaciji. …” s područjem, periodom i razlogom zabrane |
| Važi | Područje je u obuhvatu i nema zabrane | „Dozvola važi za izabrano područje i vrijeme.” |
| Aktivna, lokacija nije potvrđena | Dozvola važi, a područje nije izabrano | „Dozvola je aktivna; važenje na lokaciji nije potvrđeno.” |

- Provjera trenutka prije kasnijeg opoziva daje presudu za taj trenutak i dodaje „Dozvola je kasnije opozvana, ….”
- Za zamijenjenu dozvolu poruka dodaje „Zamijenjena je dozvolom ….” s brojem nove dozvole.
- Bez izabranog područja presuda ne potvrđuje lokaciju, ali navodi zabrane na područjima dozvole.
- Provjera ništa ne upisuje i ne ostavlja trag.

Ko šta smije:

| Radnja | Administrator udruženja | Operater udruženja |
| --- | --- | --- |
| Pregled i provjera dozvola udruženja | Da | Da |
| Opoziv dozvole udruženja | Da | Ne |

Administrator sistema i analitičari ne vide izdate dozvole ni provjeru. Ribočuvar od 15.12.2026. provjerava dozvolu na području koje mu je dodijeljeno, za sadašnji trenutak; vidi [Dokument dozvole i provjera na terenu](Dokument_dozvole_i_provjera_na_terenu.md#provjera-na-terenu).

<a id="odluke"></a>

## Odluke i pojednostavljenja

Sljedeće odluke su donesene bez posebne potvrde i lako se mijenjaju prije nastavka:

- **Opoziv je dio zapisa dozvole.** Autor, trenutak i razlog su kolone dozvole, kao kod ukidanja zabrane. Zasebna tabela ili događaj opoziva ne postoji.
- **Istekla dozvola se ne opoziva.** Opoziv poslije kraja ne bi ništa promijenio u važenju, a mijenjao bi historiju.
- **Buduća dozvola se može opozvati.** Tako se ispravlja i dozvola koja još nije počela.
- **Opoziv ne vraća novac.** Zahtjev ostaje izdat, a uplata ostaje. Zamjena s prenosom osnova naplate (DOZ-12, KP-17) i puni povrat (UPL-07, KP-18) dodani su kao zasebni koraci; vidi [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md). Storno uplate za dozvolu (UPL-06, UPL-08) i dalje ne postoji.
- **Opoziv u portalu.** Ribolovac dobija [obavještenje](Portal_ribolovca.md#obavještenja) koje otvara opozvanu dozvolu i razlog opoziva.
- **Provjeravaju službenici udruženja.** Ribočuvar u dodijeljenim područjima dodan je 15.12.2026., zajedno s QR-om na dokumentu dozvole; vidi [Dokument dozvole i provjera na terenu](Dokument_dozvole_i_provjera_na_terenu.md). Ribolovac za vlastite dozvole, offline paket i ograničenje ručnog unosa broja (API-02) i dalje dolaze kasnije. Službenik i inače vidi sve dozvole svog udruženja, pa za njega ograničenje nije uvedeno.
- **Bez fotografije.** Fotografija nosioca još ne postoji. Web traži da službenik uporedi ime i datum rođenja s ličnim dokumentom.
- **Ime nosioca je ime pri izdavanju.** Detalji pokazuju i sadašnje ime iz evidencije kada se razlikuje.
- **Provjera nije kontrola.** Provjera se ne evidentira. Ribočuvar kontrolu čuva zasebno; vidi [Zapis kontrole](Zapis_kontrole.md).
- **Autor i vrijeme su na zapisu.** Opoziv se ne upisuje u administrativni audit.

## Model i granice modula

```mermaid
erDiagram
    PERMIT_REQUEST ||--o| PERMIT : izdata
    ROLE_ASSIGNMENT ||--o{ PERMIT : "izdao, opozvao"
    PRODUCT_VERSION ||--o{ PERMIT : verzija
    PRODUCT_VERSION }o--o{ FISHING_AREA : obuhvat
    ORGANIZATION ||--o{ FISHING_BAN : objavio
```

- `Permit` dobija vezu `revokedBy` na dodjelu uloge, trenutak i razlog opoziva, metodu `revoke` i izvođenje stanja za trenutak (`stateAt`).
- Novi servis `IssuedPermits` u modulu `permits` daje listu, detalje, područja, provjeru i opoziv.
- Zabrane čita preko postojećeg `rules :: api` (`FishingBans`). Nema novih zavisnosti među modulima.
- Veze su JPA relacije sa stranim ključevima. Nema kolone `code` ni skalarnih referenci u entitetima.

## Baza i RLS

Migracija V014 mijenja `permits.permit`:

- **Kolone.** `revoked_at`, `revoked_by_id` sa stranim ključem na dodjelu uloge i `revocation_reason` do 1000 znakova, koji nije prazan.
  - Sve tri su popunjene ili nijedna.
  - Opoziv je između izdavanja i kraja dozvole.
- **Preklapanje.** Ograničenje isključenja iz V013 sada važi samo za neopozvane dozvole. Nova dozvola počinje najranije pri izdavanju, pa se ne preklapa s vremenom u kojem je opozvana važila.
- **Okidač.** Jedina izmjena dozvole je jednokratan opoziv:
  - sadržaj dozvole ostaje isti;
  - trenutak je sadašnji, uz minut tolerancije;
  - autor je administrator udruženja izdavaoca;
  - za runtime račun autor je dodjela iz vlastitog operativnog konteksta.
  Ostalo odbija, i za vlasnika šeme. Upis nove dozvole i dalje traži neopozvanu dozvolu.
- **Prava.** Runtime račun smije mijenjati samo tri kolone opoziva. Dozvole i dalje ne briše.
- **RLS.** Nova politika `permit_revoke` dopušta izmjenu samo administratoru udruženja izdavaoca, u vlastito ime. Izmjena koju pokuša operater ili administrator drugog udruženja ne pogađa nijedan red.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`/api/v1/permits` sadrži:

- `GET /` za dozvole udruženja, 50 po stranici, od posljednje izdate:
  - pretraga s cifrom traži početak broja, a ostala pretraga ime i prezime osobe;
  - filter `state` prima `UPCOMING`, `VALID`, `EXPIRED` ili `REVOKED`;
- `GET /areas` za područja kojima udruženje upravlja ili je upravljalo;
- `GET /check?number=&areaId=&at=` za provjeru; `areaId` i `at` su opcioni;
- `GET /{id}` za detalje s izdavaocem, opozivom i uslovima korištenja;
- `POST /{id}/revocation` s razlogom, za opoziv.

U `/api/v1/permit-requests` izdata dozvola u detaljima zahtjeva dobija autora, trenutak i razlog opoziva, a stavka liste dobija `permitRevoked`.

Odgovori za greške:

- Neispravan ili izostavljen broj, nepoznato stanje u filteru i prazan razlog daju 400.
- Radnja bez uloge službenika udruženja, opoziv koji pokuša operater i upis bez CSRF tokena daju 403.
- Dozvola ili područje drugog udruženja daju 404, isto kao nepostojeći zapis.
- Već opozvana i istekla dozvola, kao i istovremena izmjena, daju 409.

Svi odgovori imaju `Cache-Control: no-store`. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Web ima karticu „Izdate dozvole” za administratora i operatera udruženja.

- Lista se pretražuje po broju ili imenu i stanju. Prikazuje broj, nosioca, dozvolu s periodom i stanje, a opozvana dozvola ima oznaku na rubu reda.
- „Provjeri dozvolu” otvara obrazac s brojem, područjem i vremenom ribolova. Rezultat ističe presudu i poruku, pa navodi dokument, nosioca, obuhvat, zabrane i vrijeme podataka. Važenje na izabranom području je zeleno, aktivna dozvola bez izabranog područja žuta, a ostalo crveno.
- Detalji dozvole nude provjeru te dozvole, a administratoru i opoziv dok dozvola nije istekla ili opozvana. Operateru web navodi da dozvolu opoziva administrator.
- Kartica „Zahtjevi za dozvole” uz izdatu dozvolu prikazuje opoziv i upućuje na novu karticu.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Storno uplate za dozvolu (UPL-06, UPL-08). Zamjena dozvole i puni povrat uvedeni su naknadno; vidi [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md).
- Provjera koju radi ribolovac za vlastite dozvole, offline paket i sinhronizacija opoziva (DOZ-11, SIN-04). Online provjera ribočuvara i dokument dozvole s QR-om uvedeni su naknadno; vidi [Dokument dozvole i provjera na terenu](Dokument_dozvole_i_provjera_na_terenu.md).
- Ograničenje ručnog unosa broja protiv masovnog pretraživanja (API-02).
- Fotografija nosioca (PRO-01, DOZ-13).
- Evidencija kontrola i opoziva u administrativnom auditu.
- Pregled dozvola pri stornu ili povratu članarine i pri suspenziji članstva (UPL-08, CLA-05).

## Provjera

Lokalno, 14.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 82, od toga 3 za opoziv i provjeru |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 53, od toga 2 nova za opoziv i provjeru, na PostgreSQL-u 15 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Testovi bez PostgreSQL-a pokrivaju:

- provjeru važeće, buduće i istekle dozvole, područje izvan obuhvata, provjeru bez područja i zabranu na području;
- opoziv: odbijenog operatera, prazan razlog, drugo udruženje, ponovljen opoziv, opoziv buduće dozvole i odbijen opoziv istekle;
- provjeru opozvane dozvole i ranijeg trenutka uz napomenu o kasnijem opozivu;
- opoziv vidljiv uz zahtjev i novu dozvolu istog proizvoda poslije opoziva;
- listu s pretragom i filterom stanja, područja i izolaciju udruženja i ribočuvara;
- HTTP sloj s CSRF-om i odgovorima 400, 403, 404 i 409.

PostgreSQL testovi rade runtime računom. Pokrivaju:

- provjeru kroz RLS sa zabranom izdavaoca i izolaciju drugog udruženja i ribočuvara;
- dva istovremena opoziva, od kojih uspije jedan;
- novu dozvolu za isti dan poslije opoziva;
- RLS: izmjena koju pokuša operater ili administrator drugog udruženja ne pogađa nijedan red;
- okidač i ograničenja: opoziv u tuđe ime, opoziv unazad, izmjenu sadržaja, brisanje, ponovljen opoziv i nepotpun opoziv.

Browser scenarij pokriva:

- provjeru po broju na području dozvole, izvan obuhvata, bez područja i za kasniji dan;
- zabranu na području i opoziv uz potvrdu i razlog;
- provjeru opozvane dozvole i filter stanja;
- operatera bez radnje opoziva i opoziv vidljiv uz zahtjev;
- mobilnu širinu.

Tok kroz stvarni Keycloak i pokrenut backend nije provjeren ručno. GitHub Actions za ovu izmjenu još nije pokrenut; CI koristi PostgreSQL 17.5.
