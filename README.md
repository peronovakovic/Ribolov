# Ribolov

Informacioni sistem za upravljanje sportskim ribolovom Republike Srpske.

Postavljena je početna arhitektura projekta: modularni Java backend, Vue web aplikacija, Android aplikacija i lokalna infrastruktura. Implementirani su JPA model i administracija organizacija, korisnika i dodjela uloga, uz provjeru svježe prijave, audit i PostgreSQL RLS. Novi korisnici preuzimaju uloge kroz jednokratne pozive s potvrđenom adresom e-pošte. Administrator sistema evidentira ribolovna područja i nadležnost udruženja nad njima, a administrator udruženja dodjeljuje područja svojim ribočuvarima. Administrator i operateri udruženja vode evidenciju osoba, s ličnom provjerom identiteta i upozorenjem na moguće duplikate, a osobu jednokratnim pozivom pozivaju da poveže vlastiti korisnički nalog, što osoba potvrđuje kodom poslanim e-poštom. Administrator udruženja uređuje kategorije članstva i cjenovnik, a administrator i operateri vode članstva: zahtjev, odobravanje ili odbijanje, suspenziju i prekid, bez preklapanja perioda u istom udruženju. Odobravanje članstva otvara obavezu članarine; službenici evidentiraju punu uplatu gotovinom ili bankovnim prenosom, a administrator udruženja stornira pogrešnu uplatu, oslobađa plaćanja članove označene kategorije ili zatvara obavezu. Administrator udruženja vodi katalog dozvola: priprema i objavljuje verzije proizvoda s cijenom, trajanjem, periodom ponude i područjima u nadležnosti udruženja, a operateri vide objavljenu ponudu. Administrator udruženja objavljuje i ukida potpune zabrane ribolova na područjima kojima udruženje upravlja, a operateri ih vide. Administrator i operateri udruženja unose zahtjeve za dozvole za osobe iz evidencije. Prije unosa sistem izračuna period i cijenu i provjeri nadležnost, zabrane, članstvo i postojeće dozvole, a odobravanje traži provjeren identitet. Odobren zahtjev otvara obavezu plaćanja. Poslije pune uplate, a besplatna dozvola odmah, izdaje se dozvola s jedinstvenim brojem. Administrator udruženja opoziva izdatu dozvolu uz razlog, a administrator i operateri provjeravaju dozvolu po broju za izabrano područje i vrijeme, uz stanje dokumenta, obuhvat i zabrane. Kada se ime nosioca ispravi i identitet ponovo provjeri, administrator zamjenjuje dozvolu novom, s novim brojem, na istu uplatu. Administrator vodi i puni povrat uplate za dozvolu: zahtjev, odluku uz opoziv dozvole i evidenciju isplate, poslije koje se obaveza zatvara, a zahtjev bez dozvole zatvara bez izdavanja. Ribolovac može sam otvoriti profil, sa stranice udruženja poslati zahtjev za dozvolu i pratiti ga, uz uputstvo za uplatu; neplaćen odobren zahtjev ističe automatski. Ribolovac može zatražiti članstvo, provjeriti članarinu i štampati člansku karticu. Dozvolu i člansku karticu može [preuzeti kao PDF](docs/Portal_ribolovca.md#preuzimanje-pdf) i pokazati na telefonu bez interneta. Zvonce u privatnom profilu vodi do odluka o zahtjevima, uplata i izdatih, isteklih ili opozvanih dozvola. Ribolovac u portalu vidi svoje dozvole i pokazuje QR kod ribočuvaru, koji ga provjerava telefonom na svom području. Ribočuvar poslije provjere, ili kada dozvola nije predočena, čuva kontrolu s nalazom, koja se kasnije samo dopunjuje; administrator udruženja vidi sve kontrole udruženja. Terenska aplikacija s radom bez mreže tek slijedi.

## Struktura

| Direktorij | Namjena |
| --- | --- |
| `backend/` | Java 21, Spring Boot 4.1, Spring Modulith, JPA/Hibernate, sigurnost i Flyway migracije |
| `frontend/` | Vue 3, TypeScript i Vite; web sesija i administrativni ekrani |
| `mobile/android/` | Kotlin, Compose, početak offline pravila i Gradle wrapper |
| `infra/` | PostgreSQL/PostGIS i Keycloak za lokalni razvoj |
| `docs/` | Specifikacija, arhitektura, odluke i OpenAPI ugovor |

## Pokretanje

Potrebni su JDK 21, Maven 3.9+, Node.js 22 LTS i Docker Desktop s Compose dodatkom. Za Android su potrebni JDK 17, Android SDK 35 i pristup Google/Maven repozitorijima.

Za pokretanje svih lokalnih servisa iz PowerShella u korijenu projekta:

```powershell
.\scripts\Start-Local.ps1
```

Skripta pokreće Compose infrastrukturu, usklađuje adrese lokalnog Keycloak web klijenta, podiže backend i web u pozadini i čeka njihove provjere dostupnosti. Koristi web port **5174**, backend **8081** i PostgreSQL **5433**. Logovi su u `.cache/local-runtime`. Docker Desktop mora biti pokrenut i dostupan iz tog terminala.

Za ručno pokretanje, iz korijena projekta u PowerShellu:

```powershell
Copy-Item .env.example .env
docker compose --env-file .env -f infra/compose.yml up -d
mvn -pl backend spring-boot:run
```

Ako `.env` već postoji, zadrži njegov sadržaj. Backend automatski čita taj lokalni fajl. U drugom terminalu:

```powershell
npm --prefix frontend ci
npm --prefix frontend run dev
```

Otvori **http://localhost:5174**. Keycloak je na **http://localhost:8180**. Za prvi test prijave u Keycloak administraciji odaberi realm `ribolov`, kreiraj testnog korisnika i postavi lozinku. Administratorsko ime je `admin`, a lozinka vrijednost `KEYCLOAK_ADMIN_PASSWORD` iz lokalnog `.env`.

Za početnog administratora koristi [upute za prvi administratorski nalog](docs/Razvoj.md#prvi-administrator). Prijava traži samo lozinku, bez drugog faktora. Prijava prikazuje identitet i postojeća važeća ovlaštenja korisnika; sama po sebi ne dodjeljuje poslovne uloge. Novi nalog dobija prazan pregled dok ne postoje odobrene dodjele u bazi. Web sesija ostaje na backendu. Postavke iz `.env.example` služe isključivo lokalnom razvoju.

Detaljne upute, adrese servisa i način testiranja nalaze se u [razvojnom vodiču](docs/Razvoj.md).

## Provjere

```powershell
mvn verify
npm --prefix frontend run build
Push-Location mobile/android
.\gradlew.bat testDebugUnitTest assembleDebug
Pop-Location
```

PostgreSQL integracijski test pokreće se zasebnim profilom `postgres-it`, prema [uputama](docs/Razvoj.md#postgresql-integracijski-test). GitHub Actions konfiguracija provjerava backend, migracije, web i Android nakon slanja izmjena na GitHub.

## Dokumentacija

- [Izvorni funkcionalni koncept](docs/RibolovniSistemRS.docx)
- [Detaljna specifikacija prve operativne verzije](docs/Specifikacija_prve_operativne_verzije.md)
- [Arhitektura i granice modula](docs/Arhitektura.md)
- [Razvoj i provjere](docs/Razvoj.md)
- [Početne arhitektonske odluke](docs/adr/0001-pocetna-arhitektura.md)
- [JPA relacije bez poslovnih šifara](docs/adr/0002-jpa-relacije-bez-poslovnih-sifara.md)
- [Organizacije i pristup: implementirano i naredni koraci](docs/Organizacije_i_pristup.md)
- [Pozivi, e-pošta i provjera prijave](docs/Pozivi_i_prijava.md)
- [Područja, nadležnost i teritorijalna ovlaštenja ribočuvara](docs/Teritorijalna_ovlastenja.md)
- [Evidencija osoba i povezivanje naloga](docs/Osobe.md)
- [Članstvo, kategorije i cjenovnik](docs/Clanstvo.md)
- [Evidencija članarine](docs/Clanarina.md)
- [Katalog dozvola](docs/Katalog_dozvola.md)
- [Zabrane ribolova](docs/Zabrane_ribolova.md)
- [Zahtjevi za dozvole i izdavanje](docs/Zahtjevi_za_dozvole.md)
- [Opoziv i provjera dozvola](docs/Opoziv_i_provjera_dozvola.md)
- [Zamjena dozvole i povrat](docs/Zamjena_dozvole_i_povrat.md)
- [Dokument dozvole i provjera na terenu](docs/Dokument_dozvole_i_provjera_na_terenu.md)
- [Vode, reviri i dozvole bez prijave](docs/Portal_ribolovca.md#javne-vode)
- [Trodnevna prognoza i vodostaji na mjernim stanicama](docs/Portal_ribolovca.md#vrijeme-i-vodostaj)
- [Omiljene vode na početnoj stranici ribolovca](docs/Portal_ribolovca.md#omiljene-vode)
- [Obavještenja o zabranama na omiljenim vodama](docs/Portal_ribolovca.md#obavjestenja-zabrane)
- [Privatni dnevnik ulova, fotografije i lična statistika](docs/Portal_ribolovca.md#dnevnik-ulova)
- [Dobrovoljna rang-lista ulova po vrsti, mjesecu, težini i dužini](docs/Portal_ribolovca.md#rang-lista)
- [Ribolovački kalendar, najave udruženja i podsjetnici](docs/Portal_ribolovca.md#ribolovacki-kalendar)
- [Portal ribolovca](docs/Portal_ribolovca.md)
- [Obavještenja e-poštom za članstvo, uplate i dozvole](docs/Portal_ribolovca.md#e-posta)
- [Zapis kontrole](docs/Zapis_kontrole.md)
- [Administracija i web stranica udruženja](docs/Web_stranica_udruzenja.md)
- [Lični profil](docs/Licni_profil.md)
- [Postovi](docs/Postovi.md)
- [OpenAPI ugovor](docs/api/openapi.yaml)

Online provjera ribočuvara telefonom, zapis kontrole i portal u kojem ribolovac pokazuje svoju dozvolu postoje od 15.12.2026. Slijede terenska aplikacija s radom bez mreže, a od finansijskih ispravki storno uplate za dozvolu i preraspodjela uplate. Detaljan implementirani opseg i preostali posao opisani su u dokumentima o organizacijama i pristupu, teritorijalnim ovlaštenjima, evidenciji osoba, članstvu, članarini, katalogu dozvola, zabranama ribolova, zahtjevima za dozvole, opozivu i provjeri dozvola, zamjeni dozvole i povratu, dokumentu dozvole i provjeri na terenu, portalu ribolovca te zapisu kontrole.
