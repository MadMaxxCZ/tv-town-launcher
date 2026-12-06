package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ServicesTest {

    @Test
    public void namesMatchTmdbProviderNames() {
        assertTrue(Services.matches(Services.APPLE, "Apple TV Plus"));
        assertTrue(Services.matches(Services.APPLE, "Apple TV+"));
        assertTrue(Services.matches(Services.HOTSTAR, "JioHotstar"));
        assertTrue(Services.matches(Services.HOTSTAR, "Hotstar"));
        assertTrue(Services.matches(Services.NETFLIX, "Netflix"));
        assertFalse(Services.matches(Services.NETFLIX, "Netflix Kids"));
        assertFalse(Services.matches(Services.PRIME, "Netflix"));
    }

    @Test
    public void normalisesPlusAndPunctuation() {
        assertEquals(Services.norm("Apple TV Plus"), Services.norm("apple tv+"));
    }

    @Test
    public void findsServicesByPackage() {
        assertSame(Services.NETFLIX, Services.byPackage("com.netflix.ninja"));
        assertNull(Services.byPackage("com.example.nothing"));
    }

    @Test
    public void knowsSkyShowtime() {
        assertSame(Services.SKYSHOWTIME, Services.byPackage("com.skyshowtime.skyshowtime.google"));
        assertTrue(Services.matches(Services.SKYSHOWTIME, "SkyShowtime"));
        assertTrue(Services.matches(Services.SKYSHOWTIME, "Sky Showtime"));
    }

    @Test
    public void knowsMagentaTv() {
        assertSame(Services.MAGENTA, Services.byPackage("cz.tmobile.tvgo"));
        assertTrue(Services.matches(Services.MAGENTA, "MagentaTV"));
    }

    @Test
    public void kodiIsNotAStreamingCatalogue() {
        assertSame(null, Services.byPackage("org.xbmc.kodi"));
        assertFalse(Services.matches(Services.KODI, "Netflix"));
    }

    @Test
    public void continueWatchingIsOnlyNetflixSkyShowtimeAndKodi() {
        assertTrue(HomeView.continueApp("com.netflix.ninja"));
        assertTrue(HomeView.continueApp("com.skyshowtime.skyshowtime.google"));
        assertTrue(HomeView.continueApp("org.xbmc.kodi"));
        assertFalse(HomeView.continueApp("com.google.android.youtube.tv"));
        assertFalse(HomeView.continueApp("com.teamsmart.videomanager.tv"));
        assertFalse(HomeView.continueApp(null));
    }
}
