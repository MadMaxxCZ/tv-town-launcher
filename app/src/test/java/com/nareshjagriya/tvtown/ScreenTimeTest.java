package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.LocalDateTime;

public class ScreenTimeTest {

    private static final int MON = 1, TUE = 2, WED = 4, THU = 8, FRI = 16, SAT = 32, SUN = 64;
    private static final int WEEKDAYS = MON | TUE | WED | THU | FRI, WEEKEND = SAT | SUN;
    private static final String YT = "com.google.android.youtube.tv", ST = "com.teamsmart.videomanager.tv";

    /** 2026-12-14 is a Monday. */
    private static ScreenTime.Now at(int dayOfDec, int h, int m) {
        return new ScreenTime.Now(LocalDateTime.of(2026, 12, dayOfDec, h, m), 1_000_000L, 1_800_000_000_000L);
    }

    private static ScreenTime.Now monday(int h, int m) {
        return at(14, h, m);
    }

    private static ScreenTime.Rules rules() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        r.enabled = true;
        r.tvWindows.add(new ScreenTime.Window(WEEKDAYS, 7 * 60, 9 * 60));
        r.tvWindows.add(new ScreenTime.Window(WEEKDAYS, 16 * 60, 18 * 60));
        r.tvWindows.add(new ScreenTime.Window(WEEKEND, 8 * 60, 19 * 60));
        return r;
    }

    private static ScreenTime.Decision check(ScreenTime.Rules r, ScreenTime.State s, String pkg, ScreenTime.Now n) {
        return ScreenTime.check(r, s, pkg, n);
    }

    private static boolean ok(ScreenTime.Rules r, String pkg, ScreenTime.Now n) {
        return check(r, new ScreenTime.State(), pkg, n).allowed();
    }

    @Test
    public void weekdayAndWeekendWindows() {
        ScreenTime.Rules r = rules();
        assertTrue(ok(r, YT, monday(7, 0)));
        assertTrue(ok(r, YT, monday(8, 59)));
        assertFalse(ok(r, YT, monday(9, 0)));
        assertFalse(ok(r, YT, monday(12, 0)));
        assertTrue(ok(r, YT, monday(16, 30)));
        assertFalse(ok(r, YT, at(14, 6, 59)));
        assertFalse(ok(r, YT, at(19, 7, 30)));   // Saturday: weekday windows don't apply
        assertTrue(ok(r, YT, at(19, 10, 0)));
        assertTrue(ok(r, YT, at(20, 18, 59)));   // Sunday
        assertFalse(ok(r, YT, at(20, 19, 0)));
    }

    @Test
    public void disabledAllowsEverything() {
        ScreenTime.Rules r = rules();
        r.enabled = false;
        assertTrue(ok(r, YT, monday(12, 0)));
        assertTrue(ScreenTime.checkTv(r, new ScreenTime.State(), monday(12, 0)).allowed());
    }

    @Test
    public void overnightWindowBelongsToTheDayItStarts() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        r.enabled = true;
        r.tvWindows.add(new ScreenTime.Window(MON, 21 * 60, 7 * 60));
        assertFalse(ok(r, YT, monday(20, 59)));
        assertTrue(ok(r, YT, monday(21, 0)));
        assertTrue(ok(r, YT, monday(23, 59)));
        assertTrue(ok(r, YT, at(15, 0, 0)));      // Tuesday small hours: Monday's window
        assertTrue(ok(r, YT, at(15, 6, 59)));
        assertFalse(ok(r, YT, at(15, 7, 0)));
        assertFalse(ok(r, YT, at(15, 21, 0)));    // Tuesday evening: Tuesday's bit isn't set
        assertFalse(ok(r, YT, monday(3, 0)));     // Monday small hours belongs to Sunday's night, not set
    }

    @Test
    public void sundayNightRunsIntoMonday() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        r.enabled = true;
        r.tvWindows.add(new ScreenTime.Window(SUN, 22 * 60, 6 * 60));
        assertTrue(ok(r, YT, at(20, 23, 0)));   // Sunday
        assertTrue(ok(r, YT, at(21, 5, 59)));   // Monday morning
        assertFalse(ok(r, YT, at(21, 6, 0)));
        assertFalse(ok(r, YT, at(21, 23, 0)));
    }

    @Test
    public void fromEqualsToIsTheWholeDay() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        r.enabled = true;
        r.tvWindows.add(new ScreenTime.Window(SAT, 0, 0));
        assertTrue(ok(r, YT, at(19, 0, 0)));
        assertTrue(ok(r, YT, at(19, 23, 59)));
        assertFalse(ok(r, YT, at(20, 0, 0)));
    }

    @Test
    public void emptyWindowsFreeOrLocked() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        r.enabled = true;
        assertEquals(ScreenTime.LOCKED, r.whenNoWindows);
        assertFalse(ok(r, YT, monday(12, 0)));
        ScreenTime.Decision d = check(r, new ScreenTime.State(), YT, monday(12, 0));
        assertEquals(ScreenTime.TV, d.scope);
        assertNull(d.nextFree);
        r.whenNoWindows = ScreenTime.FREE;
        assertTrue(ok(r, YT, monday(12, 0)));
        // windows present: whenNoWindows no longer matters
        r.tvWindows.add(new ScreenTime.Window(MON, 7 * 60, 8 * 60));
        assertFalse(ok(r, YT, monday(12, 0)));
    }

    @Test
    public void ownAppAndChromeAlwaysAllowed() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        r.enabled = true;   // locked all day
        assertTrue(ok(r, ScreenTime.OWN, monday(12, 0)));
        assertTrue(ok(r, "com.android.systemui", monday(12, 0)));
        assertTrue(ok(r, "com.google.android.tv.inputmethod.latin", monday(12, 0)));
        assertFalse(ok(r, null, monday(12, 0)));   // null = the TV in general
        assertTrue(ok(r, "", monday(12, 0)));
    }

    @Test
    public void appModes() {
        ScreenTime.Rules r = rules();
        r.apps.put(ST, new ScreenTime.AppRule(ScreenTime.CODE));
        r.apps.put("free.app", new ScreenTime.AppRule(ScreenTime.FREE));
        ScreenTime.AppRule sch = new ScreenTime.AppRule(ScreenTime.SCHEDULE);
        sch.windows.add(new ScreenTime.Window(FRI | SAT | SUN, 15 * 60, 18 * 60));
        r.apps.put(YT, sch);
        r.apps.put("inh.app", new ScreenTime.AppRule(ScreenTime.INHERIT));

        // code app: needs the code even in a free TV window
        ScreenTime.Decision d = check(r, new ScreenTime.State(), ST, monday(8, 0));
        assertTrue(d.needsCode());
        assertEquals(ST, d.scope);
        assertNull(d.nextFree);
        // free app: even when the TV is locked
        assertTrue(ok(r, "free.app", monday(12, 0)));
        // schedule app follows its own windows, not the TV's
        assertFalse(ok(r, YT, monday(8, 0)));
        assertTrue(ok(r, YT, at(18, 16, 0)));    // Friday
        assertFalse(ok(r, YT, at(18, 18, 0)));
        d = check(r, new ScreenTime.State(), YT, monday(8, 0));
        assertEquals(YT, d.scope);
        assertEquals(LocalDateTime.of(2026, 12, 18, 15, 0), d.nextFree);
        // inherit (and unknown apps) follow the TV and ask for "tv"
        assertTrue(ok(r, "inh.app", monday(8, 0)));
        d = check(r, new ScreenTime.State(), "inh.app", monday(12, 0));
        assertEquals(ScreenTime.TV, d.scope);
        assertTrue(ok(r, "other.app", monday(16, 5)));
        assertFalse(ok(r, "other.app", monday(15, 59)));
    }

    @Test
    public void grantUnlocksTvOrOneApp() {
        ScreenTime.Rules r = rules();
        r.apps.put(ST, new ScreenTime.AppRule(ScreenTime.CODE));
        ScreenTime.Now n = monday(12, 0);
        ScreenTime.State s = new ScreenTime.State();
        assertFalse(check(r, s, YT, n).allowed());

        s.grants.put("other.app", ScreenTime.newGrant("other.app", 30, n));
        assertFalse(check(r, s, YT, n).allowed());   // another app's grant is no help
        s.grants.put(YT, ScreenTime.newGrant(YT, 30, n));
        assertTrue(check(r, s, YT, n).allowed());
        assertFalse(check(r, s, "third.app", n).allowed());

        s.grants.put(ScreenTime.TV, ScreenTime.newGrant(ScreenTime.TV, 15, n));
        assertTrue(check(r, s, "third.app", n).allowed());
        assertFalse(check(r, s, ST, n).allowed());   // the TV unlock does not open an "always code" app
        assertEquals(ST, check(r, s, ST, n).scope);
        s.grants.put(ST, ScreenTime.newGrant(ST, 15, n));
        assertTrue(check(r, s, ST, n).allowed());    // only its own grant does
        assertTrue(ScreenTime.checkTv(r, s, n).allowed());
    }

    @Test
    public void windowEndIsFoundOnlyWhenNear() {
        ScreenTime.Rules r = rules();   // Monday 7-9 and 16-18
        LocalDateTime end = monday(9, 0).local;
        assertEquals(end, ScreenTime.tvWindowEnd(r, monday(8, 56).local.plusSeconds(20), 6));
        assertEquals(end, ScreenTime.tvWindowEnd(r, monday(8, 59).local, 6));
        assertNull(ScreenTime.tvWindowEnd(r, monday(8, 30).local, 6));
        assertNull(ScreenTime.tvWindowEnd(r, monday(9, 1).local, 6));    // already closed
        assertNull(ScreenTime.tvWindowEnd(new ScreenTime.Rules(), monday(8, 59).local, 6));
    }

    @Test
    public void grantExpires() {
        ScreenTime.Rules r = rules();
        ScreenTime.Now n = monday(12, 0);
        ScreenTime.State s = new ScreenTime.State();
        s.grants.put(ScreenTime.TV, ScreenTime.newGrant(ScreenTime.TV, 30, n));
        ScreenTime.Now later = new ScreenTime.Now(n.local.plusMinutes(29), n.elapsedMs + 29 * 60_000L, n.wallMs + 29 * 60_000L);
        assertTrue(check(r, s, YT, later).allowed());
        later = new ScreenTime.Now(n.local.plusMinutes(30), n.elapsedMs + 30 * 60_000L, n.wallMs + 30 * 60_000L);
        assertFalse(check(r, s, YT, later).allowed());
    }

    @Test
    public void grantFollowsUptimeNotTheClock() {
        // the clock moved forward and back by a child: the uptime decides inside one boot
        ScreenTime.Rules r = rules();
        ScreenTime.Now n = monday(12, 0);
        ScreenTime.State s = new ScreenTime.State();
        s.grants.put(ScreenTime.TV, ScreenTime.newGrant(ScreenTime.TV, 10, n));
        ScreenTime.Now skewed = new ScreenTime.Now(n.local.plusHours(3), n.elapsedMs + 60_000L, n.wallMs + 3 * 3_600_000L);
        assertTrue(check(r, s, YT, skewed).allowed());   // 1 min of 10 used, whatever the clock says
        skewed = new ScreenTime.Now(n.local.minusHours(3), n.elapsedMs + 11 * 60_000L, n.wallMs - 3 * 3_600_000L);
        assertFalse(check(r, s, YT, skewed).allowed());
    }

    @Test
    public void grantSurvivesRebootByWallClock() {
        ScreenTime.Rules r = rules();
        ScreenTime.Now n = new ScreenTime.Now(LocalDateTime.of(2026, 12, 14, 12, 0), 50_000_000L, 1_800_000_000_000L);
        ScreenTime.State s = new ScreenTime.State();
        s.grants.put(ScreenTime.TV, ScreenTime.newGrant(ScreenTime.TV, 30, n));
        // restarted 5 minutes later: uptime is back near 0
        ScreenTime.Now after = new ScreenTime.Now(n.local.plusMinutes(5), 20_000L, n.wallMs + 5 * 60_000L);
        assertTrue(check(r, s, YT, after).allowed());
        assertEquals(25 * 60_000L, s.grants.get(ScreenTime.TV).leftMs(after));
        ScreenTime.Now over = new ScreenTime.Now(n.local.plusMinutes(31), 20_000L, n.wallMs + 31 * 60_000L);
        assertFalse(check(r, s, YT, over).allowed());
    }

    @Test
    public void endOfDayGrantRunsToMidnight() {
        ScreenTime.Now n = monday(21, 30);
        ScreenTime.Grant g = ScreenTime.newGrant(ScreenTime.TV, ScreenTime.END_OF_DAY, n);
        assertEquals(150 * 60_000L, g.leftMs(n));
    }

    @Test
    public void tvGrantDoesNotUnlockSettings() {
        ScreenTime.Rules r = rules();
        ScreenTime.Now n = monday(8, 0);   // a free window, too
        ScreenTime.State s = new ScreenTime.State();
        String[] settings = {"com.android.tv.settings", "com.google.android.tv.settings", "com.android.settings"};
        for (String p : settings) {
            ScreenTime.Decision d = check(r, s, p, n);
            assertTrue(p, d.needsCode());
            assertEquals(ScreenTime.SETTINGS, d.scope);
        }
        s.grants.put(ScreenTime.TV, ScreenTime.newGrant(ScreenTime.TV, 60, n));
        s.grants.put("com.android.tv.settings", ScreenTime.newGrant("com.android.tv.settings", 60, n));
        for (String p : settings) assertEquals(ScreenTime.SETTINGS, check(r, s, p, n).scope);
        s.grants.put(ScreenTime.SETTINGS, ScreenTime.newGrant(ScreenTime.SETTINGS, 5, n));
        for (String p : settings) assertTrue(p, check(r, s, p, n).allowed());
        // and a settings grant opens nothing else
        s.grants.clear();
        s.grants.put(ScreenTime.SETTINGS, ScreenTime.newGrant(ScreenTime.SETTINGS, 5, n));
        assertFalse(check(r, s, YT, monday(12, 0)).allowed());
    }

    @Test
    public void settingsLockCanBeOff() {
        ScreenTime.Rules r = rules();
        r.lockTvSettings = false;
        assertTrue(ok(r, "com.android.tv.settings", monday(8, 0)));   // then it is just an app: follows the TV windows
        assertFalse(ok(r, "com.android.tv.settings", monday(12, 0)));
    }

    @Test
    public void nextFreeWindowHint() {
        ScreenTime.Rules r = rules();
        // Monday noon: next is 16:00 today
        assertEquals(LocalDateTime.of(2026, 12, 14, 16, 0), check(r, new ScreenTime.State(), YT, monday(12, 0)).nextFree);
        // Monday 18:00: tomorrow 7:00
        assertEquals(LocalDateTime.of(2026, 12, 15, 7, 0), check(r, new ScreenTime.State(), YT, monday(18, 0)).nextFree);
        // Friday evening: Saturday 8:00
        assertEquals(LocalDateTime.of(2026, 12, 19, 8, 0), check(r, new ScreenTime.State(), YT, at(18, 20, 0)).nextFree);
        // Sunday night: Monday 7:00
        assertEquals(LocalDateTime.of(2026, 12, 21, 7, 0), check(r, new ScreenTime.State(), YT, at(20, 22, 0)).nextFree);
        // only one window, weekly: a week away
        ScreenTime.Rules one = new ScreenTime.Rules();
        one.enabled = true;
        one.tvWindows.add(new ScreenTime.Window(MON, 10 * 60, 11 * 60));
        assertEquals(LocalDateTime.of(2026, 12, 21, 10, 0), check(one, new ScreenTime.State(), YT, monday(12, 0)).nextFree);
        // no windows: nothing to name
        assertNull(ScreenTime.nextWindowStart(new ScreenTime.Rules().tvWindows, monday(12, 0).local));
    }

    @Test
    public void mayPlayIgnoresAppModes() {
        ScreenTime.Rules r = rules();
        r.apps.put(YT, new ScreenTime.AppRule(ScreenTime.FREE));
        ScreenTime.State s = new ScreenTime.State();
        assertTrue(ok(r, YT, monday(12, 0)));
        assertFalse(ScreenTime.checkTv(r, s, monday(12, 0)).allowed());
        assertEquals(ScreenTime.TV, ScreenTime.checkTv(r, s, monday(12, 0)).scope);
        assertTrue(ScreenTime.checkTv(r, s, monday(8, 0)).allowed());
    }

    @Test
    public void codeHashAndVerify() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        assertFalse(r.hasCode());
        ScreenTime.applyCode(r, "UUDLRL");
        assertTrue(r.hasCode());
        assertFalse(r.codeHash.contains("UUDLRL"));
        assertEquals(64, r.codeHash.length());
        ScreenTime.State s = new ScreenTime.State();
        ScreenTime.Now n = monday(12, 0);
        assertFalse(ScreenTime.verify(r, s, "UUDLRR", n));
        assertEquals(1, s.fails);
        assertTrue(ScreenTime.verify(r, s, "UUDLRL", n));
        assertEquals(0, s.fails);
        assertFalse(ScreenTime.verify(r, s, null, n));
        // a new code, same salt
        String salt = r.salt;
        ScreenTime.applyCode(r, "LLRR");
        assertEquals(salt, r.salt);
        assertFalse(ScreenTime.verify(r, new ScreenTime.State(), "UUDLRL", n));
        assertTrue(ScreenTime.verify(r, new ScreenTime.State(), "LLRR", n));
        // a code is never matched when none was set
        assertFalse(ScreenTime.verify(new ScreenTime.Rules(), new ScreenTime.State(), "", n));
    }

    @Test
    public void codeShape() {
        assertTrue(ScreenTime.validCode("UDLR"));
        assertTrue(ScreenTime.validCode("UDLRUDLR"));
        assertFalse(ScreenTime.validCode("UDL"));
        assertFalse(ScreenTime.validCode("UDLRUDLRU"));
        assertFalse(ScreenTime.validCode("UDLX"));
        assertFalse(ScreenTime.validCode("udlr"));
        assertFalse(ScreenTime.validCode(null));
    }

    @Test
    public void coolDownGrowsAndResets() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        ScreenTime.applyCode(r, "UDLR");
        ScreenTime.State s = new ScreenTime.State();
        long t = 0;
        // 5 wrong: 1 minute
        for (int i = 0; i < 4; i++) {
            ScreenTime.verify(r, s, "LLLL", new ScreenTime.Now(monday(12, 0).local, t, t));
            assertEquals(0, ScreenTime.coolDownLeftMs(s, new ScreenTime.Now(monday(12, 0).local, t, t)));
        }
        ScreenTime.Now n = new ScreenTime.Now(monday(12, 0).local, t, t);
        assertFalse(ScreenTime.verify(r, s, "LLLL", n));
        assertEquals(60_000L, ScreenTime.coolDownLeftMs(s, n));
        // the right code does nothing during the wait, and wrong ones aren't counted
        assertFalse(ScreenTime.verify(r, s, "UDLR", n));
        assertEquals(5, s.fails);
        t += 61_000;
        n = new ScreenTime.Now(n.local, t, t);
        assertEquals(0, ScreenTime.coolDownLeftMs(s, n));
        // next 5: 5 minutes
        for (int i = 0; i < 5; i++) ScreenTime.verify(r, s, "LLLL", n);
        assertEquals(5 * 60_000L, ScreenTime.coolDownLeftMs(s, n));
        t += 5 * 60_000L + 1;
        n = new ScreenTime.Now(n.local, t, t);
        // then 15 minutes, and it stays 15
        for (int i = 0; i < 5; i++) ScreenTime.verify(r, s, "LLLL", n);
        assertEquals(15 * 60_000L, ScreenTime.coolDownLeftMs(s, n));
        t += 15 * 60_000L + 1;
        n = new ScreenTime.Now(n.local, t, t);
        for (int i = 0; i < 5; i++) ScreenTime.verify(r, s, "LLLL", n);
        assertEquals(15 * 60_000L, ScreenTime.coolDownLeftMs(s, n));
        // success resets everything
        t += 15 * 60_000L + 1;
        n = new ScreenTime.Now(n.local, t, t);
        assertTrue(ScreenTime.verify(r, s, "UDLR", n));
        assertEquals(0, s.fails);
        for (int i = 0; i < 4; i++) ScreenTime.verify(r, s, "LLLL", n);
        assertEquals(0, ScreenTime.coolDownLeftMs(s, n));
    }

    @Test
    public void recoveryCode() {
        ScreenTime.Rules r = new ScreenTime.Rules();
        ScreenTime.applyCode(r, "UDLR");
        String rec = ScreenTime.applyRecovery(r);
        assertEquals(10, rec.length());
        assertTrue(rec.matches("[0-9]{10}"));
        assertFalse(r.recoveryHash.contains(rec));
        ScreenTime.State s = new ScreenTime.State();
        ScreenTime.Now n = monday(12, 0);
        assertFalse(ScreenTime.verifyRecovery(r, s, "0000000000", n));
        assertTrue(ScreenTime.verifyRecovery(r, s, rec, n));
        // the recovery code is not the code, and the code is not the recovery code
        assertFalse(ScreenTime.verify(r, s, rec, n));
        ScreenTime.applyCode(r, "RRRR");   // changing the code keeps the recovery code valid
        assertTrue(ScreenTime.verifyRecovery(r, new ScreenTime.State(), rec, n));
    }

    @Test
    public void rulesRoundTripAndKeepUnknownKeys() throws Exception {
        ScreenTime.Rules r = rules();
        ScreenTime.applyCode(r, "UDLR");
        r.whenNoWindows = ScreenTime.FREE;
        r.tvBreak = new ScreenTime.Break(55, 5);
        r.tvDailyMin = 120;
        r.lockTvSettings = false;
        ScreenTime.AppRule a = new ScreenTime.AppRule(ScreenTime.SCHEDULE);
        a.windows.add(new ScreenTime.Window(FRI, 15 * 60, 2 * 60));
        r.apps.put(YT, a);
        r.apps.put(ST, new ScreenTime.AppRule(ScreenTime.CODE));
        org.json.JSONObject j = ScreenTime.toJson(r);
        j.put("parentPhone", new org.json.JSONObject().put("askTopic", "x"));
        ScreenTime.Rules back = ScreenTime.rulesFrom(j.toString());
        assertTrue(back.enabled);
        assertEquals(r.codeHash, back.codeHash);
        assertEquals(r.salt, back.salt);
        assertEquals(3, back.tvWindows.size());
        assertEquals(ScreenTime.FREE, back.whenNoWindows);
        assertEquals(55, back.tvBreak.everyMin);
        assertEquals(Integer.valueOf(120), back.tvDailyMin);
        assertFalse(back.lockTvSettings);
        assertEquals(ScreenTime.SCHEDULE, back.apps.get(YT).mode);
        assertEquals(2 * 60, back.apps.get(YT).windows.get(0).to);
        assertEquals(ScreenTime.CODE, back.apps.get(ST).mode);
        assertEquals("x", ScreenTime.toJson(back).getJSONObject("parentPhone").getString("askTopic"));
        // garbage or nothing: defaults, locked
        assertFalse(ScreenTime.rulesFrom("not json").enabled);
        assertEquals(ScreenTime.LOCKED, ScreenTime.rulesFrom("").whenNoWindows);
        assertTrue(ScreenTime.rulesFrom("{}").lockTvSettings);
    }

    @Test
    public void stateRoundTrip() {
        ScreenTime.Now n = monday(12, 0);
        ScreenTime.State s = new ScreenTime.State();
        s.grants.put(YT, ScreenTime.newGrant(YT, 30, n));
        s.fails = 7;
        s.coolDown = new ScreenTime.Until();
        s.coolDown.untilElapsed = 5;
        ScreenTime.State back = ScreenTime.stateFrom(ScreenTime.toJson(s).toString());
        assertEquals(7, back.fails);
        assertEquals(s.grants.get(YT).untilElapsed, back.grants.get(YT).untilElapsed);
        assertEquals(s.grants.get(YT).untilWall, back.grants.get(YT).untilWall);
        assertEquals(5, back.coolDown.untilElapsed);
    }
}
