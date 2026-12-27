package com.nareshjagriya.tvtown;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trakt (trakt.tv): what you have watched and whether you liked it goes there, and its suggestions for you come back.
 * The TV signs in with a short code typed on a phone (OAuth device flow), so only the public client id is built in:
 * there is no client secret. Writes wait in a small queue on the TV until Trakt has taken them.
 */
final class Trakt {

    private static final String API = "https://api.trakt.tv", AUTH = "https://auth.trakt.tv";
    private static final String REDIRECT = "urn:ietf:wg:oauth:2.0:oob";   // only named when a token is renewed
    /** Your ratings out of ten for the two answers after "Watched". */
    static final int LIKED = 8, DISLIKED = 3;
    private static final int TIMEOUT = 10_000, QUEUE_MAX = 200;
    private static final long SYNC_EVERY_MS = 6L * 3600_000L;
    private static final ExecutorService SEND = Executors.newSingleThreadExecutor();

    private Trakt() {
    }

    /** The switches in Customize → Trakt, all on to begin with. */
    static final String SEND_WATCHED = "send", EPISODES = "episodes", ASK = "ask", SUGGEST = "suggest", SYNC = "sync", HOME = "home";

    static boolean option(Context c, String name) {
        return c.getSharedPreferences("trakt_opts", Context.MODE_PRIVATE).getBoolean(name, true);
    }

    static void setOption(Context c, String name, boolean on) {
        c.getSharedPreferences("trakt_opts", Context.MODE_PRIVATE).edit().putBoolean(name, on).apply();
    }

    /** A sign-in in progress: the code to type, where, and how long it lasts. */
    static final class Code {
        String device, user, url;
        int expiresIn, interval;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("trakt", Context.MODE_PRIVATE);   // not in Backup.FILES: tokens stay on this TV
    }

    static boolean available() {
        return !BuildConfig.TRAKT_CLIENT_ID.isEmpty();
    }

    static boolean connected(Context c) {
        return available() && !prefs(c).getString("refresh", "").isEmpty();
    }

    // ---- signing in ------------------------------------------------------------------------------

    static Code startSignIn() throws Exception {
        JSONObject o = new JSONObject(send(AUTH + "/oauth/device/code", "POST",
                new JSONObject().put("client_id", BuildConfig.TRAKT_CLIENT_ID), null));
        Code code = new Code();
        code.device = o.getString("device_code");
        code.user = o.getString("user_code");
        code.url = o.getString("verification_url");
        code.expiresIn = o.optInt("expires_in", 600);
        code.interval = Math.max(1, o.optInt("interval", 5));
        return code;
    }

    /** Asks once whether the code was typed in. True: signed in. False: not yet. Throws when the code is no good. */
    static boolean poll(Context c, Code code) throws Exception {
        try {
            keep(c, new JSONObject(send(AUTH + "/oauth/device/token", "POST",
                    new JSONObject().put("code", code.device).put("client_id", BuildConfig.TRAKT_CLIENT_ID), null)));
            SEND.execute(() -> flush(c.getApplicationContext()));
            return true;
        } catch (Net.Failure f) {
            if (f.status == 400 || f.status == 429) return false;
            throw f;
        }
    }

    static void disconnect(Context c) {
        String token = prefs(c).getString("access", "");
        prefs(c).edit().clear().apply();
        if (token.isEmpty()) return;
        SEND.execute(() -> {
            try {
                send(AUTH + "/oauth/revoke", "POST",
                        new JSONObject().put("token", token).put("client_id", BuildConfig.TRAKT_CLIENT_ID), null);
            } catch (Exception ignored) {
                // forgotten here either way
            }
        });
    }

    private static void keep(Context c, JSONObject token) throws Exception {
        long made = token.optLong("created_at", System.currentTimeMillis() / 1000);
        // commit, not apply: a refresh token works once, so the new one must not be lost
        prefs(c).edit().putString("access", token.getString("access_token"))
                .putString("refresh", token.getString("refresh_token"))
                .putLong("expires", (made + token.optLong("expires_in", 86_400)) * 1000).commit();
    }

    /** A token that is good now, renewed when it has less than a day left. */
    private static synchronized String token(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        String refresh = p.getString("refresh", "");
        if (refresh.isEmpty()) throw new Net.Failure("Trakt is not connected", 401);
        if (p.getLong("expires", 0) - System.currentTimeMillis() > 24 * 3600_000L) return p.getString("access", "");
        try {
            keep(c, new JSONObject(send(AUTH + "/oauth/token", "POST",
                    new JSONObject().put("refresh_token", refresh).put("client_id", BuildConfig.TRAKT_CLIENT_ID)
                            .put("redirect_uri", REDIRECT).put("grant_type", "refresh_token"), null)));
        } catch (Net.Failure f) {
            if (f.status == 400 || f.status == 401) p.edit().clear().apply();   // taken back on trakt.tv: sign in again
            throw f;
        }
        return p.getString("access", "");
    }

    // ---- reading ---------------------------------------------------------------------------------

    private static String get(Context c, String path) throws Exception {
        return send(API + path, "GET", null, token(c));
    }

    /** Trakt's suggestions for you, as TMDB ids, best first. type: "movie" or "tv". Blocking. */
    static List<Integer> recommended(Context c, String type) throws Exception {
        JSONArray a = new JSONArray(get(c, "/recommendations/" + ("tv".equals(type) ? "shows" : "movies")
                + "?ignore_watched=true&ignore_watchlisted=false&limit=24"));
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject ids = a.getJSONObject(i).optJSONObject("ids");
            int id = ids == null ? 0 : ids.optInt("tmdb");
            if (id > 0) out.add(id);
        }
        return out;
    }

    /**
     * Titles from a Trakt list (watchlist, watched films, ratings): films and series that have a TMDB id. The status
     * is given; the rating is the one in the list (ratings), else 0.
     */
    static List<Library.Entry> parse(String json, int status) {
        List<Library.Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject item = a.optJSONObject(i);
                if (item == null) continue;
                boolean show = item.optJSONObject("show") != null;
                JSONObject t = item.optJSONObject(show ? "show" : "movie");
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

    /** Takes in the watchlist, the watched films and your ratings, at most every few hours (force: now). */
    static void syncSoon(Context c, boolean force, @Nullable java.util.function.IntConsumer done) {
        if (!connected(c)) return;
        if (!force && !option(c, SYNC)) return;
        if (!force && System.currentTimeMillis() - prefs(c).getLong("synced", 0) < SYNC_EVERY_MS) return;
        Context app = c.getApplicationContext();
        SEND.execute(() -> {
            try {
                flush(app);
                int changed = 0;
                for (Library.Entry e : parse(get(app, "/sync/watchlist"), Library.WANT)) if (Library.importEntry(app, e)) changed++;
                for (Library.Entry e : parse(get(app, "/sync/watched/movies"), Library.WATCHED)) if (Library.importEntry(app, e)) changed++;
                for (Library.Entry e : parse(get(app, "/sync/ratings"), Library.NONE)) if (Library.importEntry(app, e)) changed++;
                prefs(app).edit().putLong("synced", System.currentTimeMillis()).apply();
                if (done != null) done.accept(changed);
            } catch (Exception e) {
                android.util.Log.w("TVTown", "Trakt sync: " + e);   // tried again next time
                if (done != null) done.accept(-1);
            }
        });
    }

    /** What people on Trakt are watching now, as TMDB ids. type: "movie" or "tv". Blocking. */
    static List<Integer> trending(Context c, String type) throws Exception {
        boolean tv = "tv".equals(type);
        JSONArray a = new JSONArray(get(c, "/" + (tv ? "shows" : "movies") + "/trending?limit=20"));
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.getJSONObject(i).optJSONObject(tv ? "show" : "movie");
            JSONObject ids = t == null ? null : t.optJSONObject("ids");
            int id = ids == null ? 0 : ids.optInt("tmdb");
            if (id > 0) out.add(id);
        }
        return out;
    }

    /** The series you have watched, with their seasons, as Trakt answers. Blocking. */
    static String watchedShows(Context c) throws Exception {
        return get(c, "/sync/watched/shows?limit=100");
    }

    // ---- writing ---------------------------------------------------------------------------------

    /** Saved to My List (on), or taken off it / watched (off). */
    static void watchlist(Context c, String type, int tmdbId, boolean on) {
        if (!connected(c) || !option(c, SEND_WATCHED) || tmdbId <= 0) return;
        try {
            JSONObject item = new JSONObject().put("ids", new JSONObject().put("tmdb", tmdbId));
            queue(c, on ? "/sync/watchlist" : "/sync/watchlist/remove",
                    new JSONObject().put("tv".equals(type) ? "shows" : "movies", new JSONArray().put(item)));
        } catch (Exception ignored) {
            // not sent
        }
    }

    /** "Watched" was pressed on a film or a series (a series: all its episodes). */
    static void watched(Context c, String type, int tmdbId) {
        if (!connected(c) || !option(c, SEND_WATCHED) || tmdbId <= 0) return;
        String once = "h:" + type + ":" + tmdbId;
        if (prefs(c).getBoolean(once, false)) return;   // Trakt would count a second play
        try {
            JSONObject item = new JSONObject().put("ids", new JSONObject().put("tmdb", tmdbId));
            queue(c, "/sync/history", new JSONObject().put("tv".equals(type) ? "shows" : "movies", new JSONArray().put(item)));
            prefs(c).edit().putBoolean(once, true).apply();
        } catch (Exception ignored) {
            // not sent
        }
    }

    /** Your rating out of ten; 0 takes it back. */
    static void rate(Context c, String type, int tmdbId, int rating) {
        if (!connected(c) || !option(c, SEND_WATCHED) || tmdbId <= 0) return;
        try {
            JSONObject item = new JSONObject().put("ids", new JSONObject().put("tmdb", tmdbId));
            if (rating > 0) item.put("rating", Math.min(10, rating));
            queue(c, rating > 0 ? "/sync/ratings" : "/sync/ratings/remove",
                    new JSONObject().put("tv".equals(type) ? "shows" : "movies", new JSONArray().put(item)));
        } catch (Exception ignored) {
            // not sent
        }
    }

    /**
     * You have seen this series up to this episode: that one and everything before it, earlier seasons too (episode 0:
     * the earlier seasons only). The series is known by its name; looked up and sent in the background.
     */
    static void sawUpTo(Context c, String show, int season, int episode) {
        if (!connected(c) || !option(c, EPISODES) || show == null || show.trim().isEmpty() || season < 1 || episode < 0 || season == 1 && episode == 0) return;
        Context app = c.getApplicationContext();
        String once = "u2:" + plain(show) + ":" + season + ":" + episode;
        if (prefs(app).getBoolean(once, false)) return;
        SEND.execute(() -> {
            if (prefs(app).getBoolean(once, false)) return;
            flush(app);   // what's waiting goes first, or Trakt wouldn't know it yet and it would be sent twice
            if (!"[]".equals(prefs(app).getString("queue", "[]"))) return;
            try {
                int id = showId(app, show);
                if (id > 0) {
                    JSONArray missing = unseen(new JSONObject(get(app, "/shows/" + id + "/progress/watched")), season, episode);
                    if (missing.length() > 0) {
                        JSONObject item = new JSONObject().put("ids", new JSONObject().put("trakt", id)).put("seasons", missing);
                        queue(app, "/sync/history", new JSONObject().put("shows", new JSONArray().put(item)));
                        android.util.Log.i("TVTown", "Trakt: seen " + show + " up to S" + season + "E" + episode);
                    }
                }
                prefs(app).edit().putBoolean(once, true).apply();   // also when Trakt has no series of that name
            } catch (Exception e) {
                android.util.Log.w("TVTown", "Trakt episodes: " + e);   // tried again next time
            }
        });
    }

    /**
     * From Trakt's progress for a series: the episodes up to season/episode it doesn't have as watched, ready to send.
     * The one you just saw is dated now; the earlier ones get their release date, so today's history isn't flooded.
     */
    static JSONArray unseen(JSONObject progress, int season, int episode) throws Exception {
        JSONArray out = new JSONArray();
        JSONArray seasons = progress.optJSONArray("seasons");
        for (int i = 0; seasons != null && i < seasons.length(); i++) {
            JSONObject s = seasons.getJSONObject(i);
            int n = s.optInt("number");
            if (n < 1 || n > season) continue;   // not the specials
            JSONArray eps = s.optJSONArray("episodes"), add = new JSONArray();
            for (int j = 0; eps != null && j < eps.length(); j++) {
                JSONObject e = eps.getJSONObject(j);
                int num = e.optInt("number");
                if (num < 1 || n == season && num > episode || e.optBoolean("completed")) continue;
                JSONObject one = new JSONObject().put("number", num);
                if (n != season || num != episode) one.put("watched_at", "released");
                add.put(one);
            }
            if (add.length() > 0) out.put(new JSONObject().put("number", n).put("episodes", add));
        }
        return out;
    }

    /**
     * The series with exactly this name, or 0: a near miss must not mark the wrong one. Its own title first (Trakt's best
     * match of those); else the one series that goes by this name in the TV's language ("V temnotách" is Nocturne).
     */
    private static int showId(Context c, String name) throws Exception {
        JSONArray a = new JSONArray(get(c, "/search/show?fields=title,translations&limit=10&query=" + URLEncoder.encode(name.trim(), "UTF-8")));
        List<Integer> found = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject show = a.getJSONObject(i).optJSONObject("show");
            JSONObject ids = show == null ? null : show.optJSONObject("ids");
            if (ids == null) continue;
            if (plain(show.optString("title")).equals(plain(name))) return ids.optInt("trakt");
            found.add(ids.optInt("trakt"));
        }
        String lang = Lang.code();
        if ("en".equals(lang)) return 0;
        int match = 0;
        for (int id : found.subList(0, Math.min(5, found.size()))) {
            if (!translated(new JSONArray(get(c, "/shows/" + id + "/translations/" + lang)), name)) continue;
            if (match != 0) return 0;   // two go by it: neither is marked
            match = id;
        }
        return match;
    }

    /** True when one of Trakt's translations has exactly this title. */
    static boolean translated(JSONArray translations, String name) {
        for (int i = 0; i < translations.length(); i++) {
            JSONObject t = translations.optJSONObject(i);
            if (t != null && plain(t.optString("title")).equals(plain(name))) return true;
        }
        return false;
    }

    private static synchronized void queue(Context c, String path, JSONObject body) throws Exception {
        JSONArray q = new JSONArray(prefs(c).getString("queue", "[]"));
        q.put(new JSONObject().put("path", path).put("body", body));
        while (q.length() > QUEUE_MAX) q.remove(0);
        prefs(c).edit().putString("queue", q.toString()).commit();
        Context app = c.getApplicationContext();
        SEND.execute(() -> flush(app));
    }

    /** Sends what is waiting, oldest first; stops at the first that can't go now. */
    private static void flush(Context c) {
        while (connected(c)) {
            try {
                JSONObject next;
                synchronized (Trakt.class) {
                    next = new JSONArray(prefs(c).getString("queue", "[]")).optJSONObject(0);
                }
                if (next == null) return;
                try {
                    send(API + next.getString("path"), "POST", next.getJSONObject("body"), token(c));
                } catch (Net.Failure f) {
                    // refused for good (a bad request): dropped. Anything else waits for next time.
                    if (f.status != 400 && f.status != 404 && f.status != 422) return;
                }
                synchronized (Trakt.class) {
                    JSONArray q = new JSONArray(prefs(c).getString("queue", "[]"));
                    q.remove(0);
                    prefs(c).edit().putString("queue", q.toString()).commit();
                }
                Thread.sleep(1100);   // Trakt takes one write a second
            } catch (Exception e) {
                android.util.Log.w("TVTown", "Trakt send: " + e);
                return;
            }
        }
    }

    // ---- the season and episode in what an app says it is playing ----------------------------------

    /** A series, season and episode. */
    static final class Episode {
        final String show;
        final int season, episode;

        Episode(String show, int season, int episode) {
            this.show = show;
            this.season = season;
            this.episode = episode;
        }
    }

    // "S3 E5", "S03E05", "S3:E5", "Season 3 Episode 5", "3. série, 5. díl"
    private static final Pattern[] PLACE = {
            Pattern.compile("(?i)(?<![\\p{L}\\p{N}])S\\s?(\\d{1,2})\\s*[:.,·\\-]?\\s*(?:E|Ep\\.?)\\s?(\\d{1,3})(?![\\p{L}\\p{N}])"),
            Pattern.compile("(?i)(?<!\\p{L})(?:Season|Série|Řada|Sezóna)\\s*(\\d{1,2})\\s*[:.,·\\-]?\\s*(?:Episode|Epizoda|Díl)\\s*(\\d{1,3})"),
            Pattern.compile("(?i)(?<!\\p{N})(\\d{1,2})\\.\\s*(?:série|řada|sezóna)\\s*[:.,·\\-]?\\s*(\\d{1,3})\\.\\s*(?:díl|epizoda)")};

    /**
     * The episode named in a player's title and subtitle, with the series' name: the words before the numbers, else
     * the other line. Null when there is no season and episode, or no name to go with them.
     */
    @Nullable
    static Episode parse(@Nullable String title, @Nullable String sub) {
        String[] lines = {title == null ? "" : title, sub == null ? "" : sub};
        for (int i = 0; i < 2; i++) {
            for (Pattern p : PLACE) {
                Matcher m = p.matcher(lines[i]);
                if (!m.find()) continue;
                String name = trim(lines[i].substring(0, m.start()));
                if (name.isEmpty()) name = trim(lines[1 - i]);
                if (name.isEmpty()) return null;
                return new Episode(name, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
            }
        }
        return null;
    }

    private static String trim(String s) {
        return s.replaceAll("^[\\s:.,·|\\-–—(]+|[\\s:.,·|\\-–—(]+$", "");
    }

    private static String plain(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    // ---- the network -----------------------------------------------------------------------------

    private static String send(String url, String method, @Nullable JSONObject body, @Nullable String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT);
        c.setReadTimeout(TIMEOUT);
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", "TVTownLauncher/" + BuildConfig.VERSION_NAME + " (Android TV)");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("trakt-api-version", "2");
        c.setRequestProperty("trakt-api-key", BuildConfig.TRAKT_CLIENT_ID);
        if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = c.getResponseCode();
            if (status < 200 || status >= 300) throw new Net.Failure("Trakt HTTP " + status, status);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if (out.size() > Net.MAX_BYTES) throw new Net.Failure("Response too large", 0);
                }
                return Net.text(out.toByteArray());
            }
        } finally {
            c.disconnect();
        }
    }
}
