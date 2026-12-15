package com.nareshjagriya.tvtown;

import android.content.Context;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The parent's page on the phone (Screen time → Set up from phone): the answers behind {@code <phone remote>/p}. The page
 * asks for the same code as the TV; the TV checks it (ScreenTime.verify, so wrong tries and the wait are shared) and hands
 * back a random token that lives only in the TV's memory for a while. Every other call needs that token. The code never
 * goes back to the phone. Everything here is plain JSON in, JSON out; PhoneLink only carries the bytes.
 */
final class ParentWeb {

    /** How long a token lives after its last use. */
    static final long TOKEN_MS = 30 * 60_000L;
    /** Phones logged in at once; a new login pushes out the oldest. */
    static final int MAX_TOKENS = 4;
    static final int MAX_WINDOWS = 20, MAX_APPS = 300;
    private static final Pattern PKG = Pattern.compile("[A-Za-z0-9_.]{1,150}");
    private static final int[] GRANT_MINUTES = {15, 30, 60, 120, 180, ScreenTime.END_OF_DAY};

    private ParentWeb() {
    }

    // ---- tokens -------------------------------------------------------------------------------------------------

    /** Session tokens in memory: gone when TV Town restarts, never saved. The clock is passed in so tests need no waiting. */
    static final class Tokens {
        private final Map<String, Long> until = new LinkedHashMap<>();   // token -> when it runs out
        private final SecureRandom rnd = new SecureRandom();
        private final long ttlMs;
        private final int max;

        Tokens(long ttlMs, int max) {
            this.ttlMs = ttlMs;
            this.max = max;
        }

        synchronized String issue(long now) {
            drop(now);
            while (until.size() >= max) {
                Iterator<String> it = until.keySet().iterator();
                it.next();
                it.remove();
            }
            byte[] b = new byte[24];
            rnd.nextBytes(b);
            StringBuilder s = new StringBuilder();
            for (byte x : b) s.append(String.format("%02x", x & 0xff));
            until.put(s.toString(), now + ttlMs);
            return s.toString();
        }

        /** True for a live token, and then it lives another ttl (sliding). */
        synchronized boolean check(@Nullable String token, long now) {
            drop(now);
            if (token == null || token.isEmpty()) return false;
            String hit = null;
            for (String t : until.keySet()) {   // compared without stopping at the first wrong character
                if (MessageDigest.isEqual(t.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) hit = t;
            }
            if (hit == null) return false;
            until.remove(hit);
            until.put(hit, now + ttlMs);   // to the end of the line: the oldest goes first
            return true;
        }

        synchronized void revoke(@Nullable String token) {
            if (token != null) until.remove(token);
        }

        synchronized void clear() {
            until.clear();
        }

        synchronized int size(long now) {
            drop(now);
            return until.size();
        }

        private void drop(long now) {
            for (Iterator<Long> it = until.values().iterator(); it.hasNext(); ) if (it.next() <= now) it.remove();
        }
    }

    private static final Tokens TOKENS = new Tokens(TOKEN_MS, MAX_TOKENS);

    /** Every phone has to enter the code again (the code was changed on the TV). */
    static void signOutAll() {
        TOKENS.clear();
    }

    private static long now() {
        return android.os.SystemClock.elapsedRealtime();
    }

    // ---- request parsing (pure) -----------------------------------------------------------------------------------

    /** A request the page should not have sent; nothing was changed. */
    static final class Bad extends Exception {
        Bad(String what) {
            super(what);
        }
    }

    /** One free window from the page: days 1..127 (bit 0 Monday), from and to as minutes since midnight 0..1439. */
    static ScreenTime.Window window(@Nullable JSONObject o) throws Bad {
        if (o == null) throw new Bad("window");
        int days = o.optInt("days", 0), from = o.optInt("from", -1), to = o.optInt("to", -1);
        if (days < 1 || days > 127) throw new Bad("days");
        if (from < 0 || from > 1439 || to < 0 || to > 1439) throw new Bad("time");
        return new ScreenTime.Window(days, from, to);
    }

    static List<ScreenTime.Window> windows(@Nullable JSONArray a) throws Bad {
        if (a == null || a.length() > MAX_WINDOWS) throw new Bad("windows");
        List<ScreenTime.Window> l = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) l.add(window(a.optJSONObject(i)));
        return l;
    }

    /** A break ({every, length} minutes) or null for none (JSON null or missing). */
    @Nullable
    static ScreenTime.Break brk(@Nullable Object v) throws Bad {
        if (v == null || v == JSONObject.NULL) return null;
        if (!(v instanceof JSONObject)) throw new Bad("break");
        JSONObject o = (JSONObject) v;
        int every = o.optInt("every", 0), length = o.optInt("length", 0);
        if (every < 1 || every > 720 || length < 1 || length > 240) throw new Bad("break");
        return new ScreenTime.Break(every, length);
    }

    /** A daily limit in minutes, or null for none. */
    @Nullable
    static Integer daily(@Nullable Object v) throws Bad {
        if (v == null || v == JSONObject.NULL) return null;
        if (!(v instanceof Number)) throw new Bad("daily");
        int m = ((Number) v).intValue();
        if (m == 0) return null;
        if (m < 1 || m > 1440) throw new Bad("daily");
        return m;
    }

    /** Minutes for "unlock now": one of the page's buttons, or END_OF_DAY. */
    static int grantMinutes(int m) throws Bad {
        for (int g : GRANT_MINUTES) if (g == m) return m;
        throw new Bad("minutes");
    }

    private static ScreenTime.AppRule appRule(JSONObject o) throws Bad {
        String mode = o.optString("mode", ScreenTime.INHERIT);
        if (!(mode.equals(ScreenTime.INHERIT) || mode.equals(ScreenTime.FREE) || mode.equals(ScreenTime.CODE) || mode.equals(ScreenTime.SCHEDULE))) throw new Bad("mode");
        ScreenTime.AppRule a = new ScreenTime.AppRule(mode);
        if (mode.equals(ScreenTime.SCHEDULE)) {   // only its own schedule uses windows, break and limit
            a.windows = o.has("windows") ? windows(o.optJSONArray("windows")) : new ArrayList<>();
            a.brk = brk(o.opt("break"));
            a.dailyMin = daily(o.opt("daily"));
        }
        return a;
    }

    /**
     * Applies what the page changed to a copy of the rules. Only the keys sent are touched, everything else (the code, its
     * recovery, unknown keys) stays. Nothing is applied half: a bad value throws and the caller drops the copy.
     */
    static void apply(ScreenTime.Rules r, JSONObject p) throws Bad {
        boolean enabled = r.enabled, lockSettings = r.lockTvSettings;
        if (p.has("enabled")) enabled = bool(p, "enabled");
        if (p.has("lockTvSettings")) lockSettings = bool(p, "lockTvSettings");
        String when = r.whenNoWindows;
        if (p.has("whenNoWindows")) {
            String w = p.optString("whenNoWindows");
            if (!w.equals(ScreenTime.FREE) && !w.equals(ScreenTime.LOCKED)) throw new Bad("when");
            when = w;
        }
        List<ScreenTime.Window> tvWin = p.has("tvWindows") ? windows(p.optJSONArray("tvWindows")) : r.tvWindows;
        ScreenTime.Break tvBreak = p.has("tvBreak") ? brk(p.opt("tvBreak")) : r.tvBreak;
        Integer tvDaily = p.has("tvDaily") ? daily(p.opt("tvDaily")) : r.tvDailyMin;
        Map<String, ScreenTime.AppRule> apps = new LinkedHashMap<>(r.apps);
        JSONObject sent = p.optJSONObject("apps");
        if (p.has("apps") && sent == null) throw new Bad("apps");
        if (sent != null) {
            if (sent.length() > MAX_APPS) throw new Bad("apps");
            for (Iterator<String> it = sent.keys(); it.hasNext(); ) {
                String pkg = it.next();
                if (!PKG.matcher(pkg).matches() || ScreenTime.OWN.equals(pkg)) throw new Bad("package");
                JSONObject o = sent.optJSONObject(pkg);
                if (o == null) throw new Bad("app");
                ScreenTime.AppRule a = appRule(o);
                if (a.mode.equals(ScreenTime.INHERIT)) apps.remove(pkg);   // "like the whole TV" is the same as no rule
                else apps.put(pkg, a);
            }
        }
        // all checked: now change
        r.enabled = enabled;
        r.lockTvSettings = lockSettings;
        r.whenNoWindows = when;
        r.tvWindows = tvWin;
        r.tvBreak = tvBreak;
        r.tvDailyMin = tvDaily;
        r.apps = apps;
    }

    private static boolean bool(JSONObject p, String k) throws Bad {
        Object v = p.opt(k);
        if (!(v instanceof Boolean)) throw new Bad(k);
        return (Boolean) v;
    }

    // ---- what the page is shown (pure) ----------------------------------------------------------------------------

    private static JSONArray windowsJson(List<ScreenTime.Window> l) throws JSONException {
        JSONArray a = new JSONArray();
        for (ScreenTime.Window w : l) a.put(w.json());
        return a;
    }

    /** The rules the page edits: never the code, its hash, the salt or the recovery. */
    static JSONObject rulesJson(ScreenTime.Rules r) throws JSONException {
        JSONObject o = new JSONObject().put("enabled", r.enabled).put("lockTvSettings", r.lockTvSettings)
                .put("whenNoWindows", r.whenNoWindows).put("tvWindows", windowsJson(r.tvWindows))
                .put("tvBreak", r.tvBreak == null ? JSONObject.NULL : new JSONObject().put("every", r.tvBreak.everyMin).put("length", r.tvBreak.lengthMin))
                .put("tvDaily", r.tvDailyMin == null ? JSONObject.NULL : r.tvDailyMin);
        JSONObject apps = new JSONObject();
        for (Map.Entry<String, ScreenTime.AppRule> e : r.apps.entrySet()) {
            ScreenTime.AppRule a = e.getValue();
            apps.put(e.getKey(), new JSONObject().put("mode", a.mode).put("windows", windowsJson(a.windows))
                    .put("break", a.brk == null ? JSONObject.NULL : new JSONObject().put("every", a.brk.everyMin).put("length", a.brk.lengthMin))
                    .put("daily", a.dailyMin == null ? JSONObject.NULL : a.dailyMin));
        }
        return o.put("apps", apps);
    }

    // ---- the calls -----------------------------------------------------------------------------------------------

    /** An answer: HTTP status line and JSON body. */
    static final class Answer {
        final String status, body;

        Answer(String status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static Answer ok(JSONObject o) {
        return new Answer("200 OK", o.toString());
    }

    private static Answer err(String status, String what) {
        return new Answer(status, "{\"err\":\"" + what + "\"}");
    }

    /**
     * One call from the page. {@code action} is login, logout, data, rules, grant or clear; {@code body} is the JSON the page
     * sent (always with the token t, except for login). Called on a thread of the web server, not the main thread:
     * ScreenTime's methods are synchronized and tell the home helper on the main thread themselves.
     */
    static Answer handle(Context c, String action, String body) {
        try {
            JSONObject in = body.isEmpty() ? new JSONObject() : new JSONObject(body);
            if (action.equals("login")) return login(c, in.optString("code"));
            if (!TOKENS.check(in.optString("t"), now())) return err("401 Unauthorized", "auth");   // back to the code screen
            switch (action) {
                case "logout":
                    TOKENS.revoke(in.optString("t"));
                    return ok(new JSONObject());
                case "data":
                    return ok(data(c));
                case "rules": {
                    synchronized (ScreenTime.class) {   // read, change, save as one step
                        ScreenTime.Rules copy = ScreenTime.rulesFrom(ScreenTime.toJson(ScreenTime.rules(c)).toString());
                        apply(copy, in);
                        ScreenTime.save(c, copy);
                    }
                    return ok(data(c));
                }
                case "grant":
                    ScreenTime.grant(c, ScreenTime.TV, grantMinutes(in.optInt("minutes", 0)));
                    return ok(data(c));
                case "clear":
                    ScreenTime.clearGrant(c);
                    return ok(data(c));
                default:
                    return err("404 Not Found", "no");
            }
        } catch (Bad e) {
            return err("400 Bad Request", "bad:" + e.getMessage());
        } catch (Exception e) {
            return err("400 Bad Request", "bad");
        }
    }

    private static Answer login(Context c, String code) throws Exception {
        long wait = ScreenTime.coolDownLeftMs(c);
        if (wait > 0) return ok(new JSONObject().put("ok", false).put("wait", wait));
        if (!ScreenTime.validCode(code)) return ok(new JSONObject().put("ok", false).put("wait", 0));
        if (ScreenTime.verify(c, code)) return ok(new JSONObject().put("ok", true).put("t", TOKENS.issue(now())));
        Thread.sleep(400);   // a wrong try costs a moment, on top of the shared wait after a few
        return ok(new JSONObject().put("ok", false).put("wait", ScreenTime.coolDownLeftMs(c)));
    }

    /** Status, rules and the TV's apps in one answer. */
    private static JSONObject data(Context c) throws Exception {
        JSONObject o = new JSONObject();
        ScreenTime.Rules r = ScreenTime.rules(c);
        o.put("rules", rulesJson(r)).put("hasCode", r.hasCode()).put("featureOn", Features.on(c, Features.SCREEN_TIME));
        ScreenTime.Decision d = ScreenTime.check(c, null);
        String state = !d.allowed() ? (d.isBreak() ? "break" : d.isLimit() ? "limit" : "locked") : "free";
        JSONObject st = new JSONObject().put("state", state).put("breakLeftMs", d.breakLeftMs);
        if (d.nextFree != null) st.put("nextFree", d.nextFree.toString());
        ScreenTime.Grant g = ScreenTime.activeGrant(c);
        if (g != null) st.put("grantScope", g.scope).put("grantMin", ScreenTime.minutesLeft(c, g.scope));
        JSONArray use = new JSONArray();
        for (Map.Entry<String, Long> e : ScreenTime.usageToday(c)) {
            use.put(new JSONObject().put("scope", e.getKey()).put("ms", e.getValue())
                    .put("label", ScreenTime.TV.equals(e.getKey()) ? "" : ScreenLock.appLabel(c, e.getKey())));
        }
        o.put("status", st).put("usage", use);
        JSONArray apps = new JSONArray();
        for (String[] a : PhoneRemote.appList(c)) apps.put(new JSONObject().put("id", a[0]).put("label", a[1]));
        return o.put("apps", apps);
    }

    // ---- page ----------------------------------------------------------------------------------------------------

    /** The hidden page's address (the phone remote's, then /p), or null with no network. */
    @Nullable
    static String url(Context c) {
        String u = PhoneLink.url(c);
        return u == null ? null : u + "/p";
    }

    /** Forget every logged-in phone (for tests and for a future "log out everywhere"). */
    static void logoutAll() {
        TOKENS.clear();
    }
}
