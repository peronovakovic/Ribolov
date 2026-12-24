# Lokalni razvoj

## Preduslovi

- JDK 21 i Maven 3.9+ za backend.
- Node.js 22 LTS (minimalno 20.19) i npm za web.
- Docker Desktop / Docker Compose za PostgreSQL/PostGIS i Keycloak.
- Android Studio, JDK 17 i Android SDK 35 za Android. Gradle wrapper je u repozitoriju; prvo pokretanje preuzima Gradle 8.11.1 i zavisnosti.

U IntelliJ IDEA uvezi korijenski `pom.xml`. Android projekt se otvara iz `mobile/android`. Za web se koristi `frontend/package.json`.

## Pokretanje jednim pozivom

Pokreni Docker Desktop, pa iz korijena projekta izvrši:

```powershell
.\scripts\Start-Local.ps1
```

Skripta kreira `.env` samo ako ne postoji, a postojeće postavke i kredencijale čuva. Očekuje portove web 5174, backend 8081, PostgreSQL 5433 i Keycloak 8180. Podigne infrastrukturu, ažurira redirect/origin adrese klijenta `ribolov-web`, dodaje njegov `basic` scope i primjenjuje lokalnu temu prijave. Postojeće korisnike i lozinke zadržava, a realm prebacuje na prijavu lozinkom bez OTP-a; vidi upute niže.

Backend i web rade u pozadini, uz logove u `.cache/local-runtime`. Backend koristi postojeći izvršni JAR ako je noviji od glavnog izvornog koda i konfiguracije; inače ga prvo izgradi Mavenom. Web zavisnosti ponovo instalira (`npm ci`) kada je `frontend/package-lock.json` noviji od postojeće instalacije, na primjer nakon povlačenja izmjena koje dodaju paket. Skripta ponovo koristi procese koje je već pokrenula i za nove procese provjerava zauzetost portova. Ne dodjeljuje aplikacijske uloge; prvi administrator se postavlja postupkom niže.

Ako terminal nema pristup Docker daemonu (`permission denied`), infrastruktura se ne može pokrenuti iz njega. Pokreni skriptu iz svog lokalnog PowerShell terminala koji ima pristup Docker Desktopu.

## Infrastruktura

Iz korijena, prvi put:

```powershell
Copy-Item .env.example .env
docker compose --env-file .env -f infra/compose.yml up -d
docker compose --env-file .env -f infra/compose.yml ps
```

Postojeći `.env` ne treba prepisivati. Primjer sadrži javne lokalne lozinke; za zajedničko/produkcijsko okruženje koriste se druge tajne i konfiguracija.

| Servis | Adresa |
| --- | --- |
| Web razvojni server | http://localhost:5174 |
| Backend | http://localhost:8081 |
| Keycloak | http://localhost:8180 |
| Mailpit razvojni sandučić | http://localhost:8025; SMTP localhost:1025 |
| PostgreSQL | localhost:5433, baza `ribolov` |

Compose portovi baze i Keycloaka vezani su za lokalni računar. PostgreSQL volume čuva podatke između pokretanja. Init skripta izvršava se samo na praznom volume-u. Promjena lozinke u `.env` ne mijenja već kreirani DB račun; tada lozinke treba uskladiti u bazi.

`POSTGRES_OWNER_PASSWORD` i `MIGRATION_PASSWORD` moraju odgovarati istom lokalnom računu `ribolov_owner`. Runtime račun je `ribolov_app`. Keycloak ima zasebnu bazu `keycloak` i račun `keycloak_owner`.

Keycloak uvozi realm pri prvom pokretanju. Izmjena `realm.json` ne prepisuje postojeći realm. Kasnije promjene primijeni namjenski kroz administraciju ili kontrolisanu migraciju konfiguracije.

Zaustavljanje uz zadržavanje podataka:

```powershell
docker compose --env-file .env -f infra/compose.yml stop
```

## Backend i web

Terminal 1, iz korijena:

```powershell
mvn -pl backend spring-boot:run
```

Spring konfiguracija čita `.env` iz korijena ili roditeljskog direktorija modula. Ne navoditi tajne kroz komandu koja ostaje u shell historiji.

Terminal 2:

```powershell
npm --prefix frontend ci
npm --prefix frontend run dev
```

Web koristi relativne URL-ove. Vite prosljeđuje `/api`, `/oauth2`, `/login` i `/logout` backendu. Nije potreban CORS wildcard. Konfiguracija je obični ESM `vite.config.mjs` i učitava se izvorno preko Vite `--configLoader native`.

Za provjeru prijave:

1. Otvori Keycloak na portu 8180; prijavi se kao `admin` s lokalnom administratorskom lozinkom.
2. Odaberi realm `ribolov`, kreiraj testnog korisnika i postavi mu lozinku.
3. Otvori web na portu 5174 i odaberi „Prijavite se”.
4. Provjeri da se nakon prijave prikazuje identitet korisnika i da odjava završava na početnom ekranu.

Testni korisnik nema poslovna ovlaštenja. Keycloak administratorski nalog nije aplikacijski korisnik. Izmišljeno demo udruženje s nalozima, osobama i dozvolama pravi `infra/demo/seed-demo.sh`; vidi [demo podatke](../infra/vps/README.md#demo-podaci).

Liveness je na `/actuator/health/liveness`, readiness na `/actuator/health/readiness`, a ukupno stanje na `/actuator/health`. Health detalji nisu javni.

## Prvi administrator

Prvo pokreni backend da Flyway primijeni V001–V015. U Keycloaku kreiraj ili odaberi namjenski korisnički nalog unutar realma `ribolov`; provjeri identitet osobe i kopiraj njegov **ID** iz korisničkog pregleda (OIDC `sub`). Keycloak administratorski nalog ne dobija poslovna prava u aplikaciji.

Razvojni realm koristi ugrađeni Keycloak tok `browser`: prijava traži samo lozinku, bez OTP-a. Backend za administrativne upise i prihvatanje poziva za ulogu traži prijavu staru najviše pet minuta, pa portal u zahtjevu za prijavu šalje `max_age=300`. Po potrebi provjeri ID token preko kontrolisane razvojne dijagnostike, bez spremanja tokena u log: `auth_time` mora biti vrijeme prijave.

Ako realm već postoji, `--import-realm` ga preskače. Lokalni realm usklađuje `scripts/Set-LocalLoginTheme.ps1`, koji pokreće i `Start-Local.ps1`. Skripta postavlja Browser flow na `browser`, isključuje radnju **Configure OTP**, uklanja ACR postavke web klijenta i briše postojeća OTP podešavanja korisnika, jer bi ih ugrađeni tok inače i dalje tražio. Korisnici i lozinke ostaju. Raniji tokovi `ribolov-browser`, `ribolov-otp` i srodni ostaju u realmu, ali se ne koriste. Zatim provjeri novu prijavu i obnovu prijave iz aplikacije.

Web klijentu `ribolov-web` među podrazumijevane client scope-ove dodaj i `basic`; on u Keycloaku 26.7 daje `auth_time`. Novi realm dobija ovu postavku iz JSON-a, a postojeći treba ažurirati kroz **Clients → ribolov-web → Client scopes**. Nakon promjene ponovi prijavu. Bez potpisanog `auth_time` backend odbija privilegovane upise i prihvatanje poziva za ulogu, iako je lozinka ispravna.

Za odobreni početni nalog, iz korijena projekta pokreni jednom:

```powershell
$administratorSubject = 'ZAMIJENI-ID-OM-KORISNIKA-IZ-KEYCLOAKA'
docker compose --env-file .env -f infra/compose.yml exec -T postgres psql -U ribolov_owner -d ribolov -v "issuer=http://localhost:8180/realms/ribolov" -v "subject=$administratorSubject" -v "display_name=Administrator sistema" -f /opt/ribolov/bootstrap-admin.sql
```

Issuer mora tačno odgovarati konfigurisanom OIDC issuer-u. Skripta je montirana read-only u PostgreSQL kontejner; nije automatska init skripta. Ako je kontejner kreiran prije dodavanja mount-a, pokreni `docker compose --env-file .env -f infra/compose.yml up -d` da Compose primijeni novu konfiguraciju uz postojeći volume.

Bootstrap u jednoj transakciji povezuje lokalnog korisnika, dodjeljuje `SYSTEM_ADMIN` i zapisuje audit. Odbija ponovno pokretanje ako postoji bilo koja sistemska dodjela. Nema automatskog privilegovanja prvog prijavljenog korisnika ni HTTP rute za dodjelu sistemske uloge.

Nakon prijave SYS može napraviti Ministarstvo → Savez → udruženje i poslati pozive administratorima/analitičarima. ADM poziva operatera ili ribočuvara svog udruženja. Nalog i uloga povezuju se tek prihvatanjem uz potvrđenu e-poštu i svježu prijavu. SYS zatim u kartici „Područja” evidentira područje i nadležnost udruženja, a ADM u istoj kartici, dugmetom „Dodaj ribočuvara”, određuje nadležne ribočuvare svog udruženja (jedno područje može imati više njih). ADM i operater u kartici „Osobe” evidentiraju osobe i potvrđuju njihov identitet, a zatim osobu mogu pozvati da poveže vlastiti nalog. I ta poruka, kao i kod kojim osoba potvrđuje povezivanje, stiže u Mailpit. U kartici „Članstvo” ADM unosi kategorije i cjenovnik, a ADM i operater unose zahtjeve za članstvo i odlučuju o njima; vidi [Članstvo](Clanstvo.md). Odobren zahtjev se pojavljuje u kartici „Članarine”, gdje ADM i operater evidentiraju uplatu, a ADM stornira uplatu, oslobađa plaćanja ili zatvara obavezu; vidi [Evidencija članarine](Clanarina.md). U kartici „Katalog dozvola” ADM priprema i objavljuje proizvode dozvola nad područjima u nadležnosti udruženja, a operater vidi objavljenu ponudu; vidi [Katalog dozvola](Katalog_dozvola.md). U kartici „Zahtjevi za dozvole” ADM i operater unose zahtjev za osobu iz evidencije, odobravaju ga, evidentiraju uplatu i izdaju dozvolu; vidi [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md). U kartici „Izdate dozvole” ADM i operater provjeravaju dozvolu po broju za izabrano područje i vrijeme, a ADM je opoziva uz razlog; vidi [Opoziv i provjera dozvola](Opoziv_i_provjera_dozvola.md). Kada se ime osobe ispravi u kartici „Osobe” i identitet ponovo provjeri, ADM u istoj kartici zamjenjuje dozvolu, a u kartici „Zahtjevi za dozvole” vodi povrat uplate; vidi [Zamjena dozvole i povrat](Zamjena_dozvole_i_povrat.md). Mailpit poruke su na http://localhost:8025. Podesi nove lokalne parametre i postojeći Keycloak realm prema [uputama za pozive](Pozivi_i_prijava.md).

## Automatske provjere

```powershell
mvn verify
npm --prefix frontend run build
Push-Location frontend
npx playwright install chromium
npm run test:ui
Pop-Location
```

Backend testovi provjeravaju svih 13 modula, zabranu nepredviđenih zavisnosti, sesijske/mobilne rute, CSRF i audience tokena. Za ove testove nije potreban Keycloak ili PostgreSQL; koriste testne identitete i H2 uz isključene migracije. H2 nije zamjena za provjeru PostgreSQL migracija.

Browser scenarij koristi kontrolisane API odgovore: provjerava izbor konteksta, kreiranje organizacije, područja i nadležnost, ovlaštenja ribočuvara, evidenciju osoba, povezivanje naloga kodom iz e-pošte, kategorije članstva s cjenovnikom, zahtjeve za članstvo i promjene stanja po ulozi, uplatu članarine ponovljenu s istim ključem operacije, storno i oslobađanje, katalog dozvola s nacrtom, objavom u granicama nadležnosti, novom verzijom i povlačenjem, zabrane ribolova s pregledom prije objave, provjerom nadležnosti, ukidanjem i povlačenjem, zahtjeve za dozvole s izračunom prije unosa, provjerom identiteta prije odobravanja, uplatom ponovljenom s istim ključem, izdavanjem, besplatnom dozvolom, otkazivanjem i odbijanjem, provjeru izdate dozvole po broju, području, vremenu i zabranama i njen opoziv koji radi samo administrator, dodjelu i opoziv uloge, CSRF, konflikt verzije, obnovu zastarjele prijave i širinu mobilnog prikaza. Ne potvrđuje stvarnu OIDC integraciju. Po potrebi se putanja već instaliranog Chromium/Chrome preglednika zadaje kroz PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH.

Web build uključuje TypeScript provjeru. Web CI trenutno koristi Windows runner, kao i početna lokalna provjera. Prije uvođenja drugih build platformi treba provjeriti da lockfile obuhvata njihove opcionalne native pakete za Vite/Rolldown; početni lockfile pripremljen je iz dostupnih Windows zavisnosti.

### PostgreSQL integracijski test

Na pokrenutoj razvojnoj bazi ili zasebnoj testnoj bazi postavi:

```powershell
$env:IT_DATABASE_URL = 'jdbc:postgresql://localhost:5433/ribolov'
$env:IT_MIGRATION_USERNAME = 'ribolov_owner'
$env:IT_DATABASE_USERNAME = 'ribolov_app'
# IT_MIGRATION_PASSWORD i IT_DATABASE_PASSWORD postavi iz lokalne konfiguracije.
mvn -Ppostgres-it verify
```

Test primjenjuje stvarne migracije. Zato koristiti razvojnu/testnu bazu, ne produkcijsku. Provjerava šeme, ponovljeno izvršenje, runtime prava, JPA mapiranje, strane ključeve, preklapanja perioda, RLS i dozvoljene administrativne upise, zabranu tuđeg opsega, teritorijalna ovlaštenja ribočuvara, evidenciju osoba i povezivanje naloga, članstvo s cjenovnikom i dva istovremena odobravanja, obavezu i uplatu članarine s istovremenim uplatama i oslobađanjem, katalog dozvola s nepromjenjivim objavljenim verzijama, nadležnošću nad obuhvatom i istovremenom objavom i povlačenjem, zabrane ribolova, zahtjeve za dozvole s istovremenim izdavanjem bez dvostrukih brojeva i preklopljenih dozvola, jednokratan opoziv dozvole s istovremenim opozivima i provjeru dozvole kroz RLS, jednokratne kodove za povezivanje naloga, nepromjenjive kolone i audit, svježinu prijave za administrativne upise te rollback poslovne promjene kada audit nije ispravan. Privremene probne tabele se rollback-uju.

GitHub Actions podiže zaseban PostGIS servis i pokreće ovaj profil. Lokalni obični `mvn verify` ne pokreće `*IT` testove.

## Android

Otvori `mobile/android` u Android Studiju, instaliraj SDK 35 i postavi Gradle JDK 17. Putanja SDK-a pripada lokalnom `local.properties` ili `ANDROID_HOME`, ne verzionisanom kodu.

```powershell
Push-Location mobile/android
.\gradlew.bat testDebugUnitTest assembleDebug
Pop-Location
```

Na Linuxu/macOS-u koristi `bash ./gradlew`. APK je u `mobile/android/app/build/outputs/apk/debug/`.

Početni ekran ne prikuplja podatke. Unit testovi pokrivaju granice 24/72 sata, kraće ovlaštenje i nepouzdan sat. Room/WorkManager zavisnosti su pripremljene, ali nisu implementirani baza, mrežni adapteri ili login. Manifest ne dopušta cleartext saobraćaj.

Prije povezivanja emulatora treba urediti dostupan HTTPS OIDC issuer i backend adresu. `localhost` na emulatoru označava emulator; nije adresa razvojnog računara.

<a id="zabiljezena-provjera"></a>

## Zabilježena provjera

[GitHub Actions provjere za PR #1](https://github.com/peronovakovic/Ribolov/pull/1/checks), 24.11.2026.:

| Provjera | Rezultat |
| --- | --- |
| Puni `mvn -Ppostgres-it verify` | Prošlo: 38 testova + 17 PostgreSQL integracijskih testova, ukupno 55, bez grešaka |
| PostgreSQL migracije, JPA i RLS | Prošlo na PostgreSQL-u 17.5/PostGIS-u, s odvojenim migracijskim i runtime računima |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser administrativni scenarij | Prošlo: konteksti, organizacije, pozivi, prihvatanje, CSRF, konflikti, istek MFA i mobilni prikaz |
| Stvarni OIDC/OTP tok | Prošlo na Keycloaku 26.7: OTP podešavanje, prijava, svježi potpisani MFA/email podaci, obnova, CSRF, odsustvo automatskih uloga i odjava |
| OTP testni generator | Prošla četiri regresijska testa; obnova čeka novi interval i izbjegava kod pred istekom |
| Android | Prošli `testDebugUnitTest` i `assembleDebug` |
| Compose konfiguracija | Prošlo |

Redovi o OTP-u opisuju tadašnju konfiguraciju. Od migracije V009 prijava ne koristi drugi faktor, a testovi OTP generatora su uklonjeni.

Android CI eksplicitno instalira `platform-tools`, `platforms;android-35` i `build-tools;35.0.0`, jer stari podrazumijevani paket `tools` više nije dostupan. [Upute setup-android](https://github.com/android-actions/setup-android#readme).

Lokalno ograničeno Windows okruženje i dalje ne može pristupiti Docker daemonu, a puni Maven lifecycle nailazi na zabranu zatvaranja javac arhiva. Raniji odvojeni lokalni testovi i PostgreSQL 15.1 provjera nisu zamjena za gore navedeni puni CI rezultat. Dodatno je lokalno prošlo svih 10 sigurnosnih testova, uključujući izdavanje stvarnog CSRF tokena i slanje zaštićenog zahtjeva s njim. Nakon uklanjanja OTP-a, 10.12.2026. lokalno su prošli 63 testa bez PostgreSQL-a, 35 integracijskih testova na lokalnom PostgreSQL-u 15 s migracijom V009, build weba i browser scenarij. Prijava bez OTP-a na stvarnom Keycloaku lokalno nije provjerena, jer Docker nije dostupan.

OIDC test koristi testnog korisnika s unaprijed potvrđenom adresom. Samostalna registracija i klik na Keycloak verifikacijsku e-poruku još nisu obuhvaćeni tim testom. CI ne potvrđuje spremnost kompletne operativne verzije: osobe, članstvo, dozvole, naplata i teren još slijede.
## Izgled prijave

Tema `ribolov` je u `infra/keycloak/themes/ribolov/login`. Prijava, registracija, obnova lozinke i potvrda e-mail adrese koriste zajednički izgled portala. Osnovni jezik je srpski (latinica), a dostupan je i engleski. Portal u zahtjevu za prijavu šalje `ui_locales=sr`, pa Keycloak prikazuje srpski i kada je preglednik podešen na engleski; korisnik engleski bira ručno u izborniku jezika. Lozinke i dalje obrađuje Keycloak kroz postojeći OIDC tok; portal ne prima lozinku.

Za postojeće lokalno okruženje, iz korijena projekta:

```powershell
docker compose --env-file .env -f infra/compose.yml up -d keycloak
# Kada se Keycloak pokrene:
.\scripts\Set-LocalLoginTheme.ps1
```

Prva naredba dodaje read-only mount teme bez brisanja baze. Druga provjerava da je tema dostupna, postavlja je na postojećem realmu, uključuje jezike i podešava link nazad na portal. Uz to prebacuje realm na prijavu lozinkom bez OTP-a i uklanja postojeća OTP podešavanja korisnika. Ne prepisuje korisnike, lozinke ni uloge. `Start-Local.ps1` već izvršava oba koraka.

Otvorite portal na http://localhost:5174 i odaberite „Prijavite se”. Keycloak ostaje na portu 8180, a ekran nosi izgled Ribolova. Administratorska konzola zadržava svoj postojeći izgled.

CSS, SVG ilustracije i prevodi mogu se mijenjati u folderu teme. Lokalni Compose isključuje keširanje teme radi razvoja; u produkciji keširanje treba uključiti. `template.ftl` je izveden iz Keycloak 26.7.0 rasporeda, dok se obrasci nasljeđuju. Pri nadogradnji Keycloaka uporediti predložak i ponoviti `npm --prefix frontend run test:oidc` u testnom okruženju. Ovaj test sada provjerava i temu na desktopu/telefonu, jezike, greške, registracijski ekran i obnovu lozinke. Izvor: [Keycloak upute za teme](https://www.keycloak.org/ui-customization/themes).
