package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public class KodiLibraryTest {

    @Test
    public void keepsOnlyTheViewersOwnFiles() {
        assertTrue(KodiLibrary.ownFile("/storage/1234-ABCD/Films/A.mkv"));
        assertTrue(KodiLibrary.ownFile("smb://nas/films/A.mkv"));
        assertTrue(KodiLibrary.ownFile("nfs://nas/films/A.mkv"));
        assertTrue(KodiLibrary.ownFile("stack:///storage/a/cd1.avi , /storage/a/cd2.avi"));
        assertFalse(KodiLibrary.ownFile("plugin://plugin.video.example/?id=1"));
        assertFalse(KodiLibrary.ownFile("https://example.com/a.mkv"));
        assertFalse(KodiLibrary.ownFile("/storage/films/A.STRM"));
        assertFalse(KodiLibrary.ownFile("smb://nas/films/a.strm"));
        assertFalse(KodiLibrary.ownFile("special://profile/a.mkv"));
        assertFalse(KodiLibrary.ownFile("stack:///storage/a.avi , https://example.com/b.avi"));
        assertFalse(KodiLibrary.ownFile(""));
    }

    @Test
    public void readsTheFilmList() throws Exception {
        java.util.List<KodiLibrary.Movie> got = KodiLibrary.parse(new JSONObject("{\"movies\":["
                + "{\"movieid\":3,\"title\":\"Mine\",\"year\":1999,\"file\":\"/storage/m.mkv\"},"
                + "{\"movieid\":4,\"title\":\"Other\",\"file\":\"plugin://x/\"}]}"));
        assertEquals(1, got.size());
        assertEquals(3, got.get(0).id);
        assertEquals("Mine", got.get(0).title);
    }
}
