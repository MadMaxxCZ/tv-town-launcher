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
}
