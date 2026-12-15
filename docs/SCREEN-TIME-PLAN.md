# Plán: Čas u TV (rodičovský zámek, rozvrh, přestávky)

Stav: **návrh**, nic z toho zatím není v kódu. Inspirace: screenusage.app.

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
}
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

**Fáze 2 – přestávky a vlastní rozvrhy aplikací**
7. Počítání používání, přestávky pro TV a aplikace, odpočet, varování předem.
8. Režim *Vlastní rozvrh* a *Vždy volná* pro aplikace.
9. Kontrola v `PhoneRemote`, zálohy (`Backup.FILES` bez kódu).

**Fáze 3 – navíc**
10. Přehled „Dnes“ / týden.
11. Odemknutí z telefonu rodiče (jen s kódem), případně device admin proti odinstalaci.
12. `FEATURES.md`, `CHANGELOG.md`, snímky obrazovky.

Testování na TV: SmartTube zamčený, YouTube v okně, posun okna přes konec během přehrávání,
přestávka uprostřed videa, restart TV, Home/Back na zámku, držená hlasitost mimo zámek.

## 9. Otevřené otázky

1. Jeden společný kód stačí, nebo chceš víc profilů (každé dítě jiné limity)? Plán počítá s jedním.
2. Má zámek celé TV pustit TV Town samotné (procházení, Sport, hudba z disku), nebo zamknout úplně všechno?
   Navrhuji pustit TV Town a zamknout aplikace, které spouští.
3. Denní limit („max 2 h denně“) navíc k oknům? Snadno přidáme ve fázi 2, data už budou.
4. Nastavovat i z telefonu (stránka telefonního ovladače)? Pohodlnější než šipkami, ale je to další vstup
   do nastavení, který se musí zabezpečit.
