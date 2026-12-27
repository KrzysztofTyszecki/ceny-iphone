# Ceny iPhone – widżet 2 × 1: iPhone 18 Pro Max 256 GB, UK vs Polska

Natywna aplikacja Android (Kotlin) z widżetem ekranu głównego 2 × 1, który pokazuje **najniższą zweryfikowaną cenę**
nowego, fabrycznie zapakowanego iPhone'a 18 Pro Max 256 GB (SIM-free, bez umowy, od wiarygodnego sprzedawcy):

```
┌──────────────────────────────┐
│ 🇬🇧 UK: 6 650 zł ▼          • │   ← cena UK przeliczona kursem NBP (z dostawą)
│ 🇵🇱 PL: 6 499 zł            │   ← cena w Polsce
└──────────────────────────────┘     • = status / dotknij, aby odświeżyć
```

Widżet nie zawiera żadnych wpisanych na sztywno cen. Dopóki nie ma zweryfikowanych danych, pokazuje „—".

**Drugi wariant – 512 GB.** Aplikacja monitoruje też iPhone'a 18 Pro Max **512 GB** w tych samych sklepach i według
tych samych zasad (przełącznik „256 GB · widżet / 512 GB" pod kursem). Widżet pokazuje wyłącznie 256 GB. Wariant 512 GB
ma własną historię, listę źródeł, odczyt z telefonu i powiadomienia (tytuł zaczyna się od „512 GB · …"). Progi 512 GB są
przesunięte o różnicę ceny katalogowej (7 799 zł zamiast 6 799 zł), czyli oznaczają te same rabaty: **≤ 7 500 zł** dobra,
**≤ 7 300 zł** bardzo dobra, **≤ 7 100 zł** doskonała oferta (`core/Products.kt`). Serwer publikuje osobny plik
`prices-512.json` obok `prices.json`; adresy stron produktów są w `config.toml` pod kluczami `urls_256` i `urls_512`.

---

## Spis treści
1. [Jak to działa](#1-jak-to-działa)
2. [Źródła cen – co ma oficjalne API, a co nie](#2-źródła-cen)
3. [Budowa APK – GitHub zbuduje ją za Ciebie](#3-budowa-apk)
4. [Instalacja i dodanie widżetu](#4-instalacja-i-dodanie-widżetu)
5. [Uruchomienie serwera z cenami (GitHub, za darmo)](#5-uruchomienie-serwera-z-cenami)
6. [Co oznaczają kolory, strzałki i kropka](#6-widżet-kolory-strzałki-kropka)
7. [Ograniczenia – przeczytaj koniecznie](#7-ograniczenia)
8. [Decyzje techniczne](#8-decyzje-techniczne)
9. [Struktura projektu i testy](#9-struktura-projektu-i-testy)
10. [Format feedu `prices.json`](#10-format-feedu-pricesjson)

---

## 1. Jak to działa

```
 GitHub Actions (2× dziennie)                         Telefon (co 6 h + ręcznie)
┌─────────────────────────────────┐   prices.json   ┌──────────────────────────────────┐
│ backend/aggregator.py            │ ──────────────▶ │ WorkManager → PriceSyncWorker     │
│  • Amazon Creators API / Keepa   │  (GitHub Pages) │  • pobiera prices.json            │
│  • feedy afiliacyjne (Awin, …)   │                 │  • pobiera kurs GBP/PLN z NBP     │
│  • schema.org ze stron produktów │                 │    (zapasowo EBC)                 │
│  • filtr: nowy, SIM-free, bez    │                 │  • waliduje, scala, liczy progi   │
│    umowy, sprzedawca = sam sklep │                 │  • DataStore + historia zmian     │
└─────────────────────────────────┘                 │  • odświeża widżet                │
                                                    └──────────────────────────────────┘
```

**Dlaczego serwer, a nie pobieranie cen bezpośrednio na telefonie?**
* Żaden z wymienionych sklepów nie ma publicznego API cen dla konsumentów. Legalne, stabilne kanały (Amazon Creators API,
  feedy afiliacyjne) wymagają kluczy, których **nie wolno** umieszczać w APK.
* Strony sklepów zmieniają się – poprawka parsera na serwerze nie wymaga nowego APK.
* Jedno zapytanie na sklep 2× dziennie z serwera zamiast z każdego telefonu = mniejsze ryzyko blokad i mniejsze zużycie baterii.

Kurs walut telefon pobiera sam, bezpośrednio z oficjalnego API NBP (tabela A, kurs średni). Cena UK w PLN =
`(cena + standardowa dostawa) × kurs GBP/PLN`, bez cła i opłat importowych.

**Zasady, których aplikacja pilnuje (kod: `core/PriceLogic.kt`, testy w `app/src/test`):**
* oferta starsza niż **72 h** nie jest pokazywana (ani w widżecie, ani jako najlepsza),
* nieudana aktualizacja → zostają ostatnie poprawne ceny (do 72 h), błąd jest pokazany **w aplikacji**, widżet ma tylko żółtą kropkę,
* brak aktualnego kursu (starszy niż 7 dni) → cena UK jest ukryta („—"), zamiast pokazywać nieprawdziwą wartość,
* odrzucane są: oferty używane/odnowione/outlet, z umową lub simlockiem, od sprzedawców marketplace, z inną pojemnością,
  akcesoria, ceny poza zakresem sensowności (np. raty), ceny bez linku https,
* zapisywana jest data i godzina ostatniej **poprawnej** aktualizacji oraz ostatniej próby.

---

## 2. Źródła cen

| Sklep | Oficjalne API cen? | Legalny i stabilny sposób (w `backend/config.toml`) | Stan po instalacji |
|---|---|---|---|
| **Amazon UK** | **Tak** – Amazon **Creators API** (następca PA-API 5, wycofanego w 2026 r.) | `amazon-creators-api` – darmowe, ale wymaga zaakceptowanego konta Amazon Associates UK i co najmniej 10 sprzedaży z linków partnerskich w ostatnich 30 dniach. Alternatywa: `keepa-api` (oficjalne, **płatne** API Keepa). Scrapowanie amazon.co.uk jest zabronione regulaminem – nie jest używane. | wyłączony, dopóki nie dodasz ASIN-ów i kluczy |
| **Currys** | Nie (publicznie) | `awin-feed` – oficjalny, codzienny feed produktowy Currys w sieci **Awin** (program 1599) po akceptacji jako wydawca. Zapasowo `structured-data` (adresy produktów już wpisane). | działa od razu przez `structured-data`*, feed po dodaniu sekretu |
| **John Lewis** | Nie | Katalog produktów w programie partnerskim (**Impact**) → `merchant-feed` (format Google). Zapasowo `structured-data` (adres wpisany). | `structured-data`* od razu |
| **Apple UK** | Nie | `apple-store` – strona „Buy iPhone 18 Pro" zawiera listę wszystkich wariantów (nazwa z pojemnością i kolorem + cena); JSON-LD podaje tylko „od … do …". Nieoficjalne – zmiana strony = błąd źródła. | działa od razu (serwer) |
| **Media Expert** | Nie | Własny program partnerski Media Expert (także w Webgains) → feed XML (`merchant-feed`). Zapasowo `structured-data` (4 kolory wpisane). | `structured-data`* od razu |
| **RTV Euro AGD** | Nie | Własny Program Partnerski euro.com.pl → feed (`merchant-feed`). Zapasowo `structured-data` (adresy wpisane). | `structured-data`* od razu |
| **OleOle** (grupa Euro-net) | Nie | `structured-data` (po 4 kolory dla 256 i 512 GB); outlet i obcy sprzedawcy są odrzucani. | `structured-data`* od razu |
| **MediaMarkt** | Nie | Program partnerski (sieci afiliacyjne) → `merchant-feed`. Zapasowo `structured-data` (adresy ofert samego MediaMarkt wpisane; oferty marketplace są odrzucane). | `structured-data`* od razu |
| **x-kom** | Nie | Program SalesMasters x-kom → feed, jeśli dostępny. Zapasowo `structured-data` (adres wpisany). | `structured-data`* od razu |
| **Morele** | Nie | Feed z programu partnerskiego (format Google lub Ceneo XML). Zapasowo `structured-data` (4 karty wpisane) – przyjmowane tylko, gdy strona jawnie podaje Morele jako sprzedawcę (dużo kart to „Market"). | `structured-data`* od razu |
| **iDream** (Apple Premium Partner) | Nie | `structured-data` (256 GB: 2 kolory, 512 GB: 4 kolory). | `structured-data`* od razu |
| **iSpot** (Apple Premium Partner) | Nie | `structured-data` (256 GB: 3 kolory, 512 GB: 4 kolory). Blokuje serwer GitHuba → czyta telefon. | odczyt z telefonu |
| **Kurs GBP/PLN** | **Tak** – NBP API (`api.nbp.pl`), zapasowo EBC (`data-api.ecb.europa.eu`) | pobierany bezpośrednio przez telefon | działa od razu |

**Odczyt z telefonu.** Część sklepów (np. Currys, x-kom, RTV Euro AGD) blokuje ruch z serwerów GitHuba. Dla każdego sklepu,
którego serwer nie mógł odczytać (status „błąd"), aplikacja sama pobiera jego strony produktów przez sieć telefonu –
sklep z udanym odczytem najwyżej co ~11 h automatycznie (po ręcznym odświeżeniu co 30 min), a sklep, którego poprzedni
odczyt się nie udał – przy każdym odświeżeniu. Różne sklepy czyta równolegle, do jednego sklepu wysyła zapytania po kolei
z robots.txt, uczciwym User-Agentem i 3-sekundowymi przerwami. Ostatni wynik telefonu (cena albo błąd z opisem i godziną)
zostaje widoczny przy sklepie do następnego odczytu; strony są kompresowane, więc to zwykle kilkaset KB na stronę. Lista sklepów i adresów przychodzi z serwera
(sekcja `device` w `prices.json`, budowana z `config.toml`), więc dodanie adresu nie wymaga nowego APK. Te same reguły
(nowy, SIM-free, bez umowy, sprzedawca = sklep) sprawdza kod `core/Matching.kt`. Funkcję można wyłączyć w ⚙.
W zestawieniu takie ceny mają źródło „strona produktu – odczyt z telefonu".

\* `structured-data` = dane schema.org (JSON-LD / microdata), które sklepy publikują na stronach produktów dla wyszukiwarek.
To **nie jest** oficjalne API. Adapter respektuje `robots.txt` (18.12.2026 sprawdziłem: robots.txt Currys, John Lewis,
x-kom, MediaMarkt i RTV Euro AGD nie blokują tych stron produktów), przedstawia się uczciwym User-Agentem i pobiera każdą
stronę najwyżej 4× dziennie. Brak dostępu do `robots.txt` jest traktowany zgodnie z RFC 9309: odpowiedź 4xx (także
401/403) = brak ograniczeń, 429/5xx/błąd sieci = nic nie pobieramy. Jeśli sklep odmówi strony produktu (401/403/429),
serwer i telefon nie wysyłają mu już kolejnych zapytań w tym przebiegu – blokad nie obchodzimy. Mimo to sklep może zablokować ruch z serwerów GitHuba (Cloudflare/Akamai) albo zmienić stronę –
wtedy źródło ma status „błąd" i aplikacja zachowuje ostatnią poprawną cenę maks. 72 h. **Najstabilniejsze są feedy
afiliacyjne i API** – warto o nie wystąpić.

---

## 3. Budowa APK

### Najprościej: APK zbuduje GitHub (bez Android Studio, za darmo)

W repozytorium są dwa automaty GitHub Actions:
* `build-apk` – kompiluje aplikację na serwerach GitHuba, uruchamia testy i publikuje gotowy plik `.apk` w zakładce
  **Releases**; adres feedu z cenami jest wpisywany do aplikacji automatycznie,
* `price-feed` – 4× dziennie zbiera ceny i publikuje `prices.json` na GitHub Pages (patrz sekcja 5).

Jednorazowa konfiguracja (ok. 10 min, potrzebny komputer z przeglądarką – tylko do wgrania plików):

1. Załóż darmowe konto na github.com → **New repository** → nazwa np. `ceny-iphone`, widoczność **Public** → *Create repository*.
2. *Settings → Pages → Build and deployment → Source:* **GitHub Actions**.
3. Rozpakuj `CenyiPhone.zip` na komputerze. W repozytorium kliknij **uploading an existing file** i przeciągnij
   **zawartość** folderu `CenyiPhone` (foldery `app`, `backend`, `gradle`, `.github` i pliki z katalogu głównego) → *Commit changes*.
   Folder `.github` jest ukryty – na macOS pokaż ukryte pliki skrótem `Cmd + Shift + .`, w Windows: Eksplorator → Widok → Ukryte elementy.
   Sprawdź po wgraniu, że w repozytorium jest `.github/workflows/build-apk.yml`. Jeśli go brakuje, kliknij
   *Add file → Create new file*, wpisz tę ścieżkę jako nazwę i wklej treść pliku.
4. Zakładka **Actions** → jeśli GitHub zapyta, włącz workflowy. Oba ruszą same po wgraniu plików
   (albo: *build-apk → Run workflow* i *price-feed → Run workflow*).
5. Po 5–10 minutach: strona repozytorium → **Releases** → najnowsza wersja → plik `CenyiPhone-1.0.N.apk`.

Jeśli kompilacja się nie powiedzie (czerwony krzyżyk w Actions), otwórz log kroku „Testy i budowa APK” i wyślij mi
jego końcówkę albo zrzut ekranu – poprawię kod.

**Aktualizacje:** każda zmiana w katalogu `app/` buduje nową wersję z wyższym numerem. Kolejne wersje są podpisane tym samym
kluczem, więc instalują się na poprzednią bez utraty historii cen. Klucz „sideload” workflow tworzy sam i trzyma w cache
repozytorium. Jeśli wolisz własny klucz, dodaj sekrety `SIGNING_KEYSTORE_BASE64` (plik .jks w base64),
`SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. Zmiana klucza wymaga jednorazowej reinstalacji aplikacji.

### Alternatywa: Android Studio (też bezpłatne)

Android Studio jest darmowe w całości, łącznie z budowaniem APK. Płatne plany dotyczą tylko asystenta AI Gemini w Android Studio.
*File → Open* → katalog `CenyiPhone` → poczekaj na synchronizację Gradle → *Build → Build App Bundle(s) / APK(s) → Build APK(s)*.
Gotowy plik: `app/build/outputs/apk/debug/app-debug.apk`. Adres feedu wpisz wtedy w aplikacji (⚙) albo w `local.properties`
jako `priceFeedUrl=https://krzysztoftyszecki.github.io/ceny-iphone/prices.json`.

Wiersz poleceń (z zainstalowanym Android SDK): `./gradlew testDebugUnitTest assembleDebug`.

---

## 4. Instalacja i dodanie widżetu

1. Na telefonie otwórz w przeglądarce `https://github.com/KrzysztofTyszecki/ceny-iphone/releases/latest` i stuknij plik `.apk`.
2. Otwórz pobrany plik i zezwól przeglądarce na instalację aplikacji z tego źródła („Instaluj nieznane aplikacje”).
   Google Play Protect może pokazać ostrzeżenie o nieznanej aplikacji – to normalne przy instalacji spoza Sklepu Play
   (*Więcej szczegółów → Zainstaluj mimo to*).
3. Uruchom **Ceny iPhone**. Adres feedu jest już wpisany (zmienisz go w ⚙).
4. Przytrzymaj palec na pustym miejscu ekranu głównego → **Widżety** → **Ceny iPhone** → przeciągnij widżet **2 × 1**.
5. (Zalecane) *Ustawienia → Aplikacje → Ceny iPhone → Bateria → Bez ograniczeń* – na telefonach Xiaomi, Huawei, Oppo,
   Samsung z agresywnym oszczędzaniem energii inaczej system może opóźniać aktualizacje w tle.

Dotknięcie cen otwiera aplikację z pełnym zestawieniem. Dotknięcie kropki po prawej uruchamia **ręczne odświeżenie**.

---

## 5. Uruchomienie serwera z cenami

Serwer to `backend/aggregator.py` (sama biblioteka standardowa Pythona 3.11+) uruchamiany przez workflow `price-feed`
w tym samym repozytorium; wynik trafia na GitHub Pages: `https://krzysztoftyszecki.github.io/ceny-iphone/prices.json`.
Koszt: 0 zł (konto GitHub Free, repozytorium publiczne – w plikach nie ma żadnych sekretów).

1. W `backend/config.toml` (można edytować w przeglądarce, ikoną ołówka) zmień `user_agent` (adres repozytorium) i uzupełnij,
   co masz: adresy produktów (`urls`) dla Media Expert / Morele / iDream, ASIN-y Amazon, EAN-y (`gtins` – najpewniejsze dopasowanie).
2. Sekrety (*Settings → Secrets and variables → Actions → New repository secret*) – tylko te, które masz:

   | Sekret | Skąd |
   |---|---|
   | `AMAZON_CREATORS_CLIENT_ID`, `AMAZON_CREATORS_CLIENT_SECRET`, `AMAZON_PARTNER_TAG` | Associates Central UK → Creators API |
   | `KEEPA_API_KEY` | keepa.com → API (płatne) |
   | `AWIN_FEED_URL` | Awin → Toolbox → Create-a-Feed (CSV, gzip) dla Currys – link zawiera klucz API |
   | `JOHNLEWIS_FEED_URL`, `MEDIAEXPERT_FEED_URL`, `RTVEURO_FEED_URL`, `MEDIAMARKT_FEED_URL`, `XKOM_FEED_URL`, `MORELE_FEED_URL` | link do feedu XML z programu partnerskiego (format Google Merchant; Morele – Ceneo) |

3. *Actions → price-feed → Run workflow*. W logu kroku „Pobierz i zweryfikuj ceny” widać status każdego sklepu
   i powód odrzucenia ofert.

Nowy adres produktu najprościej sprawdzić workflowem **inspect-page** (*Actions → inspect-page → Run workflow*, wklej adres
i nazwę sklepu): log pokazuje, co strona publikuje i czy oferta zostałaby przyjęta.

Lokalnie: `python3 backend/aggregator.py --out-dir public` (opcjonalnie `--only x-kom`, `--variant 512`).
Testy serwera: `python3 -m unittest discover -s backend/tests`.

Zamiast GitHuba możesz uruchamiać agregator z crona na dowolnym serwerze / Raspberry Pi i wystawić `prices.json` przez HTTPS –
adres domowy bywa rzadziej blokowany przez sklepy niż serwery w chmurze.

---

## 6. Widżet: kolory, strzałki, kropka

| Element | Znaczenie |
|---|---|
| kwota w kolorze neutralnym | cena powyżej 6 500 zł |
| **zielony** | ≤ 6 500 zł – dobra oferta |
| **mocniejszy zielony** | ≤ 6 300 zł – bardzo dobra oferta |
| **złoty akcent** | ≤ 6 100 zł – doskonała oferta |
| ▼ / ▲ | ostatnia zmiana najniższej ceny (spadek / wzrost) z ostatnich 7 dni |
| „—" | brak aktualnej, zweryfikowanej oferty (lub brak kursu dla UK) |
| kropka zielona | ostatnia aktualizacja poprawna, < 26 h temu |
| kropka żółta | ostatnia próba nieudana albo dane starsze niż 26 h (szczegóły w aplikacji) |
| kropka niebieska | trwa odświeżanie |
| kropka szara | jeszcze nie pobrano danych |

**Powiadomienia o promocjach** (domyślnie włączone, ⚙ → „Powiadomienia o promocjach"; Android 13+ pyta o zgodę):
* najniższa cena weszła w lepszy próg (≤ 6 500 / 6 300 / 6 100 zł) – zawsze,
* najniższa cena spadła o co najmniej 100 zł od ostatniego punktu odniesienia; dla UK liczy się obniżka w sklepie
  (w GBP), a nie sam ruch kursu,
* po wzroście ceny punkt odniesienia idzie w górę, więc kolejna obniżka znów powiadomi; ta sama cena nie powiadamia dwa razy.
Powiadomienie ma przycisk „Otwórz ofertę". Logika: `core/Alerts.kt` (testy: `AlertsTest`). Opóźnienie wykrycia: serwer
sprawdza ceny 4× dziennie, telefon pobiera feed co ~6 h, a strony sklepów blokujących serwer czyta co ~12 h.

Progi są w `app/src/main/java/pl/cenyiphone/core/Rules.kt` (osobno dla UK i PL). Kolory w `res/values*/colors.xml`
(warianty jasny/ciemny; od Androida 12 tło i tekst neutralny biorą kolory z palety systemu – Material You).

Aplikacja pokazuje: najniższą cenę w UK i w PL, sklep, sprzedawcę (✓ zweryfikowany), dokładną cenę i walutę źródłową, koszt
dostawy, cenę UK po przeliczeniu, kolor, dostępność, link do produktu, kurs GBP/PLN z numerem tabeli NBP i datą, pozostałe
oferty, historię zmian cen, status każdego źródła oraz datę ostatniego sprawdzenia i ostatniej poprawnej aktualizacji.

---

## 7. Ograniczenia

* **APK nie zostało zbudowane w środowisku, w którym powstał projekt** (brak Android SDK i dostępu do repozytoriów Maven).
  Logika rdzenia (`core/`: walidacja, scalanie, progi, parsery feedu i kursów, formatowanie, rozmiary widżetu) została
  skompilowana kompilatorem Kotlina i przechodzi 59 testów jednostkowych; serwer przechodzi 28 testów na danych syntetycznych.
  Warstwa Androida (widżet, WorkManager, DataStore, Compose) była starannie przejrzana, ale pierwszą kompilację zrobi
  workflow `build-apk` na GitHubie (albo Android Studio) – jeśli coś się nie skompiluje, log wskaże dokładne miejsce.
* **Ceny ze stron sklepów nie były sprawdzone na żywo** z tego samego powodu – pierwszy przebieg w GitHub Actions pokaże w logu,
  które sklepy oddają dane schema.org, a które blokują automat.
* Bez kluczy API / feedów **Amazon UK nie będzie monitorowany** (scrapowanie Amazona jest zabronione). Creators API wymaga
  konta Associates spełniającego warunki Amazon; Keepa jest płatne.
* **Feedy afiliacyjne** wymagają akceptacji przez sklep/sieć i bywają aktualizowane raz dziennie – cena może się różnić
  od bieżącej o kilka godzin.
* **Brak internetu w telefonie** (słaby zasięg, roaming, oszczędzanie baterii blokujące sieć w tle) nie jest traktowany jak
  błąd sklepu: sklep, którego telefon nie zdążył sprawdzić, zachowuje status i cenę z ostatniego udanego odczytu (maks. 72 h,
  z datą tamtego odczytu), a aplikacja ponawia próbę, gdy wróci sieć. Automatyczne sprawdzanie co 6 h uruchamia się tylko
  przy dostępnym internecie. Jeśli telefon często odcina aplikacji sieć w tle, ustaw dla niej baterię „bez ograniczeń".
* **Sklep może odmawiać odczytu także telefonowi** (np. x-kom: HTTP 403). Taki sklep ma szary status „⊘ sklep blokuje
  odczyt" zamiast czerwonego błędu i nie trafia do ostrzeżeń; telefon próbuje przy każdym odświeżeniu (jedno zapytanie,
  bez podszywania się pod przeglądarkę), a cena pojawia się sama, gdy sklep ją przepuści.
* **Odczyt z telefonu też może zostać zablokowany** (sklep może odrzucać każdy automat, niezależnie od sieci). Wtedy w
  zestawieniu źródło ma status „serwer: …; telefon: …" i aplikacja zachowuje ostatnią poprawną cenę maks. 72 h.
* **GitHub wyłącza harmonogram** workflow w repozytorium publicznym po 60 dniach bez żadnej aktywności (przyjdzie e-mail;
  wystarczy kliknąć „Enable workflow" albo zrobić dowolny commit). Wtedy aplikacja po 72 h przestanie pokazywać ceny i zgłosi,
  że serwer nie aktualizuje danych.
* **WorkManager** gwarantuje wykonanie, ale nie dokładną godzinę – w trybie Doze system może przesunąć aktualizację; okres
  6 h daje zapas, by ceny były sprawdzane co najmniej raz dziennie.
* **Android 10–11:** kolory kwot zmieniają się po przełączeniu trybu jasny/ciemny dopiero przy następnym odświeżeniu widżetu
  (od Androida 12 natychmiast – kolory są rozwiązywane przez launcher).
* Kurs NBP to kurs średni – nie uwzględnia spreadu karty ani kosztów przewalutowania; zgodnie z wymaganiami pominięte są cło,
  VAT importowy i opłaty importowe (przy zakupie w UK z dostawą do PL realnie wystąpią).
* Dopasowanie produktu opiera się na nazwie (+ adresie strony) i słowach wykluczających; najpewniejsze jest dodanie EAN-ów
  wariantów do `gtins`. Sprzedawca „zweryfikowany" = sam sklep z listy `seller_allow` (marketplace jest odrzucany).

---

## 8. Decyzje techniczne

* **AppWidgetProvider + RemoteViews zamiast Jetpack Glance** – w tak małym widżecie liczy się precyzja: rozmiar tekstu jest
  dobierany do realnego rozmiaru widżetu (Android 12+: osobny układ dla każdego rozmiaru zgłoszonego przez launcher), kolory
  progów są rozwiązywane z zasobów przez launcher (natychmiastowa zmiana motywu), brak runtime'u Compose w procesie widżetu.
* **Rozmiar tekstu w dp, nie sp** – w 2 × 1 dwie linie muszą się zmieścić zawsze; przy dużym powiększeniu czcionki systemowej
  tekst w sp zostałby obcięty. Zamiast tego kwota jest maksymalnie duża dla danego rozmiaru widżetu (powiększ widżet, by
  powiększyć tekst). Widżet ma pełne opisy dla TalkBack.
* **DataStore (Preferences) + ręczna serializacja JSON** – mały stan (oferty, kurs, ≤ 400 wpisów historii), zapis atomowy,
  brak generowania kodu (bez KSP/wtyczki serializacji) i brak refleksji, więc R8 nie wymaga reguł.
* **WorkManager**: okresowo co 6 h; ręczne odświeżenie jako praca „expedited" (na Androidzie 10–11 z krótkim, cichym
  powiadomieniem – wymóg systemu).
* **Minimalny Android 10 (API 29)**, target API 35.

---

## 9. Struktura projektu i testy

```
CenyiPhone/
├── app/src/main/java/pl/cenyiphone/
│   ├── core/        czysta logika (bez Androida): modele, progi, walidacja, scalanie, parsery, formatowanie
│   ├── data/        HTTP (OkHttp), klienci feedu i kursów, DataStore, SyncRepository
│   ├── work/        PriceSyncWorker, harmonogram, powiadomienie (Android 10–11)
│   ├── widget/      PriceWidgetProvider, WidgetRenderer
│   └── ui/          MainActivity, ekran Compose, motyw
├── app/src/main/res/  layout/widget_price.xml, xml/price_widget_info.xml, kolory jasne/ciemne/Material You
├── app/src/test/      testy JUnit logiki
├── backend/           agregator (Python), config.toml, adaptery źródeł, testy + dane testowe
└── .github/workflows/  build-apk.yml (APK → Releases), price-feed.yml (ceny → Pages)
```

* Android: `./gradlew testDebugUnitTest`
* Serwer: `python3 -m unittest discover -s backend/tests`

---

## 10. Format feedu `prices.json`

```json
{
  "schema": 1,
  "product": "iphone-18-pro-max-256",
  "generatedAt": "2026-12-18T04:17:42Z",
  "offers": [
    {
      "market": "UK", "shop": "Currys", "seller": "Currys", "sellerVerified": true,
      "title": "APPLE iPhone 18 Pro Max - 256 GB, Glacier", "color": "Glacier",
      "price": 0.0, "currency": "GBP", "shipping": 0.0,
      "availability": "in_stock", "availabilityText": "In stock",
      "condition": "new", "simFree": true, "contract": false,
      "url": "https://www.currys.co.uk/products/…", "checkedAt": "2026-12-18T04:16:10Z", "source": "awin-feed"
    }
  ],
  "sources": [
    { "shop": "Currys", "market": "UK", "status": "ok", "method": "awin-feed", "message": null,
      "checkedAt": "2026-12-18T04:16:10Z", "offers": 1, "rejected": {"inna pojemność": 3} }
  ]
}
```
(Przykład pokazuje tylko strukturę – wartości liczbowe są zerowe celowo.)

* `availability`: `in_stock` | `limited` | `preorder` | `out_of_stock` | `unknown`
* `status` źródła: `ok` | `no_match` (sklep odpowiedział, ale nic nie spełnia kryteriów) | `error` (aplikacja zachowuje
  poprzednią cenę tego sklepu do 72 h) | `disabled` (brak kluczy/adresów)
* Aplikacja niezależnie od serwera ponownie sprawdza każdą ofertę (waluta, stan, SIM-free, umowa, sprzedawca, zakres ceny,
  https, wiek) – brakujące pole jest traktowane najostrożniej, jak to możliwe.
