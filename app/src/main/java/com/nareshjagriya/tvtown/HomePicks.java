package com.nareshjagriya.tvtown;

import android.content.Context;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Home's pages from Trakt, under Continue watching: new seasons of series you watch, then films and series for you
 * (Trakt's suggestions from what you watched and rated, in turn with what's popular there now), then the next episodes
 * of the series you watch. Needs a Trakt sign-in and TMDB; a page with nothing in it isn't there.
 */
final class HomePicks {

    private static final long DAY = 24 * 3600_000L;
    private static final int MAX_SHOWS = 30, MAX_PICKS = 20, OUT_DAYS = 180, SOON_DAYS = 60;

    static final class Page {
        final String name;
        final List<Tmdb.Title> items;
        final boolean seasons;   // new seasons: these also lead the top picture
        boolean upcoming;        // next episodes: airAt is the day, airLine the episode ("S3 E4")

        Page(String name, List<Tmdb.Title> items, boolean seasons) {
            this.name = name;
            this.items = items;
            this.seasons = seasons;
        }
    }

    private HomePicks() {
    }

    static boolean wanted(Context c) {
        return Trakt.connected(c) && Trakt.option(c, Trakt.HOME) && Catalog.tmdb();
    }

    /** Blocking. A page that can't be loaded now is left out. */
    static List<Page> load(Context c) {
        List<Page> out = new ArrayList<>();
        if (!wanted(c)) return out;
        Set<String> seen = new HashSet<>(Library.watched(c));
        // The series you watch: Trakt's (last watched first), then those saved or marked Watched here.
        java.util.Map<Integer, Integer> shows = new java.util.LinkedHashMap<>();   // TMDB id → last season seen (0: not known)
        try {
            for (int[] w : watchedShows(new JSONArray(Trakt.watchedShows(c)))) {
                shows.put(w[0], w[1]);
                seen.add("tv:" + w[0]);
            }
        } catch (Exception e) {
            android.util.Log.w("TVTown", "watched series: " + e);
        }
        for (Library.Entry e : Library.all(c)) {
            if ("tv".equals(e.type) && e.tmdbId > 0 && (e.status == Library.WANT || e.status == Library.WATCHED) && !shows.containsKey(e.tmdbId))
                shows.put(e.tmdbId, 0);
        }
        List<Tmdb.Title> fresh = new ArrayList<>(), coming = new ArrayList<>();
        int asked = 0;
        for (java.util.Map.Entry<Integer, Integer> w : shows.entrySet()) {
            if (asked++ >= MAX_SHOWS) break;
            try {
                JSONObject o = Tmdb.series(c, w.getKey());
                long now = System.currentTimeMillis();
                String season = w.getValue() > 0 ? newSeason(o, w.getValue(), now) : null;
                if (season != null) for (Tmdb.Title t : Tmdb.parse(new JSONArray().put(o), "tv")) {
                    t.airLine = season;
                    fresh.add(t);
                }
                Next next = nextEpisode(o, now);
                if (next != null) for (Tmdb.Title t : Tmdb.parse(new JSONArray().put(o), "tv")) {
                    t.airLine = next.line;
                    t.airAt = next.at;
                    coming.add(t);
                }
            } catch (Exception ignored) {
                // that series: left out
            }
        }
        coming.sort((x, y) -> Long.compare(x.airAt, y.airAt));
        if (!fresh.isEmpty()) out.add(new Page(L10n.t("New seasons"), fresh, true));
        for (String type : new String[]{"movie", "tv"}) {
            try {
                List<Integer> ids = inTurn(Trakt.recommended(c, type), Trakt.trending(c, type));
                List<Tmdb.Title> list = new ArrayList<>();
                for (int id : ids) {
                    if (list.size() >= MAX_PICKS) break;
                    if (seen.contains(type + ":" + id)) continue;
                    try {
                        Tmdb.Title t = Tmdb.byId(c, type, id);
                        if (t != null && t.poster() != null) list.add(t);
                    } catch (Exception ignored) {
                        // that one: left out
                    }
                }
                if (!list.isEmpty()) out.add(new Page(L10n.t("movie".equals(type) ? "Films for you" : "Series for you"), list, false));
            } catch (Exception e) {
                android.util.Log.w("TVTown", "Trakt picks: " + e);
            }
        }
        if (!coming.isEmpty()) {
            Page p = new Page(L10n.t("Upcoming"), coming, false);
            p.upcoming = true;
            out.add(p);
        }
        return out;
    }

    static final class Next {
        final long at;
        final String line;

        Next(long at, String line) {
            this.at = at;
            this.line = line;
        }
    }

    /** The next episode if it airs from today to two months on; else null. */
    @Nullable
    static Next nextEpisode(JSONObject series, long now) {
        JSONObject next = series.optJSONObject("next_episode_to_air");
        if (next == null) return null;
        long at = airDay(series, next, Style.country()), today = day(new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(now)));
        if (at < today || at - today > SOON_DAYS * DAY) return null;
        return new Next(at, "S" + next.optInt("season_number") + " E" + next.optInt("episode_number"));
    }

    /** How many days from today the date is (both at midnight); never below 0. */
    static int daysTo(long at, long now) {
        long today = day(new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(now)));
        return (int) Math.max(0, Math.round((at - today) / (double) DAY));
    }

    /** "Today", "Tomorrow", "in 3 days". The two plural keys read the same in English; Czech needs both. */
    static String inDays(int days) {
        if (days == 0) return L10n.t("Today");
        if (days == 1) return L10n.t("Tomorrow");
        return String.format(days < 5 ? L10n.t("in %1$d days") : L10n.t("in %d days"), days);
    }

    /** "Tuesday 29.12." in the language in use. */
    static String dayName(long at) {
        Locale l = L10n.translated() ? new Locale(Lang.code()) : Locale.ENGLISH;
        String s = new SimpleDateFormat("EEEE d.M.", l).format(new Date(at));
        return s.substring(0, 1).toUpperCase(l) + s.substring(1);
    }

    /** One from each in turn, each id once. */
    static List<Integer> inTurn(List<Integer> a, List<Integer> b) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            if (i < a.size() && !out.contains(a.get(i))) out.add(a.get(i));
            if (i < b.size() && !out.contains(b.get(i))) out.add(b.get(i));
        }
        return out;
    }

    /** From Trakt's watched series: {TMDB id, the last season you have seen any of}, last watched first. */
    static List<int[]> watchedShows(JSONArray a) {
        List<JSONObject> rows = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) if (a.optJSONObject(i) != null) rows.add(a.optJSONObject(i));
        rows.sort((x, y) -> y.optString("last_watched_at").compareTo(x.optString("last_watched_at")));
        List<int[]> out = new ArrayList<>();
        for (JSONObject row : rows) {
            JSONObject show = row.optJSONObject("show");
            JSONObject ids = show == null ? null : show.optJSONObject("ids");
            int id = ids == null ? 0 : ids.optInt("tmdb");
            JSONArray seasons = row.optJSONArray("seasons");
            int last = 0;
            for (int i = 0; seasons != null && i < seasons.length(); i++) {
                JSONObject s = seasons.optJSONObject(i);
                if (s != null) last = Math.max(last, s.optInt("number"));
            }
            if (id > 0 && last > 0) out.add(new int[]{id, last});
        }
        return out;
    }

    /**
     * What to say when the season after the one you got to is out (within half a year) or about to be (two months);
     * null otherwise. `series` is TMDB's page for it.
     */
    @Nullable
    static String newSeason(JSONObject series, int seen, long now) {
        JSONObject last = series.optJSONObject("last_episode_to_air"), next = series.optJSONObject("next_episode_to_air");
        if (last != null && last.optInt("season_number") == seen + 1) {
            long at = airDay(series, last, Style.country());
            if (at > 0 && now - at < OUT_DAYS * DAY) return L10n.t("New season") + " " + (seen + 1);
        }
        if (next != null && next.optInt("season_number") == seen + 1 && next.optInt("episode_number") == 1) {
            long at = airDay(series, next, Style.country());
            if (at > 0 && at - now < SOON_DAYS * DAY)
                return L10n.t("New season") + " " + (seen + 1) + L10n.t(" from ") + new SimpleDateFormat("d.M.", Locale.US).format(new Date(at));
        }
        return null;
    }

    /**
     * The day an episode can be watched here (midnight; 0: unknown). TMDB gives a Showtime series its US Sunday
     * broadcast, but it streams earlier: on SkyShowtime in Czechia and Slovakia the day before.
     */
    static long airDay(JSONObject series, JSONObject episode, String country) {
        long at = day(episode.optString("air_date"));
        if (at <= 0 || !"CZ".equals(country) && !"SK".equals(country)) return at;
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(at);
        if (c.get(java.util.Calendar.DAY_OF_WEEK) != java.util.Calendar.SUNDAY) return at;
        JSONArray networks = series.optJSONArray("networks");
        for (int i = 0; networks != null && i < networks.length(); i++) {
            JSONObject n = networks.optJSONObject(i);
            if (n != null && n.optString("name").contains("Showtime")) {
                c.add(java.util.Calendar.DAY_OF_MONTH, -1);
                return c.getTimeInMillis();
            }
        }
        return at;
    }

    private static long day(String ymd) {
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(ymd);
            return d == null ? 0 : d.getTime();
        } catch (Exception e) {
            return 0;
        }
    }
}
