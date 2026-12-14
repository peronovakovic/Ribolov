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
- **Podaci:** baza je u Docker volumenu `ribolov_db-data` i ostaje između izdanja.
- **Compose projekat** se zove `ribolov` i sadrži kontejnere `ribolov-db-1`, `-keycloak-1`, `-api-1`, `-web-1` i `-mailpit-1`.
- **Memorija:** svaki kontejner ima `mem_limit`. Server ima 4 GB RAM-a koje dijeli s drugim projektima.
- **Caddy blok** je dodat na kraj `/opt/edge/Caddyfile`. Kopija prethodnog fajla je `/opt/edge/Caddyfile.bak-20261210-ribolov`. Fajl se mijenja samo na licu mjesta (`cat novi > Caddyfile`), jer ga kontejner montira kao jedan fajl. Prije `caddy reload` uvijek pokreni `caddy validate`.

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
