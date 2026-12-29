# Ribolov na VPS-u

Probna instalacija na zajedničkom VPS-u `91.98.35.123`, na kojem rade i drugi projekti. Postavljena je 10.12.2026.

## Adrese i portovi

| Šta | Adresa |
|---|---|
| Aplikacija | `https://91.98.35.123:6810/` |
| Keycloak (prijava i administracija) | `https://91.98.35.123:6810/auth/`, konzola na `/auth/admin/` |
| Mailpit (sva pošta aplikacije i Keycloaka) | `https://91.98.35.123:6810/mail/` |

- **6810:** javni HTTPS port. Otvara ga zajednički Caddy iz `/opt/edge`, s istim IP sertifikatom kao `https://91.98.35.123`.
- **6811:** nginx iz ovog stacka, samo na `127.0.0.1`. Caddy na njega prosljeđuje zahtjeve.
- Ostali kontejneri nemaju objavljen port.

Nginx dijeli zahtjeve na sljedeći način:
- `/` ide na web;
- `/api`, `/oauth2`, `/login` i `/logout` idu na backend;
- `/auth/` ide na Keycloak;
- `/mail/` ide na Mailpit.

Backend Keycloak poziva interno na `http://keycloak:8080/auth` (`OIDC_BACKCHANNEL_ISSUER`). Tokeni i dalje nose javni issuer.

## Server

- **`/opt/ribolov/.env`:**
  - tajne (lozinke baze, Keycloak admin, OIDC klijent, Mailpit, ključ pozivnica);
  - `PUBLIC_HOST=91.98.35.123`, `PUBLIC_PORT=6810` i `WEB_PORT=6811`.
- **Kako `.env` nastaje:** `install.sh` ga pravi pri prvoj instalaciji, sa pravima `600`. Tajne se ne ispisuju i ne prepisuju.
- **Izdanja:** svako izdanje je u `/opt/ribolov/releases/<oznaka>`, a `/opt/ribolov/current` pokazuje na aktivno.
- **Podaci:**
  - baza je u Docker volumenu `ribolov_db-data` i ostaje između izdanja;
  - slike i video [postova](../../docs/Postovi.md) su u `/opt/ribolov/media` i takođe ostaju između izdanja. Kopiju tog direktorija treba čuvati zajedno s kopijom baze.
- **Veličina zahtjeva:** nginx prima do 101 MB, za post s videom.
- **Compose projekat** se zove `ribolov` i sadrži kontejnere `ribolov-db-1`, `-keycloak-1`, `-api-1`, `-web-1` i `-mailpit-1`.
- **Memorija:** svaki kontejner ima `mem_limit`. Server ima 4 GB RAM-a koje dijeli s drugim projektima.
- **Caddy blok** je dodat na kraj `/opt/edge/Caddyfile`. Kopija prethodnog fajla je `/opt/edge/Caddyfile.bak-20261210-ribolov`. Fajl se mijenja samo na licu mjesta (`cat novi > Caddyfile`), jer ga kontejner montira kao jedan fajl. Prije `caddy reload` uvijek pokreni `caddy validate`.

## Obavještenja ribolovcu

Na ovom VPS-u [obavještenja ribolovcu](../../docs/Portal_ribolovca.md#e-posta) stižu u isti Mailpit kao i pozivi. Poruke se mogu pregledati u `/mail/` i ne izlaze na vanjske adrese. Za provjeru koristite povezani testni nalog s potvrđenom adresom i novu uplatu, odobrenje članstva, izdavanje ili opoziv dozvole.

Obrada reda je uključena po zadanim postavkama. Ako se u `/opt/ribolov/.env` postavi `ANGLER_EMAIL_ENABLED=false`, nakon ponovnog kreiranja API kontejnera nove stavke čekaju u redu do uključivanja obrade. Ova postavka ne utiče na pozive ni na kodove za povezivanje naloga.

## Nova verzija

1. **Lokalni build:**
   - `mvn -pl backend -DskipTests package`;
   - u `frontend` pokreni `npm run build`.
2. **Paket:** `.\infra\vps\New-Release.ps1`. Ispisuje oznaku, putanju arhive i SHA-256.
3. **Prenos:**
   - napravi `/opt/ribolov/releases/<oznaka>` na serveru;
   - arhivu prenesi `scp`-om kao `release.tar.gz`.
4. **Instalacija:** u tom direktoriju pokreni:

   ```bash
   echo '<sha256>  release.tar.gz' | sha256sum --check
   tar -xzf release.tar.gz --no-same-owner
   (setsid nohup bash install.sh > install.log 2>&1 < /dev/null &)
   ```

5. **Provjera:**
   - `docker exec ribolov-api-1 wget -qO- http://127.0.0.1:8080/actuator/health/readiness`;
   - s lokalnog računara otvori `https://91.98.35.123:6810/`.

Pravila za udaljene skripte:
- iz Windows PowerShella šalji ih na stdin: `cmd /c "ssh <opcije> root@91.98.35.123 bash -s < skripta.sh"`, jer PowerShell 5.1 briše navodnike iz argumenata;
- skripta mora imati LF krajeve redova;
- svaki `docker exec -i` bez heredoc-a mora imati `< /dev/null`, inače pojede ostatak skripte.

**Vraćanje na prethodno izdanje:** u direktoriju tog izdanja ponovo pokreni `bash install.sh`. Migracije baze se ne vraćaju.

## Demo podaci

Skripta `demo/seed-demo.sh` iz izdanja pravi izmišljeno „Demo udruženje Vrbas”, da se aplikacija može probati bez pozivanja korisnika i ručnog unosa. Na ovom serveru prvi put je pokrenuta 15.12.2026.

Šta pravi:
- **Naloge:**
  - `demo.sisadmin@ribolov.local` (sistemski administrator „Sis Admin”, bez udruženja; pored administratora iz `bootstrap-admin.sql`, ako ga instalacija ima);
  - `demo.admin@ribolov.local` (administrator udruženja, povezan s osobom „Demo Administrator”, članom udruženja, pa mu [lični profil](../../docs/Licni_profil.md) pokazuje članstvo);
  - `demo.operater@ribolov.local` (operater);
  - `demo.ribocuvar@ribolov.local` (ribočuvar za Vrbas i Bočac, ne i za Ukrinu);
  - `demo.ribolovac@ribolov.local` (ribolovac, povezan s osobom Jelena Kovačević, koja ima godišnju dozvolu, za probu [portala ribolovca](../../docs/Portal_ribolovca.md)).

  Lozinke se generišu pri prvom pokretanju i čuvaju samo u `/opt/ribolov/demo-accounts.txt`, s pravima `600`.
- **Još pet aktivnih udruženja:** „Demo udruženje Una”, „Drina”, „Sana”, „Trebišnjica” i „Sutjeska”. Nemaju područja, dozvole, osoblje ni članove. Služe da web stranica i izbor udruženja pri objavi posta imaju više udruženja; „Trebišnjica” pokazuje da se lista filtrira i bez kvačica.
- **Područja:** „Demo: rijeka Vrbas”, „Demo: rijeka Ukrina” i „Demo: jezero Bočac”, pod nadležnošću demo udruženja. Sistemski administrator ih vidi među ostalim područjima.
- **Proizvode:** dnevnu dozvolu za Vrbas, sedmičnu, godišnju, dnevnu za Ukrinu i besplatnu dječju.
- **Osobe:** jedanaest osoba, uz osobu demo administratora. Sara Tomić nema provjeren identitet, a Petar Ilić nema dozvolu, za probu unosa.
- **Članove tekuće godine:** kategoriju „Redovni član” s cijenom od 50 KM od 1. januara i pet članova s izmišljenim JMBG-om i brojem lične karte. Demo Administrator, Ana Marić i Milica Đurić platili su godišnju članarinu, a Marko Petrović i Nikola Jovanović nisu. U kartici „Članstvo” zato se vide i zeleni i crveni redovi.
- **Dozvole od danas:**
  - važeće;
  - jednu koja počinje sutra;
  - jednu opozvanu;
  - jednu zamijenjenu poslije ispravke prezimena (Milica);
  - godišnju koja obuhvata jezero, na kojem 14 dana važi potpuna zabrana ribolova.

Pokretanje, kao root na serveru:

```bash
bash /opt/ribolov/current/demo/seed-demo.sh
```

Skripta na kraju ispiše dozvole koje važe ili tek počinju i članove tekuće godine s tim je li članarina plaćena. Lozinke čita `ssh root@91.98.35.123 cat /opt/ribolov/demo-accounts.txt`.

Ponovno pokretanje ništa ne pravi dvaput. Udruženje, naloge, proizvode i osobe pronalazi, a izdaje samo dozvole koje danas ne važe. Člana upisuje samo ako te godine još nije član, pa pokretanje u novoj godini pravi članstva te godine. Postojeću vezu naloga ribolovca s osobom ne mijenja; ako Jelena već ima drugi povezan nalog, demo ribolovac ostaje nepovezan i portal mu to kaže. Dozvola se uvijek izdaje u trenutku upisa, pa demo nema dozvola izdatih u prošlosti. Dnevne dozvole ističu u ponoć, pa za probu narednog dana skriptu treba ponovo pokrenuti.

Podaci prolaze iste okidače i provjere baze kao unos kroz aplikaciju. Ne brišu se. Za bazu bez demo podataka vrati kopiju `/opt/ribolov/backups/ribolov-before-demo-20261214-235727.dump`.

Na drugoj instalaciji imena kontejnera, baze i realma zadaju se varijablama `DB_CONTAINER`, `KEYCLOAK_CONTAINER`, `DB_USER`, `DB_NAME`, `REALM` i `KEYCLOAK_URL`, a mjesto fajla s lozinkama varijablom `RIBOLOV_ROOT`. Za lokalni Compose iz Bash-a u korijenu projekta:

```bash
DB_CONTAINER=ribolov-postgres-1 KEYCLOAK_URL=http://localhost:8080 RIBOLOV_ROOT=.cache bash infra/demo/seed-demo.sh
```

U Git Bash-u na Windowsu dodati `MSYS_NO_PATHCONV=1` na početak, da Git Bash ne pretvori putanje unutar kontejnera u Windows putanje. Lozinke tada stoje u `.cache/demo-accounts.txt`, koji git ne prati.

Lokalno pokretanje kroz Compose isprobano je 21.12.2026, s nalogom Sis Admin: drugo pokretanje ne pravi drugu ulogu, a postojeće lozinke ostaju. Sama `demo-data.sql` provjerena je na PostgreSQL-u 15 sa svim migracijama, s dva uzastopna pokretanja. Ribolovac je 15.12.2026. dodat i provjeren isto tako, uz čitanje runtime računom: vidi samo Jeleninu dozvolu, njenu osobu i zabranu na jezeru.

## Prvi administrator

Na ovom serveru je 10.12.2026 napravljen `admin@ribolov.local`, s privremenom lozinkom koja se mijenja pri prvoj prijavi, i dobio je SYSTEM_ADMIN. Postupak ispod važi za novu instalaciju. Uloga SYSTEM_ADMIN se dodjeljuje samo skriptom `bootstrap-admin.sql`.

1. **Keycloak korisnik.** Napravi ga na jedan od dva načina:
   - **Registracija:** na `https://91.98.35.123:6810/` izaberi prijavu, pa „Registruj se”. Poruku za potvrdu e-pošte otvori u Mailpitu. Korisnik je `ribolov`, a lozinka je `MAILPIT_PASSWORD` iz `/opt/ribolov/.env`.
   - **Keycloak konzola:** u konzoli `/auth/admin/` napravi korisnika. Korisnik je `admin`, a lozinka je `KEYCLOAK_ADMIN_PASSWORD` iz `.env`.
2. **ID korisnika.** U konzoli otvori realm `ribolov`, pa Users, i kopiraj ID korisnika.
3. **Dodjela uloge.** Na serveru pokreni:

   ```bash
   docker exec -i ribolov-db-1 psql -U ribolov_owner -d ribolov \
     -v issuer=https://91.98.35.123:6810/auth/realms/ribolov -v subject=<ID korisnika> \
     -v display_name='Sistemski administrator' -f /opt/ribolov/bootstrap-admin.sql < /dev/null
   ```

Skripta odbija drugo pokretanje kada SYSTEM_ADMIN već postoji.
