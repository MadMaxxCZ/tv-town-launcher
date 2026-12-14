package com.nareshjagriya.tvtown;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Kodi's films and series as TMDB titles, for Discover and Home: the library Kodi lists over its JSON-RPC (kept for the
 * times Kodi isn't running), then the ".strm" files on the drive. Each name is looked up on TMDB once and remembered.
 */
final class KodiTitles {

    private KodiTitles() {
    }

    /** One film or series in Kodi's library. */
    static final class Entry {
        final String type;   // "movie" or "tv"
        final int id, year;  // Kodi's own id
        final String title;
        final String link;   // what Watch now plays: "rpc:movie:12" (Kodi's library) or "strm:<key>" (a ".strm" file)

        Entry(String type, int id, String title, int year, String link) {
            this.type = type;
            this.id = id;
            this.title = title;
            this.year = year;
            this.link = link;
        }

        String key() {
            return "kodi:" + type + ":" + Songs.squash(title) + ":" + year;
        }
    }

    /** Why the last look at Kodi's library failed: "denied" (name or password), "down" (not answering), or null. */
    static volatile String problem;
    /** What went wrong, in words: "refused" (nothing listens: Kodi is closed) or the error itself. */
    static volatile String detail = "";
    /** What the last load saw: ".strm" files found, titles TMDB knew of Kodi's library and files, new names looked up. */
    static volatile int strmFound, matched, looked;

    /** The match kept for a film or show of Kodi's by what its file name says, or null. */
    @Nullable
    static MyMovies.Match matchFor(Context ctx, MyMovies.Parsed p) {
        return MyMovies.saved(ctx, "kodi:" + (p.series ? "tv" : "movie") + ":" + Songs.squash(p.title) + ":" + p.year);
    }

    /** True when there may be something: Kodi is on this TV, or a drive is plugged in. */
    static boolean possible(Context ctx) {
        return Services.installed(ctx, Services.KODI.pkg) || MyMovies.driveMounted(ctx);
    }

    /** Kodi's library now; when Kodi isn't answering, as it was last time. Blocking. */
    static List<Entry> library(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("kodi", Context.MODE_PRIVATE);
        KodiLibrary.Conn c = KodiLibrary.conn(ctx);
        List<Entry> out = new ArrayList<>();
        try {
            for (KodiLibrary.Movie m : KodiLibrary.movies(c.port, c.user, c.password)) out.add(new Entry("movie", m.id, m.title, m.year, "rpc:movie:" + m.id));
            for (KodiLibrary.Show s : KodiLibrary.shows(c.port, c.user, c.password)) out.add(new Entry("tv", s.id, s.title, s.year, "rpc:tv:" + s.id));
            JSONArray a = new JSONArray();
            for (Entry e : out) a.put(new JSONObject().put("t", e.type).put("i", e.id).put("n", e.title).put("y", e.year));
            prefs.edit().putString("library", a.toString()).apply();
            problem = null;
            return out;
        } catch (KodiLibrary.Denied denied) {
            problem = "denied";
            detail = "401";
            out.clear();
        } catch (Exception notRunning) {
            problem = "down";
            String m = String.valueOf(notRunning.getMessage());
            detail = notRunning instanceof java.net.ConnectException || m.contains("ECONNREFUSED") || m.contains("Failed to connect")
                    ? "refused" : notRunning.getClass().getSimpleName() + ": " + m;
            out.clear();
        }
        android.util.Log.w("TVTown", "Kodi library not read: " + problem + " " + detail + " (port " + c.port + ", user " + c.user + ")");
        try {
            JSONArray a = new JSONArray(prefs.getString("library", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Entry(o.optString("t"), o.optInt("i"), o.optString("n"), o.optInt("y"), "rpc:" + o.optString("t") + ":" + o.optInt("i")));
            }
        } catch (Exception ignored) {
            // nothing kept
        }
        return out;
    }

    /** The ".strm" files on this TV, one entry per film and per show, newest first. Blocking. */
    static List<Entry> strmEntries(Context ctx) {
        List<MyMovies.Video> files = MyMovies.scanStrmFiles(ctx);
        java.util.Collections.sort(files, (a, b) -> Long.compare(b.added, a.added));
        java.util.Set<String> done = new java.util.HashSet<>();
        List<Entry> out = new ArrayList<>();
        for (MyMovies.Video v : files) {
            MyMovies.Parsed p = MyMovies.parse(v.name, v.folder, "");
            String key = MyMovies.matchKey(v, p);
            if (p.title.length() < 2 || !done.add(key)) continue;
            out.add(new Entry(p.series ? "tv" : "movie", -1, p.title, p.year, "strm:" + key));
        }
        return out;
    }

    /**
     * Everything of Kodi's that TMDB knows, with a picture. Up to `lookups` names not looked up before are looked up
     * now (four at a time); the rest come next time. Blocking.
     */
    static List<Tmdb.Title> load(Context ctx, int lookups) {
        Map<String, Tmdb.Title> out = new LinkedHashMap<>();
        List<Entry> todo = new ArrayList<>();
        List<Entry> all = library(ctx);
        List<Entry> strm = strmEntries(ctx);
        strmFound = strm.size();
        all.addAll(strm);
        for (Entry e : all) {
            MyMovies.Match m = MyMovies.saved(ctx, e.key());
            if (m != null) add(out, m, e);
            else if (!MyMovies.missedRecently(ctx, e.key()) && todo.size() < lookups) todo.add(e);
        }
        if (!todo.isEmpty()) {
            ExecutorService pool = Work.pool(4);
            List<Future<MyMovies.Match>> jobs = new ArrayList<>();
            for (Entry e : todo) jobs.add(pool.submit(() -> lookUp(ctx, e)));
            pool.shutdown();
            for (int i = 0; i < jobs.size(); i++) {
                try {
                    MyMovies.Match m = jobs.get(i).get();
                    if (m != null) add(out, m, todo.get(i));
                } catch (Exception ignored) {
                    // next time
                }
            }
        }
        matched = out.size();
        looked = todo.size();
        android.util.Log.i("TVTown", "Kodi titles: " + all.size() + " names (" + strm.size() + " from .strm files), "
                + todo.size() + " looked up, " + out.size() + " with a TMDB picture; Kodi library: " + problem + " " + detail);
        return new ArrayList<>(out.values());
    }

    @Nullable
    private static MyMovies.Match lookUp(Context ctx, Entry e) {
        MyMovies.Parsed p = new MyMovies.Parsed();
        p.title = e.title;
        p.year = e.year;
        p.series = "tv".equals(e.type);
        try {
            List<Tmdb.Title> found = Tmdb.searchType(ctx, e.type, e.title, e.year);
            if (found.isEmpty() && e.year > 0) found = Tmdb.searchType(ctx, e.type, e.title, 0);
            if (found.isEmpty()) {
                if (Net.online(ctx)) MyMovies.missed(ctx, e.key());
                return null;
            }
            Tmdb.Title t = MyMovies.best(found, p);
            MyMovies.Match m = new MyMovies.Match();
            m.type = t.type;
            m.id = t.id;
            m.title = t.title;
            m.overview = t.overview;
            m.poster = t.poster();
            m.backdrop = t.backdrop();
            m.year = t.year;
            MyMovies.save(ctx, e.key(), m);
            return m;
        } catch (Exception ex) {
            return null;   // offline: next time
        }
    }

    private static void add(Map<String, Tmdb.Title> out, MyMovies.Match m, Entry e) {
        if (m.id <= 0 || m.poster == null && m.backdrop == null) return;
        Tmdb.Title t = m.title();
        t.detailed = false;   // runtime, genres and trailer are fetched when the title is opened
        t.backdropUrl = m.backdrop;
        t.service = Services.KODI;
        t.links = new java.util.HashMap<>();
        t.links.put(Services.KODI.key, e.link);
        out.putIfAbsent(t.key(), t);
    }

    /**
     * Backs up the intent that opens a ".strm" file in Kodi: a few seconds later, when Kodi is up but plays nothing, it is
     * told over its JSON-RPC to play the link inside (a "plugin://" one too). Needs Kodi's web server (and its password,
     * once, in Discover); without that nothing more happens.
     */
    static void playLinkIfIdle(Context ctx, String link) {
        final Context app = ctx.getApplicationContext();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            KodiLibrary.Conn c = KodiLibrary.conn(app);
            String last = "";
            try {
                Thread.sleep(6000);
                for (int i = 0; i < 8; i++) {
                    try {
                        int playing = KodiLibrary.activePlayers(c.port, c.user, c.password);
                        android.util.Log.i("TVTown", "Kodi link: " + playing + " players running");
                        if (playing == 0) KodiLibrary.playFile(c.port, c.user, c.password, link);
                        return;
                    } catch (KodiLibrary.Denied denied) {
                        android.util.Log.w("TVTown", "Kodi refused the web server password");
                        app.getSharedPreferences("kodi", Context.MODE_PRIVATE).edit().putBoolean("need_password", true).apply();
                        main.post(() -> android.widget.Toast.makeText(app, L10n.t("Kodi refused the web server password. Open Discover: it asks for the password."), android.widget.Toast.LENGTH_LONG).show());
                        return;
                    } catch (Exception notYet) {
                        last = String.valueOf(notYet.getMessage());
                        Thread.sleep(1500);
                    }
                }
            } catch (InterruptedException stop) {
                return;
            }
            android.util.Log.w("TVTown", "Kodi link: no answer from the web server (port " + c.port + "): " + last);
            main.post(() -> android.widget.Toast.makeText(app, L10n.t("Kodi did not play it, and its web server did not answer (port ") + c.port + ").", android.widget.Toast.LENGTH_LONG).show());
        }, "kodi-link").start();
    }

    /** Kodi's half-watched films, half-watched episodes and next episodes: as Kodi says now, else as last time. Blocking. */
    static List<KodiLibrary.Progress> progress(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("kodi", Context.MODE_PRIVATE);
        KodiLibrary.Conn c = KodiLibrary.conn(ctx);
        List<KodiLibrary.Progress> out = new ArrayList<>();
        try {
            out = KodiLibrary.progress(c.port, c.user, c.password);
            JSONArray a = new JSONArray();
            for (KodiLibrary.Progress p : out) {
                a.put(new JSONObject().put("k", p.kind).put("i", p.id).put("t", p.title).put("s", p.show).put("v", p.tvshowid).put("se", p.season)
                        .put("e", p.episode).put("y", p.year).put("r", p.resumeMs).put("d", p.totalMs).put("a", p.playedAt).put("n", p.next));
            }
            prefs.edit().putString("progress", a.toString()).apply();
        } catch (Exception notRunning) {
            out = new ArrayList<>();
            try {
                JSONArray a = new JSONArray(prefs.getString("progress", "[]"));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    KodiLibrary.Progress p = new KodiLibrary.Progress();
                    p.kind = o.optString("k");
                    p.id = o.optInt("i");
                    p.title = o.optString("t");
                    p.show = o.optString("s");
                    p.tvshowid = o.optInt("v");
                    p.season = o.optInt("se");
                    p.episode = o.optInt("e");
                    p.year = o.optInt("y");
                    p.resumeMs = o.optLong("r");
                    p.totalMs = o.optLong("d");
                    p.playedAt = o.optLong("a");
                    p.next = o.optBoolean("n");
                    out.add(p);
                }
            } catch (Exception ignored) {
                // none kept
            }
        }
        // the year of a show is its own, not its episode's: from the library list kept
        java.util.Map<Integer, Integer> years = new java.util.HashMap<>();
        for (Entry e : library(ctx)) if ("tv".equals(e.type)) years.put(e.id, e.year);
        for (KodiLibrary.Progress p : out) if ("episode".equals(p.kind) && years.containsKey(p.tvshowid)) p.year = years.get(p.tvshowid);
        return out;
    }

    /** Plays a library entry in Kodi over its JSON-RPC, trying for a while: Kodi may still be starting. */
    static void playWhenReady(Context ctx, String type, int id) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            KodiLibrary.Conn c = KodiLibrary.conn(app);
            for (int i = 0; i < 12; i++) {
                try {
                    if ("episode".equals(type)) KodiLibrary.playEpisode(c.port, c.user, c.password, id);
                    else if ("tv".equals(type)) KodiLibrary.playShow(c.port, c.user, c.password, id);
                    else KodiLibrary.play(c.port, c.user, c.password, id);
                    return;
                } catch (KodiLibrary.Denied denied) {
                    return;
                } catch (Exception notYet) {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        }, "kodi-play").start();
    }
}
