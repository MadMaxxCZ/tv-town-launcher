package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public class KodiLibraryTest {

    @Test
    public void keepsEveryFilmKodiPlays() {
        assertTrue(KodiLibrary.playable("/storage/1234-ABCD/Films/A.mkv"));
        assertTrue(KodiLibrary.playable("smb://nas/films/A.mkv"));
        assertTrue(KodiLibrary.playable("nfs://nas/films/A.mkv"));
        assertTrue(KodiLibrary.playable("stack:///storage/a/cd1.avi , /storage/a/cd2.avi"));
        assertTrue(KodiLibrary.playable("plugin://plugin.video.example/?id=1"));
        assertTrue(KodiLibrary.playable("https://example.com/a.mkv"));
        assertTrue(KodiLibrary.playable("/storage/1234-ABCD/Films/A.strm"));
        assertFalse(KodiLibrary.playable(""));
        assertFalse(KodiLibrary.playable("  "));
        assertFalse(KodiLibrary.playable(null));
    }

    @Test
    public void readsTheFilmList() throws Exception {
        java.util.List<KodiLibrary.Movie> got = KodiLibrary.parse(new JSONObject("{\"movies\":["
                + "{\"movieid\":3,\"title\":\"Mine\",\"year\":1999,\"file\":\"/storage/m.mkv\"},"
                + "{\"movieid\":4,\"title\":\"Stream\",\"file\":\"plugin://x/\"},"
                + "{\"movieid\":5,\"title\":\"Blank\",\"file\":\"\"}]}"));
        assertEquals(2, got.size());
        assertEquals(3, got.get(0).id);
        assertEquals("Mine", got.get(0).title);
    }

    @Test
    public void picksTheNextEpisodeToPlay() throws Exception {
        org.json.JSONArray eps = new org.json.JSONArray("[{\"episodeid\":12,\"season\":2,\"episode\":1,\"playcount\":0},"
                + "{\"episodeid\":11,\"season\":1,\"episode\":2,\"playcount\":0},"
                + "{\"episodeid\":10,\"season\":1,\"episode\":1,\"playcount\":3}]");
        assertEquals(11, KodiLibrary.nextEpisode(eps));
        org.json.JSONArray all = new org.json.JSONArray("[{\"episodeid\":5,\"season\":1,\"episode\":2,\"playcount\":1},"
                + "{\"episodeid\":4,\"season\":1,\"episode\":1,\"playcount\":1}]");
        assertEquals(4, KodiLibrary.nextEpisode(all));
        assertEquals(-1, KodiLibrary.nextEpisode(new org.json.JSONArray()));
    }

    @Test
    public void readsWhatIsInProgress() throws Exception {
        java.util.List<KodiLibrary.Progress> got = KodiLibrary.parseProgress(new org.json.JSONArray("[{\"movieid\":7,\"title\":\"Film\",\"year\":2020,"
                + "\"resume\":{\"position\":600.5,\"total\":6000},\"lastplayed\":\"2026-12-08 21:05:33\"},{\"title\":\"no id\"}]"), "movie");
        assertEquals(1, got.size());
        assertEquals(7, got.get(0).id);
        assertEquals(600_500, got.get(0).resumeMs);
        assertEquals(6_000_000, got.get(0).totalMs);
        assertTrue(got.get(0).playedAt > 0);
    }

    @Test
    public void picksTheEpisodeAfterTheOneWatched() throws Exception {
        java.util.List<KodiLibrary.Progress> left = KodiLibrary.parseProgress(new org.json.JSONArray("["
                + "{\"episodeid\":1,\"season\":1,\"episode\":2},{\"episodeid\":5,\"season\":2,\"episode\":1},{\"episodeid\":3,\"season\":1,\"episode\":4}]"), "episode");
        assertEquals(3, KodiLibrary.nextAfter(left, 1, 2).id);
        assertEquals(5, KodiLibrary.nextAfter(left, 1, 4).id);
        org.junit.Assert.assertNull(KodiLibrary.nextAfter(left, 2, 1));
    }
}
