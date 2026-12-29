# Evidencija članarine

Implementirano 10.12.2026. Ovo je treći dio cjeline „Osobe i članstvo”: obaveza članarine za odobreno članstvo, evidencija uplate, storno pogrešno unesene uplate, oslobađanje od plaćanja i zatvaranje obaveze. Time se prvi put može utvrditi aktivno članstvo iz poglavlja 2 specifikacije. Kategorije, cjenovnik i stanja članstva opisani su u dokumentu [Članstvo, kategorije i cjenovnik](Clanstvo.md). Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

## Obaveza članarine

Od 25.12.2026. ribolovac provjerava vlastite obaveze kroz [Moja članstva](Portal_ribolovca.md#moja-clanstva). Za neizmirenu članarinu vidi rok i kontakt udruženja. Uputstvo za plaćanje dozvole odnosi se samo na dozvole. Uplatu i dalje evidentira službenik.

1. Odobravanje zahtjeva za članstvo otvara obavezu članarine u istoj transakciji, pa ne postoji odobreno članstvo bez obaveze (CLA-02).
2. Iznos obaveze je cijena pod kojom je zahtjev unesen. Kasnija promjena cjenovnika ga ne mijenja (CLA-03).
3. Rok plaćanja je kasniji od dva datuma: prvog dana perioda i dana odobravanja po vremenu Europe/Sarajevo.
4. Stanje se ne upisuje ručno, nego se izvodi (UPL-01):

| Stanje | Kada |
| --- | --- |
| Neizmirena | Nema važeće uplate niti odluke administratora |
| Izmirena | Postoji uplata koja nije stornirana |
| Oslobođen plaćanja | Administrator je oslobodio člana plaćanja |
| Zatvorena | Administrator je zatvorio obavezu jer se uplata više ne očekuje |

5. Uz neizmirenu obavezu poslije roka piše da je rok prošao. Zatvorena obaveza se ne prikazuje kao dug.
6. Članstvo je aktivno na dan kada je odobreno (nije suspendovano), period obuhvata taj dan, a članarina je izmirena ili je član oslobođen plaćanja. To je definicija aktivnog člana iz poglavlja 2 i KP-07. Aktivnost se izračunava, ne čuva.

Suspendovano ili prekinuto članstvo zadržava svoju obavezu. Uplata se i tada može evidentirati, jer je novac možda stvarno primljen; članstvo zbog nje ne postaje aktivno.

## Uplata

1. Administrator ili operater udruženja evidentira stvarno primljenu gotovinu ili bankovni prenos koji se vidi na izvodu (UPL-02). Zapis čuva način plaćanja, iznos, datum naplate, broj blagajničke potvrde ili referencu transakcije, napomenu, autora i vrijeme unosa.
2. Prima se samo puna uplata, u iznosu obaveze (UPL-03, ODL-04). Za manji ili veći iznos uplata se odbija s porukom da djelimične uplate još nisu podržane.
3. Datum naplate ne može biti poslije današnjeg dana po vremenu Europe/Sarajevo.
4. Obaveza može imati samo jednu važeću uplatu. Dvije istovremene uplate iste obaveze završavaju jednom uplatom (UPL-04).
5. Broj blagajničke potvrde je jedinstven u udruženju i kalendarskoj godini naplate. Referenca bankovnog prenosa je jedinstvena u udruženju. Poređenje ne razlikuje velika i mala slova, a suvišni razmaci se uklanjaju. Stornirana uplata oslobađa svoj broj ili referencu.
6. Svako slanje obrasca nosi ključ operacije (`Idempotency-Key`). Ponovljeno slanje s istim ključem i istim podacima vraća već evidentiranu uplatu i ne pravi novu. Isti ključ s drugim podacima se odbija (UPL-04). Web pravi novi ključ pri svakom otvaranju obrasca i zadržava ga kada se isti obrazac šalje ponovo, na primjer poslije prekida veze.

## Storno, oslobađanje i zatvaranje

Sve tri radnje odobrava samo administrator udruženja, uz obavezan razlog. Nijedna se ne može poništiti.

- **Storno** ispravlja pogrešno unesenu uplatu (UPL-06). Uplata se ne mijenja i ne briše: uz nju se bilježe vrijeme, autor i razlog storna. Obaveza ponovo postaje neizmirena, pa se može unijeti ispravna uplata.
- **Oslobađanje od plaćanja** moguće je samo za članstvo kategorije koju je administrator unaprijed označio da dopušta oslobađanje (CLA-02). Oslobođen član se smatra aktivnim kao da je platio.
- **Zatvaranje** znači da se naplata više ne očekuje, na primjer kada je članstvo prekinuto prije uplate (UPL-01). Zatvorena obaveza ne čini članstvo aktivnim.

Oslobađanje i zatvaranje nisu dozvoljeni dok postoji važeća uplata. Pogrešno unesena uplata se prvo stornira.

Oznaku kategorije administrator zadaje pri unosu kategorije i može je kasnije promijeniti. Ukidanje oznake ne mijenja ranije odobrena oslobađanja. Promjena se bilježi u historiji kategorije.

<a id="odluke"></a>

## Odluke i pojednostavljenja

Sljedeće odluke su donesene bez posebne potvrde i lako se mijenjaju prije nastavka:

- **Obaveza pripada modulu `billing`.** Specifikacija uplate i ispravke stavlja u cjelinu „Uplate”, a od migracije V013 isti registar obaveza i uplata služi i zahtjevima za dozvole (UPL-01); vidi [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md). Članstvo samo objavljuje da je zahtjev odobren.
- **Rok plaćanja** je prvi dan perioda ili dan odobravanja, ako je kasniji. Udruženje još ne zadaje poseban rok.
- **Samo puna uplata.** Neraspoređena uplata s razlogom odstupanja i njeno razrješenje (UPL-03) dolaze kasnije. Do tada se odstupajući iznos ne evidentira.
- **Jedinstvenost bankovne reference** važi unutar udruženja, jer sistem još ne vodi račune primaoca. Kada računi postoje, granica postaje račun (UPL-04).
- **Storno je zapis na samoj uplati**, a ne zaseban korektivni zapis s iznosom. Pokriva storno cijele pogrešno unesene uplate, što je jedini slučaj kada postoji samo puna uplata.
- **Oslobađanje i zatvaranje su konačni.** Greška se ne ispravlja poništavanjem odluke; za to bi trebao novi tok s odobrenjem.
- **Ključ operacije** traži se samo za uplatu. Ostale radnje nose verziju zapisa, pa ponovljeni zahtjev dobija 409 umjesto dvostrukog upisa.
- **Uplata ne zavisi od stanja članstva.** Primljen novac se evidentira i za suspendovano ili prekinuto članstvo; o njegovoj sudbini odlučuje administrator.

Pojednostavljenja u odnosu na specifikaciju:

- Obaveza nema zasebnu referencu za uplatu (poziv na broj). Uplata se veže na obavezu JPA relacijom.
- Članstva odobrena prije ove verzije dobila su obavezu migracijom: s vremenom prvog odobravanja kao datumom nastanka i rokom izračunatim po istom pravilu.

## Model i granice modula

```mermaid
erDiagram
    ORGANIZATION ||--o{ OBLIGATION : udruzenje
    MEMBERSHIP ||--o| OBLIGATION : clanstvo
    ROLE_ASSIGNMENT ||--o{ OBLIGATION : odlucio
    OBLIGATION ||--o{ PAYMENT : uplate
    ORGANIZATION ||--o{ PAYMENT : udruzenje
    ROLE_ASSIGNMENT ||--o{ PAYMENT : unio
    ROLE_ASSIGNMENT ||--o{ PAYMENT : stornirao
```

Obaveza i uplata pripadaju modulu `billing`. Zavisi od `access :: api`, `access :: model`, `organizations :: model`, `people :: model`, `membership :: api` i `membership :: model`. Za zahtjeve za dozvole izlaže `billing :: model` (obaveza, uplata i službenik) i, u `billing :: api`, ugovore `PermitCharges` i `MembershipStanding`; `billing` ne zavisi od modula `permits`.

Modul `membership` pri odobravanju zahtjeva objavljuje događaj `MembershipApproved` iz `membership :: api`. `billing` ga prima sinhrono, u transakciji odobravanja, i otvara obavezu. Ako otvaranje ne uspije, ni odobravanje se ne upisuje. `billing` ne mijenja članstvo; oznaku kategorije za oslobađanje mijenja `membership`.

Veze su JPA relacije sa stranim ključevima. Nema kolone `code` ni skalarnih referenci u entitetima. Odluka administratora je enum na obavezi, a autori uplate, storna i odluke su dodjele uloga, pa se vidi i korisnik i uloga u kojoj je radio.

Uplata, storno i odluka prije čitanja zaključavaju obavezu. Zato se istovremena uplata i oslobađanje iste obaveze odlučuju jedno za drugim.

## Baza i RLS

Migracija V010 dodaje oznaku `exemption_allowed` kategoriji članstva i tabele `billing.obligation` i `billing.payment`. Članstvima koja su već odobrena, suspendovana ili prekinuta dodaje obavezu. Migracija V013 obavezi dodaje vrstu (članarina ili dozvola) i osobu; pravila za obavezu i uplatu dozvole su u dokumentu [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md#baza-i-rls).

- Službenik udruženja čita obaveze i uplate samo svog udruženja. Bez provjerenog identiteta i operativnog konteksta nije vidljiv nijedan red. Administrator sistema, ribočuvar i administrativni kontekst ne vide ništa.
- Okidač pri upisu obaveze provjerava da članstvo pripada istom udruženju, da je odobreno i da je iznos upravo cijena članstva. Obaveza počinje bez odluke.
- Uplatu upisuje službenik u svoje ime. Okidač zaključava obavezu, pa uplata čeka odluku koja je u toku i obrnuto. Okidač zatim provjerava isto udruženje, puni iznos, obavezu bez odluke i datum naplate koji nije u budućnosti.
- Jedinstveni indeksi dopuštaju samo jednu važeću uplatu po obavezi i čuvaju jedinstvenost potvrde, reference i ključa operacije i kada bi aplikacijska provjera bila zaobiđena.
- Runtime račun smije promijeniti samo odluku na obavezi i storno na uplati, i to jednom, kao administrator udruženja u svoje ime. Oslobađanje traži kategoriju s oznakom, a nijedna odluka nije moguća dok postoji važeća uplata.
- Runtime račun ne može brisati ove zapise niti mijenjati iznos, datum ili referencu uplate.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

## API i web

`/api/v1/obligations` sadrži:

- `GET /` za pretragu po imenu i prezimenu, stanju i članstvu;
- `GET /{id}` s uplatama i odlukom;
- `POST /{id}/payments` za uplatu, sa zaglavljem `Idempotency-Key`: 201 za novu uplatu, 200 za ponovljeno slanje;
- `POST /{id}/payments/{paymentId}/reversal` za storno;
- `POST /{id}/exemption` i `POST /{id}/closure` za odluku administratora.

Ove rute i kartica 
U `/api/v1/membership-categories` dodani su polje `exemptionAllowed` i `PUT /{id}/exemption` za promjenu oznake.

Iznosi se razmjenjuju kao tekst s decimalnom tačkom, a datumi kao kalendarski datumi. Izmirena ili odlučena obaveza, zauzeta potvrda ili referenca, ključ operacije upotrijebljen za drugu uplatu i zastarjela verzija daju 409. Radnja rezervisana za administratora daje 403. Tuđa obaveza ili uplata daju 404, isto kao nepostojeći zapis. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

Web ima karticu „Članarine” za administratora i operatera udruženja. Lista prvo prikazuje neizmirene članarine, a pretražuje se po imenu i stanju. Uz članarinu se vide iznos, rok, članstvo, uplate sa stornima i odluka administratora. Obrazac uplate nudi iznos obaveze i današnji datum. Kartica „Članstvo” uz odobreno članstvo prikazuje stanje članarine i vodi na njenu evidenciju. U pregledu „Kategorije i cjenovnik” administrator dopušta ili ukida oslobađanje za kategoriju.

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Neraspoređena uplata s pogrešnim iznosom i njeno razrješenje (UPL-03).
- Povrat članarine (UPL-07) i korektivni zapis s iznosom (UPL-06). Od V015 postoji puni povrat uplate za dozvolu; vidi [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md#povrat).
- Računi primaoca, instrukcije za uplatu i poziv na broj.
- Lista plaćenih, a neizdatih dozvola (UPL-05) i prikaz dozvola koje zavise od članarine pri njenom stornu (UPL-08). Obaveza dozvole postoji od V013; vidi [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md).
- Izvoz i izvještaj o naplati (UPL-09) i broj aktivnih članova.
- Poništavanje oslobađanja ili zatvaranja.

## Provjera

Lokalno, 10.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 67, od toga 4 za članarinu |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 39, od toga 4 za članarinu, na PostgreSQL-u 15.1 |
| Migracija V010 nad postojećim članstvima | Prošlo: obaveze za odobreno, suspendovano i prekinuto članstvo, bez obaveze za zahtjev |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |

Testovi bez PostgreSQL-a pokrivaju otvaranje obaveze pri odobravanju, zadržani iznos i rok, provjere uplate, ponovljeni ključ operacije, jedinstvenost potvrde i reference, storno, oslobađanje i zatvaranje po ulozi, filtere liste, izolaciju udruženja te HTTP sloj s CSRF-om i zaglavljem `Idempotency-Key`.

PostgreSQL testovi rade runtime računom. Pokrivaju tok kroz servise, izolaciju dva udruženja, RLS za obje tabele, okidače i ograničenja u bazi te tri istovremena slučaja: dvije uplate s različitim ključevima, isti ključ poslan dvaput i uplatu naspram oslobađanja. U svakom slučaju ostaje jedan ishod.

Browser scenarij pokriva uplatu čiji se odgovor izgubio pa je ponovo poslana s istim ključem, storno, označavanje kategorije, oslobađanje, uplatu koju unosi operater, ono što operater ne smije te mobilnu širinu.

Tok kroz stvarni Keycloak i pokrenut backend nije provjeren ručno. GitHub Actions za ovu izmjenu još nije pokrenut; CI koristi PostgreSQL 17.5.
