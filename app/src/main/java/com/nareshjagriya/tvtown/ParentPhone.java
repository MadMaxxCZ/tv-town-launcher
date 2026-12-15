package com.nareshjagriya.tvtown;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Asking a parent's phone for more minutes, through ntfy (a free push service; the parent has its Android app). The TV
 * publishes a high-priority message to the "ask" topic with up to three buttons in it. The ntfy app shows it as a pop-up
 * and runs a button's HTTP call in the background, so one tap answers without opening anything: the button posts
 * "ok:nonce:30" or "no:nonce" to the "reply" topic, which the TV polls while a request is waiting.
 *
 * The topics are long random names only the TV and the phone know. The nonce is new for every request and counts once, so
 * an old button left in the notification history (or a stranger who guessed the reply topic) can do nothing. Nothing
 * with a name or an address goes in the text.
 */
final class ParentPhone {

    interface Callback {
        /** The parent allowed {@code minutes}: the grant is already saved. */
        void approved(int minutes);

        void denied();

        /** Nobody answered in 15 minutes. */
        void timeout();

        /** Could not reach the server (no network, or it refused). */
        void error();
    }

    interface Done {
        void done(boolean ok);
    }

    /** The scope of a request for a new code (the old one forgotten): nothing is granted, the parent only allows choosing a code. */
    static final String RESET = "reset";
    static final String DEFAULT_SERVER = "https://ntfy.sh";
    static final long MIN_GAP_MS = 5 * 60_000L, WAIT_MS = 15 * 60_000L, POLL_MS = 3000;
    static final int MAX_PER_DAY = 6;
    private static final String PREFS = "screentime_phone";
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Bumped by every new request and by cancel: a worker that no longer holds the number stops and says nothing. */
    private static volatile int generation;
    private static long waitingSince;

    private ParentPhone() {
    }

    // ---- set-up -------------------------------------------------------------------------------------------------

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Switched on and the topics exist: the lock may offer "Ask a parent". */
    static boolean ready(Context c) {
        SharedPreferences p = prefs(c);
        return p.getBoolean("enabled", false) && !p.getString("ask", "").isEmpty() && !p.getString("reply", "").isEmpty();
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("enabled", false);
    }

    static void setEnabled(Context c, boolean on) {
        if (on) pair(c);
        else prefs(c).edit().putBoolean("enabled", false).apply();
    }

    /** Turns it on, making the two topics the first time. */
    static void pair(Context c) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit().putBoolean("enabled", true);
        if (p.getString("ask", "").isEmpty() || p.getString("reply", "").isEmpty()) {
            e.putString("ask", newTopic(RANDOM)).putString("reply", newTopic(RANDOM));
        }
        e.apply();
    }

    /** New secret topics (the phone has to scan the code again). */
    static void regenerate(Context c) {
        cancel();
        prefs(c).edit().putString("ask", newTopic(RANDOM)).putString("reply", newTopic(RANDOM)).apply();
    }

    static String server(Context c) {
        String s = prefs(c).getString("server", DEFAULT_SERVER);
        return s == null || s.isEmpty() ? DEFAULT_SERVER : s;
    }

    static String askTopic(Context c) {
        return prefs(c).getString("ask", "");
    }

    /** What the QR code holds: ntfy://host/topic opens the ntfy app on "subscribe". */
    static String pairLink(Context c) {
        return pairLink(server(c), askTopic(c));
    }

    // ---- asking -------------------------------------------------------------------------------------------------

    /**
     * Asks for {@code minutes} (-1: until the end of the day) for {@code scope} (a package, or ScreenTime.TV; never SETTINGS, which only a code opens).
     * {@code appLabel} is only for the pop-up's text. Everything on the network runs in the background, the callback
     * on the main thread. A request still waiting is dropped first.
     */
    static void ask(Context c, int minutes, String scope, String appLabel, Callback cb) {
        Context app = c.getApplicationContext();
        cancel();
        if (ScreenTime.SETTINGS.equals(scope) || !ready(app) || nextAskInMs(app) > 0) {
            MAIN.post(cb::error);
            return;
        }
        final int mine = ++generation;
        final String server = server(app), askTopic = askTopic(app), replyTopic = prefs(app).getString("reply", "");
        final String nonce = newNonce(RANDOM);
        final long since = System.currentTimeMillis() / 1000 - 30;   // a little slack for clocks that differ
        final boolean reset = RESET.equals(scope);
        final String json = (reset
                ? resetMessage(askTopic, server + "/" + replyTopic, nonce, L10n.t("TV: forgotten code"), L10n.t("Someone on the TV asks to choose a new code. Allow only if it is you"),
                        L10n.t("Allow a new code"), L10n.t("Deny"))
                : actionsMessage(askTopic, server + "/" + replyTopic, nonce, minutes,
                        minutes < 0 ? L10n.t("TV: request until the end of the day") : String.format(L10n.t("TV: request for %d min"), minutes), appLabel,
                        minutes < 0 ? L10n.t("Allow until the end of the day") : L10n.t("Allow %d min"), L10n.t("Only 15 min"), L10n.t("Deny"))).toString();
        waitingSince = System.currentTimeMillis();
        new Thread(() -> {
            if (!post(server, json)) {
                finish(mine, cb::error);
                return;
            }
            count(app);
            long end = System.currentTimeMillis() + WAIT_MS;
            while (generation == mine && System.currentTimeMillis() < end) {
                try {
                    Thread.sleep(POLL_MS);
                } catch (InterruptedException e) {
                    return;
                }
                if (generation != mine) return;
                String lines = poll(server, replyTopic, since);
                Reply r = lines == null ? null : findReply(lines, nonce, minutes);
                if (r == null) continue;
                if (r.ok) {
                    finish(mine, () -> {
                        if (!reset) ScreenTime.grant(app, scope, r.minutes);
                        cb.approved(r.minutes);
                    });
                } else {
                    finish(mine, cb::denied);
                }
                return;
            }
            finish(mine, cb::timeout);
        }, "ParentPhone").start();
    }

    /** Runs the answer on the main thread, once, unless the request was cancelled or replaced meanwhile. */
    private static void finish(int mine, Runnable r) {
        MAIN.post(() -> {
            if (generation != mine) return;
            generation++;   // the nonce is spent
            r.run();
        });
    }

    /** Stops waiting (Back on the card, or the lock went away). A late answer then does nothing. */
    static void cancel() {
        generation++;
    }

    /** When the current request began (wall clock ms), for the countdown on the card. */
    static long waitingSince() {
        return waitingSince;
    }

    /** A plain message to the ask topic, to check the pop-up shows on the phone. */
    static void testNotification(Context c, Done done) {
        Context app = c.getApplicationContext();
        String server = server(app), topic = askTopic(app);
        new Thread(() -> {
            boolean ok = false;
            try {
                JSONObject o = new JSONObject().put("topic", topic).put("title", L10n.t("TV: test"))
                        .put("message", L10n.t("If you see this, requests from the TV will arrive here.")).put("priority", 4)
                        .put("tags", new JSONArray().put("tv"));
                ok = !topic.isEmpty() && post(server, o.toString());
            } catch (Exception ignored) {
                // stays false
            }
            boolean r = ok;
            MAIN.post(() -> done.done(r));
        }, "ParentPhoneTest").start();
    }

    // ---- limits -------------------------------------------------------------------------------------------------

    /** Milliseconds until the next request is allowed (5 minutes after the last, at most 6 a day); 0 when it can be made now. */
    static long nextAskInMs(Context c) {
        SharedPreferences p = prefs(c);
        LocalDateTime now = LocalDateTime.now();
        long toMidnight = java.time.Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay()).toMillis();
        return waitMs(System.currentTimeMillis(), p.getLong("last", 0), p.getString("day", ""), p.getInt("count", 0),
                LocalDate.now().toString(), toMidnight);
    }

    private static void count(Context c) {
        SharedPreferences p = prefs(c);
        String today = LocalDate.now().toString();
        int n = today.equals(p.getString("day", "")) ? p.getInt("count", 0) : 0;
        p.edit().putLong("last", System.currentTimeMillis()).putString("day", today).putInt("count", n + 1).apply();
    }

    /** The waiting time from what was saved. A clock that went back counts as "just now" (never a lock-out for hours). */
    static long waitMs(long now, long last, String savedDay, int count, String today, long msToMidnight) {
        long w = 0;
        if (last > 0) w = now < last ? MIN_GAP_MS : Math.max(0, last + MIN_GAP_MS - now);
        if (today.equals(savedDay) && count >= MAX_PER_DAY) w = Math.max(w, msToMidnight);
        return w;
    }

    // ---- the wire format (pure, tested) -------------------------------------------------------------------------

    static String newTopic(SecureRandom r) {
        StringBuilder b = new StringBuilder("tvt-");
        for (int i = 0; i < 24; i++) b.append(ALPHABET.charAt(r.nextInt(ALPHABET.length())));
        return b.toString();
    }

    static String newNonce(SecureRandom r) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 16; i++) b.append(ALPHABET.charAt(r.nextInt(ALPHABET.length())));
        return b.toString();
    }

    static String pairLink(String server, String topic) {
        String host = server.replaceFirst("^https?://", "");
        while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
        return "ntfy://" + host + "/" + topic;
    }

    /**
     * The JSON publish for ntfy: title, text and up to three buttons that POST the answer to {@code replyUrl}. JSON
     * (not headers) so Czech letters come through. Allow N; Only 15 when N is more than 15; Deny.
     */
    static JSONObject actionsMessage(String askTopic, String replyUrl, String nonce, int minutes, String title, String text,
                                     String allowFmt, String only15, String deny) {
        try {
            JSONArray actions = new JSONArray();
            actions.put(action(String.format(allowFmt, minutes), replyUrl, "ok:" + nonce + ":" + minutes));
            if (minutes > 15 || minutes < 0) actions.put(action(only15, replyUrl, "ok:" + nonce + ":15"));
            actions.put(action(deny, replyUrl, "no:" + nonce));
            return new JSONObject().put("topic", askTopic).put("title", title).put("message", text).put("priority", 4)
                    .put("tags", new JSONArray().put("tv")).put("actions", actions);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The publish for a forgotten code: Allow (answers like one minute) and Deny. */
    static JSONObject resetMessage(String askTopic, String replyUrl, String nonce, String title, String text, String allow, String deny) {
        try {
            JSONArray actions = new JSONArray();
            actions.put(action(allow, replyUrl, "ok:" + nonce + ":1"));
            actions.put(action(deny, replyUrl, "no:" + nonce));
            return new JSONObject().put("topic", askTopic).put("title", title).put("message", text).put("priority", 4)
                    .put("tags", new JSONArray().put("tv").put("key")).put("actions", actions);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JSONObject action(String label, String url, String body) throws org.json.JSONException {
        return new JSONObject().put("action", "http").put("label", label).put("url", url).put("method", "POST")
                .put("body", body).put("clear", true);
    }

    /** An answer from the phone. */
    static final class Reply {
        final boolean ok;
        final int minutes;

        Reply(boolean ok, int minutes) {
            this.ok = ok;
            this.minutes = minutes;
        }
    }

    /** One message text ("ok:nonce:30" / "no:nonce") against the nonce waiting; null if it isn't a valid answer to it. */
    @Nullable
    static Reply parseBody(@Nullable String body, String nonce, int asked) {
        if (body == null || nonce.isEmpty()) return null;
        String[] p = body.trim().split(":");
        if (p.length == 2 && p[0].equals("no") && p[1].equals(nonce)) return new Reply(false, 0);
        if (p.length == 3 && p[0].equals("ok") && p[1].equals(nonce)) {
            try {
                int m = Integer.parseInt(p[2]);
                // never more than was asked; -1 (until the end of the day) only when that was asked, and then anything goes
                if (m == -1 ? asked == -1 : m > 0 && (asked < 0 || m <= asked)) return new Reply(true, m);
            } catch (NumberFormatException ignored) {
                // not a number: not ours
            }
        }
        return null;
    }

    /** ntfy's /json output: one JSON object per line. The first "message" event with a valid answer wins. */
    @Nullable
    static Reply findReply(String lines, String nonce, int asked) {
        for (String line : lines.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            try {
                JSONObject o = new JSONObject(line);
                if (!"message".equals(o.optString("event"))) continue;
                Reply r = parseBody(o.optString("message", null), nonce, asked);
                if (r != null) return r;
            } catch (org.json.JSONException ignored) {
                // a broken line: skip it
            }
        }
        return null;
    }

    // ---- network (background thread only) -----------------------------------------------------------------------

    private static boolean post(String server, String json) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(server + "/").openConnection();
            c.setConnectTimeout(10_000);
            c.setReadTimeout(10_000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", "TVTownLauncher/" + BuildConfig.VERSION_NAME + " (Android TV)");
            try (OutputStream o = c.getOutputStream()) {
                o.write(json.getBytes(StandardCharsets.UTF_8));
            }
            int s = c.getResponseCode();
            return s >= 200 && s < 300;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    @Nullable
    private static String poll(String server, String replyTopic, long since) {
        try {
            byte[] b = Net.get(server + "/" + replyTopic + "/json?poll=1&since=" + since, null, 10_000, 0);
            return new String(b, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;   // a network hiccup: the next poll tries again
        }
    }
}
