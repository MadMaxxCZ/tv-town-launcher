package com.nareshjagriya.tvtown;

import android.util.Base64;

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
import java.util.Locale;

/**
 * The films of Kodi's library on this TV, over its JSON-RPC on localhost: every film Kodi lists, wherever it comes
 * from (this TV's drives, SMB and NFS shares, add-ons, web addresses and .strm links).
 */
final class KodiLibrary {

    static final String PKG = "org.xbmc.kodi";

    static final class Movie {
        final int id, year;
        final String title;

        Movie(int id, String title, int year) {
            this.id = id;
            this.title = title;
            this.year = year;
        }
    }

    static final class Show {
        final int id, year;
        final String title;

        Show(int id, String title, int year) {
            this.id = id;
            this.title = title;
            this.year = year;
        }
    }

    /** Where Kodi's web server is, and the name and password chosen for it (Connection, in Kodi's list). */
    static final class Conn {
        final int port;
        final String user, password;

        Conn(int port, String user, String password) {
            this.port = port;
            this.user = user;
            this.password = password;
        }
    }

    static Conn conn(android.content.Context ctx) {
        android.content.SharedPreferences p = ctx.getSharedPreferences("kodi", android.content.Context.MODE_PRIVATE);
        return new Conn(p.getInt("port", 8080), p.getString("user", "kodi"), p.getString("password", ""));
    }

    /** Kodi refused the name or password. */
    static final class Denied extends IOException {
        Denied() {
            super("401");
        }
    }

    private KodiLibrary() {
    }

    /** Kodi plays any address it lists (a file, a share, an add-on's plugin:// link, a web address): only blanks are left out. */
    static boolean playable(String file) {
        return file != null && !file.trim().isEmpty();
    }

    static List<Movie> parse(JSONObject result) {
        List<Movie> out = new ArrayList<>();
        JSONArray list = result.optJSONArray("movies");
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject m = list.optJSONObject(i);
            if (m == null || !playable(m.optString("file"))) continue;
            out.add(new Movie(m.optInt("movieid"), m.optString("title", m.optString("label")), m.optInt("year")));
        }
        return out;
    }

    static List<Movie> movies(int port, String user, String password) throws Exception {
        JSONObject params = new JSONObject()
                .put("properties", new JSONArray().put("title").put("year").put("file"))
                .put("sort", new JSONObject().put("method", "title").put("order", "ascending"));
        return parse(call(port, user, password, "VideoLibrary.GetMovies", params).getJSONObject("result"));
    }

    static List<Show> shows(int port, String user, String password) throws Exception {
        JSONObject params = new JSONObject()
                .put("properties", new JSONArray().put("title").put("year"))
                .put("sort", new JSONObject().put("method", "title").put("order", "ascending"));
        JSONArray list = call(port, user, password, "VideoLibrary.GetTVShows", params).getJSONObject("result").optJSONArray("tvshows");
        List<Show> out = new ArrayList<>();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o != null) out.add(new Show(o.optInt("tvshowid"), o.optString("title", o.optString("label")), o.optInt("year")));
        }
        return out;
    }

    /** The episode of a show to play next: the first one not watched yet (by season, then number), else the first. */
    static int nextEpisode(JSONArray episodes) {
        int best = -1, bestKey = Integer.MAX_VALUE, first = -1, firstKey = Integer.MAX_VALUE;
        for (int i = 0; episodes != null && i < episodes.length(); i++) {
            JSONObject e = episodes.optJSONObject(i);
            if (e == null) continue;
            int key = e.optInt("season") * 100_000 + e.optInt("episode");
            if (key < firstKey) {
                firstKey = key;
                first = e.optInt("episodeid", -1);
            }
            if (e.optInt("playcount") == 0 && key < bestKey) {
                bestKey = key;
                best = e.optInt("episodeid", -1);
            }
        }
        return best >= 0 ? best : first;
    }

    static void playShow(int port, String user, String password, int showId) throws Exception {
        JSONObject params = new JSONObject().put("tvshowid", showId)
                .put("properties", new JSONArray().put("season").put("episode").put("playcount"));
        int id = nextEpisode(call(port, user, password, "VideoLibrary.GetEpisodes", params).getJSONObject("result").optJSONArray("episodes"));
        if (id < 0) throw new IOException("no episodes");
        playEpisode(port, user, password, id);
    }

    static void playEpisode(int port, String user, String password, int episodeId) throws Exception {
        call(port, user, password, "Player.Open",
                new JSONObject().put("item", new JSONObject().put("episodeid", episodeId)).put("options", new JSONObject().put("resume", true)));
    }

    /** Something in progress in Kodi, or the next episode of a show being watched. */
    static final class Progress {
        String kind = "movie";   // "movie" or "episode"
        String title = "", show = "";
        int id, tvshowid, season, episode, year;
        long resumeMs, totalMs, playedAt;
        boolean next;
    }

    /** Kodi writes "2026-12-08 21:05:33" (the TV's own time). */
    static long playedAt(String s) {
        try {
            java.util.Date d = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).parse(s);
            return d == null ? 0 : d.getTime();
        } catch (java.text.ParseException e) {
            return 0;
        }
    }

    /** Films ("movies") or episodes ("episodes") out of a library answer. */
    static List<Progress> parseProgress(JSONArray list, String kind) {
        List<Progress> out = new ArrayList<>();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            Progress p = new Progress();
            p.kind = kind;
            p.id = o.optInt("movie".equals(kind) ? "movieid" : "episodeid");
            p.title = o.optString("title", o.optString("label"));
            p.show = o.optString("showtitle");
            p.tvshowid = o.optInt("tvshowid");
            p.season = o.optInt("season");
            p.episode = o.optInt("episode");
            p.year = o.optInt("year");
            JSONObject r = o.optJSONObject("resume");
            if (r != null) {
                p.resumeMs = Math.round(r.optDouble("position", 0) * 1000);
                p.totalMs = Math.round(r.optDouble("total", 0) * 1000);
            }
            p.playedAt = playedAt(o.optString("lastplayed"));
            if (p.id > 0) out.add(p);
        }
        return out;
    }

    /** The first episode that comes after (season, episode) and is not watched: the next one to watch; null when there is none. */
    @Nullable
    static Progress nextAfter(List<Progress> unwatched, int season, int episode) {
        Progress best = null;
        for (Progress p : unwatched) {
            if (p.season * 100_000 + p.episode <= season * 100_000 + episode) continue;
            if (best == null || p.season * 100_000 + p.episode < best.season * 100_000 + best.episode) best = p;
        }
        return best;
    }

    /**
     * What is in the middle in Kodi's library, latest first: half-watched films, half-watched episodes, and, for the shows
     * you watched last, the next episode.
     */
    static List<Progress> progress(int port, String user, String password) throws Exception {
        JSONObject inprogress = new JSONObject().put("field", "inprogress").put("operator", "true").put("value", "");
        JSONObject sort = new JSONObject().put("method", "lastplayed").put("order", "descending");
        JSONObject limits = new JSONObject().put("start", 0).put("end", 12);
        List<Progress> out = new ArrayList<>();
        JSONObject mv = new JSONObject().put("properties", new JSONArray().put("title").put("year").put("resume").put("lastplayed"))
                .put("filter", inprogress).put("sort", sort).put("limits", limits);
        out.addAll(parseProgress(call(port, user, password, "VideoLibrary.GetMovies", mv).getJSONObject("result").optJSONArray("movies"), "movie"));
        JSONArray props = new JSONArray().put("title").put("showtitle").put("season").put("episode").put("tvshowid").put("resume").put("lastplayed");
        JSONObject ep = new JSONObject().put("properties", props).put("filter", inprogress).put("sort", sort).put("limits", limits);
        List<Progress> half = parseProgress(call(port, user, password, "VideoLibrary.GetEpisodes", ep).getJSONObject("result").optJSONArray("episodes"), "episode");
        JSONObject seen = new JSONObject().put("properties", props).put("sort", sort).put("limits", new JSONObject().put("start", 0).put("end", 12))
                .put("filter", new JSONObject().put("field", "playcount").put("operator", "greaterthan").put("value", "0"));
        List<Progress> done = parseProgress(call(port, user, password, "VideoLibrary.GetEpisodes", seen).getJSONObject("result").optJSONArray("episodes"), "episode");
        java.util.Set<Integer> shows = new java.util.HashSet<>();
        for (Progress p : current(half, done)) {
            out.add(p);
            shows.add(p.tvshowid);
        }
        int asked = 0;
        for (Progress last : done) {
            if (asked >= 4 || !shows.add(last.tvshowid)) continue;   // the latest episode of each show, a few shows
            asked++;
            JSONObject rest = new JSONObject().put("tvshowid", last.tvshowid).put("properties", props)
                    .put("filter", new JSONObject().put("field", "playcount").put("operator", "is").put("value", "0"))
                    .put("limits", new JSONObject().put("start", 0).put("end", 60));
            List<Progress> left = parseProgress(call(port, user, password, "VideoLibrary.GetEpisodes", rest).getJSONObject("result").optJSONArray("episodes"), "episode");
            Progress next = nextAfter(left, last.season, last.episode);
            if (next != null) {
                next.next = true;
                next.show = last.show;
                next.playedAt = last.playedAt;   // sits where you last watched the show
                out.add(next);
            }
        }
        java.util.Collections.sort(out, (a, b) -> Long.compare(b.playedAt, a.playedAt));
        return out;
    }

    /**
     * The half-watched episodes still worth going back to, one a show (the latest played). One you have since passed
     * (a later episode watched afterwards) is dropped, so it doesn't hide the show's real next episode.
     */
    static List<Progress> current(List<Progress> half, List<Progress> done) {
        List<Progress> out = new ArrayList<>();
        java.util.Set<Integer> shows = new java.util.HashSet<>();
        for (Progress p : half) {   // latest played first
            boolean passed = false;
            for (Progress d : done)
                passed |= d.tvshowid == p.tvshowid && d.playedAt > p.playedAt && d.season * 100_000 + d.episode > p.season * 100_000 + p.episode;
            if (!passed && shows.add(p.tvshowid)) out.add(p);
        }
        return out;
    }

    /** How many players Kodi has running (0: nothing is playing). */
    static int activePlayers(int port, String user, String password) throws Exception {
        JSONArray a = call(port, user, password, "Player.GetActivePlayers", new JSONObject()).optJSONArray("result");
        return a == null ? 0 : a.length();
    }

    /** Plays an address or file by itself, as Kodi would from its own screens ("plugin://…" links too). */
    static void playFile(int port, String user, String password, String file) throws Exception {
        call(port, user, password, "Player.Open", new JSONObject().put("item", new JSONObject().put("file", file)));
    }

    static void play(int port, String user, String password, int movieId) throws Exception {
        call(port, user, password, "Player.Open",
                new JSONObject().put("item", new JSONObject().put("movieid", movieId)).put("options", new JSONObject().put("resume", true)));
    }

    private static volatile boolean secure;   // Kodi's web server has "Allow SSL" on: https, with its own certificate

    /** Plain http first (Kodi's default), https when Kodi's web server has SSL on; whichever answers is kept. */
    private static JSONObject call(int port, String user, String password, String method, JSONObject params)
            throws Exception {
        try {
            return send(secure, port, user, password, method, params);
        } catch (Denied d) {
            throw d;
        } catch (Exception first) {
            try {
                JSONObject r = send(!secure, port, user, password, method, params);
                secure = !secure;
                return r;
            } catch (Denied d) {
                secure = !secure;
                throw d;
            } catch (Exception second) {
                throw first;
            }
        }
    }

    /** Kodi's own certificate is self-made: trusted here, for the TV's own address (127.0.0.1) only. */
    private static void trustKodi(HttpURLConnection c) throws Exception {
        javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
        ctx.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
            @Override
            public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String type) {
            }

            @Override
            public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String type) {
            }

            @Override
            public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                return new java.security.cert.X509Certificate[0];
            }
        }}, null);
        javax.net.ssl.HttpsURLConnection s = (javax.net.ssl.HttpsURLConnection) c;
        s.setSSLSocketFactory(ctx.getSocketFactory());
        s.setHostnameVerifier((host, session) -> "127.0.0.1".equals(host));
    }

    private static JSONObject send(boolean https, int port, String user, String password, String method, JSONObject params)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL((https ? "https" : "http") + "://127.0.0.1:" + port + "/jsonrpc").openConnection();
        try {
            if (https) trustKodi(c);
            c.setConnectTimeout(4000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Content-Type", "application/json");
            if (!password.isEmpty()) {
                c.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(
                        (user + ":" + password).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
            }
            c.setDoOutput(true);
            JSONObject body = new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method)
                    .put("params", params);
            try (OutputStream o = c.getOutputStream()) {
                o.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code == 401) throw new Denied();
            if (code != 200) throw new IOException("HTTP " + code);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) bytes.write(buf, 0, n);
            }
            JSONObject reply = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            if (reply.has("error")) throw new IOException(reply.getJSONObject("error").optString("message"));
            return reply;
        } finally {
            c.disconnect();
        }
    }
}
