# Portal ribolovca

Implementirano 15.12.2026. Ribolovac se prijavi u portal i na telefonu vidi svoje dozvole s QR kodom. Ribočuvar QR skenira s ekrana, kao s papira, pa ribolovac na vodi ne treba odštampan dokument (DOZ-13).

Ovo nastavlja [dokument dozvole i provjeru na terenu](Dokument_dozvole_i_provjera_na_terenu.md): isti QR i ista provjera ribočuvara, samo što ga ribolovac pokazuje sam. Vidi i [odluke i pojednostavljenja](#odluke) i [šta nije obuhvaćeno](#sta-nije-obuhvaceno).

<a id="javne-vode"></a>

## Vode i reviri bez prijave

Na početnoj stranici unesite naziv vode, revira, područja ili udruženja. Pretraga zanemaruje razliku velikih i malih slova i dijakritičke znakove. Izaberite vrstu vode pa otvorite rezultat s liste ili oznaku na karti. Na telefonu dugme „Prikaži kartu” otvara kartu. Oznake prikazuju pristupne tačke koje je unijelo udruženje. Granice područja nisu ucrtane. Karta koristi podlogu OpenStreetMap. I bez podloge ostaju lista, koordinate i opis pristupa ako ih je udruženje upisalo.

Detalji prikazuju objavljena pravila, tekuće i najavljene potpune zabrane, kontakt udruženja i cijene dozvola. Za dozvolu koja pokriva više područja sva moraju imati objavu istog izdavaoca. Katalog prikazuje današnju ponudu ili narednu najavljenu verziju. Dostupnost za traženi period provjerava se prilikom podnošenja zahtjeva.

„Prijavi se za dozvolu” pamti izbor udruženja i proizvoda u istoj kartici preglednika do 30 minuta. Poslije prijave, a po potrebi i otvaranja profila, portal ponovo učitava ponudu. Ribolovac bira datum, provjerava iznos i sam potvrđuje slanje. Prijavljeni korisnik vodič nalazi u pretrazi pod „Pretraži ribolovne vode i revire”.

<a id="omiljene-vode"></a>

### Omiljene vode

Prijavite se kao ribolovac. Na početnoj stranici u odjeljku **Omiljene vode** izaberite **Pronađi vodu**. Otvorite vodu u vodiču i pritisnite **Dodaj u omiljene**. Lista je privatna i dostupna na svim uređajima na kojima koristite isti profil. Ako se prekine veza računa s osobom, novi profil ne nasljeđuje njen izbor.

Na početnoj stranici vidite po tri vode, počevši od posljednje dodane. Uz svaku vodu prikazuju se tekuće i najavljene potpune zabrane, vrijeme provjere, današnja prognoza i vodostaj kada su podaci dostupni. Ako portal ne predloži stanicu, izaberite je iz spiska dostupnih stanica. Ručni izbor vrijedi za trenutni prikaz.

Pritisnite naziv vode za pravila, trodnevnu prognozu i dozvole. **Osvježi podatke** ponovo provjerava objavu, zabrane i dostupna mjerenja. Ako udruženje povuče objavu, pri sljedećoj provjeri prikazuje se obavijest o nedostupnosti. Vodu i dalje možete ukloniti dugmetom **Ukloni iz omiljenih**.

<a id="obavjestenja-zabrane"></a>

#### Obavještenja o zabranama

Kad dodate vodu u omiljene, automatski pratite nove objave, ukidanja i povlačenja potpunih zabrana na toj vodi. Dozvola i članstvo nisu potrebni. Zvonce na privatnom profilu prikazuje naziv vode, udruženje i vrijeme promjene. Izaberite obavještenje da otvorite aktuelna pravila i sve zabrane na toj vodi. Ukidanje jedne zabrane ne znači da su prestale ostale.

Na primjer, ako danas dodate vodu na kojoj je zabrana već na snazi, vidjet ćete je na početnoj stranici. Njena ranija objava neće se pojaviti kao novo obavještenje. Ako je udruženje sutra ukine, dobit ćete obavještenje o ukidanju. Ako odustane od zabrane prije njenog početka, u zvoncu piše da je najava povučena. Redovni istek i početak ranije najavljene zabrane ne stvaraju nova obavještenja.

Uklanjanjem vode iz omiljenih prestajete je pratiti i njene stavke nestaju pri sljedećem osvježavanju zvonca. Ponovnim dodavanjem pratite promjene od tog trenutka. Za vodu bez javne objave u vodiču obavještenja se ne prikazuju. Ova obavještenja dostupna su samo na portalu.

<a id="vrijeme-i-vodostaj"></a>

### Vrijeme i vodostaj

Otvorite vodu s liste ili karte. Ispod pravila ribolova prikazane su prognoza i mjerne stanice. Dostupne su prije i nakon prijave. **Osvježi** ponovo traži podatke za odabranu vodu. Kvar vanjskog izvora ne zaustavlja pregled zabrana i dozvola.

**Prognoza** za javnu tačku pristupa vodi prikazuje trenutnu temperaturu zraka, brzinu i smjer vjetra. Za danas i naredna dva dana vidite minimalnu i maksimalnu temperaturu, najveću brzinu vjetra, zbir padavina te izlazak i zalazak sunca po vremenu u Sarajevu. Crtica znači da nedostaje podatak. Ako udruženje nije navelo koordinate, nema prognoze. Koriste se zaokruženi podaci [Open-Meteo](https://open-meteo.com/en/docs) pod licencom [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

**Vodostaj** dolazi sa stanica [RHMZ RS](https://www.rhmzrs.com/page/hidrologija-mapa-stanica) i [AVP Sava](https://voda.ba/vodostaji). Prikaz u centimetrima odnosi se na vodomjernu stanicu. Iz njega se ne može zaključiti kolika je dubina na vašem mjestu ribolova. Uz posljednje mjerenje vidite vrijeme, izvor i udaljenost zračne linije od javnog pristupa ako su poznate obje tačke. Kada izvor nudi prethodno mjerenje, prikazuje se i promjena u odnosu na njega. Neke stanice daju i temperaturu vode.

Za rijeku s koordinatama portal predlaže najbližu stanicu unutar 50 km čiji se naziv vodotoka pojavljuje u nazivu vode, uz mjerenje staro najviše tri sata. Provjerite naziv vodotoka i lokaciju stanice. Spisak uključuje i druge rijeke. Stanicu možete izabrati ručno i bez koordinata. Starija mjerenja nose upozorenje, a ona starija od 24 sata se izostavljaju. Ovim pregledom nisu pokrivene sve vode.

#### Postavke izvora

Poziv `GET /api/v1/public/waters/{id}/conditions` prihvata samo identifikator objavljenog područja. Zahtjev za prognozu koristi javne koordinate iz vodiča. Server preuzima zajedničke podatke stanica, bez slanja identiteta korisnika, lokacije uređaja ili zapisa dnevnika. Prognozu čuva do 20 minuta, očitanja do 10 minuta, a katalog stanica AVP Sava do šest sati. Nakon neuspjelog poziva prema izvoru čeka do minutu prije ponovnog pokušaja.

Bez ključa koristi se besplatni servis za nekomercijalnu upotrebu. Za komercijalni portal postavite `OPEN_METEO_API_KEY` na serveru prema [uslovima pružaoca](https://open-meteo.com/en/terms). Ključ se ne šalje pregledniku. Postavka `WATER_CONDITIONS_ENABLED=false` isključuje sve vanjske pozive za ovaj prikaz.

### Objava iz udruženja

Administrator udruženja otvara **Administracija → Područja → Javni portal** uz područje kojim trenutno upravlja. Unosi naziv, vrstu i pravila, a po želji i opis pristupa te obje koordinate u decimalnim stepenima. Za nacrt ostavlja „Objavi na javnom portalu” isključeno. Uključivanjem i čuvanjem objavljuje podatke, a isključivanjem ih povlači. Za upis su potrebni svježa prijava i razlog koji se čuva u historiji administracije.

Migracija V039 uvodi jedan zapis `waters.area_guide` po periodu nadležnosti. Područja se ne objavljuju automatski. Kad nadležnost prestane, objava se više ne prikazuje. Novi upravljač priprema svoju objavu. Pristup bez prijave ograničen je na dva GET poziva `/api/v1/public/waters` i `/api/v1/public/waters/{id}`. Portal ne otvara pristup profilima, objavama korisnika, administraciji ili predaji zahtjeva bez prijave.

## Ko dolazi do portala

Do portala se dolazi na dva načina:

- udruženje jednokratnim pozivom povezuje nalog s osobom iz svoje evidencije (OSO-07); vidi [evidenciju osoba](Osobe.md#povezivanje-naloga);
- od 24.12.2026. ribolovac bez poziva [sam otvara profil](#profil) (OSO-02).

Za oba načina važi:

- Povezivanje ili otvaranje profila nalogu dodjeljuje ulogu ribolovca. Ta uloga ne pripada nijednom udruženju.
- Ribolovac se prijavljuje na „Početnu”. U navigaciji su „Moje dozvole”, „Moji zahtjevi”, „Moja članstva” i „Dnevnik ulova”. Svaki ekran učitava podatke zasebno, pa greška pri čitanju zahtjeva ne sakriva važeću dozvolu.
- Na početnoj su QR važeće dozvole, zabrane, prečica za novi zahtjev i najbliži rok uplate među učitanim zahtjevima za dozvole. Za slanje zahtjeva s ulogom u udruženju korisnik u meniju bira privatni profil.
- Nalog s ulogom ribolovca koji ne predstavlja nijednu osobu može sam otvoriti profil ribolovca. Poslije prekida veze to nije moguće; za novo povezivanje javlja se udruženju.

<a id="profil"></a>

## Profil ribolovca

1. Prijavljen korisnik unosi ime, prezime, datum rođenja, državu prebivališta i, po želji, telefon. Adresa e-pošte je potvrđena adresa naloga i ne unosi se.
2. Važe ista pravila unosa kao u [evidenciji osoba](Osobe.md), pa i najmanje 18 godina (ODL-12).
3. Profil ništa ne dokazuje o identitetu: osoba počinje kao neprovjerena. Identitet lično provjerava udruženje, prije odobravanja prvog zahtjeva.
4. Udruženje dobija pristup novom profilu tek kad mu ribolovac pošalje zahtjev za [dozvolu](Zahtjevi_za_dozvole.md#zahtjev-ribolovca) ili [članstvo](#moja-clanstva). Pregled cijene ne uvodi osobu u evidenciju udruženja.
5. Nalog otvara najviše jedan profil. Osoba koju je već evidentiralo udruženje ne preuzima se ovim putem, nego samo pozivom.

<a id="ribolovacki-kalendar"></a>

## Ribolovački kalendar

Na **Početnoj** otvorite **Ribolovački kalendar**. Prijavljeni korisnici vide tekuće i buduće događaje po vremenu u Sarajevu. Strelice mijenjaju mjesec, a **Danas** vraća tekući mjesec. Izaberite područje ili vrstu događaja. Obojene tačke pokazuju dane na koje se događaji odnose. Odabirom dana dobijate sve događaje za taj dan, uključujući cijeli period lovostaja. **Cijeli mjesec** uklanja izbor dana.

- **Lovostaj** navodi vrstu ribe i period koji uključuje prvi i posljednji dan.
- **Otvaranje sezone** prikazuje datum za vrstu koju je navelo udruženje.
- **Takmičenje** prikazuje datum, vrijeme početka i opis organizatora ako ga je unio.
- **Potpuna zabrana** dolazi iz evidencije zabrana. Prikazan je trenutak početka i prestanka ili oznaka „do daljnjeg”. Ukidanje i promjena nadležnosti utiču na prikaz pri narednom učitavanju.

Kalendar ne sadrži nužno sva ograničenja. Prazan dan ili najava događaja ne znači da je ribolov dozvoljen. Provjerite pravila područja, važeće zabrane i svoju dozvolu. Kad se period najave poklapa s potpunom zabranom u istom području u prikazanom mjesecu, upozorenje uz najavu ostaje vidljivo i pri filtriranju vrste događaja.

### Podsjetnik na telefonu ili računaru

Uz događaj odaberite **Dodaj podsjetnik**, vrijeme alarma i **Preuzmi podsjetnik (.ics)**. Otvorite datoteku u svom kalendaru, provjerite alarm i sačuvajte događaj. Dostupni su budući termini jedan, tri ili sedam dana ranije u 09:00 po vremenu u Sarajevu. Za događaje s tačnim početkom postoji i opcija sat unaprijed, a za višednevne periode opcija posljednjeg dana u 09:00 ako period tada još traje.

Podsjetnik zavisi od podrške i postavki vašeg kalendara. Portal ne šalje e-mail ni push poruku. Kopija ostaje na uređaju i ne ažurira se sama ako udruženje povuče najavu ili promijeni termin. Za zabranu do daljnjeg datoteka bilježi samo početak uz opis trajanja.

### Objave udruženja

U ulozi administratora udruženja otvorite **Područja → Kalendar** uz područje u trenutnoj nadležnosti. Odaberite vrstu događaja i upišite vrstu ribe ili naziv takmičenja, datume i po potrebi vrijeme. U opisu možete dati upute za dolazak ili prijavu. Razlog promjene je interni podatak. **Objavi događaj** odmah prikazuje najavu prijavljenim korisnicima.

Za ispravku odaberite **Povuci događaj**, unesite razlog, potvrdite povlačenje pa objavite ispravne podatke. Najava je vezana za konkretan period nadležnosti. Potpune zabrane se posebno evidentiraju u [zabranama ribolova](Zabrane_ribolova.md). Najave u kalendaru ne mijenjaju pravila provjere i izdavanja dozvola.

Migracija V042 uvodi `waters.area_event` s vezom na `waters.area_jurisdiction` i pravilima RLS. Pregled `GET /api/v1/site/calendar?month=GGGG-MM` radi bez izbora uloge. Administracija koristi `/api/v1/admin/jurisdictions/{id}/events` uz kontekst administratora udruženja. Objava i povlačenje traže svježu prijavu, CSRF token i razlog promjene.

<a id="dnevnik-ulova"></a>

## Dnevnik ulova

U privatnom profilu odaberite **Dnevnik ulova → Novi ulov**. Svaki zapis predstavlja jednu ribu. Unesite vrstu, datum i opis mjesta pa označite je li riba vraćena u vodu ili zadržana. Vrstu možete odabrati među prijedlozima ili upisati svoju. Datum može biti najkasnije današnji prema vremenu u Sarajevu.

Mjesto je lični opis i može biti van javnog kataloga voda. Ako želite, upišite obje koordinate ili izaberite **Upiši trenutnu lokaciju**. Preglednik tada traži pristup lokaciji uređaja ako ga još nema. Uskraćivanje pristupa ne sprečava unos ulova. Koordinate možete ukloniti pražnjenjem oba polja.

Težinu unesite u kilogramima do tri decimale, a dužinu u centimetrima do jedne decimale. Prihvaćeni su zarez i tačka. Neizmjerene vrijednosti ostavite prazne. Možete dodati bilješku i do tri fotografije. Preglednik prihvata JPEG, PNG i WebP do 15 MB po datoteci i priprema manji JPEG prije slanja. Server provjerava dimenzije i sadržaj te ponovo kodira fotografiju bez izvornih metapodataka. Dodirnite fotografiju za uvećani prikaz.

Lista prikazuje po 12 ulova, od najnovijeg. **Lična statistika** prikazuje broj ulova, broj vrsta, koliko je riba vraćeno u vodu, zbir upisanih težina te najtežu i najdužu ribu. Izbor godine važi za cijelu listu i statistiku. Ako mjera nije zabilježena ni za jednu ribu, prikazuje se crtica. Pri brojanju vrsta zanemaruju se velika i mala slova. Različiti nazivi iste vrste računaju se zasebno.

**Uredi** služi za promjene podataka i fotografija. **Obriši** traži dodatnu potvrdu i trajno uklanja zapis i pripadajuće fotografije iz dnevnika. Dnevnik je privatan. Zapisi ne ulaze u evidenciju kontrola. Podatke o pojedinom ulovu možete podijeliti zasebnom objavom.

Migracija V040 uvodi tabele `journal.catch_entry` i `journal.catch_photo`. Zapisi pripadaju konkretnoj vezi naloga i osobe. Prekid te veze ukida pristup i nova veza ne nasljeđuje stare zapise. Svaki poziv na `/api/v1/portal/catches`, uključujući preuzimanje fotografije, traži vlastitu aktivnu ulogu ribolovca. PostgreSQL primjenjuje RLS na obje tabele. Izmjene i brisanje traže važeću verziju zapisa i CSRF token.

<a id="rang-lista"></a>

### Rang-lista ulova

Na **Početnoj** ili u **Dnevniku ulova** otvorite **Rang-lista ulova**. Prijavljeni korisnici mogu odabrati poredak po težini ili dužini i suziti ga na vrstu ribe i mjesec ulova. Rezultati obuhvataju sve godine ako ne odaberete mjesec. Svaki ulov zauzima zasebno mjesto. Dva jednako teška ulova mogu dijeliti prvo mjesto, a sljedeći je tada treći. Mjere unose sami ribolovci.

Svi ulovi su u početku izvan liste. Za učešće u dnevniku odaberite **Prijavi na rang-listu** na pojedinom ulovu. Potrebna je barem jedna mjera. Ulov koji ima samo dužinu učestvuje samo u poretku po dužini. Pregledajte ime s profila, vrstu, mjesec, godinu i upisane mjere pa odaberite **Potvrdi prijavu**. Na listi se ne prikazuju tačan dan, mjesto, koordinate, fotografije ni bilješka. Svoje zapise prepoznat ćete po oznaci **Vaš ulov**.

Za povlačenje odaberite **Povuci s rang-liste → Potvrdi povlačenje**. Ulov i fotografije ostaju u dnevniku. Čuvanje izmjena automatski povlači ulov i možete ga ponovo prijaviti. Brisanje ulova uklanja ga i s liste. Objavljivanje ili uklanjanje posta ne mijenja učešće na listi. Povlačenje s liste također ne uklanja post.

Migracija V041 dodaje oznaku `ranked` i pogled `journal.catch_ranking`. Prikazuju se samo prijavljeni ulovi s aktivnim nalogom, vezom s osobom i ulogom ribolovca. Poziv `GET /api/v1/site/catch-ranking` vraća do 25 rezultata po stranici. Poziv `PUT /api/v1/portal/catches/{id}/ranking` traži vlastitu ulogu ribolovca, CSRF token, trenutnu verziju ulova i željeno stanje učešća.

<a id="dijeljenje-ulova"></a>

### Podijeli ulov

Na zapisu u dnevniku izaberite **Podijeli ulov** i označite ribolovačko udruženje. Post vide prijavljeni korisnici na početnoj stranici, na vašem profilu i na stranici odabranog udruženja. U objavi je vaše ime kao i kod ostalih postova.

U tekst ulaze vrsta ribe, upisane mjere, datum i podatak o vraćanju ribe u vodu. Bilješka iz dnevnika ostaje privatna. Po želji napišite posebnu poruku.

- **Bez lokacije** je početni izbor pri svakom otvaranju. Opis mjesta i koordinate iz dnevnika ostaju skriveni.
- **Samo opis mjesta** prenosi cijeli upisani opis. Provjerite da li tekst otkriva tačnu lokaciju.
- **Opis mjesta i GPS koordinate** dostupan je samo ako ste upisali obje koordinate. Prenosi i tačne koordinate.

Fotografije nisu unaprijed odabrane. Izaberite samo one koje želite podijeliti. Ako nijednu ne odaberete, preglednik pravi ilustriranu karticu s vrstom ribe, datumom, upisanim mjerama i podatkom o vraćanju ribe u vodu. Lokacija se nikada ne ispisuje na kartici.

Izaberite **Pregledaj objavu** i provjerite poruku i fotografije jer i one mogu otkriti mjesto. **Nazad** vraća na izbor, a **Odustani** zatvara prozor bez objavljivanja. Tek **Objavi ulov** šalje post. Ako je zapis u međuvremenu izmijenjen ili uklonjen sa stranice, osvježite dnevnik i ponovite izbor.

Post je nezavisna kopija. Izmjena ili brisanje zapisa u dnevniku neće izmijeniti ili ukloniti post. Za uklanjanje posta otvorite ga na početnoj stranici ili profilu i odaberite **Ukloni → Ukloni post**. Ulov ostaje u dnevniku.

## Moje dozvole

1. Iznad dozvola stoje ime, prezime i datum rođenja osobe, kako ih udruženje sada vodi.
2. Svaka važeća i buduća dozvola je zasebna kartica sa:
   - stanjem, nazivom dozvole i udruženjem koje ju je izdalo;
   - QR kodom i brojem dozvole, krupno;
   - imenom nosioca u trenutku izdavanja;
   - područjima, početkom i krajem važenja i trajanjem;
   - zabranama ribolova na njenim područjima;
   - uslovima korištenja;
   - opcijama „Preuzmi PDF” i „Štampaj dokument”.
3. Zabrana se prikazuje ako djeluje od sada, odnosno od početka buduće dozvole, do kraja njenog važenja. Kartica tada kaže da se na tom području ne lovi ni s ovom dozvolom.
4. Istekle i opozvane dozvole su sklopljene pod „Ranije dozvole”, bez QR koda. Opozvana nosi trenutak i razlog opoziva, a zamijenjena i broj dozvole koja ju je zamijenila (DOZ-12).
5. „Štampaj dokument” štampa isti [dokument dozvole](Dokument_dozvole_i_provjera_na_terenu.md#dokument-dozvole) koji štampa službenik.
6. Ispod dozvola piše da QR sadrži samo broj, da važenje provjerava ribočuvar u sistemu i od kada su podaci servera. „Osvježi” ih ponovo učitava.

Ribolovac vidi do 100 posljednjih dozvola svih udruženja. Ekran prvo prikazuje važeće dozvole pa buduće, a ranije dozvole su sklopljene. Vrijeme na portalu, u PDF-u i na štampanom dokumentu je u zoni Europe/Sarajevo.

<a id="preuzimanje-pdf"></a>

## Preuzimanje PDF-a

Prije odlaska na vodu otvorite „Moje dozvole” ili [člansku karticu](#clanska-kartica) i izaberite „Preuzmi PDF”. Za preuzimanje je potreban internet jer portal ponovo provjerava podatke na serveru. Ako provjera ne uspije, preuzimanje se zaustavlja. Preglednik priprema dokument na uređaju, bez javne veze za preuzimanje.

- **Dozvola** se preuzima u formatu A4. Dostupne su važeće i buduće dozvole. Svaka kopija nosi isti broj i QR kao štampani dokument. Na svakoj stranici je vrijeme preuzimanja. Ponovnim preuzimanjem ne izdaje se nova dozvola.
- **Članska kartica** prikazuje status za izabranu sezonu u trenutku provjere. Širina je 85,6 mm, a visina se prilagođava sadržaju.

Bez interneta otvorite sačuvani PDF na telefonu. Kasniji opoziv dozvole, promjene zabrana i promjene članstva neće se prikazati u toj kopiji. Ribočuvar provjerava dozvolu u sistemu.

## Moji zahtjevi

Poseban ekran prikazuje do 100 posljednjih zahtjeva za dozvolu. „Detalji zahtjeva” učitavaju pojedinačni zahtjev s periodom, područjima, uslovima i datumima odluka. Odobren zahtjev koji čeka uplatu prikazuje iznos, rok i uputstvo ili kontakt. Ribolovac može povući zahtjev koji je sam poslao dok čeka odluku. Završeni zahtjevi su sklopljeni pod „Raniji zahtjevi”. Cijeli tok opisuju [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md#zahtjev-ribolovca).

<a id="moja-clanstva"></a>

## Moja članstva

1. Na stranici udruženja ribolovac bira „Članstvo i članarina” i kategoriju. Ako prvo otvara profil, po povratku na stranicu otvara se izabrana ponuda.
2. Bira tekuću ili narednu kalendarsku godinu, po želji upisuje napomenu i provjerava iznos. Članstvo počinje 1. januara. Portal prikazuje posljednji uključeni dan, a API vraća prvi dan nakon isteka. Promjena cijene ili njene verzije zahtijeva novu provjeru.
3. Ribolovac može povući samo zahtjev koji je poslao svojom ulogom dok čeka odluku. Službenik odlučuje o zahtjevu i evidentira uplatu. Za period koji se preklapa s postojećim zahtjevom, odobrenim ili suspendovanim članstvom u istom udruženju portal ne prima novi zahtjev.
4. Pregled razdvaja odluku, iznos, stanje obaveze i [aktivnost članstva](Clanarina.md). Uz dug prikazuje rok i kontakt udruženja. Uz važeću uplatu prikazuje datum prijema. Storno uklanja taj datum. Dug ostaje vidljiv i nakon isteka sezone. Ranija članstva i zaključeni zahtjevi su sklopljeni.
5. Dugme „Otvori udruženje” vodi do ponude istog udruženja. Ako zahtjev za člansku dozvolu ne prođe provjeru, obrazac nudi prečice do članarine tog udruženja i vlastitih članstava.

<a id="clanska-kartica"></a>

## Članska kartica

U „Moja članstva” izaberite udruženje i sezonu pa „Članska kartica”. Odobrene sezone istog udruženja dijele [stalni članski broj](Clanstvo.md#odluke). Zahtjev koji čeka odluku, odbijen je ili otkazan nema karticu, čak i ako osoba ima broj iz prethodne sezone.

Kartica prikazuje ime i prezime iz evidencije osoba, udruženje, broj, kategoriju, period, status i vrijeme provjere u Sarajevu. Aktivno članstvo zahtijeva odobrenje, tekući period i izmirenu članarinu ili oslobađanje. Kartica razlikuje i neaktivno, buduće, isteklo, suspendovano i prekinuto članstvo. Na kartici nema iznosa, podataka za uplatu, datuma rođenja ni brojeva ličnih dokumenata.

Portal provjerava status pri otvaranju, povratku u prozor, svakih 10 sekundi dok je kartica vidljiva te prije preuzimanja PDF-a ili štampe. Ako provjera ne uspije, kartica se skloni do uspješne provjere. „Štampaj karticu” štampa samo karticu s vremenom generisanja. Za ribolov je potrebna zasebna dozvola. Kartica nema QR kod.

## Obavještenja

Od 28.12.2026. zvonce uz meni privatnog profila prikazuje broj nepročitanih obavještenja. Pregled se osvježava pri otvaranju zvonca, pri povratku na karticu preglednika i svake minute dok je stranica vidljiva. U ulozi udruženja zvonce je skriveno.

| Događaj | Šta se otvara |
| --- | --- |
| Odobren ili odbijen zahtjev za dozvolu, istekao rok za uplatu ili evidentirana uplata | Detalji tog zahtjeva |
| Izdavanje, istek ili opoziv dozvole | Odgovarajuća dozvola, po potrebi u otvorenoj historiji |
| Odobren ili odbijen zahtjev za članstvo ili evidentirana članarina | Članstvo u konkretnom udruženju i sezoni |
| Objava, ukidanje ili povlačenje potpune zabrane na [omiljenoj vodi](#obavjestenja-zabrane) | Voda u vodiču s aktuelnim zabranama i pravilima |

Otvaranje zvonca ne mijenja broj nepročitanih. Izbor stavke je označava pročitanom na svim uređajima i vodi na aktuelne podatke. Dugme „Označi sve kao pročitano” obuhvata samo prikazane stavke. Ako upis ne uspije, broj ostaje nepromijenjen i korisnik može ponoviti radnju.

Pregled sadrži najviše 100 najnovijih događaja od početka trenutne veze naloga i osobe. Za dozvole se uzima istih 100 dokumenata kao na ekranu „Moje dozvole”. Istek slijedi iz kraja važenja prema vremenu servera. Opozvana dozvola nema dodatno obavještenje o isteku. Stornirana uplata nestaje iz pregleda, a nova uplata iste obaveze daje novo obavještenje.

<a id="e-posta"></a>

## Obavještenja e-poštom

Ribolovac s povezanim nalogom dobija poruku kada udruženje odobri članstvo, evidentira uplatu članarine ili dozvole, izda dozvolu ili je opozove. Uplata i izdavanje su odvojeni događaji. Za besplatnu dozvolu nema poruke o uplati.

Veza u poruci vodi na prijavu u portal. Poslije prijave otvorite zvonce u privatnom profilu za detalje i trenutno stanje. U poruci nema priloga, javne veze na dokument, imena, broja dozvole, iznosa ili razloga opoziva. Čitanje e-pošte ne utiče na broj nepročitanih stavki u portalu.

Adresa se potvrđuje pri otvaranju profila ili povezivanju naloga i osvježava pri prijavi. Izmjena kontakta u evidenciji udruženja ne mijenja adresu za dostavu. Ako prijava ne potvrdi adresu, slanje prestaje do prijave s potvrđenom adresom. Prekid veze s osobom zaustavlja slanje po toj vezi.

## Pristup podacima

| Podatak | Ribolovac | Ribočuvar u provjeri | Službenik udruženja |
| --- | --- | --- | --- |
| Vlastite dozvole svih udruženja | Da | Ne, samo dozvole svog udruženja | Ne, samo dozvole svog udruženja |
| QR i dokument dozvole | Da, za važeće i buduće | Ne | Da |
| Datum rođenja i stanje provjere identiteta | Vlastite | Nosioca provjerene dozvole | Osoba udruženja |
| Ko je izdao ili opozvao dozvolu | Ne, samo udruženje, trenutak i razlog | Ne | Da |
| Zahtjev, iznos, rok i stanje uplate | Vlastiti (od V034) | Ne | Da, svog udruženja |
| Članstva i stanje članarine | Vlastiti (od V035) | Ne | Da, svog udruženja |
| Stalni članski broj | Vlastiti (od V036) | Ne | Da, u detaljima članstva svog udruženja |
| Obavještenja i oznake čitanja | Vlastita (od V037) | Ne | Ne |

<a id="odluke"></a>

## Odluke i pojednostavljenja

- **Prikaz bez mreže (UI-02).** Ribolovac može pokazati ranije preuzet PDF ili štampani dokument. Za pristup portalu i provjeru važenja potrebna je veza sa serverom.
- **QR bez potpisa, kao na papiru.** Snimak ekrana vodi na istu dozvolu i istog nosioca. Autentičnost potvrđuje provjera ribočuvara, a ne QR (OFF-03).
- **Vrijeme provjere dozvola.** Lista prikazuje stanje u trenutku učitavanja. Dugme „Osvježi” ili izbor obavještenja o opozivu ponovo učitava dozvole. Ribočuvar vidi opoziv odmah pri online provjeri.
- **Opoziv (DOZ-11).** Opoziv se odmah vidi u zvoncu. Kašnjenje ili neuspjeh dostave e-pošte ne utiče na važenje dozvole.
- **Bez plaćanja u portalu.** Ribolovac otvara profil, šalje i povlači zahtjeve, a plaća po uputstvu udruženja. Podatke iz profila zasad ne mijenja sam (OSO-09).
- **Svježa prijava se ne traži** za pregled dozvola, koji ribolovac otvara na vodi.

## Model i granice modula

- `access :: api` dobija `PortalAccounts.requireAngler`. Traži vlastitu važeću ulogu ribolovca izabranu kao kontekst i za tu transakciju je postavlja u bazi.
- `AnglerPermits` u modulu `permits`:
  1. osobu nalazi kroz aktivnu vezu `PersonAccount` iz `people :: model`;
  2. čita njene dozvole s verzijama proizvoda, područjima i udruženjem;
  3. čita zamjene i zabrane kroz `rules :: api`.
- Prikaz dozvole, područja i veze zamjene isti je kao u listi izdatih dozvola.
- Modul `membership` obrađuje pregled cijene, slanje i povlačenje. Za upis osobe u evidenciju poziva `people :: api`. Modul `billing` vraća članstva i članarine kroz isti izračun aktivnosti koji koristi evidencija udruženja.
- Modul `inbox` čita vlastite odluke, uplate, dozvole i promjene zabrana na omiljenim vodama u kontekstu ribolovca. Čuva potvrde čitanja, potvrđenu adresu povezanu s nalogom i red za slanje. Za SMTP koristi `notifications :: api`. Prikaz ne uključuje službenike, njihove bilješke ni dokumente osobe.

## Baza i RLS

Migracija V017 dodaje kontekst ribolovca i politike samo za čitanje.

- **Kontekst.** `people.angler_person()` vraća osobu koju predstavlja nalog prijavljenog korisnika. Vraća je samo dok važe korisnik, izabrana uloga ribolovca i veza naloga s osobom. Uloga se bira istim podešavanjem `ribolov.operation_assignment_id` kao kod službenika i ribočuvara.
- **Politike za čitanje.** Ribolovac čita:
  - svoju osobu;
  - svoje dozvole;
  - verzije proizvoda tih dozvola i njihova područja;
  - udruženja koja su ih izdala;
  - zabrane i nadležnost tih udruženja na područjima njegovih dozvola.
- **Šta ostaje skriveno.** Ribolovac ne vidi tuđe osobe, dozvole, zahtjeve, obaveze ni uplate, a ni brojače, provjere identiteta, događaje osobe i ovlaštenja ribočuvara.
- V034 uvodi [zahtjev za dozvolu](Zahtjevi_za_dozvole.md#baza-i-rls). V035 označava porijeklo zahtjeva za članstvo kolonom `from_portal`. RLS ograničava upis na vlastiti zahtjev i povlačenje, uz događaje u historiji. Jedinstveni indeks sprečava dva otvorena portalna zahtjeva iste osobe za istu godinu i udruženje. Službenik vidi podnosioca za svoje udruženje.
- **Otvaranje profila.** V033 dodaje poseban način rada za jednu transakciju, bez izabrane uloge. Dopušta samo vlastiti nalog, ulogu ribolovca, neprovjerenu osobu s vlastitom potvrđenom adresom i njihovu vezu.
- **Odvojenost.** Kontekst druge uloge, kao operatera, i prekinuta veza naloga ne daju nijednu dozvolu ni osobu.

Aplikacijski sloj provjerava ista pravila, tako da važe i na H2 bez RLS-a.

V037 dodaje vrijeme prve odluke o prijemu u članstvo. Za postojeće sezone preuzima ga iz historije odluka. Tabela `notifications.notification_read` povezuje potvrdu s aktivnom vezom naloga i osobe te s jednim zahtjevom, članstvom, dokumentom ili uplatom. RLS dopušta čitanje i unos vlastitih potvrda. Runtime račun nema prava izmjene ni brisanja.

V044 dodaje pregled `notifications.favorite_ban_event` za aktivnu vezu naloga i osobe, njene omiljene vode i javne objave nadležnog udruženja. Pregled izostavlja podatke o administratoru i razlog ukidanja. Potvrda čitanja povezana je sa zabranom preko stranog ključa `ban_id`. RLS pri unosu provjerava i vrstu događaja. Objava i ukidanje imaju odvojene potvrde. Promjene zabrana ne ulaze u red za slanje e-pošte.

V038 dodaje privatnu adresu u `notifications.angler_contact` i red za slanje u `notifications.angler_email`. Pri nadogradnji se preuzimaju samo potvrđene adrese iz prihvaćenih poziva za aktivne veze. Za ostale postojeće profile adresa se preuzima pri narednoj prijavi. Stari događaji se ne šalju retroaktivno.

PostgreSQL okidači upisuju stavku reda u transakciji odobrenja, uplate, izdavanja ili opoziva. Jedinstveni indeks sprečava dupliranje iste vrste poruke za isti izvor. RLS izdvaja red za pozadinski posao i otkriva adresu samo za odabranu dospjelu stavku. Prije slanja provjeravaju se veza, aktivnost naloga i uloga ribolovca. Preskaču se i stornirana uplata, odobrenje članstva koje više nije u stanju `APPROVED` te izdavanje dozvole koja je u međuvremenu istekla ili je opozvana.

### Dostava i provjera grešaka

- `ANGLER_EMAIL_ENABLED` uključuje obradu reda. Ako nije postavljen, prati `INVITATION_DELIVERY_ENABLED`. Dok je obrada isključena, stavke čekaju u bazi. Koriste se postojeći `SMTP_*` parametri. Veza za prijavu koristi adresu iz `WEB_URL` i putanju `/oauth2/authorization/keycloak`. Lokalni Mailpit prikazuje poruke na <http://localhost:8025>.
- Svakih 15 sekundi posao obrađuje do deset poruka, svaku u zasebnoj transakciji. Zaključani redovi se preskaču. Poslije neuspjeha novi pokušaj slijedi za 1, 2, 4 pa 8 minuta. Nakon petog neuspjeha u dnevnik se upisuje identifikator stavke bez adrese i sadržaja poruke. Prekid procesa nakon što SMTP prihvati poruku, a prije potvrde transakcije, može ponoviti istu poruku.
- Podrška s administrativnim pristupom bazi može pregledati neuspjele isporuke upitom ispod. Za ispravku problema sa SMTP-om ne ponavljati uplatu, izdavanje ili opoziv.

```sql
SELECT id, kind, attempts FROM notifications.angler_email
WHERE attempts = 5 AND sent_at IS NULL AND skipped_at IS NULL;
```

## API i web

`GET /api/v1/portal/notifications` vraća stavke i broj nepročitanih. `POST /api/v1/portal/notifications/read` prima `ids` i vraća osvježen pregled. Obje rute traže vlastitu ulogu ribolovca i isključuju keširanje. Upis zahtijeva CSRF token. Tuđi ili nedostupan ID odbija cijeli unos sa 404.

`GET /api/v1/portal/permits` traži zaglavlje `X-Access-Context` s ID-jem vlastite uloge ribolovca. Vraća osobu, dozvole i trenutak podataka, bez keširanja. Bez uloge odgovor je 400, a s drugom ulogom 403.

Od 24.12.2026. postoje i:

- `POST /api/v1/portal/profile` za otvaranje profila, bez zaglavlja `X-Access-Context`;
- `GET /api/v1/portal/permit-requests` i `GET /{id}` za vlastite zahtjeve;
- `POST /api/v1/portal/permit-requests/preview` za izračun bez upisa;
- `POST /api/v1/portal/permit-requests` za slanje i `POST /{id}/withdraw` za povlačenje.

Od 25.12.2026. pregled članstava je na `GET /api/v1/portal/memberships`. Na istoj putanji `POST /preview` računa iznos, `POST` šalje zahtjev s potvrđenom cijenom, a `POST /{id}/withdraw` prima verziju zahtjeva. Sve operacije koriste ulogu ribolovca. Za POST je potreban CSRF token.

`GET /api/v1/portal/memberships/{id}/card` vraća karticu odabrane sezone u vlastitom kontekstu ribolovca, uz `Cache-Control: no-store`. Za tuđu, neodobrenu ili nepostojeću sezonu vraća 404. Detalji su u [OpenAPI ugovoru](api/openapi.yaml).

U webu:

- `AnglerPermits` je ekran „Moje dozvole”, napravljen za širinu telefona;
- `PermitDocument` je premješten iz administracije, jer ga koriste i službenik i ribolovac;
- `shared/api/portal.ts` povezuje portal s API-jem za dozvole, zahtjeve i članstva.
- `AnglerMemberships` prikazuje vlastita članstva i članarine. `MembershipRequestForm` obrađuje prijavu za članstvo.
- `AnglerProfileForm` otvara profil, `PermitRequestForm` šalje zahtjev sa stranice udruženja, a `AnglerRequests` prikazuje „Moje zahtjeve”.

## Demo

Demo podaci prave nalog `demo.ribolovac@ribolov.local`, povezan s osobom Jelena Kovačević. Ona ima godišnju dozvolu za Vrbas, Ukrinu i Bočac, a na Bočcu važi zabrana. Vidi [VPS uputstvo](../infra/vps/README.md#demo-podaci).

<a id="sta-nije-obuhvaceno"></a>

## Šta nije obuhvaćeno

- Potpisani QR i provjera ribočuvara bez mreže (OFF-01, OFF-02).
- Posebno obavještenje o početku važenja buduće dozvole.
- Online plaćanje iz portala.
- Izmjena vlastitih podataka (OSO-09).
- Prihvatanje uslova korištenja pri otvaranju profila (OSO-02): tekst uslova još nije određen.

Provjeru profila i zahtjeva od 24.12.2026. navode [Zahtjevi za dozvole](Zahtjevi_za_dozvole.md#provjera).

## Provjera

Za obavještenja su 28.12.2026. lokalno provjereni sljedeći slučajevi.

- H2 i HTTP testovi pokrivaju odluke o zahtjevima, uplate, storno članarine, izdavanje, istek, provjeru uloge, CSRF i ponovljeno čitanje.
- PostgreSQL testovi s runtime računom provjeravaju izdvajanje vlastitih podataka, zabranu tuđeg upisa i brisanja, istovremeno označavanje na dva uređaja i novo obavještenje nakon opoziva.
- Testovi dostave (API-05, KP-34) provjeravaju odobrenje članstva, obje vrste uplata, izdavanje i opoziv, promjenu potvrđene adrese, prekid veze, privatnost poruka, neuspjeli SMTP i istovremene pokušaje slanja.
- Playwright s kontrolisanim API odgovorima provjerava zvonce, broj nepročitanih, greške čitanja i upisa, ponovni ulazak, otvaranje zahtjeva, sezone i ranije dozvole te prikaz na širini od 320 i 390 piksela.

Lokalno, 15.12.2026.:

| Provjera | Rezultat |
| --- | --- |
| Backend testovi bez PostgreSQL-a | Prošlo 88, od toga 1 nov za portal ribolovca |
| PostgreSQL integracijski testovi (`postgres-it`) | Prošlo 57, od toga 1 nov za portal ribolovca kroz RLS, na PostgreSQL-u 15 |
| Vue/TypeScript i produkcijski bundle | Prošlo |
| Browser scenarij | Prošlo, s kontrolisanim API odgovorima |
| Demo podaci | Dva pokretanja na PostgreSQL-u 15 sa svim migracijama, uz čitanje runtime računom demo ribolovca |

Testovi bez PostgreSQL-a pokrivaju:

- nalog bez veze, koji ne vidi osobu ni dozvole;
- vlastite dozvole, najnovije prvo: zamjenu poslije ispravke prezimena, buduću dozvolu sa zabranom u svom periodu i zamijenjenu dozvolu s razlogom i vezom zamjene;
- udruženje izdavaoca, područja i uslove;
- dozvole druge osobe, koje se ne vide;
- tuđi kontekst i kontekst operatera, koji se odbijaju;
- prekinutu vezu, poslije koje se ništa ne vidi;
- HTTP odgovore 200, 400 i 403, bez autora opoziva i bez keširanja.

PostgreSQL test radi runtime računom. Pokriva:

- pregled kroz politike ribolovca: udruženje izdavaoca i zabranu na području dozvole, bez zabrane drugog udruženja;
- šta runtime račun ribolovcu pokazuje:
  - samo njegovu dozvolu i osobu, verziju proizvoda s područjima, udruženje izdavaoca, njegovu zabranu i nadležnost;
  - nijedan zahtjev, proizvod, broj, obavezu, uplatu, povrat, registraciju, provjeru identiteta, događaj osobe, članstvo, ovlaštenje ni tuđi nalog;
- izmjenu dozvole i osobe, koja ne pogađa nijedan red, i odbijen upis;
- kontekst operatera i prekinutu vezu, s kojima se ne vidi ništa.

Browser scenarij, na širini telefona, pokriva:

- nalog bez veze, s porukom o povezivanju i bez izbora uloge;
- važeću dozvolu čiji QR se čita kao `RIBOLOV:DOZ:1:<broj>`, s nosiocem, područjem i zabranom;
- sklopljene ranije dozvole, s razlogom opoziva i brojem zamjene, bez QR koda;
- štampu, pri kojoj se vidi samo dokument;
- preuzimanje oba PDF-a poslije ponovne provjere na serveru, uz provjeru naziva i formata datoteke,
- odustajanje od preuzimanja ako je dozvola u međuvremenu opozvana ili provjera članstva ne uspije,
- širinu stranice, koja ne prelazi širinu ekrana.

Na pravom telefonu i kroz stvarni Keycloak tok još nije isproban. GitHub Actions za ovu izmjenu još nije pokrenut.
