package com.nareshjagriya.tvtown;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Screen time: which apps may be on right now, and the code that opens the lock. The parental rules (windows when the TV
 * is free, apps that always need the code) are JSON in the "screentime" file; what is only true right now (unlocked for
 * 30 minutes, wrong tries) is in "screentime_state" and is never backed up.
 *
 * Everything that decides is a pure function of Rules + State + Now, so it is tested without a TV (ScreenTimeTest); the
 * methods taking a Context only load those three and save what changed.
 *
 * Scopes name what a grant or a lock is about: "tv" (everything), "settings" (the TV's own settings) or a package name.
 */
final class ScreenTime {

    static final String OWN = "com.nareshjagriya.tvtown";
    static final String TV = "tv", SETTINGS = "settings";
    /** Minutes value of grant() meaning "until midnight". */
    static final int END_OF_DAY = -1;
    /** What the Settings grant lasts: long enough to change something, short enough that it is not left open. */
    static final int SETTINGS_MINUTES = 5;

    static final String FREE = "free", LOCKED = "locked";
    static final String INHERIT = "inherit", CODE = "code", SCHEDULE = "schedule";

    /** TV settings, and the screens that can remove or switch off TV Town (installer). Locked as a group. */
    private static final Set<String> SETTINGS_PKGS = new HashSet<>(Arrays.asList("com.android.tv.settings", "com.google.android.tv.settings",
            "com.android.settings", "com.android.settings.intelligence", "com.google.android.settings.intelligence",
            "com.android.packageinstaller", "com.google.android.packageinstaller", "com.android.tv.settings.intelligence"));
    /** Always shown: the TV's own chrome, keyboards and dialogs. Without these a lock would break typing and permissions. */
    private static final Set<String> CHROME_PKGS = new HashSet<>(Arrays.asList("android", "com.android.systemui",
            "com.google.android.permissioncontroller", "com.android.permissioncontroller", "com.google.android.tvlauncher",
            "com.google.android.apps.tv.launcherx", "com.google.android.leanbacklauncher", "com.google.android.tv.remote.service"));

    private ScreenTime() {
    }

    // ---- model --------------------------------------------------------------------------------------------------

    /**
     * Days (bit 0 = Monday … bit 6 = Sunday) and minutes since midnight. from < to is within one day. to < from runs over
     * midnight and belongs to the day it starts on: Mon 21:00-07:00 is Mon 21:00 to Tue 07:00 and uses Monday's bit.
     * from == to is the whole day (00:00-24:00) on those days.
     */
    static final class Window {
        int days, from, to;

        Window(int days, int from, int to) {
            this.days = days;
            this.from = from;
            this.to = to;
        }

        boolean overnight() {
            return to < from;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("days", days).put("from", from).put("to", to);
        }

        static Window of(JSONObject o) {
            return new Window(o.optInt("days"), o.optInt("from"), o.optInt("to"));
        }
    }

    /** "Every everyMin minutes of use, lengthMin of rest". Stored now, used by a later phase. */
    static final class Break {
        int everyMin, lengthMin;

        Break(int everyMin, int lengthMin) {
            this.everyMin = everyMin;
            this.lengthMin = lengthMin;
        }
    }

    static final class AppRule {
        String mode = INHERIT;   // INHERIT, FREE, CODE or SCHEDULE
        List<Window> windows = new ArrayList<>();   // SCHEDULE only
        @Nullable
        Break brk;   // later phase

        AppRule(String mode) {
            this.mode = mode;
        }
    }

    static final class Rules {
        boolean enabled;
        String codeHash = "", salt = "", recoveryHash = "";
        List<Window> tvWindows = new ArrayList<>();
        /** With no windows at all: FREE = the TV is free, LOCKED (default) = everything needs the code. */
        String whenNoWindows = LOCKED;
        @Nullable
        Break tvBreak;   // later phase
        @Nullable
        Integer tvDailyMin;   // later phase
        Map<String, AppRule> apps = new LinkedHashMap<>();
        boolean lockTvSettings = true;
        /** Keys this version doesn't know (a later phase wrote them); kept so saving doesn't lose them. */
        JSONObject extra = new JSONObject();

        AppRule app(String pkg) {
            AppRule a = apps.get(pkg);
            return a != null ? a : new AppRule(INHERIT);
        }

        boolean hasCode() {
            return !codeHash.isEmpty();
        }
    }

    /** A time limit that survives a reboot: counted on the uptime clock, and (only if a reboot is seen) on the wall clock. */
    static class Until {
        long setElapsed, untilElapsed, untilWall;

        /** True once the uptime clock is behind where it was when this was set: the TV was restarted. */
        boolean rebooted(long elapsedNow) {
            return elapsedNow < setElapsed;
        }

        long leftMs(Now now) {
            long left = rebooted(now.elapsedMs) ? untilWall - now.wallMs : untilElapsed - now.elapsedMs;
            return Math.max(0, left);
        }

        boolean active(Now now) {
            return leftMs(now) > 0;
        }
    }

    static final class Grant extends Until {
        final String scope;

        Grant(String scope) {
            this.scope = scope;
        }
    }

    static final class State {
        final Map<String, Grant> grants = new LinkedHashMap<>();
        int fails;
        @Nullable
        Until coolDown;
    }

    /** "Now" as the rules need it: local clock (for windows), uptime and wall millis (for grants). */
    static final class Now {
        final LocalDateTime local;
        final long elapsedMs, wallMs;

        Now(LocalDateTime local, long elapsedMs, long wallMs) {
            this.local = local;
            this.elapsedMs = elapsedMs;
            this.wallMs = wallMs;
        }

        static Now real() {
            return new Now(LocalDateTime.now(), SystemClock.elapsedRealtime(), System.currentTimeMillis());
        }
    }

    enum Kind {ALLOW, NEED_CODE, BREAK}

    /** The answer: let it be, ask for the code for {@link #scope}, or (later) a rest. */
    static final class Decision {
        static final Decision ALLOW = new Decision(Kind.ALLOW, "", null, 0);

        final Kind kind;
        /** TV, SETTINGS or a package name. */
        final String scope;
        /** When the next free window starts (NEED_CODE), or null when there is none to name. The screen words it. */
        @Nullable
        final LocalDateTime nextFree;
        final long breakLeftMs;   // BREAK: later phase

        Decision(Kind kind, String scope, @Nullable LocalDateTime nextFree, long breakLeftMs) {
            this.kind = kind;
            this.scope = scope;
            this.nextFree = nextFree;
            this.breakLeftMs = breakLeftMs;
        }

        static Decision needCode(String scope, @Nullable LocalDateTime nextFree) {
            return new Decision(Kind.NEED_CODE, scope, nextFree, 0);
        }

        boolean allowed() {
            return kind == Kind.ALLOW;
        }

        boolean needsCode() {
            return kind == Kind.NEED_CODE;
        }
    }

    // ---- windows ------------------------------------------------------------------------------------------------

    private static int dayBit(LocalDateTime t) {
        return 1 << (t.getDayOfWeek().getValue() - 1);   // Monday = 1 -> bit 0
    }

    private static int prevDayBit(LocalDateTime t) {
        return 1 << ((t.getDayOfWeek().getValue() + 5) % 7);
    }

    /** True if any window covers this moment, counting the after-midnight part of last night's window. */
    static boolean inWindow(List<Window> list, LocalDateTime t) {
        int m = t.getHour() * 60 + t.getMinute(), today = dayBit(t), yesterday = prevDayBit(t);
        for (Window w : list) {
            if (w.from == w.to) {
                if ((w.days & today) != 0) return true;
            } else if (!w.overnight()) {
                if ((w.days & today) != 0 && m >= w.from && m < w.to) return true;
            } else if (((w.days & today) != 0 && m >= w.from) || ((w.days & yesterday) != 0 && m < w.to)) {
                return true;
            }
        }
        return false;
    }

    /** The first moment after {@code t} when a window opens (within a week), or null if there is none. */
    @Nullable
    static LocalDateTime nextWindowStart(List<Window> list, LocalDateTime t) {
        LocalDateTime best = null;
        for (int d = 0; d <= 7; d++) {
            LocalDateTime day = t.toLocalDate().plusDays(d).atStartOfDay();
            int bit = dayBit(day);
            for (Window w : list) {
                if ((w.days & bit) == 0) continue;
                LocalDateTime start = day.plusMinutes(w.from == w.to ? 0 : w.from);
                if (start.isAfter(t) && (best == null || start.isBefore(best))) best = start;
            }
        }
        return best;
    }

    /** Is the whole TV free of the code right now (ignoring grants and apps)? */
    static boolean tvOpen(Rules r, LocalDateTime t) {
        if (r.tvWindows.isEmpty()) return FREE.equals(r.whenNoWindows);
        return inWindow(r.tvWindows, t);
    }

    /**
     * When the TV's free window ends, if that is within {@code withinMin} minutes (the first whole minute it is no longer
     * free); null if the TV is not free by its windows now, or stays free that long. For the warning before it closes.
     */
    @Nullable
    static LocalDateTime tvWindowEnd(Rules r, LocalDateTime t, int withinMin) {
        if (r.tvWindows.isEmpty() || !inWindow(r.tvWindows, t)) return null;
        LocalDateTime base = t.truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        for (int m = 1; m <= withinMin; m++) {
            LocalDateTime next = base.plusMinutes(m);
            if (!inWindow(r.tvWindows, next)) return next;
        }
        return null;
    }

    // ---- decisions ----------------------------------------------------------------------------------------------

    static boolean isSettingsPkg(@Nullable String pkg) {
        return pkg != null && SETTINGS_PKGS.contains(pkg);
    }

    static boolean isChrome(@Nullable String pkg) {
        return pkg == null || pkg.isEmpty() || CHROME_PKGS.contains(pkg) || pkg.contains(".inputmethod.") || pkg.endsWith(".inputmethod");
    }

    private static boolean granted(State s, String scope, Now now) {
        Grant g = s.grants.get(scope);
        return g != null && g.active(now);
    }

    /** What TV Town itself asks before starting playback or an app of its own: only the TV scope, no per-app modes. */
    static Decision checkTv(Rules r, State s, Now now) {
        if (!r.enabled) return Decision.ALLOW;
        if (granted(s, TV, now) || tvOpen(r, now.local)) return Decision.ALLOW;
        return Decision.needCode(TV, nextWindowStart(r.tvWindows, now.local));
    }

    /**
     * Whether {@code pkg} may be on screen. Order: off; TV Town and the TV's chrome; TV settings (only their own short
     * grant: free minutes for the TV must not open them); a grant for the app; an "always code" app (a TV grant doesn't
     * open it); a grant for the TV; the app's own mode; else the
     * TV's windows. A null package means "the TV in general".
     */
    static Decision check(Rules r, State s, @Nullable String pkg, Now now) {
        if (!r.enabled) return Decision.ALLOW;
        if (pkg == null) return checkTv(r, s, now);
        if (OWN.equals(pkg) || isChrome(pkg)) return Decision.ALLOW;
        if (r.lockTvSettings && isSettingsPkg(pkg)) {
            return granted(s, SETTINGS, now) ? Decision.ALLOW : Decision.needCode(SETTINGS, null);
        }
        if (granted(s, pkg, now)) return Decision.ALLOW;
        AppRule a = r.app(pkg);
        // "always on code" means it: free minutes for the TV don't open it, only a grant for the app itself does
        if (CODE.equals(a.mode)) return Decision.needCode(pkg, null);
        if (granted(s, TV, now)) return Decision.ALLOW;
        switch (a.mode) {
            case FREE:
                return Decision.ALLOW;
            case SCHEDULE:
                if (inWindow(a.windows, now.local)) return Decision.ALLOW;
                return Decision.needCode(pkg, nextWindowStart(a.windows, now.local));
            default:
                if (tvOpen(r, now.local)) return Decision.ALLOW;
                return Decision.needCode(TV, nextWindowStart(r.tvWindows, now.local));
        }
    }

    /** A grant of {@code minutes} (or {@link #END_OF_DAY}) for a scope, starting now. */
    static Grant newGrant(String scope, int minutes, Now now) {
        long ms = minutes == END_OF_DAY
                ? java.time.Duration.between(now.local, now.local.toLocalDate().plusDays(1).atStartOfDay()).toMillis()
                : minutes * 60_000L;
        Grant g = new Grant(scope);
        g.setElapsed = now.elapsedMs;
        g.untilElapsed = now.elapsedMs + ms;
        g.untilWall = now.wallMs + ms;
        return g;
    }

    // ---- code ---------------------------------------------------------------------------------------------------

    static boolean validCode(@Nullable String code) {
        if (code == null || code.length() < 4 || code.length() > 8) return false;
        for (int i = 0; i < code.length(); i++) if ("UDLR".indexOf(code.charAt(i)) < 0) return false;
        return true;
    }

    static String hash(String salt, String code) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((salt + code).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean same(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    /** Sets (or changes) the code. The salt stays, so an earlier recovery code keeps working. */
    static void applyCode(Rules r, String code) {
        if (r.salt.isEmpty()) r.salt = randomHex(16);
        r.codeHash = hash(r.salt, code);
    }

    /** Makes a new recovery code (10 digits), stores its hash and returns it. Shown once. */
    static String applyRecovery(Rules r) {
        if (r.salt.isEmpty()) r.salt = randomHex(16);
        SecureRandom rnd = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) sb.append(rnd.nextInt(10));
        r.recoveryHash = hash(r.salt, "r:" + sb);
        return sb.toString();
    }

    static long coolDownLeftMs(State s, Now now) {
        return s.coolDown == null ? 0 : s.coolDown.leftMs(now);
    }

    /** Wrong tries so far (since the last success) make a wait: 1 minute after 5, 5 minutes after 10, 15 minutes after 15, 20… */
    static long coolDownFor(int fails) {
        if (fails <= 0 || fails % 5 != 0) return 0;
        int step = fails / 5;
        return (step == 1 ? 1 : step == 2 ? 5 : 15) * 60_000L;
    }

    private static boolean tryHash(Rules r, State s, String expected, String given, Now now) {
        if (coolDownLeftMs(s, now) > 0) return false;   // waiting: not even a right code counts
        if (!expected.isEmpty() && given != null && same(expected, given)) {
            s.fails = 0;
            s.coolDown = null;
            return true;
        }
        s.fails++;
        long wait = coolDownFor(s.fails);
        if (wait > 0) {
            Until u = new Until();
            u.setElapsed = now.elapsedMs;
            u.untilElapsed = now.elapsedMs + wait;
            u.untilWall = now.wallMs + wait;
            s.coolDown = u;
        }
        return false;
    }

    /** Checks the code, counting a wrong one. False while waiting. */
    static boolean verify(Rules r, State s, String code, Now now) {
        return tryHash(r, s, r.codeHash, code == null ? null : hash(r.salt, code), now);
    }

    static boolean verifyRecovery(Rules r, State s, String digits, Now now) {
        return tryHash(r, s, r.recoveryHash, digits == null ? null : hash(r.salt, "r:" + digits), now);
    }

    // ---- JSON ---------------------------------------------------------------------------------------------------

    private static final Set<String> KNOWN = new HashSet<>(Arrays.asList("enabled", "codeHash", "salt", "recoveryHash", "tv", "apps", "lockTvSettings"));

    private static JSONArray windowsJson(List<Window> l) throws JSONException {
        JSONArray a = new JSONArray();
        for (Window w : l) a.put(w.json());
        return a;
    }

    private static List<Window> windowsOf(@Nullable JSONArray a) {
        List<Window> l = new ArrayList<>();
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) l.add(Window.of(o));
        }
        return l;
    }

    private static JSONObject breakJson(Break b) throws JSONException {
        return new JSONObject().put("everyMin", b.everyMin).put("lengthMin", b.lengthMin);
    }

    @Nullable
    private static Break breakOf(@Nullable JSONObject o) {
        return o == null ? null : new Break(o.optInt("everyMin"), o.optInt("lengthMin"));
    }

    static JSONObject toJson(Rules r) {
        try {
            JSONObject o = new JSONObject();
            for (Iterator<String> it = r.extra.keys(); it.hasNext(); ) {
                String k = it.next();
                o.put(k, r.extra.get(k));
            }
            o.put("enabled", r.enabled).put("codeHash", r.codeHash).put("salt", r.salt).put("recoveryHash", r.recoveryHash);
            JSONObject tv = new JSONObject().put("windows", windowsJson(r.tvWindows)).put("whenNoWindows", r.whenNoWindows);
            if (r.tvBreak != null) tv.put("break", breakJson(r.tvBreak));
            if (r.tvDailyMin != null) tv.put("dailyMin", r.tvDailyMin);
            o.put("tv", tv);
            JSONObject apps = new JSONObject();
            for (Map.Entry<String, AppRule> e : r.apps.entrySet()) {
                JSONObject a = new JSONObject().put("mode", e.getValue().mode);
                if (!e.getValue().windows.isEmpty()) a.put("windows", windowsJson(e.getValue().windows));
                if (e.getValue().brk != null) a.put("break", breakJson(e.getValue().brk));
                apps.put(e.getKey(), a);
            }
            o.put("apps", apps).put("lockTvSettings", r.lockTvSettings);
            return o;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static Rules rulesFrom(@Nullable String json) {
        Rules r = new Rules();
        if (json == null || json.isEmpty()) return r;
        try {
            JSONObject o = new JSONObject(json);
            r.enabled = o.optBoolean("enabled");
            r.codeHash = o.optString("codeHash");
            r.salt = o.optString("salt");
            r.recoveryHash = o.optString("recoveryHash");
            r.lockTvSettings = o.optBoolean("lockTvSettings", true);
            JSONObject tv = o.optJSONObject("tv");
            if (tv != null) {
                r.tvWindows = windowsOf(tv.optJSONArray("windows"));
                r.whenNoWindows = FREE.equals(tv.optString("whenNoWindows")) ? FREE : LOCKED;
                r.tvBreak = breakOf(tv.optJSONObject("break"));
                if (tv.has("dailyMin") && !tv.isNull("dailyMin")) r.tvDailyMin = tv.optInt("dailyMin");
            }
            JSONObject apps = o.optJSONObject("apps");
            if (apps != null) for (Iterator<String> it = apps.keys(); it.hasNext(); ) {
                String pkg = it.next();
                JSONObject a = apps.optJSONObject(pkg);
                if (a == null) continue;
                String mode = a.optString("mode", INHERIT);
                AppRule ar = new AppRule(FREE.equals(mode) || CODE.equals(mode) || SCHEDULE.equals(mode) ? mode : INHERIT);
                ar.windows = windowsOf(a.optJSONArray("windows"));
                ar.brk = breakOf(a.optJSONObject("break"));
                r.apps.put(pkg, ar);
            }
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!KNOWN.contains(k)) r.extra.put(k, o.get(k));
            }
        } catch (JSONException e) {
            android.util.Log.w("ScreenTime", "rules: " + e);
        }
        return r;
    }

    static JSONObject toJson(State s) {
        try {
            JSONObject o = new JSONObject();
            JSONArray gs = new JSONArray();
            for (Grant g : s.grants.values()) {
                gs.put(new JSONObject().put("scope", g.scope).put("set", g.setElapsed).put("untilElapsed", g.untilElapsed).put("untilWall", g.untilWall));
            }
            o.put("grants", gs).put("fails", s.fails);
            if (s.coolDown != null) {
                o.put("coolDown", new JSONObject().put("set", s.coolDown.setElapsed).put("untilElapsed", s.coolDown.untilElapsed).put("untilWall", s.coolDown.untilWall));
            }
            return o;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static State stateFrom(@Nullable String json) {
        State s = new State();
        if (json == null || json.isEmpty()) return s;
        try {
            JSONObject o = new JSONObject(json);
            s.fails = o.optInt("fails");
            JSONArray gs = o.optJSONArray("grants");
            if (gs != null) for (int i = 0; i < gs.length(); i++) {
                JSONObject g = gs.getJSONObject(i);
                Grant x = new Grant(g.getString("scope"));
                x.setElapsed = g.optLong("set");
                x.untilElapsed = g.optLong("untilElapsed");
                x.untilWall = g.optLong("untilWall");
                s.grants.put(x.scope, x);
            }
            JSONObject c = o.optJSONObject("coolDown");
            if (c != null) {
                s.coolDown = new Until();
                s.coolDown.setElapsed = c.optLong("set");
                s.coolDown.untilElapsed = c.optLong("untilElapsed");
                s.coolDown.untilWall = c.optLong("untilWall");
            }
        } catch (JSONException e) {
            android.util.Log.w("ScreenTime", "state: " + e);
        }
        return s;
    }

    // ---- storage and the Context API ---------------------------------------------------------------------------

    /** Told (on whatever thread made the change) when rules or a grant change, so the home helper can look again. */
    interface Listener {
        void onScreenTimeChanged();
    }

    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    @Nullable
    private static Rules cachedRules;
    @Nullable
    private static State cachedState;

    static void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }

    private static void changed() {
        for (Listener l : listeners) l.onScreenTimeChanged();
    }

    private static SharedPreferences rulesPrefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("screentime", Context.MODE_PRIVATE);
    }

    private static SharedPreferences statePrefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("screentime_state", Context.MODE_PRIVATE);
    }

    /** Forget what was read (after a backup is restored over the files). */
    static synchronized void reload() {
        cachedRules = null;
        cachedState = null;
        changed();
    }

    /** The current rules. Treat as read-only: change a copy of what you need and call {@link #save}. */
    static synchronized Rules rules(Context c) {
        if (cachedRules == null) cachedRules = rulesFrom(rulesPrefs(c).getString("rules", ""));
        return cachedRules;
    }

    /** Edit rules in place and save them: {@code Rules r = rules(c); r.enabled = true; save(c, r);}. */
    static synchronized void save(Context c, Rules r) {
        cachedRules = r;
        rulesPrefs(c).edit().putString("rules", toJson(r).toString()).apply();
        changed();
    }

    private static synchronized State state(Context c) {
        if (cachedState == null) cachedState = stateFrom(statePrefs(c).getString("state", ""));
        return cachedState;
    }

    private static void saveState(Context c, State s) {
        statePrefs(c).edit().putString("state", toJson(s).toString()).apply();
    }

    static boolean enabled(Context c) {
        return Features.on(c, Features.SCREEN_TIME) && rules(c).enabled;
    }

    static boolean hasCode(Context c) {
        return rules(c).hasCode();
    }

    /** Should {@code pkg} be on screen now? Used by the home helper when the front app changes, and on its tick. */
    static synchronized Decision check(Context c, @Nullable String pkg) {
        if (!Features.on(c, Features.SCREEN_TIME)) return Decision.ALLOW;
        return check(rules(c), state(c), pkg, Now.real());
    }

    /** Before TV Town starts {@code pkg} (null: starts playback itself). Same rules as {@link #check(Context, String)}. */
    static Decision checkLaunch(Context c, @Nullable String pkg) {
        return check(c, pkg);
    }

    /** May TV Town start playback (My Movies, My Music, trailers, Useful Extras)? Looks at the TV scope only. */
    static synchronized boolean mayPlay(Context c) {
        if (!Features.on(c, Features.SCREEN_TIME)) return true;
        return checkTv(rules(c), state(c), Now.real()).allowed();
    }

    /** True if the code is right. Wrong tries are counted, and after a few the answer is false for a while. */
    static synchronized boolean verify(Context c, String code) {
        State s = state(c);
        boolean ok = verify(rules(c), s, code, Now.real());
        saveState(c, s);
        return ok;
    }

    /** Same for the 10-digit recovery code. */
    static synchronized boolean verifyRecovery(Context c, String digits) {
        State s = state(c);
        boolean ok = verifyRecovery(rules(c), s, digits, Now.real());
        saveState(c, s);
        return ok;
    }

    /** Milliseconds left of the wait after too many wrong tries; 0 when it can be tried. */
    static synchronized long coolDownLeftMs(Context c) {
        return coolDownLeftMs(state(c), Now.real());
    }

    /** Sets the code (4-8 of U D L R); false if it isn't one. Turns nothing on by itself. */
    static synchronized boolean setCode(Context c, String code) {
        if (!validCode(code)) return false;
        Rules r = rules(c);
        applyCode(r, code);
        save(c, r);
        State s = state(c);
        s.fails = 0;
        s.coolDown = null;
        saveState(c, s);
        return true;
    }

    /** A new recovery code for the parent to write down. Only its hash is kept. */
    static synchronized String newRecoveryCode(Context c) {
        Rules r = rules(c);
        String code = applyRecovery(r);
        save(c, r);
        return code;
    }

    /** Unlocks {@code scope} (TV, SETTINGS or a package) for {@code minutes}, or until midnight with {@link #END_OF_DAY}. */
    static synchronized void grant(Context c, String scope, int minutes) {
        State s = state(c);
        s.grants.put(scope, newGrant(scope, minutes, Now.real()));
        saveState(c, s);
        changed();
    }

    static synchronized void clearGrant(Context c) {
        State s = state(c);
        s.grants.clear();
        saveState(c, s);
        changed();
    }

    static synchronized void clearGrant(Context c, String scope) {
        State s = state(c);
        if (s.grants.remove(scope) != null) {
            saveState(c, s);
            changed();
        }
    }

    /** The unlock that matters on screen: the TV's if there is one, else the first running one; null if none. */
    @Nullable
    static synchronized Grant activeGrant(Context c) {
        State s = state(c);
        Now now = Now.real();
        Grant tv = s.grants.get(TV);
        if (tv != null && tv.active(now)) return tv;
        for (Grant g : s.grants.values()) if (g.active(now) && !SETTINGS.equals(g.scope)) return g;
        return null;
    }

    /** Whole minutes left (rounded up) of the grant for a scope; 0 if none. */
    static synchronized long minutesLeft(Context c, String scope) {
        Grant g = state(c).grants.get(scope);
        return g == null ? 0 : (g.leftMs(Now.real()) + 59_999) / 60_000;
    }

    /**
     * Call after the TV starts. The uptime clock starts again from 0, so a running grant is moved onto it using the wall
     * clock (and an ended one is dropped), instead of waiting for check() to notice the restart.
     */
    static synchronized void onBoot(Context c) {
        State s = state(c);
        Now now = Now.real();
        for (Iterator<Grant> it = s.grants.values().iterator(); it.hasNext(); ) {
            Grant g = it.next();
            long left = g.untilWall - now.wallMs;
            if (left <= 0) {
                it.remove();
            } else {
                g.setElapsed = now.elapsedMs;
                g.untilElapsed = now.elapsedMs + left;
            }
        }
        if (s.coolDown != null) {
            long left = s.coolDown.untilWall - now.wallMs;
            if (left <= 0) s.coolDown = null;
            else {
                s.coolDown.setElapsed = now.elapsedMs;
                s.coolDown.untilElapsed = now.elapsedMs + left;
            }
        }
        saveState(c, s);
    }

    /** Package names the windows can't tell apart from TV settings (for the settings list): read-only copy. */
    static Set<String> settingsPackages() {
        return Collections.unmodifiableSet(SETTINGS_PKGS);
    }
}
