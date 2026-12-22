package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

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
    public void notEpisodes() {
        assertNull(read("Se7en", ""));
        assertNull(read("Apollo 13", "1995"));
        assertNull(read("S3E3", ""));
    }
}
