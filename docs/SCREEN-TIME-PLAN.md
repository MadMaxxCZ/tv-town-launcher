# Plán: Čas u TV (rodičovský zámek, rozvrh, přestávky)

Stav: **fáze 1–3 jsou v kódu** (prosinec 2026); zatím nevyzkoušeno na TV ani s ntfy. Inspirace: screenusage.app.

## 1. Co má funkce umět

1. **Volná okna pro celou TV** – např. Po–Pá 7:00–9:00 a 16:00–18:00, So–Ne 8:00–19:00. Mimo okna je
   potřeba zadat kód.
2. **Volná okna pro jednotlivé aplikace** – stejné jako výše, ale jen pro jednu aplikaci (např. SmartTube
   jen Pá–Ne odpoledne).
3. **Aplikace vždy na kód** – TV je volná, ale SmartTube (nebo YouTube, Netflix…) se otevře jen po zadání kódu.
4. **Kód z ovladače** – sekvence šipek ↑ ↓ ← → potvrzená OK. Na obrazovce se neukazuje, která šipka byla
   zmáčknuta, jen stejné tečky. Po kódu volba: **15 / 30 / 60 / 120 minut / vlastní počet minut**.
5. **Přestávky** – pro celou TV nebo pro aplikaci: např. každých 55 minut 5 minut pauza. Během pauzy se video
   zastaví a ukáže se odpočet.
6. **Denní limit** – např. max 2 h denně pro celou TV nebo pro aplikaci (počítá se i ve volném okně).
7. **Žádost na telefon rodiče** – dítě na zámku vybere „Požádat o 30 minut“, rodiči přijde notifikace
   s tlačítky *Povolit 15 / 30 / 60* a *Zamítnout*. Bez instalace aplikací mimo Google Play (viz bod 6a).
8. **Nastavení z telefonu** – skrytá rodičovská stránka, chráněná kódem (viz bod 6b).

Rozhodnuto: **jeden společný kód**, žádné profily. Při zámku celé TV **TV Town zůstává použitelné**
(procházení, přehledy), ale nic se z něj nepustí: spuštění aplikace, přehrávání z disku, My Music,
trailery a videa z Useful Extras ukážou zámek.

## 2. Na čem to postavíme (co už TV Town má)

| Potřeba | Co už existuje | Soubor |
|---|---|---|
| Vědět, která aplikace je vepředu | Home helper (služba usnadnění) dostává `TYPE_WINDOW_STATE_CHANGED` a drží `front` | `HomeKeyService.java` |
| Kreslit přes jinou aplikaci | Okno `TYPE_ACCESSIBILITY_OVERLAY` (rohové poznámky, „Uložit?“) | `SaveNote.java` |
| Brát tlačítka ovladače i v cizí aplikaci | `FLAG_REQUEST_FILTER_KEY_EVENTS` + `onKeyEvent`, zapíná se jen na chvíli (`filterKeys`) | `HomeKeyService.java` |
| Zastavit přehrávání | `MediaSessionManager` přes Notification access | `TvTools.nowPlaying`, `MediaWatch` |
| Vrátit helper po restartu / force stopu | `ServiceRepair` (s `WRITE_SECURE_SETTINGS`) | `ServiceRepair.java` |
| Nastavení v Customize | `GlassSheet` sekce v `HomeView` (`addSection`, `"f:" + …`) | `HomeView.java` |
| Zálohy nastavení | `Backup.FILES` | `Backup.java` |
| Překlady | `L10n.t(...)` + `assets/lang/cs.json` | `L10n.java` |

Nepotřebujeme žádná nová oprávnění. Všechno jede přes home helper, který uživatelé už zapínají při
uvítání. Bez něj zámek nefunguje a nastavení to musí jasně říct.

**Rozhodnutí:** zámek je překryvné okno home helperu nad běžící aplikací, ne přesměrování do TV Town.
Aplikace zůstane pod ním (video se jen pozastaví), takže po zadání kódu nebo po přestávce se pokračuje
přesně tam, kde se skončilo. Tlačítka se chytají jen dokud je zámek vidět. Repo už ví, že trvalé
chytání tlačítek kazí držení hlasitosti, takže tohle omezení zůstává.

## 3. Datový model

Nový soubor nastavení `screentime` (SharedPreferences, pravidla jako JSON):

```
enabled: bool
codeHash: sha256(salt + "UUDLR…")        // nikdy ne samotný kód
salt, recoveryHash                       // záchranný kód, ukáže se jednou při nastavení
tv: {
  windows: [ {days: 0b0011111, from: 420, to: 540}, … ]   // minuty od půlnoci; to < from = přes půlnoc
  whenNoWindows: "free" | "locked"                         // prázdný rozvrh = volno, nebo vše na kód
  break: {everyMin: 55, lengthMin: 5} | null
  dailyMin: 120 | null                                     // denní limit
}
parentPhone: { server: "https://ntfy.sh", askTopic: "<náhodných 24 znaků>", replyTopic: "<jiných 24>" } | null
apps: {
  "com.teamsmart.videomanager.tv": { mode: "code" },            // vždy na kód
  "com.google.android.youtube.tv": { mode: "schedule", windows: [...], break: {...} },
  "cz.ceskatelevize.ivysilani":    { mode: "free" }             // povolená i mimo okna TV (výjimka)
  // nezmíněné aplikace = "inherit" (řídí se celou TV)
}
lockTvSettings: true                     // nastavení TV vždy na kód (viz bezpečnost)
```

Běhový stav (soubor `screentime_state`, **ne** v záloze):

```
grant: {scope: "tv" | pkg, untilWall, untilElapsed}   // odemčeno na X minut
usage: {tv: {usedMs, lastTick}, pkg: {...}}            // nepřetržité používání pro přestávky
today: {date, tvMs, pkg: ms}                            // denní limit a přehled „Dnes“
pending: {nonce, minutes, scope, askedAt}               // čekající žádost na telefon
breakUntil: {scope → elapsed}
fails, coolDownUntil                                    // špatné pokusy
```

Do `Backup.FILES` přidat `screentime` **bez** `codeHash/salt/recoveryHash` (záloha leží na disku, kam
se dostanou i děti; po obnovení se kód nastaví znovu).

## 4. Logika rozhodování (`ScreenTime.java`, čistá a testovatelná)

`Decision check(Rules r, State s, String pkg, ZonedDateTime now, long elapsed)` vrací
`ALLOW` / `NEED_CODE(scope)` / `BREAK(scope, remainingMs)`.

Pořadí:

1. Zámek vypnutý, TV Town samo (bez zámku celé TV), systémové UI, klávesnice → `ALLOW`.
2. Běží přestávka pro TV nebo pro tuto aplikaci → `BREAK`.
3. Platné odemčení (grant) pro TV nebo pro tuto aplikaci → `ALLOW` (přestávky ale počítáme dál).
4. Režim aplikace: `code` → `NEED_CODE(app)`; `free` → `ALLOW`; `schedule` → podle jejích oken.
5. `inherit` → podle oken celé TV; mimo okno `NEED_CODE(tv)`.
6. Čas přestávky: když `usedMs ≥ everyMin` → začne `BREAK`.
7. Denní limit vyčerpaný → `NEED_CODE(scope)` (i ve volném okně; grant ho přebije).

Zámek celé TV a TV Town samo: `HomeView` a ostatní aktivity se před spuštěním čehokoli (aplikace z doku,
Resume, přehrávač My Movies, My Music, trailer, YouTube z Useful Extras) zeptají `ScreenTime.mayPlay(...)`.
Když ne, ukážou stejný zámek (tady jako normální view v TV Town, ne overlay).

Počítání pro přestávky:
- TV: čas se zapnutou obrazovkou (`ACTION_SCREEN_ON/OFF`, `PowerManager.isInteractive`).
- Aplikace: čas, kdy je vepředu.
- Pauza delší než délka přestávky (TV vypnutá, jiná aplikace) se počítá jako odbytá přestávka a vynuluje čas.
- Délky (grant, přestávka) počítat přes `SystemClock.elapsedRealtime()`, ne přes hodiny. Kdyby si dítě
  posunulo čas, neprodlouží si tím odemčení. Rozvrh se ale řídí hodinami (jinak to nejde), proto je
  nastavení TV zamčené (viz bod 7).

Unit testy (`app/src/test/.../ScreenTimeTest.java`, stejně jako ostatní testy): okna přes půlnoc,
víkend vs. všední den, výjimky aplikací, přednost grantu, start a vynulování přestávky, posun hodin.

## 5. Vymáhání (`HomeKeyService` + nový `ScreenGate`)

- V `onAccessibilityEvent`, když se změní `front` → `ScreenTime.check(...)`.
- Navíc tik každých 30 s (`Handler`) jen když je zámek zapnutý: konec okna, konec grantu, začátek přestávky
  i když dítě zůstává ve stejné aplikaci.
- Varování v rohu (stávající `note`) 5 minut a 1 minutu před koncem okna, grantu nebo před přestávkou.
- `NEED_CODE` nebo `BREAK` →
  1. pozastavit přehrávání (`TvTools.nowPlaying(...).getTransportControls().pause()`, pro jistotu všechny
     aktivní media sessions),
  2. ukázat `ScreenGate` – celoobrazovkové `TYPE_ACCESSIBILITY_OVERLAY`, neprůhledné,
  3. zapnout chytání tlačítek (`filterKeys` bere v úvahu i `gate.wantsKeys()`), Home/Back/šipky jdou do
     zámku. Výjimka: hlasitost a vypínání.
- Po správném kódu: grant → zavřít zámek → `play()` (jen pokud jsme pozastavovali my).
- Po přestávce: zavřít zámek, nechat pozastavené (dítě si pustí samo).
- Na zámku je volba **„Zpět na TV Town“**, aby se dítě mohlo vrátit k povoleným aplikacím, a není
  zaseknuté na zamčené.

### Obrazovka zámku

```
┌──────────────────────────────────────────┐
│            🔒  SmartTube je zamčený        │
│        Volné okno začíná zítra v 7:00      │
│                                            │
│             ●  ●  ●  ○  ○  ○               │   ← tečky, ne šipky
│                                            │
│   Zadej kód šipkami a potvrď OK            │
│   [ Zpět na TV Town ]                      │
└──────────────────────────────────────────┘
```

- Kód je 4–8 šipek. Každý stisk přidá stejnou tečku. Žádný pohyb, zvuk ani animace podle směru, takže z
  obrazovky se kód odkoukat nedá (z ruky rodiče pořád jde, proto doporučit aspoň 6 kroků).
- OK = potvrdit, Back = smazat všechno.
- Špatně: zatřese tečkami. Po 5 chybách 1 minuta čekání, potom 5 minut, pak 15 minut.
- Správně → volba: **15 · 30 · 60 · 120 · Vlastní · Do konce dne · ⚙ Nastavení**.
  „Vlastní“ = číslo, které se mění ↑↓ po 5 min a ←→ po 1 min.
  U zámku aplikace navíc přepínač **Jen tato aplikace / Celá TV**.
- Přestávka: velký odpočet „Přestávka – ještě 4:12“, krátký tip („Protáhni se, napij se 💧“) a skryté
  „Ukončit přestávku kódem“ (stejné zadávání).

## 6. Nastavení (Customize → **Čas u TV**)

Celá sekce je za kódem (po prvním nastavení).

1. **Zapnout zámek** – průvodce: zadej kód 2×, ukáže se záchranný kód (napsat si), kontrola, jestli běží
   home helper a Notification access.
2. **Celá TV**
   - Volná okna: seznam řádků „Po Út St Čt Pá · 7:00–9:00“, přidat, upravit, smazat. Dny se vybírají
     čipy, čas po 15 min šipkami.
   - Mimo okna: *na kód* (výchozí) / *volno*.
   - Přestávka: vypnuto / každých 30·45·55·60·90 min · délka 5·10·15 min.
3. **Aplikace** – seznam nainstalovaných aplikací (stejný zdroj jako dok). Každá má režim:
   *Jako celá TV* · *Vždy volná* · *Vlastní rozvrh* · *Vždy na kód*, a volitelně vlastní přestávku.
4. **Zabezpečení** – zamknout nastavení TV (doporučeno), změnit kód, záchranný kód.
5. **Dnes** (fáze 3) – kolik minut běžela TV a jednotlivé aplikace (data už máme z tiků).

Přidat `Features.SCREEN_TIME` do `Features`, aby to šlo vypnout jako ostatní části, které běží na pozadí.
Vypnutí ale také vyžaduje kód.

## 6a. Žádost o minuty na telefon rodiče

Problém: služební telefon, žádná aplikace mimo Google Play, a TV doma není vidět z internetu.
Řešení: **ntfy** (ntfy.sh), jednoduchá otevřená služba na push notifikace přes HTTP.

- Rodič má aplikaci **ntfy** z Google Play. **Požadavek: notifikace sama vyskočí a schválí se jedním
  ťuknutím přímo v ní.** Rodič nic neotevírá a nic nehledá, žádný prohlížeč ani aplikace. To ntfy umí:
  - zprávy s `Priority: high` (4) se v Androidu ukážou jako vyskakovací (heads-up) notifikace i se zvukem,
  - tlačítka typu `http` udělá aplikace ntfy **na pozadí** po ťuknutí přímo v notifikaci, nic se neotevře,
  - `clear=true` u tlačítka notifikaci po ťuknutí sama zavře.
- Párování je jednou: QR kód na TV obsahuje odkaz `ntfy://ntfy.sh/<askTopic>`. Fotoaparát ho otevře
  rovnou v aplikaci ntfy s nabídkou „Přihlásit k odběru“. V ntfy doporučit u tématu zapnout
  *Okamžité doručení* (instant delivery), aby notifikace chodila bez zpoždění i při úsporném režimu.
- Nepotřebujeme vlastní server: TV i telefon se jen připojují ven na ntfy.sh. Nastavení umožní i vlastní
  ntfy server.
- Alternativa: **Telegram bot** (Telegram je na Google Play, tlačítka v chatu fungují spolehlivě). Nastavení je
  ale složitější: bota je potřeba založit přes BotFather a vložit token. Proto až jako druhá možnost.

Průběh:

1. Rodič v *Čas u TV → Telefon rodiče* (za kódem) zapne funkci. TV vylosuje dvě tajná témata:
   `askTopic` (TV → telefon) a `replyTopic` (telefon → TV). Ukáže QR kód s odkazem
   `ntfy://ntfy.sh/<askTopic>`. Rodič ho naskenuje a v ntfy se k tématu přihlásí. Tlačítko
   „Poslat zkušební notifikaci“.
2. Dítě na zámku stiskne **OK bez zadaného kódu** (tlačítko „OK bez kódu: požádat rodiče“) → vybere 15 / 30 / 60 / 120 min.
3. TV pošle `POST https://ntfy.sh/<askTopic>` s textem „TV: žádost o 30 min (SmartTube)“, `Priority: high`,
   `Tags: tv` a s akcemi (hlavička `Actions`, max 3 tlačítka, všechna s `clear=true`):
   `http, Povolit 30 min, https://ntfy.sh/<replyTopic>, body=ok:<nonce>:30` ·
   `http, Jen 15 min, …, body=ok:<nonce>:15` · `http, Zamítnout, …, body=no:<nonce>`
4. TV mezitím každé 3 s volá `GET https://ntfy.sh/<replyTopic>/json?poll=1&since=<čas žádosti>` (dotazování místo
   streamu, jen dokud žádost čeká, max 15 min). Žádost se publikuje jako JSON (`POST https://ntfy.sh/`), aby fungovala
   čeština v titulku i tlačítkách. Na zámku je vidět „Čekám na rodiče… 2:31“.
5. Přijde `ok:<nonce>:30` → grant na 30 min → zámek zmizí. `no` → „Rodič nepovolil“. Vypršení → „Bez odpovědi“.
   Každá žádost má nový náhodný `nonce` a platí jen jednou, takže staré tlačítko z historie notifikací nic
   neudělá.
6. Proti spamu: další žádost nejdřív za 5 minut, nejvýš 6 žádostí denně.

Bezpečnost a soukromí:
- Témata jsou dlouhá náhodná jména a znají je jen TV a telefon rodiče. Kdo je nezná, nemůže nic
  poslat ani číst. Kdo zná `replyTopic`, mohl by poslat „ok“ jen k právě čekající žádosti (nonce),
  proto to nevadí. Pro jistotu jde nastavit i přístupový token ntfy (rezervovaná témata / vlastní server).
- V textu notifikace není jméno ani adresa, jen „TV“, minuty a název aplikace (veřejný ntfy.sh zprávy na
  chvíli ukládá).
- Témata nejsou v záloze (`Backup`). V nastavení jde „Vygenerovat nová“, kdyby je někdo viděl.

Nový soubor `ParentPhone.java`: `pair()`, `ask(minutes, scope, callback)`, `cancel()`, poslouchání přes
stávající `Net`.

## 6b. Nastavení z telefonu (aby na to nepřišly děti)

Telefonní ovladač už běží jako web server na TV (`PhoneRemote`, adresa s tajným klíčem, viz
`docs/HOME-ASSISTANT.md`), jenže ten mají i děti. Proto:

- Na stránce ovladače nebude žádné viditelné tlačítko. Rodičovská stránka je na **samostatné adrese**
  `…/<klíč>/p`, kterou TV ukáže jako QR jen v *Čas u TV → Nastavit z telefonu* (za kódem). Rodič si ji uloží
  do záložek nebo na plochu telefonu.
- I tak se stránka otevře až po zadání kódu: šipky na telefonu, stejný kód jako na TV. Kontroluje ho TV
  (hash), platí stejný limit špatných pokusů a zámek po chybách je společný s TV.
- Po přihlášení dostane telefon krátkodobý token (30 min v paměti TV). Stránka umí: okna celé TV, režimy
  aplikací, přestávky, denní limit, rychlé „Odemknout na X min“ / „Zamknout teď“ a přehled Dnes.
- Funguje jen na domácí Wi-Fi (stejně jako ovladač). Mimo domov slouží ntfy z bodu 6a.
- Ovladač při zámku zablokuje spouštění aplikací přes `/open` a `/find` (stejná kontrola `ScreenTime`).

## 7. Jak by to děti mohly obejít (a co s tím)

| Cesta | Ochrana |
|---|---|
| Vypnout home helper v Nastavení TV → Usnadnění | Nastavení TV (`com.android.tv.settings`, `com.google.android.tv.settings` …) je při zapnutém zámku vždy na kód. `ServiceRepair` helper vrací po restartu, pokud má `WRITE_SECURE_SETTINGS`. |
| Force stop / odinstalace TV Town | Taky jen přes Nastavení TV, která jsou zamčená. Device admin proti odinstalaci (možná fáze 3). |
| Přepnout výchozí domovskou obrazovku | Zámek kreslí helper, nezáleží na tom, který launcher je vepředu. |
| Hlasový asistent „pusť YouTube“, Cast z mobilu | Aplikace se stejně objeví vepředu, takže ji zámek chytí. |
| Telefonní ovladač TV Town (otevírá aplikace) | Spouštění aplikací z `PhoneRemote` projde stejnou kontrolou. Kód se dá zadat i šipkami z telefonu, což je v pořádku. |
| Hraní na pozadí / PiP | Při zámku pozastavit všechny media sessions. |
| Posun hodin | Granty a přestávky běží podle `elapsedRealtime`. Při `ACTION_TIME_CHANGED` se znovu vyhodnotí, nastavení času je za kódem. |
| Restart TV | Helper naběhne při startu a zámek se ukáže hned po prvním okně. Krátká mezera při startu je přijatelná. |
| Zapomenutý kód | Záchranný kód. Jinak smazání dat TV Town (Nastavení TV jsou ale zamčená) nebo `adb shell pm clear`. |

Upřímně: tohle je „dost dobré pro děti“, ne nerozbitná ochrana. Bez device owner režimu Android neumí
aplikaci úplně zamknout, ale pro běžné obcházení to stačí.

## 8. Fáze implementace

**Fáze 1 – jádro (MVP)**
1. `ScreenTime` (model, JSON, rozhodování) + `ScreenTimeTest`.
2. `ScreenGate` (overlay, zadávání kódu, volba minut) + napojení do `HomeKeyService`
   (`onAccessibilityEvent`, tik, `filterKeys`, `onKeyEvent`).
3. Aplikace vždy na kód + celá TV s volnými okny.
4. Nastavení: zapnout/nastavit kód, okna celé TV, seznam aplikací s režimem *Vždy na kód*.
5. Zamčené nastavení TV, kontrola běhu helperu.
6. Texty přes `L10n.t` + české a španělské překlady v `assets/lang`.

7. Zámek uvnitř TV Town při zámku celé TV (`ScreenTime.mayPlay` před každým spuštěním).

**Fáze 2 – přestávky, limity, telefon**
8. Počítání používání, přestávky pro TV a aplikace, odpočet, varování předem.
9. Denní limit.
10. Režim *Vlastní rozvrh* a *Vždy volná* pro aplikace.
11. **Žádost na telefon přes ntfy** (`ParentPhone`, párování QR, tlačítka v notifikaci).
12. Kontrola v `PhoneRemote`, zálohy (`Backup.FILES` bez kódu a témat).

**Fáze 3 – navíc**
13. Skrytá rodičovská stránka v telefonu (`…/p`).
14. Přehled „Dnes“ / týden.
15. Případně device admin proti odinstalaci, Telegram jako druhá cesta pro žádosti.
16. `FEATURES.md`, `CHANGELOG.md`, snímky obrazovky.

Testování na TV: SmartTube zamčený, YouTube v okně, posun okna přes konec během přehrávání,
přestávka uprostřed videa, restart TV, Home/Back na zámku, držená hlasitost mimo zámek.

## 9. Rozhodnuto

1. Jeden společný kód.
2. Při zámku celé TV je TV Town vidět a dá se procházet, ale nic se z něj nepustí.
3. Denní limit ano (fáze 2).
4. Nastavení z telefonu ano, na skryté adrese a za kódem (bod 6b).
5. Žádost o minuty na telefon přes ntfy (bod 6a).

Rodič má aplikaci ntfy z Google Play. Schvaluje se jen tlačítky ve vyskakovací notifikaci, bez otevírání
čehokoli (bod 6a). Při testu ověřit, že tlačítka jsou vidět ve vyskakovací notifikaci na rodičově telefonu
(některé verze Androidu je ukážou až po stažení notifikace dolů).
