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
import java.time.LocalDate;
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

    /** "Every everyMin minutes of use, lengthMin of rest". */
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
        /** The app's own break and daily limit: they work in every mode ("always the code" and a rest, for example). */
        @Nullable
        Break brk;
        @Nullable
        Integer dailyMin;

        AppRule(String mode) {
            this.mode = mode;
        }
    }

    static final class Rules {
        boolean enabled;
        String codeHash = "", salt = "";
        List<Window> tvWindows = new ArrayList<>();
        /** With no windows at all: FREE = the TV is free, LOCKED (default) = everything needs the code. */
        String whenNoWindows = LOCKED;
        @Nullable
        Break tvBreak;
        @Nullable
        Integer tvDailyMin;
        Map<String, AppRule> apps = new LinkedHashMap<>();
        boolean lockTvSettings = true;
        /** Keys this version doesn't know (a later phase wrote them); kept so saving doesn't lose them. */
        JSONObject extra = new JSONObject();

        AppRule app(String pkg) {
            AppRule a = apps.get(pkg);
            return a != null ? a : new AppRule(INHERIT);
        }

        /** The break that counts for a scope (the TV, or an app in any of its modes), or null. */
        @Nullable
        Break breakOf(String scope) {
            if (TV.equals(scope)) return valid(tvBreak);
            AppRule a = apps.get(scope);
            return a != null ? valid(a.brk) : null;
        }

        /** The daily limit in minutes for a scope, or null. */
        @Nullable
        Integer limitOf(String scope) {
            Integer m;
            if (TV.equals(scope)) m = tvDailyMin;
            else {
                AppRule a = apps.get(scope);
                m = a != null ? a.dailyMin : null;
            }
            return m != null && m > 0 ? m : null;
        }

        private static Break valid(@Nullable Break b) {
            return b != null && b.everyMin > 0 && b.lengthMin > 0 ? b : null;
        }

        /** Does any scope have a break or a limit (so use has to be counted)? */
        boolean usesTime() {
            if (breakOf(TV) != null || limitOf(TV) != null) return true;
            for (String pkg : apps.keySet()) if (breakOf(pkg) != null || limitOf(pkg) != null) return true;
            return false;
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

    /** Continuous use of one scope since its last rest: usedMs of use, and idleMs of rest so far (a rest of lengthMin wipes usedMs). */
    static final class Use {
        long usedMs, idleMs;
    }

    static final class State {
        final Map<String, Grant> grants = new LinkedHashMap<>();
        int fails;
        @Nullable
        Until coolDown;
        /** Use since the last rest, for the scopes that have a break. */
        final Map<String, Use> use = new LinkedHashMap<>();
        /** Breaks running now (or just ended, until the next tick drops them); same clock as grants, so a reboot keeps them. */
        final Map<String, Until> breaks = new LinkedHashMap<>();
        /** Today's use in ms for each scope; {@link #day} says which day (local date, "2026-12-14"). */
        final Map<String, Long> today = new LinkedHashMap<>();
        String day = "";
        /** Finished days: date ("2026-12-13") to that day's counters (same keys as {@link #today}); at most {@link #HISTORY_DAYS}. */
        final Map<String, Map<String, Long>> history = new LinkedHashMap<>();
        /** Only in memory: when the last tick was (uptime) and what was in use then; the time since is counted for those. */
        long lastTick;
        Set<String> lastActive = new HashSet<>();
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

    /** The answer: let it be, ask for the code for {@link #scope}, or a rest (BREAK). */
    static final class Decision {
        static final Decision ALLOW = new Decision(Kind.ALLOW, "", null, 0);
        /** {@link #reason} of a NEED_CODE: not in a free window / the day's limit is used up. */
        static final String WINDOW = "window", LIMIT = "limit";

        final Kind kind;
        /** TV, SETTINGS or a package name. */
        final String scope;
        /** When the next free window starts (NEED_CODE), or null when there is none to name. The screen words it. */
        @Nullable
        final LocalDateTime nextFree;
        final long breakLeftMs;   // BREAK: how long the rest still lasts
        /** NEED_CODE: WINDOW (the default) or LIMIT. Empty for the others. */
        final String reason;

        Decision(Kind kind, String scope, @Nullable LocalDateTime nextFree, long breakLeftMs) {
            this(kind, scope, nextFree, breakLeftMs, kind == Kind.NEED_CODE ? WINDOW : "");
        }

        Decision(Kind kind, String scope, @Nullable LocalDateTime nextFree, long breakLeftMs, String reason) {
            this.kind = kind;
            this.scope = scope;
            this.nextFree = nextFree;
            this.breakLeftMs = breakLeftMs;
            this.reason = reason;
        }

        static Decision needCode(String scope, @Nullable LocalDateTime nextFree) {
            return new Decision(Kind.NEED_CODE, scope, nextFree, 0);
        }

        static Decision limit(String scope) {
            return new Decision(Kind.NEED_CODE, scope, null, 0, LIMIT);
        }

        static Decision rest(String scope, long leftMs) {
            return new Decision(Kind.BREAK, scope, null, leftMs);
        }

        boolean isLimit() {
            return LIMIT.equals(reason);
        }

        boolean isBreak() {
            return kind == Kind.BREAK;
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

    /** The break running for a scope now, or null. */
    @Nullable
    private static Decision resting(State s, String scope, Now now) {
        Until b = s.breaks.get(scope);
        return b != null && b.active(now) ? Decision.rest(scope, b.leftMs(now)) : null;
    }

    /** Has the scope used up today's limit? (False without a limit.) */
    static boolean limitReached(Rules r, State s, String scope, Now now) {
        Integer m = r.limitOf(scope);
        return m != null && todayMs(s, scope, now) >= m * 60_000L;
    }

    /** Today's use of a scope in ms; 0 when the stored day is not today (the counter starts again at midnight). */
    static long todayMs(State s, String scope, Now now) {
        if (!s.day.equals(now.local.toLocalDate().toString())) return 0;
        Long v = s.today.get(scope);
        return v == null ? 0 : v;
    }

    /** How many finished days are kept, and how many apps of each (the TV's own total is always kept). */
    static final int HISTORY_DAYS = 14, HISTORY_APPS = 10;

    /**
     * A new day (ISO date) starts the counters again. The finished day goes to the history first (days nobody used the TV
     * are simply not there). If the clock went back, nothing is archived: the later day is not finished and must not end
     * up in the history under a date that has not happened yet.
     */
    static void rollDay(State s, String day) {
        if (s.day.equals(day)) return;
        if (!s.day.isEmpty() && s.day.compareTo(day) < 0) archive(s, s.day, s.today);
        s.day = day;
        s.today.clear();
        // a clock that went back to a day already in the history: carry on with what it had, so nothing is counted twice
        Map<String, Long> had = s.history.remove(day);
        if (had != null) s.today.putAll(had);
    }

    /** Puts one finished day in the history: the TV total and the top apps of at least a minute; keeps the newest days. */
    private static void archive(State s, String day, Map<String, Long> counters) {
        Long tv = counters.get(TV);
        List<Map.Entry<String, Long>> apps = new ArrayList<>();
        for (Map.Entry<String, Long> e : counters.entrySet()) {
            if (!TV.equals(e.getKey()) && !e.getKey().startsWith(HOUR) && e.getValue() >= 60_000L) apps.add(e);
        }
        Collections.sort(apps, (a, b) -> Long.compare(b.getValue(), a.getValue()));
        Map<String, Long> kept = new LinkedHashMap<>();
        if (tv != null && tv > 0) kept.put(TV, tv);
        for (int i = 0; i < apps.size() && i < HISTORY_APPS; i++) kept.put(apps.get(i).getKey(), apps.get(i).getValue());
        if (kept.isEmpty()) return;
        for (Map.Entry<String, Long> e : counters.entrySet()) {   // the hours of the TV and of the apps kept
            if (!e.getKey().startsWith(HOUR) || e.getValue() < 1000L) continue;
            String scope = e.getKey().substring(5);
            if (TV.equals(scope) || kept.containsKey(scope)) kept.put(e.getKey(), e.getValue());
        }
        Map<String, Long> old = s.history.get(day);
        if (old != null) {   // the same date twice (the clock went back and forth): the larger counts, they overlap
            for (Map.Entry<String, Long> e : old.entrySet()) {
                Long v = kept.get(e.getKey());
                if (v == null || v < e.getValue()) kept.put(e.getKey(), e.getValue());
            }
        }
        s.history.put(day, kept);
        while (s.history.size() > HISTORY_DAYS) {   // drop the oldest date, whatever the order they came in
            String oldest = null;
            for (String k : s.history.keySet()) if (oldest == null || k.compareTo(oldest) < 0) oldest = k;
            s.history.remove(oldest);
        }
    }

    /** One day of use: the TV's screen-on time and each app's time in front (longest first). For the overview and the phone page. */
    static final class DayUsage {
        final LocalDate date;
        final long tvMs;
        final Map<String, Long> apps;
        /** Scope ("tv" or a package) to 24 values: ms used in each hour of the day. */
        final Map<String, long[]> hours;

        DayUsage(LocalDate date, long tvMs, Map<String, Long> apps) {
            this(date, tvMs, apps, Collections.<String, long[]>emptyMap());
        }

        DayUsage(LocalDate date, long tvMs, Map<String, Long> apps, Map<String, long[]> hours) {
            this.date = date;
            this.tvMs = tvMs;
            this.apps = apps;
            this.hours = hours;
        }

        LocalDate getDate() {
            return date;
        }

        long getTvMs() {
            return tvMs;
        }

        Map<String, Long> getApps() {
            return apps;
        }
    }

    /** Did the TV go over its daily limit that day? (False without a limit. The limit now is used, not the one then.) */
    static boolean overLimit(Rules r, DayUsage d) {
        return r.tvDailyMin != null && r.tvDailyMin > 0 && d.tvMs >= r.tvDailyMin * 60_000L;
    }

    /**
     * Today first, then back {@code days} in all (at most {@link #HISTORY_DAYS}); a day nobody used the TV has 0 and no apps.
     * The counters of the stored day count even if no tick has moved them to the history yet.
     */
    static List<DayUsage> usageDays(State s, LocalDate today, int days) {
        Map<String, Map<String, Long>> all = new LinkedHashMap<>(s.history);
        if (!s.day.isEmpty() && !s.today.isEmpty()) all.put(s.day, new LinkedHashMap<>(s.today));
        List<DayUsage> out = new ArrayList<>();
        for (int i = 0; i < Math.min(days, HISTORY_DAYS); i++) {
            LocalDate d = today.minusDays(i);
            Map<String, Long> m = all.get(d.toString());
            long tv = 0;
            List<Map.Entry<String, Long>> apps = new ArrayList<>();
            Map<String, long[]> hours = new LinkedHashMap<>();
            if (m != null) for (Map.Entry<String, Long> e : m.entrySet()) {
                if (e.getKey().startsWith(HOUR)) {
                    String key = e.getKey();
                    try {
                        int h = Integer.parseInt(key.substring(2, 4));
                        long[] arr = hours.get(key.substring(5));
                        if (arr == null) hours.put(key.substring(5), arr = new long[24]);
                        if (h >= 0 && h < 24) arr[h] = e.getValue();
                    } catch (RuntimeException ignored) {
                        // a key that is not an hour: leave it out
                    }
                } else if (TV.equals(e.getKey())) tv = e.getValue();
                else apps.add(e);
            }
            Collections.sort(apps, (a, b) -> Long.compare(b.getValue(), a.getValue()));
            Map<String, Long> sorted = new LinkedHashMap<>();
            for (Map.Entry<String, Long> e : apps) sorted.put(e.getKey(), e.getValue());
            out.add(new DayUsage(d, tv, Collections.unmodifiableMap(sorted), hours));
        }
        return out;
    }

    /**
     * What TV Town itself asks before starting playback or an app of its own: only the TV scope, no per-app modes. A TV
     * break refuses it (TV Town stays open to browse, but nothing plays from it); a grant skips the windows and the day's limit.
     */
    static Decision checkTv(Rules r, State s, Now now) {
        if (!r.enabled) return Decision.ALLOW;
        Decision rest = resting(s, TV, now);
        if (rest != null) return rest;   // before grants: a code for minutes doesn't skip the rest
        if (granted(s, TV, now)) return Decision.ALLOW;
        if (!tvOpen(r, now.local)) return Decision.needCode(TV, nextWindowStart(r.tvWindows, now.local));
        return limitReached(r, s, TV, now) ? Decision.limit(TV) : Decision.ALLOW;
    }

    /**
     * Whether {@code pkg} may be on screen. Order: off; TV Town and the TV's chrome; TV settings (only their own short
     * grant: free minutes for the TV must not open them); a break of the TV or of the app (before grants: a code for
     * minutes does not skip a rest); a grant for the app (also lifts the day's limits); an "always code" app (a TV grant
     * doesn't open it); a grant for the TV; the app's own mode; else the TV's windows; and last the day's limits. A null
     * package means "the TV in general".
     */
    static Decision check(Rules r, State s, @Nullable String pkg, Now now) {
        if (!r.enabled) return Decision.ALLOW;
        if (pkg == null) return checkTv(r, s, now);
        if (OWN.equals(pkg) || isChrome(pkg)) return Decision.ALLOW;
        if (r.lockTvSettings && isSettingsPkg(pkg)) {
            return granted(s, SETTINGS, now) ? Decision.ALLOW : Decision.needCode(SETTINGS, null);
        }
        Decision rest = resting(s, TV, now);
        if (rest == null && r.breakOf(pkg) != null) rest = resting(s, pkg, now);   // not after the break was switched off
        if (rest != null) return rest;
        if (granted(s, pkg, now)) return Decision.ALLOW;
        AppRule a = r.app(pkg);
        // "always on code" means it: free minutes for the TV don't open it, only a grant for the app itself does
        if (CODE.equals(a.mode)) return Decision.needCode(pkg, null);
        if (granted(s, TV, now)) return Decision.ALLOW;
        switch (a.mode) {
            case FREE:
                return Decision.ALLOW;   // free is free: no window, no limit (a break of the whole TV came above)
            case SCHEDULE:
                if (!inWindow(a.windows, now.local)) return Decision.needCode(pkg, nextWindowStart(a.windows, now.local));
                if (limitReached(r, s, pkg, now)) return Decision.limit(pkg);
                break;
            default:
                if (!tvOpen(r, now.local)) return Decision.needCode(TV, nextWindowStart(r.tvWindows, now.local));
                if (limitReached(r, s, pkg, now)) return Decision.limit(pkg);   // its own day's limit, whatever its mode
        }
        return limitReached(r, s, TV, now) ? Decision.limit(TV) : Decision.ALLOW;
    }

    // ---- counting use -------------------------------------------------------------------------------------------

    /** A gap between two ticks longer than this means the helper (or the TV) was asleep: nothing is counted as use for it. */
    static final long MAX_GAP_MS = 90_000;

    /**
     * Counts the time since the last tick. It goes to the scopes that were in use at that tick ({@code s.lastActive}),
     * and every other scope with a break rests for it; a rest of its break's length wipes that scope's use (a break
     * taken). A gap too long to be one tick (the TV was off) counts as rest for all. Then the scopes now in use are
     * remembered for the next tick, a break runs when use reaches "every" minutes, and ended breaks are dropped.
     *
     * {@code active} are the scopes in use right now ({@link #TV} when the screen is on, the app in front); the caller
     * leaves out whatever is locked (nothing is watched behind the lock). Scopes in a break are left out here.
     */
    static void tick(Rules r, State s, Set<String> active, Now now) {
        String day = now.local.toLocalDate().toString();
        rollDay(s, day);
        long d = s.lastTick == 0 || now.elapsedMs < s.lastTick ? 0 : now.elapsedMs - s.lastTick;
        boolean asleep = d > MAX_GAP_MS;
        s.lastTick = now.elapsedMs;
        Set<String> was = asleep ? java.util.Collections.<String>emptySet() : s.lastActive;
        for (String scope : was) {
            s.today.put(scope, todayMs(s, scope, now) + d);
            addHour(s, scope, d, now);
            Use u = s.use.get(scope);
            if (u != null) {
                u.usedMs += d;
                u.idleMs = 0;
            }
        }
        for (Iterator<Map.Entry<String, Use>> it = s.use.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Use> e = it.next();
            Break b = r.breakOf(e.getKey());
            if (b == null) {   // the break was switched off: nothing to count
                it.remove();
                continue;
            }
            if (was.contains(e.getKey())) continue;
            Use u = e.getValue();
            u.idleMs += d;
            if (u.idleMs >= b.lengthMin * 60_000L) {   // rested long enough: counts as a break taken
                u.usedMs = 0;
                u.idleMs = 0;
            }
        }
        for (Iterator<Map.Entry<String, Until>> it = s.breaks.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Until> e = it.next();
            if (!e.getValue().active(now) || r.breakOf(e.getKey()) == null) it.remove();   // over, or switched off
        }
        Set<String> next = new HashSet<>();
        for (String scope : active) {
            if (resting(s, scope, now) != null || (!TV.equals(scope) && resting(s, TV, now) != null)) continue;
            next.add(scope);
            if (r.breakOf(scope) != null && !s.use.containsKey(scope)) s.use.put(scope, new Use());
        }
        for (Map.Entry<String, Use> e : s.use.entrySet()) {
            Break b = r.breakOf(e.getKey());
            if (b != null && e.getValue().usedMs >= b.everyMin * 60_000L && !s.breaks.containsKey(e.getKey())) {
                s.breaks.put(e.getKey(), newUntil(b.lengthMin * 60_000L, now));
                e.getValue().usedMs = 0;
                e.getValue().idleMs = 0;
                next.remove(e.getKey());   // it is resting from now
            }
        }
        s.lastActive = next;
    }

    /** The hour counters: "h:17:tv" is the TV's time in the hour 17:00-18:00, "h:17:com.x.y" an app's. */
    static final String HOUR = "h:";

    static String hourKey(int hour, String scope) {
        return HOUR + (hour < 10 ? "0" : "") + hour + ":" + scope;
    }

    /** The time since the last tick goes to the hour it mostly lay in. */
    private static void addHour(State s, String scope, long ms, Now now) {
        if (ms <= 0) return;
        int hour = now.local.minusNanos(ms * 500_000L).getHour();
        String k = hourKey(hour, scope);
        Long v = s.today.get(k);
        s.today.put(k, (v == null ? 0 : v) + ms);
    }

    private static Until newUntil(long ms, Now now) {
        Until u = new Until();
        u.setElapsed = now.elapsedMs;
        u.untilElapsed = now.elapsedMs + ms;
        u.untilWall = now.wallMs + ms;
        return u;
    }

    /** Ends the scope's break at once (the right code) and starts its count again. */
    static void endBreak(State s, String scope) {
        s.breaks.remove(scope);
        s.use.remove(scope);
        s.lastActive.remove(scope);
    }

    /** What is coming for the corner warnings; -1 = nothing. */
    static final class Soon {
        /** Use left before the next break starts, and the day's use left before a limit runs out (a grant lifts that one). */
        long untilBreakMs = -1, untilLimitMs = -1;
        /** The scopes those two are about. */
        String breakScope = "", limitScope = "";
    }

    /** The nearest break and the nearest daily limit that apply to {@code pkg} (null: only the TV's). */
    static Soon soon(Rules r, State s, @Nullable String pkg, Now now) {
        Soon x = new Soon();
        boolean lifted = granted(s, TV, now) || (pkg != null && granted(s, pkg, now));
        for (String sc : pkg == null ? new String[]{TV} : new String[]{TV, pkg}) {
            Break b = r.breakOf(sc);
            if (b != null && resting(s, sc, now) == null) {
                Use u = s.use.get(sc);
                long left = Math.max(0, b.everyMin * 60_000L - (u == null ? 0 : u.usedMs));
                if (x.untilBreakMs < 0 || left < x.untilBreakMs) {
                    x.untilBreakMs = left;
                    x.breakScope = sc;
                }
            }
            Integer lim = r.limitOf(sc);
            if (lim != null && !lifted) {
                long left = Math.max(0, lim * 60_000L - todayMs(s, sc, now));
                if (x.untilLimitMs < 0 || left < x.untilLimitMs) {
                    x.untilLimitMs = left;
                    x.limitScope = sc;
                }
            }
        }
        return x;
    }

    /** Use left before the scope's break starts; -1 without a break (or while it is resting). */
    static long untilBreakMs(Rules r, State s, String scope, Now now) {
        Break b = r.breakOf(scope);
        if (b == null || resting(s, scope, now) != null) return -1;
        Use u = s.use.get(scope);
        return Math.max(0, b.everyMin * 60_000L - (u == null ? 0 : u.usedMs));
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

    /** Sets (or changes) the code. */
    static void applyCode(Rules r, String code) {
        if (r.salt.isEmpty()) r.salt = randomHex(16);
        r.codeHash = hash(r.salt, code);
    }

    static long coolDownLeftMs(State s, Now now) {
        return s.coolDown == null ? 0 : s.coolDown.leftMs(now);
    }

    /**
     * Wrong tries so far (since the last success): the first is free, the second makes a wait of 2 minutes, the third
     * 5 minutes, the fourth 10, the fifth 30, and every one after that an hour. A slip costs nothing; guessing a code of
     * six arrows (4096 of them) would take weeks. The parent's phone can still open the lock meanwhile.
     */
    static long coolDownFor(int fails) {
        if (fails < 2) return 0;
        return (fails == 2 ? 2 : fails == 3 ? 5 : fails == 4 ? 10 : fails == 5 ? 30 : 60) * 60_000L;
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

    private static JSONObject untilJson(String scope, Until u) throws JSONException {
        return new JSONObject().put("scope", scope).put("set", u.setElapsed).put("untilElapsed", u.untilElapsed).put("untilWall", u.untilWall);
    }

    private static Until untilOf(JSONObject o) {
        Until u = new Until();
        u.setElapsed = o.optLong("set");
        u.untilElapsed = o.optLong("untilElapsed");
        u.untilWall = o.optLong("untilWall");
        return u;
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
            o.put("enabled", r.enabled).put("codeHash", r.codeHash).put("salt", r.salt);
            JSONObject tv = new JSONObject().put("windows", windowsJson(r.tvWindows)).put("whenNoWindows", r.whenNoWindows);
            if (r.tvBreak != null) tv.put("break", breakJson(r.tvBreak));
            if (r.tvDailyMin != null) tv.put("dailyMin", r.tvDailyMin);
            o.put("tv", tv);
            JSONObject apps = new JSONObject();
            for (Map.Entry<String, AppRule> e : r.apps.entrySet()) {
                JSONObject a = new JSONObject().put("mode", e.getValue().mode);
                if (!e.getValue().windows.isEmpty()) a.put("windows", windowsJson(e.getValue().windows));
                if (e.getValue().brk != null) a.put("break", breakJson(e.getValue().brk));
                if (e.getValue().dailyMin != null) a.put("dailyMin", e.getValue().dailyMin);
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
                if (a.has("dailyMin") && !a.isNull("dailyMin")) ar.dailyMin = a.optInt("dailyMin");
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
            JSONObject use = new JSONObject();
            for (Map.Entry<String, Use> e : s.use.entrySet()) use.put(e.getKey(), new JSONObject().put("used", e.getValue().usedMs).put("idle", e.getValue().idleMs));
            JSONArray bs = new JSONArray();
            for (Map.Entry<String, Until> e : s.breaks.entrySet()) bs.put(untilJson(e.getKey(), e.getValue()));
            JSONObject today = new JSONObject();
            for (Map.Entry<String, Long> e : s.today.entrySet()) today.put(e.getKey(), (long) e.getValue());
            JSONArray hist = new JSONArray();
            for (Map.Entry<String, Map<String, Long>> h : s.history.entrySet()) {
                JSONObject m = new JSONObject();
                for (Map.Entry<String, Long> e : h.getValue().entrySet()) m.put(e.getKey(), (long) e.getValue());
                hist.put(new JSONObject().put("d", h.getKey()).put("u", m));
            }
            o.put("use", use).put("breaks", bs).put("day", s.day).put("today", today).put("history", hist);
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
            JSONObject use = o.optJSONObject("use");
            if (use != null) for (Iterator<String> it = use.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject u = use.optJSONObject(k);
                if (u == null) continue;
                Use x = new Use();
                x.usedMs = u.optLong("used");
                x.idleMs = u.optLong("idle");
                s.use.put(k, x);
            }
            JSONArray bs = o.optJSONArray("breaks");
            if (bs != null) for (int i = 0; i < bs.length(); i++) {
                JSONObject b = bs.optJSONObject(i);
                if (b != null && !b.optString("scope").isEmpty()) s.breaks.put(b.getString("scope"), untilOf(b));
            }
            s.day = o.optString("day");
            JSONObject today = o.optJSONObject("today");
            if (today != null) for (Iterator<String> it = today.keys(); it.hasNext(); ) {
                String k = it.next();
                s.today.put(k, today.optLong(k));
            }
            JSONArray hist = o.optJSONArray("history");
            if (hist != null) for (int i = 0; i < hist.length(); i++) {
                JSONObject h = hist.optJSONObject(i);
                JSONObject u = h == null ? null : h.optJSONObject("u");
                if (u == null || h.optString("d").isEmpty()) continue;
                Map<String, Long> m = new LinkedHashMap<>();
                for (Iterator<String> it = u.keys(); it.hasNext(); ) {
                    String k = it.next();
                    m.put(k, u.optLong(k));
                }
                s.history.put(h.getString("d"), m);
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

    /**
     * Counts the use since the last call, from the home helper's tick and whenever the front app or the screen changes.
     * {@code pkg} is the app in front (null or TV Town/chrome: no app), {@code screenOn} whether the TV is awake,
     * {@code locked} whether a lock is covering the screen (nothing is being watched then). Does nothing while Screen time is off.
     */
    static synchronized void tick(Context c, @Nullable String pkg, boolean screenOn, boolean locked) {
        if (!enabled(c)) return;
        Rules r = rules(c);
        State s = state(c);
        Set<String> active = new HashSet<>();
        if (screenOn && !locked) {
            active.add(TV);
            if (pkg != null && !OWN.equals(pkg) && !isChrome(pkg) && !isSettingsPkg(pkg)) active.add(pkg);
        }
        boolean had = !s.breaks.isEmpty();
        tick(r, s, active, Now.real());
        saveState(c, s);
        if (had != !s.breaks.isEmpty()) changed();   // a break started or ended: the helper looks again
    }

    /** Milliseconds left of the break of a scope; 0 when there is none. */
    static synchronized long breakLeftMs(Context c, String scope) {
        Decision d = resting(state(c), scope, Now.real());
        return d == null ? 0 : d.breakLeftMs;
    }

    /** The right code ended a break early: it is over and the count starts again. */
    static synchronized void endBreak(Context c, String scope) {
        State s = state(c);
        endBreak(s, scope);
        saveState(c, s);
        changed();
    }

    /** What the corner warnings need for the app in front (null: the TV only). */
    static synchronized Soon soon(Context c, @Nullable String pkg) {
        return soon(rules(c), state(c), pkg, Now.real());
    }

    /** Today's use, longest first: scope ("tv" or a package) and ms. Empty after midnight until something is used. */
    static synchronized List<Map.Entry<String, Long>> usageToday(Context c) {
        State s = state(c);
        List<Map.Entry<String, Long>> out = new ArrayList<>();
        Now now = Now.real();
        for (String k : s.today.keySet()) {
            if (k.startsWith(HOUR)) continue;
            long ms = todayMs(s, k, now);
            if (ms >= 60_000L) out.add(new java.util.AbstractMap.SimpleEntry<>(k, ms));
        }
        Collections.sort(out, (a, b) -> Long.compare(b.getValue(), a.getValue()));
        return out;
    }

    /** Today first, then the days before (up to 14): TV time and apps for each. Today is live. */
    static synchronized List<DayUsage> usageDays(Context c, int days) {
        return usageDays(state(c), LocalDate.now(), days);
    }

    /** True if the code is right. Wrong tries are counted, and after a few the answer is false for a while. */
    static synchronized boolean verify(Context c, String code) {
        State s = state(c);
        boolean ok = verify(rules(c), s, code, Now.real());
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
        ParentWeb.signOutAll();   // a phone signed in with the old code shouldn't keep its way in
        return true;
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
        for (Iterator<Until> it = s.breaks.values().iterator(); it.hasNext(); ) {
            Until b = it.next();
            long left = b.untilWall - now.wallMs;
            if (left <= 0) {
                it.remove();
            } else {
                b.setElapsed = now.elapsedMs;
                b.untilElapsed = now.elapsedMs + left;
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

    // ---- backup -------------------------------------------------------------------------------------------------

    /** Keys of the rules JSON that stay on this TV: the code and its recovery, and anything of the phone feature. */
    private static boolean secret(String key) {
        return key.equals("codeHash") || key.equals("salt") || key.equals("recoveryHash") || key.startsWith("parentPhone");
    }

    /** The rules JSON for a backup file: without the code, the recovery code and the phone pairing (the file lies on a disk children can reach). */
    static String forBackup(String rulesJson) {
        try {
            JSONObject o = new JSONObject(rulesJson);
            for (String k : new ArrayList<>(iterable(o))) if (secret(k)) o.remove(k);
            return o.toString();
        } catch (JSONException e) {
            return "";
        }
    }

    /**
     * The rules JSON to keep when a backup is restored: the backup's rules with this TV's own code, recovery code and
     * phone pairing. A TV with no code yet has Screen time off after the restore (it would lock with nothing to open it).
     */
    static String fromBackup(String backupJson, String currentJson) {
        try {
            JSONObject o = new JSONObject(backupJson);
            for (String k : new ArrayList<>(iterable(o))) if (secret(k)) o.remove(k);
            JSONObject cur = currentJson.isEmpty() ? new JSONObject() : new JSONObject(currentJson);
            for (String k : iterable(cur)) if (secret(k)) o.put(k, cur.get(k));
            if (cur.optString("codeHash").isEmpty()) o.put("enabled", false);
            return o.toString();
        } catch (JSONException e) {
            return currentJson;
        }
    }

    private static List<String> iterable(JSONObject o) {
        List<String> l = new ArrayList<>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) l.add(it.next());
        return l;
    }
}
