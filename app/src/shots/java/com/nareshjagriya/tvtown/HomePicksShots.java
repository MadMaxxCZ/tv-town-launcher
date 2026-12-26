package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;

import android.view.KeyEvent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** Home's Trakt pages: down from the apps they come one after another; drawn with made-up titles. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w1920dp-h1080dp-mdpi")
public class HomePicksShots {

    private static HomePicks.Page page(String name, boolean seasons, String... titles) {
        java.util.List<Tmdb.Title> l = new java.util.ArrayList<>();
        for (int i = 0; i < titles.length; i++) {
            Tmdb.Title t = new Tmdb.Title(100 + i, "tv", titles[i], "A story.", "2026-01-01", 1, 8.1, null, null);
            if (seasons) t.airLine = "New season 3";
            l.add(t);
        }
        return new HomePicks.Page(name, l, seasons);
    }

    private static String row(HomeView home) throws Exception {
        java.lang.reflect.Field r = HomeView.class.getDeclaredField("row"), p = HomeView.class.getDeclaredField("pickAt");
        r.setAccessible(true);
        p.setAccessible(true);
        return r.get(home) + (r.get(home).toString().equals("PICKS") ? ":" + p.get(home) : "");
    }

    private static void press(HomeView home, int code) {
        home.onKeyDown(code, new KeyEvent(KeyEvent.ACTION_DOWN, code));
        home.onKeyUp(code, new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    @Test
    public void upcomingInCzech() throws Exception {
        android.app.Activity act = Robolectric.buildActivity(android.app.Activity.class).setup().get();
        HomeView home = new HomeView(act, null);
        act.setContentView(home);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        java.lang.reflect.Field welcome = HomeView.class.getDeclaredField("sheet");
        welcome.setAccessible(true);
        welcome.set(home, null);
        Lang.choose(act, "cs");
        L10n.init(act);
        HomePicks.Page p = page("Brzy", false, "Severance", "The Last of Us", "Dark", "Fargo", "Andor");
        p.upcoming = true;
        java.util.Calendar day = java.util.Calendar.getInstance();
        day.set(java.util.Calendar.HOUR_OF_DAY, 0);
        day.set(java.util.Calendar.MINUTE, 0);
        day.set(java.util.Calendar.SECOND, 0);
        day.set(java.util.Calendar.MILLISECOND, 0);
        int[] in = {0, 1, 3, 6, 39};
        for (int i = 0; i < p.items.size(); i++) {
            java.util.Calendar at = (java.util.Calendar) day.clone();
            at.add(java.util.Calendar.DATE, in[i]);
            p.items.get(i).airAt = at.getTimeInMillis();
            p.items.get(i).airLine = "S2 E" + (i + 3);
        }
        assertEquals("za 3 dny", HomePicks.inDays(3));
        assertEquals("za 6 dn\u00ed", HomePicks.inDays(6));
        home.showPicks(java.util.Collections.singletonList(p));
        press(home, KeyEvent.KEYCODE_DPAD_DOWN);
        press(home, KeyEvent.KEYCODE_DPAD_RIGHT);
        press(home, KeyEvent.KEYCODE_DPAD_RIGHT);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2));
        Shots.save(home, "home-upcoming");
        Lang.choose(act, "");
        L10n.init(act);
    }

    @Test
    public void downThroughThePages() throws Exception {
        android.app.Activity act = Robolectric.buildActivity(android.app.Activity.class).setup().get();
        HomeView home = new HomeView(act, null);
        act.setContentView(home);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        home.showPicks(java.util.Arrays.asList(page("New seasons", true, "Dexter", "Severance"),
                page("Films for you", false, "Heat", "Dune", "Arrival"), page("Series for you", false, "Fargo", "Dark")));
        java.lang.reflect.Field welcome = HomeView.class.getDeclaredField("sheet");   // a new TV greets you first
        welcome.setAccessible(true);
        welcome.set(home, null);
        assertEquals("APPS", row(home));
        press(home, KeyEvent.KEYCODE_DPAD_DOWN);
        assertEquals("PICKS:0", row(home));
        press(home, KeyEvent.KEYCODE_DPAD_DOWN);
        assertEquals("PICKS:1", row(home));
        press(home, KeyEvent.KEYCODE_DPAD_RIGHT);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2));
        Shots.save(home, "home-picks");
        press(home, KeyEvent.KEYCODE_DPAD_DOWN);
        assertEquals("PICKS:2", row(home));
        press(home, KeyEvent.KEYCODE_DPAD_DOWN);
        assertEquals("APPS", row(home));
    }
}
