# Zabrane ribolova

Implementirano 10.12.2026. Ovo je prvi dio cjeline „Područja i pravila”: potpune zabrane ribolova koje udruženje objavljuje za područja kojima upravlja (POD-06). Od zahtjeva za dozvole zabrana blokira unos, odobravanje i izdavanje dozvole čiji obuhvat i period pogađa; vidi [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md). Prikaz pri kontroli dolazi s provjerom dozvole, preko istog ugovora `FishingBans`. Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Zabrana

1. Zabrana ima područje, početak, kraj ili oznaku „do daljnjeg”, razlog i autora (POD-06). Odnosi se na cijelo područje.
2. Zabranu objavljuje administrator udruženja koje upravlja područjem na prvi dan zabrane.
3. Web unosi kalendarske dane po vremenu Europe/Sarajevo:
   - Bez prvog dana, ili s današnjim danom, zabrana počinje u trenutku objave. Kasniji prvi dan počinje u ponoć tog dana.
   - Posljednji dan je uključen; zabrana se čuva do ponoći sljedećeg dana. Bez posljednjeg dana zabrana važi do daljnjeg.
   - Prvi dan ne može biti prije današnjeg, a posljednji ne može biti prije prvog.
4. Razlog je obavezan, do 1000 znakova. U njega ide i oznaka odluke kada postoji.
5. Prije objave web prikazuje šta se objavljuje i šta je posljedica, a administrator to potvrđuje (UI-03).
6. Objavljena zabrana se ne mijenja. Pogrešna zabrana se ukida, a ispravna objavljuje kao nova.

## Dejstvo i nadležnost

1. Zabrana djeluje samo dok udruženje bez prekida upravlja područjem od njenog početka. Uzastopni periodi nadležnosti računaju se kao jedan.
2. Kada nadležnost pređe na drugo udruženje, zabrane prethodnog udruženja prestaju u tom trenutku. Novo udruženje objavljuje svoje zabrane od dana kada preuzima područje. Tako u području u svakom trenutku važe samo zabrane udruženja koje njime upravlja.
3. Ako je zabrana objavljena do daljnjeg, a nadležnost je ograničena, pregled navodi dan do kojeg zabrana djeluje.
4. Zabrane se smiju preklapati. Svaka ima svoj razlog i ukida se zasebno.

## Ukidanje

1. Administrator udruženja ukida zabranu koja važi ili je zakazana. Razlog je obavezan, a web prije ukidanja traži potvrdu.
2. Ukidanje važi odmah i događa se jednom. Zakazana zabrana ukinuta prije početka je povučena i nikad ne važi.
3. Zabrana koja je istekla ili je već ukinuta ne može se ukinuti.
4. Ukidanje nosi verziju iz posljednjeg pregleda, pa zastarjeli pregled ne ukida zabranu. Istovremena ukidanja iste zabrane odlučuju se jedno za drugim, i uspije samo jedno.

Stanje se izvodi u trenutku pregleda:

| Stanje | Kada |
| --- | --- |
| Zakazana | Počinje kasnije |
| Na snazi | Počela je i još djeluje |
| Istekla | Kraj ili nadležnost udruženja je prošla, ili udruženje ne upravlja područjem kada bi zabrana počela |
| Ukinuta | Ukinuta je dok je djelovala |
| Povučena prije početka | Ukinuta je prije početka |

Lista prikazuje prvo zabrane na snazi, zatim zakazane, pa ostale, svaku grupu od posljednjeg početka. Prikazuje se najviše 500 posljednjih zabrana.

Ko šta smije:

| Radnja | Administrator udruženja | Operater udruženja |
| --- | --- | --- |
| Pregled zabrana udruženja | Da | Da |
| Objava i ukidanje | Da | Ne |

Administrator sistema, ribočuvar i analitičari zasad ne vide zabrane. Ribočuvar će ih dobiti uz provjeru dozvole i terenski paket.

<a id="odluke"></a>

## Odluke i pojednostavljenja

Sljedeće odluke su donesene bez posebne potvrde i lako se mijenjaju prije nastavka:

- **Prostor zabrane je jedno cijelo područje.** Reviri i dijelovi područja još ne postoje. Za više područja objavljuje se više zabrana.
- **Zabranu objavljuje udruženje koje upravlja područjem.** Savez i ministarstvo ne objavljuju zabrane. Odluka nadležnog organa unosi se kao razlog.
- **Zabrana djeluje samo uz nadležnost.** Prenos područja ne prenosi zabrane; novo udruženje ih objavljuje samo.
- **Početak danas znači odmah.** Zabrana koja počinje danas ne vraća se na ponoć, jer ne smije djelovati prije objave.
- **Nema retroaktivne zabrane.** Početak nije prije objave, a ukidanje važi od trenutka ukidanja.
- **Kraj se ne pomjera.** Produženje je nova zabrana, a skraćenje je ukidanje.
- **Preklapanja su dozvoljena.**
- **Autor i vrijeme su na zapisu.** Vidi se ko je zabranu objavio i ukinuo, kada i s kojim razlogom. Zabrane ne upisuju događaje u administrativni audit.

## Model i granice modula

```mermaid
erDiagram
    FISHING_AREA ||--o{ FISHING_BAN : prostor
    ORGANIZATION ||--o{ FISHING_BAN : izdavalac
    ROLE_ASSIGNMENT ||--o{ FISHING_BAN : objavio
    ROLE_ASSIGNMENT ||--o{ FISHING_BAN : ukinuo
```

Zabrana pripada novom modulu `rules` („Pravila i zabrane”), u kojem će biti i verzije pravila (POD-04). Zavisi od `access :: api`, `access :: model`, `organizations :: model` i `waters :: model`. Područja i nadležnost samo čita.

Zabrana nije u modulu `waters`, jer joj treba JPA veza na dodjelu uloge autora. `access` već zavisi od `waters`, pa bi zavisnost `waters` → `access` napravila ciklus.

Veze su JPA relacije sa stranim ključevima. Nema kolone `code` ni skalarnih referenci u entitetima. Stanje je enum i ne čuva se, nego se izvodi.

`rules :: api` izlaže `FishingBans.blocking(područja, od, do)`. Ugovor vraća zabrane koje u tom periodu djeluju u nekom od područja, s periodom ograničenim na nadležnost i s razlogom. Radi samo unutar postojeće transakcije, pa ga zahtjev za dozvolu poziva u svojoj transakciji.

## Baza i RLS

Migracija V012 dodaje šemu `rules` i tabelu `rules.fishing_ban`.

- Službenik udruženja čita zabrane svog udruženja. Bez provjerenog identiteta i operativnog konteksta nije vidljiv nijedan red. Administrator sistema, ribočuvar i administrativni kontekst ne vide ništa.
- Zabranu upisuje samo administrator udruženja, u svoje ime. Okidač odbija i migracijskom računu:
  - zabranu organizacije koja nije udruženje;
  - autora koji nije administrator tog udruženja;
  - početak u prošlosti;
  - područje kojim udruženje ne upravlja na početku zabrane;
  - zabranu koja je već ukinuta.
- Jedina izmjena je ukidanje. Runtime račun ima pravo izmjene samo kolona ukidanja i verzije. Okidač i za migracijski račun traži sljedeće:
  - ukidanje je jednom i sada;
  - ukidanje je prije planiranog kraja;
  - ukida administrator istog udruženja, a runtime račun u svoje ime;
  - ostale kolone su nepromijenjene.
- Ograničenja provjeravaju razlog, kraj poslije početka i potpune podatke ukidanja.
- Runtime račun ne briše zabrane. Područje sa zabranom ne može se obrisati.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a. Ukidanje zaključava red zabrane.

Od migracije V013 okidač izdate dozvole odbija dozvolu u čijem obuhvatu i periodu djeluje zabrana udruženja izdavaoca.

## API i web

`/api/v1/fishing-bans` sadrži:

- `GET /` za zabrane udruženja;
- `GET /areas` za područja koja administrator može izabrati, s periodima nadležnosti;
- `POST /` za objavu zabrane;
- `POST /{id}/lifting` za ukidanje ili povlačenje.

Prvi i posljednji dan razmjenjuju se kao kalendarski datumi. Početak, planirani kraj, kraj dejstva i ukidanje razmjenjuju se kao UTC trenuci.

Odgovori za greške:

- Zastarjela verzija, zabrana koja više ne važi i područje kojim udruženje ne upravlja na prvi dan daju 409.
- Radnja rezervisana za administratora daje 403.
- Tuđa zabrana i područje izvan nadležnosti daju 404, isto kao nepostojeći zapis.
- Neispravan datum ili razlog daju 400.

Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Web ima karticu „Zabrane ribolova” za administratora i operatera udruženja. Tabela prikazuje područje, period, stanje, razlog, autora i ukidanje. Zabrana na snazi je označena. Administrator bira područje iz liste s periodima nadležnosti. Bira početak „odmah” ili od izabranog dana, i kraj „do daljnjeg” ili zaključno s izabranim danom. Potvrđuje objavu poslije pregleda, a zabranu ukida ili povlači uz razlog.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Prikaz zabrane pri kontroli, rezultat „Ribolov je zabranjen na ovoj lokaciji” i terenski paket (PRO-01, OFF-05, KP-19).
- Javni prikaz aktuelnih zabrana (POD-07) i pregled za savez i ministarstvo.
- Verzije pravila i uslova, reviri i dijelovi područja (POD-04, POD-05).
- Obavještavanje ribolovaca s važećim dozvolama i događaji zabrana u administrativnom auditu.

## Provjera

Lokalno, 10.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 75, od toga 4 za zabrane |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 47, od toga 4 za zabrane, na PostgreSQL-u 15.1 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Testovi bez PostgreSQL-a pokrivaju:

- objavu odmah i od izabranog dana, s uključenim posljednjim danom;
- neispravne datume i razlog;
- područje drugog udruženja i nadležnost koja prestaje prije početka;
- dejstvo ograničeno nadležnošću i prenos područja na drugo udruženje;
- ukidanje, povlačenje i zastarjelu verziju;
- izolaciju udruženja, pregled operatera i `FishingBans.blocking`;
- HTTP sloj s CSRF-om.

PostgreSQL testovi rade runtime računom. Pokrivaju tok kroz servise, izolaciju dva udruženja, RLS za čitanje, upis i ukidanje, okidače i ograničenja u bazi i istovremeno ukidanje iste zabrane.

Browser scenarij pokriva:

- odbijenu objavu zbog nadležnosti i ispravku prvog dana;
- zabranu do daljnjeg ograničenu nadležnošću i zabranu koja počinje odmah;
- pregled operatera bez radnji;
- ukidanje, povlačenje i mobilnu širinu.

Tok kroz stvarni Keycloak i pokrenut backend nije provjeren ručno. GitHub Actions za ovu izmjenu još nije pokrenut; CI koristi PostgreSQL 17.5.
