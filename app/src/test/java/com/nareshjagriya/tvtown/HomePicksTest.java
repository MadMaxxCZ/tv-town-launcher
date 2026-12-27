package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class HomePicksTest {

    private static long at(String ymd) throws Exception {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(ymd).getTime();
    }

    private static JSONObject series(String key, int season, int episode, String date) throws Exception {
        return new JSONObject().put(key, new JSONObject().put("season_number", season).put("episode_number", episode).put("air_date", date));
    }

    @Test
    public void newSeasonOnlyRightAfterTheOneYouSaw() throws Exception {
        long now = at("2026-12-22");
        assertNotNull(HomePicks.newSeason(series("last_episode_to_air", 3, 4, "2026-12-01"), 2, now));
        assertNull(HomePicks.newSeason(series("last_episode_to_air", 3, 4, "2025-01-01"), 2, now));   // long out
        assertNull(HomePicks.newSeason(series("last_episode_to_air", 3, 4, "2026-12-01"), 3, now));   // you're on it
        assertNull(HomePicks.newSeason(series("last_episode_to_air", 6, 1, "2026-12-01"), 1, now));   // far behind
        assertNotNull(HomePicks.newSeason(series("next_episode_to_air", 3, 1, "2027-01-10"), 2, now));
        assertNull(HomePicks.newSeason(series("next_episode_to_air", 3, 2, "2027-01-10"), 2, now));
        assertNull(HomePicks.newSeason(series("next_episode_to_air", 3, 1, "2027-08-10"), 2, now));   // too far off
    }

    @Test
    public void watchedShowsLatestFirstWithTheLastSeason() throws Exception {
        JSONArray a = new JSONArray("[{\"last_watched_at\":\"2026-01-01\",\"show\":{\"ids\":{\"tmdb\":1}},\"seasons\":[{\"number\":1}]},"
                + "{\"last_watched_at\":\"2026-05-01\",\"show\":{\"ids\":{\"tmdb\":2}},\"seasons\":[{\"number\":1},{\"number\":3}]},"
                + "{\"show\":{\"ids\":{}},\"seasons\":[{\"number\":1}]}]");
        List<int[]> got = HomePicks.watchedShows(a);
        assertEquals(2, got.size());
        assertEquals(2, got.get(0)[0]);
        assertEquals(3, got.get(0)[1]);
    }

    @Test
    public void nextEpisodeFromTodayOn() throws Exception {
        long now = at("2026-12-25") + 20 * 3600_000L;
        assertEquals("S2 E5", HomePicks.nextEpisode(series("next_episode_to_air", 2, 5, "2026-12-25"), now).line);
        assertEquals("Today", HomePicks.inDays(HomePicks.daysTo(at("2026-12-25"), now)));
        assertEquals("Tomorrow", HomePicks.inDays(HomePicks.daysTo(at("2026-12-26"), now)));
        assertEquals("in 14 days", HomePicks.inDays(HomePicks.daysTo(at("2027-01-08"), now)));
        assertEquals("Friday 8.1.", HomePicks.dayName(at("2027-01-08")));
        assertNull(HomePicks.nextEpisode(series("next_episode_to_air", 2, 5, "2026-12-24"), now));
        assertNull(HomePicks.nextEpisode(series("next_episode_to_air", 2, 5, "2027-06-01"), now));
        assertNull(HomePicks.nextEpisode(series("last_episode_to_air", 2, 5, "2026-12-26"), now));
    }

    @Test
    public void showtimeSeriesComeOnSaturdayHere() throws Exception {
        JSONObject ep = new JSONObject().put("air_date", "2026-12-27");   // a Sunday
        JSONObject showtime = new JSONObject().put("networks", new JSONArray().put(new JSONObject().put("name", "Paramount+ with Showtime")));
        assertEquals(at("2026-12-26"), HomePicks.airDay(showtime, ep, "CZ"));
        assertEquals(at("2026-12-27"), HomePicks.airDay(showtime, ep, "US"));
        assertEquals(at("2026-12-27"), HomePicks.airDay(new JSONObject(), ep, "CZ"));
        assertEquals(at("2026-12-25"), HomePicks.airDay(showtime, new JSONObject().put("air_date", "2026-12-25"), "CZ"));
    }

    @Test
    public void picksTakeTurns() {
        assertEquals(Arrays.asList(1, 9, 2, 3), HomePicks.inTurn(Arrays.asList(1, 2, 3), Arrays.asList(9, 1)));
    }
}
