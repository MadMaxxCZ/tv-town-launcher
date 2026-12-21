package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

public class TraktTest {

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
