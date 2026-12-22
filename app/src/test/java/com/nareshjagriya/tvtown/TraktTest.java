package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;

import org.junit.Test;

public class TraktTest {

    private static String read(String title, String sub) {
        Trakt.Episode e = Trakt.parse(title, sub);
        return e == null ? null : e.show + "|" + e.season + "|" + e.episode;
    }

    @Test
    public void episodes() {
        assertEquals("Dexter|3|3", read("Dexter S3E3", ""));
        assertEquals("Dexter|3|3", read("Dexter - S03E03 - Title", ""));
        assertEquals("Dexter|3|3", read("Dexter", "S3:E3 The Lion Sleeps Tonight"));
        assertEquals("Dexter|3|3", read("S3 E3", "Dexter"));
        assertEquals("Dexter|3|3", read("Dexter: Season 3 Episode 3", null));
        assertEquals("Dexter|3|3", read("Dexter", "3. série, 3. díl"));
    }

    @Test
    public void everythingBeforeIsFilledIn() throws Exception {
        org.json.JSONObject progress = new org.json.JSONObject("{\"seasons\":["
                + "{\"number\":1,\"episodes\":[{\"number\":1,\"completed\":true},{\"number\":2,\"completed\":false}]},"
                + "{\"number\":2,\"episodes\":[{\"number\":1},{\"number\":2},{\"number\":3}]},"
                + "{\"number\":3,\"episodes\":[{\"number\":1}]}]}");
        org.json.JSONArray got = Trakt.unseen(progress, 2, 2);
        assertEquals(2, got.length());
        assertEquals(1, got.getJSONObject(0).getJSONArray("episodes").length());   // S1E2 only: E1 is on Trakt
        org.json.JSONArray second = got.getJSONObject(1).getJSONArray("episodes");
        assertEquals(2, second.length());                                         // not E3, not season 3
        assertEquals("released", second.getJSONObject(0).getString("watched_at"));
        assertEquals(false, second.getJSONObject(1).has("watched_at"));           // the one just seen: now
        assertEquals(1, Trakt.unseen(progress, 2, 0).length());                   // on S2E1: season 1 only
    }

    @Test
    public void notEpisodes() {
        assertNull(read("Se7en", ""));
        assertNull(read("Apollo 13", "1995"));
        assertNull(read("S3E3", ""));
    }

    @Test
    public void listsBecomeEntriesAndTitlesWithoutATmdbIdAreLeftOut() {
        String json = "[{\"type\":\"movie\",\"rating\":9,\"movie\":{\"title\":\"Heat\",\"year\":1995,\"ids\":{\"tmdb\":949}}},"
                + "{\"type\":\"show\",\"show\":{\"title\":\"Dexter\",\"year\":2006,\"ids\":{\"tmdb\":1405}}},"
                + "{\"type\":\"movie\",\"movie\":{\"title\":\"No id\",\"year\":2000,\"ids\":{}}}]";
        List<Library.Entry> l = Trakt.parse(json, Library.WANT);
        assertEquals(2, l.size());
        assertEquals("movie:949", l.get(0).key);
        assertEquals(9, l.get(0).rating);
        assertEquals("tv:1405", l.get(1).key);
        assertEquals(Library.WANT, l.get(1).status);
        assertEquals(0, Trakt.parse("not json", Library.WANT).size());
    }
}
