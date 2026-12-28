# Pozivi korisnicima i provjera prijave

Implementirano 23.11.2026. Pozivni tok zamjenjuje ručno povezivanje naloga i direktnu dodjelu nove uloge kroz web/API.

## Poslovni tok

1. SYS poziva analitičara Ministarstva/Saveza ili administratora udruženja. ADM poziva operatera ili ribočuvara samo svog aktivno izabranog udruženja.
2. Administrator unosi adresu e-pošte, ulogu, organizaciju i razlog. Opcioni kraj ovlaštenja mora biti nakon isteka poziva.
3. Poziv i audit upisuju se u istoj transakciji. Poziv važi tačno 48 sati. Još ne postoji nova dodjela uloge.
4. Pozadinski proces šalje vezu. Primalac se prijavljuje ili registruje u Keycloaku i potvrđuje svoju adresu.
5. Server traži prijavu ne stariju od pet minuta i potvrđenu adresu koja odgovara pozivu. Adresa, potvrda, issuer, subject i auth_time dolaze iz verifikovanog ID tokena.
6. Ekran prikazuje organizaciju, ulogu i rok. Tek dugme „Prihvati poziv” kreira/povezuje lokalni nalog, kreira JPA dodjelu, označava poziv prihvaćenim i evidentira audit, u jednoj transakciji.

Otvaranje veze i GET zahtjev ne aktiviraju ulogu. Dva istovremena prihvatanja daju samo jednu dodjelu. Ponovljeni pokušaj nakon uspjeha se odbija. Pogrešna/nepotvrđena adresa, neaktivan lokalni nalog, istek, opoziv i povučeno ovlaštenje pošiljaoca sprečavaju prihvatanje. Poziv ne reaktivira deaktiviran nalog.

Adresu normalizujemo uklanjanjem vanjskih praznina i pretvaranjem u mala slova. U ovoj verziji prihvatamo ASCII adrese; ne spajamo plus-adrese niti uklanjamo tačke.

Postojeće uloge i nalozi ostaju u evidenciji. SYS i dalje može mijenjati ime/aktivnost lokalnog naloga, a dozvoljeni administratori opozivati postojeće uloge. Početni SYS se i dalje postavlja zasebnom bootstrap skriptom. HTTP `POST /admin/users` i `POST /admin/roles` su uklonjeni; novi nalozi i uloge nastaju prihvatanjem poziva.

## JPA, transakcije i RLS

`RoleInvitation` ima stvarne `@ManyToOne` veze prema organizaciji, dodjeli pošiljaoca i prihvaćenoj dodjeli. `AdministrationEvent` referencira poziv. Ne postoje skalarni FK atributi ili kolona `code`.

Migracija V004 dodaje tabelu, FK i uske RLS politike. Pri prihvatanju se zaključava poziv; kreiranje istog issuer/subject para kroz različite pozive dodatno serijalizuje PostgreSQL transakcijsko zaključavanje. Postojeće exclusion ograničenje sprečava preklapajuće iste uloge.

RLS kontekst za primaoca sadrži samo provjereni identitet, potvrđenu adresu i hash poziva. Otkriva taj poziv i minimalno potrebne povezane zapise. Ne otvara globalnu pretragu korisnika ili organizacija. Pozadinski proces ima zaseban transakcijski kontekst za dostavu; trigger mu ne dopušta prihvatanje ili opoziv. Sve GUC vrijednosti postavlja pouzdani server kroz parametrizovane upite; DB runtime kredencijali nisu korisnički interfejs.

## Veze i dostava

Tajni dio veze nastaje kroz HMAC-SHA256 s privatnim ključem od 32 bajta i slučajnim UUID-om poziva. U bazi je samo SHA-256 digest; pozadinski proces može ponovo formirati istu vezu. Administrativni DTO i audit nikada ne vraćaju tajni dio.

Veza koristi URL fragment `#invite=...`, koji se ne šalje HTTP serveru kao URL. Web ga odmah uklanja iz adresne trake i privremeno čuva u `sessionStorage` istog taba, radi nastavka poslije OIDC preusmjeravanja. Uspješno prihvatanje ili zatvaranje poziva uklanjaju ga iz pohrane. Zahtjevi za pregled i prihvatanje šalju tajnu u JSON tijelu uz CSRF; nema automatskog prihvatanja ili ponavljanja upisa.

Pozivi kojima osoba povezuje vlastiti korisnički nalog koriste isti postupak s vlastitim redom u modulu `people`; opisani su u [dokumentu o osobama](Osobe.md#povezivanje-naloga). Trajni red poziva za poslovne uloge je dio zapisa poziva u modulu `access`. Modul `notifications` pruža samo SMTP transport kroz javni `EmailDelivery` ugovor, bez povratne zavisnosti na access model. Ovim nije uveden opšti outbox za sve module.

Proces preuzima jedan zaključan poziv, koristi ograničene SMTP timeoute i čuva rezultat. Automatski pokušava najviše pet puta, s rastućim razmakom. Nakon toga administrator vidi neuspjeh i može zatražiti ponovno slanje. Ponovno slanje zadržava prvobitnu vezu i rok; za novi rok treba opozvati stari poziv i napraviti novi.

Ako proces prekine rad nakon što SMTP prihvati poruku, može poslati istu vezu ponovo. To ne stvara novu ulogu i ne produžava rok. Oznaka „Predato pošti” potvrđuje prihvatanje od SMTP servera, ne isporuku u sandučić. Greške transporta ne spremaju sadržaj poruke, adresu ili token u log.

## Lokalno pokretanje

Dopuni postojeći `.env` novim parametrima iz `.env.example`, bez prepisivanja postojećih vrijednosti. `INVITATION_SIGNING_KEY` mora biti base64 kodiran privatni ključ od 32 bajta. Objavljeni primjer je samo za lokalni razvoj. Primjer generisanja bez ispisa ključa u terminal:

```powershell
$invitationKeyBytes = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($invitationKeyBytes)
# Vrijednost [Convert]::ToBase64String($invitationKeyBytes) sačuvaj kao INVITATION_SIGNING_KEY u lokalnu konfiguraciju.
```

Razvojne postavke su:
- `INVITATION_DELIVERY_ENABLED=true`;
- `PERMIT_REQUEST_EXPIRY_ENABLED=true` ako treba isprobati [istek neplaćenih zahtjeva](Zahtjevi_za_dozvole.md#istek);
- `SMTP_HOST=localhost`, `SMTP_PORT=1025`, `SMTP_FROM=noreply@ribolov.local`, `SMTP_STARTTLS=false`;
- prazni SMTP username/password samo za lokalni Mailpit.

`docker compose --env-file .env -f infra/compose.yml up -d` sada podiže i Mailpit. Poruke se pregledaju na **http://localhost:8025** i ne prosljeđuju se na internet. Keycloak u kontejneru koristi SMTP host `mailpit`. Backend na hostu koristi `localhost`.

Za zajedničko okruženje podesiti stvarni SMTP, njegove kredencijale, `SMTP_STARTTLS=true`, HTTPS i privatni ključ. SMTP transport zahtijeva STARTTLS kada je uključen; ne nastavlja nezaštićeno ako ga server ne podržava.

Promjena signing ključa ne poništava već poslane veze: njihovi digest-i ostaju važeći do prihvatanja, opoziva ili isteka. Neposlani stari pozivi ne mogu se regenerisati novim ključem, pa dostava prijavljuje neuspjeh. Planirana rotacija zahtijeva završetak ili opoziv tih poziva; nakon kompromitovanja treba opozvati sve pogođene pozive.

## Keycloak i provjere
Web klijent mora imati `basic` među podrazumijevanim client scope-ovima. U Keycloaku 26.7 taj scope daje potpisani `auth_time`, kojim backend provjerava starost prijave. Ako je realm već uvezen, otvori **Clients → ribolov-web → Client scopes → Add client scope**, dodaj `basic` kao **Default** i ponovi prijavu. Ponovni import JSON-a ne ažurira postojeći realm. Bez ove postavke prijava može uspjeti, ali administrativni upisi i preuzimanje poziva ispravno ostaju odbijeni.

Izvor: [Keycloak 26.7 definicija basic scope-a](https://github.com/keycloak/keycloak/blob/26.7.0/services/src/main/java/org/keycloak/protocol/oidc/OIDCLoginProtocolFactory.java).

Realm sada dopušta registraciju i zahtijeva potvrdu e-pošte, prijava traži samo lozinku, a web klijent traži email scope i potpisane email/email_verified tvrdnje. Sama registracija ne daje poslovnu ulogu. Postojeći realm se ne mijenja automatski: primijeni promjene iz `infra/keycloak/realm.json` kroz namjensku administraciju, čuvajući korisnike. Lokalni realm usklađuje `scripts/Set-LocalLoginTheme.ps1`.

Realm mora imati registrovanu radnju „Update Password”. Bez nje Keycloak preskače postavljanje lozinke: privremena lozinka se nikad ne mijenja, a link „Zaboravili ste lozinku?” prijavi korisnika bez nove lozinke, pa se svaka sljedeća prijava radi preko e-pošte. Uvoz iz `realm.json` je registruje od 14.12.2026. U postojećem realmu uključi je pod **Authentication → Required actions → Update Password**. Na probnom serveru registrovana je 14.12.2026.

Registracija zavisi od iste radnje. Keycloak 26.7 uz uključenu potvrdu e-pošte ne prikazuje polja za lozinku na formi za registraciju. Lozinka se postavlja tek poslije klika na link iz poruke za potvrdu. Tok registracije je zato:

1. korisnik upiše e-mail, ime i prezime;
2. dobije poruku za potvrdu e-maila;
3. klikne link iz poruke;
4. postavi lozinku na stranici „Postavite lozinku” i tek tada je prijavljen.

Bez radnje „Update Password” korisnika prijavi već sam link, a lozinku nikad ne dobije.

Lokalni realm 17.12.2026. tu radnju nije imao registrovanu. Od tada je `scripts/Set-LocalLoginTheme.ps1` registruje i uključuje, zajedno s „Verify Email”, pri svakom lokalnom pokretanju.

Lokalno i na probnom serveru poruke ne stižu u stvarno sanduče. Hvata ih Mailpit, lokalno na **http://localhost:8025**, a na serveru na putanji `/mail/`.

Provjereno 17.12.2026. u lokalnoj aplikaciji: registracija, link iz Mailpita, postavljanje lozinke i nova prijava tom lozinkom.

Browser scenarij OIDC provjere dva puta obnavlja prijavu i pada ako se pojavi ekran za podešavanje ili unos OTP koda.

`npm run test:oidc` iz `frontend` priprema zaseban slučajno imenovan testni realm i korisnika, pokreće izgrađeni backend JAR i poslužuje izgrađeni web. Provjerava stvarnu OIDC prijavu, svježe email tvrdnje i `auth_time`, obnovu prijave bez OTP-a, CSRF, odsustvo automatskih poslovnih uloga i odjavu. Nakon toga uklanja samo realm koji je sam kreirao.

Preduslovi: slobodni portovi 8080/5174, lokalni Keycloak na 8180, izgrađen JAR i `frontend/dist`, instaliran Playwright Chromium te zasebna testna baza. Postavi `IT_DATABASE_URL`, `IT_DATABASE_USERNAME`, `IT_DATABASE_PASSWORD`, `IT_MIGRATION_USERNAME`, `IT_MIGRATION_PASSWORD` i `TEST_KEYCLOAK_ADMIN_PASSWORD`; opcionalno `TEST_KEYCLOAK_ADMIN_USERNAME`. CI ih postavlja nad izolovanim servisima. Testni korisnik ima unaprijed potvrđenu adresu; potpuni tok samostalne registracije i klika na Keycloak verifikacijsku poruku treba dodatno potvrditi ručno.

Lokalno je prošlo **54 backend testa**, uključujući **17 na PostgreSQL-u** i dva stvarna SMTP transport testa, te web build i browser scenarij s kontrolisanim API odgovorima. Browser scenarij provjerava pozive, opoziv, explicitno prihvatanje, čuvanje veze kroz ponovno učitavanje, uklanjanje tajne iz URL-a/pohrane i CSRF.

Naknadna [CI provjera od 24.11.2026.](https://github.com/peronovakovic/Ribolov/actions/runs/45369955061) prošla je s **55 backend testova**, punim Maven lifecycle-om, PostgreSQL-om 17.5 i stvarnim Keycloakom 26.7. Potvrđeni su OTP podešavanje, prijava, potpisani MFA/email podaci, obnova prijave, CSRF i odjava. Dodavanje `basic` scope-a ispravilo je nedostajući `auth_time`; sigurnosni zahtjevi nisu ublaženi. Prošli su i web te Android build/testovi.

Izvori konfiguracije: [Keycloak 26.7 administracija](https://www.keycloak.org/docs/26.7.0/server_admin/), [Angus SMTP postavke](https://eclipse-ee4j.github.io/angus-mail/docs/api/org.eclipse.angus.mail/org/eclipse/angus/mail/smtp/package-summary.html), [Mailpit 1.34.0](https://github.com/axllent/mailpit/releases/tag/v1.34.0).
