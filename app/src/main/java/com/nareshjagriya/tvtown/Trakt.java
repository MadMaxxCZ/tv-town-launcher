package com.nareshjagriya.tvtown;

import android.content.Context;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Trakt.tv: what you want to watch, what you have watched and how you rated it, kept the same on the TV and on
 * Trakt (which your phone and other apps can use too). You sign in with a code typed on trakt.tv/activate, so
 * no password is typed on the TV. The app's own Client ID and Secret are added in Settings, like the TMDB key.
 */
final class Trakt {

    private static final String API = "https://api.trakt.tv";
    private static final long SYNC_EVERY_MS = 6L * 3600_000L;
    private static final ExecutorService PUSH = Executors.newSingleThreadExecutor();

    private Trakt() {
    }

    // ---- state -----------------------------------------------------------------------------------

    static boolean configured() {
        return !Keys.get(Keys.TRAKT_ID).isEmpty() && !Keys.get(Keys.TRAKT_SECRET).isEmpty();
    }

    static boolean connected() {
        return configured() && !Keys.get(Keys.TRAKT_ACCESS).isEmpty();
    }

    static void disconnect() {
        Keys.set(Keys.TRAKT_ACCESS, "");
        Keys.set(Keys.TRAKT_REFRESH, "");
        Keys.set(Keys.TRAKT_EXPIRES, "");
    }

    // ---- signing in ------------------------------------------------------------------------------

    /** The code to type on trakt.tv/activate. */
    static final class Code {
        String device = "", user = "", url = "https://trakt.tv/activate";
        int interval = 5, expiresIn = 600;
    }

    static Code start() throws Exception {
        JSONObject o = request("POST", "/oauth/device/code", new JSONObject().put("client_id", Keys.get(Keys.TRAKT_ID)), false);
        Code c = new Code();
        c.device = o.optString("device_code");
        c.user = o.optString("user_code");
        String u = o.optString("verification_url", "");
        if (u.startsWith("https://")) c.url = u;
        c.interval = Math.max(2, o.optInt("interval", 5));
        c.expiresIn = Math.max(60, o.optInt("expires_in", 600));
        if (c.device.isEmpty() || c.user.isEmpty()) throw new Net.Failure("No code from Trakt", 0);
        return c;
    }

    /** One try: 1 signed in, 0 not yet, -1 it will not work (expired, refused, wrong Client ID or Secret). */
    static int poll(Code c) {
        try {
            JSONObject o = request("POST", "/oauth/device/token", new JSONObject().put("code", c.device)
                    .put("client_id", Keys.get(Keys.TRAKT_ID)).put("client_secret", Keys.get(Keys.TRAKT_SECRET)), false);
            keep(o);
            return 1;
        } catch (Net.Failure f) {
            return f.status == 400 || f.status == 429 ? 0 : -1;   // 400 waiting, 429 too fast
        } catch (Exception e) {
            return 0;   // the network blinked: try again
        }
    }

    private static void keep(JSONObject o) throws Exception {
        String access = o.optString("access_token"), refresh = o.optString("refresh_token");
        if (access.isEmpty()) throw new Net.Failure("No token", 0);
        long created = o.optLong("created_at", System.currentTimeMillis() / 1000), life = o.optLong("expires_in", 7_776_000L);
        Keys.set(Keys.TRAKT_ACCESS, access);
        Keys.set(Keys.TRAKT_REFRESH, refresh);
        Keys.set(Keys.TRAKT_EXPIRES, String.valueOf((created + life) * 1000L));
    }

    private static void refreshIfNeeded() throws IOException {
        String at = Keys.get(Keys.TRAKT_EXPIRES);
        long expires = at.isEmpty() ? 0 : Long.parseLong(at);
        if (expires == 0 || expires - System.currentTimeMillis() > 86_400_000L || Keys.get(Keys.TRAKT_REFRESH).isEmpty()) return;
        try {
            keep(request("POST", "/oauth/token", new JSONObject().put("refresh_token", Keys.get(Keys.TRAKT_REFRESH))
                    .put("client_id", Keys.get(Keys.TRAKT_ID)).put("client_secret", Keys.get(Keys.TRAKT_SECRET))
                    .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob").put("grant_type", "refresh_token"), false));
        } catch (Net.Failure f) {
            if (f.status == 400 || f.status == 401) disconnect();   // the sign-in is gone: sign in again
            throw f;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    // ---- requests --------------------------------------------------------------------------------

    private static JSONObject request(String method, String path, @Nullable JSONObject body, boolean auth) throws IOException {
        String text = requestText(method, path, body == null ? null : body.toString(), auth);
        try {
            return text.isEmpty() ? new JSONObject() : new JSONObject(text);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static String requestText(String method, String path, @Nullable String body, boolean auth) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(API + path).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(20_000);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", "TVTownLauncher/" + BuildConfig.VERSION_NAME + " (Android TV)");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("trakt-api-version", "2");
        c.setRequestProperty("trakt-api-key", Keys.get(Keys.TRAKT_ID));
        if (auth) c.setRequestProperty("Authorization", "Bearer " + Keys.get(Keys.TRAKT_ACCESS));
        try {
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = c.getResponseCode();
            if (status < 200 || status >= 300) throw new Net.Failure("HTTP " + status, status);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if (out.size() > 8 * 1024 * 1024) throw new Net.Failure("Response too large", 0);
                }
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    // ---- reading ---------------------------------------------------------------------------------

    /**
     * Titles from a Trakt list (watchlist, watched movies, ratings): movies and shows that have a TMDB id. The status
     * is given, the rating is the one in the list (ratings), else 0.
     */
    static List<Library.Entry> parse(String json, int status) {
        List<Library.Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject item = a.optJSONObject(i);
                if (item == null) continue;
                boolean show = item.optJSONObject("show") != null;
                JSONObject t = show ? item.optJSONObject("show") : item.optJSONObject("movie");
                if (t == null) continue;
                JSONObject ids = t.optJSONObject("ids");
                int tmdb = ids == null ? 0 : ids.optInt("tmdb");
                String title = t.optString("title", "").trim();
                if (tmdb <= 0 || title.isEmpty()) continue;
                Library.Entry e = new Library.Entry();
                e.type = show ? "tv" : "movie";
                e.key = e.type + ":" + tmdb;
                e.tmdbId = tmdb;
                e.title = title;
                e.year = t.optInt("year");
                e.status = status;
                e.rating = Math.max(0, Math.min(10, item.optInt("rating")));
                out.add(e);
            }
        } catch (Exception ignored) {
            // what could be read is used
        }
        return out;
    }

    private static String get(String path) throws IOException {
        return requestText("GET", path, null, true);
    }

    /** Takes in what is on Trakt: the watchlist, the watched films and your ratings. Run it away from the main thread. */
    static int sync(Context ctx) throws IOException {
        if (!connected()) return 0;
        refreshIfNeeded();
        int changed = 0;
        for (Library.Entry e : parse(get("/sync/watchlist"), Library.WANT)) if (Library.importEntry(ctx, e)) changed++;
        for (Library.Entry e : parse(get("/sync/watched/movies"), Library.WATCHED)) if (Library.importEntry(ctx, e)) changed++;
        for (Library.Entry e : parse(get("/sync/ratings"), Library.NONE)) if (Library.importEntry(ctx, e)) changed++;
        ctx.getSharedPreferences("trakt", Context.MODE_PRIVATE).edit().putLong("synced", System.currentTimeMillis()).apply();
        return changed;
    }

    /** A sync on its own thread, at most every few hours (force: now); done runs on that thread with how many titles changed. */
    static void syncSoon(Context ctx, boolean force, @Nullable java.util.function.IntConsumer done) {
        if (!connected()) return;
        long last = ctx.getSharedPreferences("trakt", Context.MODE_PRIVATE).getLong("synced", 0);
        if (!force && System.currentTimeMillis() - last < SYNC_EVERY_MS) return;
        PUSH.execute(() -> {
            try {
                int n = sync(ctx.getApplicationContext());
                if (done != null) done.accept(n);
            } catch (Exception ignored) {
                // tried again next time
            }
        });
    }

    // ---- writing ---------------------------------------------------------------------------------

    private static JSONObject one(Library.Entry e, boolean rating) throws Exception {
        JSONObject o = new JSONObject().put("ids", new JSONObject().put("tmdb", e.tmdbId));
        if (rating) o.put("rating", e.rating);
        return new JSONObject().put("tv".equals(e.type) ? "shows" : "movies", new JSONArray().put(o));
    }

    /** Tells Trakt what you did here (saved, watched, rated, removed), in the background. A failed one is not retried. */
    static void push(Context ctx, Library.Entry e) {
        if (!connected() || e.tmdbId <= 0) return;
        Library.Entry copy = Library.Entry.from(jsonOf(e));
        PUSH.execute(() -> {
            try {
                refreshIfNeeded();
                if (copy.status == Library.WANT) {
                    requestText("POST", "/sync/watchlist", one(copy, false).toString(), true);
                } else if (copy.status == Library.WATCHED) {
                    requestText("POST", "/sync/history", one(copy, false).toString(), true);
                    requestText("POST", "/sync/watchlist/remove", one(copy, false).toString(), true);
                } else {
                    requestText("POST", "/sync/watchlist/remove", one(copy, false).toString(), true);
                }
                if (copy.rating > 0) requestText("POST", "/sync/ratings", one(copy, true).toString(), true);
            } catch (Exception ignored) {
                // the next sync brings the two together
            }
        });
    }

    private static JSONObject jsonOf(Library.Entry e) {
        try {
            return e.json();
        } catch (Exception ex) {
            return new JSONObject();
        }
    }
}
