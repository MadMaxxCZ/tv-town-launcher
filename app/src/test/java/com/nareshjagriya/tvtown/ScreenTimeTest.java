package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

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

    // ---- breaks, daily limits, own schedules --------------------------------------------------------------------

    private static final LocalDateTime MON_16 = LocalDateTime.of(2026, 12, 14, 16, 0);   // inside the weekday window 16-18
    private static final Set<String> TV_ONLY = Collections.singleton(ScreenTime.TV);

    /** Monday 16:00 plus {@code sec} seconds on every clock. */
    private static ScreenTime.Now t(long sec) {
        return new ScreenTime.Now(MON_16.plusSeconds(sec), 1_000_000L + sec * 1000, 1_800_000_000_000L + sec * 1000);
    }

    /** Ticks every 30 s from {@code from} to {@code to} (seconds after 16:00) with the same scopes in use. */
    private static void run(ScreenTime.Rules r, ScreenTime.State s, Set<String> active, long from, long to) {
        for (long sec = from; sec <= to; sec += 30) ScreenTime.tick(r, s, active, t(sec));
    }

    private static Set<String> set(String... x) {
        return new HashSet<>(Arrays.asList(x));
    }

    private static ScreenTime.Rules withBreak() {
        ScreenTime.Rules r = rules();
        r.tvBreak = new ScreenTime.Break(30, 5);
        return r;
    }

    @Test
    public void breakStartsAfterEveryMinutesAndEndsAfterItsLength() {
        ScreenTime.Rules r = withBreak();
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, TV_ONLY, 0, 1770);
        assertTrue(check(r, s, YT, t(1770)).allowed());
        assertEquals(30_000, ScreenTime.untilBreakMs(r, s, ScreenTime.TV, t(1770)));
        run(r, s, TV_ONLY, 1800, 1800);
        ScreenTime.Decision d = check(r, s, YT, t(1800));
        assertEquals(ScreenTime.Kind.BREAK, d.kind);
        assertEquals(ScreenTime.TV, d.scope);
        assertEquals(300_000, d.breakLeftMs);
        // TV Town stays open to browse, its own playback (null) is refused, other apps too, chrome is not touched
        assertTrue(check(r, s, ScreenTime.OWN, t(1800)).allowed());
        assertEquals(ScreenTime.Kind.BREAK, check(r, s, null, t(1800)).kind);
        assertEquals(ScreenTime.Kind.BREAK, ScreenTime.checkTv(r, s, t(1800)).kind);
        assertTrue(check(r, s, "com.android.systemui", t(1800)).allowed());
        // the TV is not counted as in use during the break
        run(r, s, TV_ONLY, 1830, 2070);
        assertEquals(ScreenTime.Kind.BREAK, check(r, s, YT, t(2070)).kind);
        assertEquals(30_000, check(r, s, YT, t(2070)).breakLeftMs);
        run(r, s, TV_ONLY, 2100, 2100);   // 5 minutes after it began
        assertTrue(check(r, s, YT, t(2100)).allowed());
        assertTrue(s.breaks.isEmpty());
        assertEquals(30 * 60_000L, ScreenTime.untilBreakMs(r, s, ScreenTime.TV, t(2100)));   // a fresh count
    }

    @Test
    public void aRestAsLongAsTheBreakResetsTheCount() {
        ScreenTime.Rules r = withBreak();
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, TV_ONLY, 0, 1200);                    // 20 minutes
        run(r, s, Collections.<String>emptySet(), 1230, 1560);   // 5+ minutes off
        run(r, s, TV_ONLY, 1590, 1590 + 1500);          // 25 more: 45 in all, but not in one go
        assertTrue(check(r, s, YT, t(3090)).allowed());
        // a shorter rest does not
        ScreenTime.State s2 = new ScreenTime.State();
        run(r, s2, TV_ONLY, 0, 1200);
        run(r, s2, Collections.<String>emptySet(), 1230, 1400);   // under 5 minutes
        run(r, s2, TV_ONLY, 1430, 2000);
        assertEquals(ScreenTime.Kind.BREAK, check(r, s2, YT, t(2000)).kind);
    }

    @Test
    public void aSleepingTvCountsAsARest() {
        ScreenTime.Rules r = withBreak();
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, TV_ONLY, 0, 1200);
        ScreenTime.tick(r, s, TV_ONLY, t(1800));   // 10 minutes with no tick at all: screen was off
        assertEquals(30 * 60_000L, ScreenTime.untilBreakMs(r, s, ScreenTime.TV, t(1800)));
        assertTrue(check(r, s, YT, t(1800)).allowed());
    }

    @Test
    public void aBreakBeatsAGrantButAGrantStillOpensAfterwards() {
        ScreenTime.Rules r = withBreak();
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, TV_ONLY, 0, 1800);
        s.grants.put(ScreenTime.TV, ScreenTime.newGrant(ScreenTime.TV, 60, t(1800)));
        s.grants.put(YT, ScreenTime.newGrant(YT, 60, t(1800)));
        assertEquals(ScreenTime.Kind.BREAK, check(r, s, YT, t(1810)).kind);
        assertEquals(ScreenTime.Kind.BREAK, ScreenTime.checkTv(r, s, t(1810)).kind);
        assertTrue(check(r, s, YT, t(2200)).allowed());   // the break is over, the grant runs on
        // ending it early with the code
        ScreenTime.State s2 = new ScreenTime.State();
        run(r, s2, TV_ONLY, 0, 1800);
        ScreenTime.endBreak(s2, ScreenTime.TV);
        assertTrue(check(r, s2, YT, t(1810)).allowed());
        assertEquals(30 * 60_000L, ScreenTime.untilBreakMs(r, s2, ScreenTime.TV, t(1810)));
    }

    @Test
    public void anAppBreakCountsOnlyWhileThatAppIsInFront() {
        ScreenTime.Rules r = rules();
        ScreenTime.AppRule a = new ScreenTime.AppRule(ScreenTime.SCHEDULE);
        a.windows.add(new ScreenTime.Window(WEEKDAYS, 15 * 60, 18 * 60));
        a.brk = new ScreenTime.Break(10, 2);
        r.apps.put(YT, a);
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, set(ScreenTime.TV, ST), 0, 900);   // another app for 15 minutes: no break for YT
        assertTrue(check(r, s, YT, t(900)).allowed());
        run(r, s, set(ScreenTime.TV, YT), 930, 1560);
        ScreenTime.Decision d = check(r, s, YT, t(1560));
        assertEquals(ScreenTime.Kind.BREAK, d.kind);
        assertEquals(YT, d.scope);
        assertTrue(check(r, s, ST, t(1560)).allowed());   // other apps and the TV go on
        assertTrue(check(r, s, ScreenTime.OWN, t(1560)).allowed());
        assertTrue(check(r, s, null, t(1560)).allowed());
        // not in "own schedule" mode the app's break is not used
        a.mode = ScreenTime.FREE;
        assertTrue(check(r, s, YT, t(1560)).allowed());
        assertNull(r.breakOf(YT));
    }

    @Test
    public void aTvBreakCoversEveryApp() {
        ScreenTime.Rules r = withBreak();
        r.apps.put(YT, new ScreenTime.AppRule(ScreenTime.FREE));
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, set(ScreenTime.TV, YT), 0, 1800);
        assertEquals(ScreenTime.Kind.BREAK, check(r, s, YT, t(1800)).kind);   // even an always-free app
        assertEquals(ScreenTime.Kind.BREAK, check(r, s, ST, t(1800)).kind);
    }

    @Test
    public void dailyLimitNeedsTheCodeWithItsReason() {
        ScreenTime.Rules r = rules();
        r.tvDailyMin = 60;
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, TV_ONLY, 0, 3570);
        assertTrue(check(r, s, YT, t(3570)).allowed());
        assertEquals(30_000, ScreenTime.soon(r, s, YT, t(3570)).untilLimitMs);
        run(r, s, TV_ONLY, 3600, 3600);
        ScreenTime.Decision d = check(r, s, YT, t(3600));   // 17:00, inside the free window
        assertTrue(d.needsCode());
        assertTrue(d.isLimit());
        assertEquals(ScreenTime.TV, d.scope);
        assertTrue(ScreenTime.checkTv(r, s, t(3600)).isLimit());
        assertTrue(check(r, s, ScreenTime.OWN, t(3600)).allowed());
        // a code for minutes (the parent's decision) overrides it, for the TV or for the app
        s.grants.put(ScreenTime.TV, ScreenTime.newGrant(ScreenTime.TV, 30, t(3600)));
        assertTrue(check(r, s, YT, t(3601)).allowed());
        assertTrue(ScreenTime.checkTv(r, s, t(3601)).allowed());
        s.grants.clear();
        s.grants.put(YT, ScreenTime.newGrant(YT, 30, t(3600)));
        assertTrue(check(r, s, YT, t(3601)).allowed());
        assertEquals(-1, ScreenTime.soon(r, s, YT, t(3601)).untilLimitMs);   // no warnings while a grant lifts it
        // a window that is closed is still "window", not "limit"
        s.grants.clear();
        assertFalse(check(r, s, YT, new ScreenTime.Now(LocalDateTime.of(2026, 12, 14, 12, 0), 5_000_000L, 1_800_000_000_000L + 4_000_000L)).isLimit());
    }

    @Test
    public void dailyUseStartsAgainAtMidnight() {
        ScreenTime.Rules r = rules();
        r.whenNoWindows = ScreenTime.FREE;
        r.tvWindows.clear();
        r.tvDailyMin = 30;
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, TV_ONLY, 0, 1800);
        assertTrue(check(r, s, YT, t(1800)).isLimit());
        // just before midnight still used up; the day after, nothing counted, even before a tick has noticed
        long toMidnight = java.time.Duration.between(MON_16, LocalDateTime.of(2026, 12, 15, 0, 0)).getSeconds();
        assertTrue(check(r, s, YT, t(toMidnight - 1)).isLimit());
        assertTrue(check(r, s, YT, t(toMidnight)).allowed());
        ScreenTime.tick(r, s, TV_ONLY, t(toMidnight));   // (the TV slept before: this one only starts the count)
        ScreenTime.tick(r, s, TV_ONLY, t(toMidnight + 30));
        assertEquals(30_000, ScreenTime.todayMs(s, ScreenTime.TV, t(toMidnight + 30)));   // only what ran since midnight
        assertTrue(check(r, s, YT, t(toMidnight + 60)).allowed());
    }

    @Test
    public void anAppsOwnDailyLimitAndOwnWindows() {
        ScreenTime.Rules r = rules();
        ScreenTime.AppRule a = new ScreenTime.AppRule(ScreenTime.SCHEDULE);
        a.windows.add(new ScreenTime.Window(WEEKDAYS, 15 * 60, 18 * 60));   // wider than the TV's windows
        a.dailyMin = 30;
        r.apps.put(YT, a);
        ScreenTime.State s = new ScreenTime.State();
        // its own windows, not the TV's: 15:30 is outside the TV's windows but inside the app's
        assertTrue(check(r, s, YT, t(-1800)).allowed());
        assertFalse(check(r, s, ST, t(-1800)).allowed());
        assertFalse(check(r, s, YT, t(-3600 * 2)).allowed());   // 14:00: outside its window
        run(r, s, set(ScreenTime.TV, YT), 0, 1800);
        ScreenTime.Decision d = check(r, s, YT, t(1800));
        assertTrue(d.isLimit());
        assertEquals(YT, d.scope);
        assertTrue(check(r, s, ST, t(1800)).allowed());   // the other apps use no limit but the TV's
        assertEquals(30 * 60_000L, ScreenTime.todayMs(s, YT, t(1800)));
        assertEquals(30 * 60_000L, ScreenTime.todayMs(s, ScreenTime.TV, t(1800)));
        // without own schedule mode the limit is not used
        a.mode = ScreenTime.INHERIT;
        assertTrue(check(r, s, YT, t(1800)).allowed());
        assertNull(r.limitOf(YT));
    }

    @Test
    public void usageStateRoundTripsAndKeepsBreaksAcrossARestart() {
        ScreenTime.Rules r = withBreak();
        r.tvDailyMin = 120;
        ScreenTime.AppRule a = new ScreenTime.AppRule(ScreenTime.SCHEDULE);
        a.windows.add(new ScreenTime.Window(WEEKDAYS, 15 * 60, 18 * 60));
        a.dailyMin = 45;
        a.brk = new ScreenTime.Break(20, 3);
        r.apps.put(YT, a);
        ScreenTime.Rules back = ScreenTime.rulesFrom(ScreenTime.toJson(r).toString());
        assertEquals(Integer.valueOf(45), back.apps.get(YT).dailyMin);
        assertEquals(20, back.apps.get(YT).brk.everyMin);
        ScreenTime.State s = new ScreenTime.State();
        run(r, s, TV_ONLY, 0, 1800);
        run(r, s, TV_ONLY, 1830, 1860);
        ScreenTime.State s2 = ScreenTime.stateFrom(ScreenTime.toJson(s).toString());
        assertEquals(ScreenTime.Kind.BREAK, check(r, s2, YT, t(1860)).kind);
        assertEquals(s.today.get(ScreenTime.TV), s2.today.get(ScreenTime.TV));
        assertEquals(s.day, s2.day);
        // the clock restarted (uptime back to near 0): the wall clock says how much of the break is left
        ScreenTime.Now rebooted = new ScreenTime.Now(MON_16.plusSeconds(1900), 20_000L, 1_800_000_000_000L + 1_900_000L);
        assertEquals(ScreenTime.Kind.BREAK, check(r, s2, YT, rebooted).kind);
        ScreenTime.Now later = new ScreenTime.Now(MON_16.plusSeconds(2200), 320_000L, 1_800_000_000_000L + 2_200_000L);
        assertTrue(check(r, s2, YT, later).allowed());
    }

    @Test
    public void backupDropsTheCodeAndKeepsThisTvsOwn() throws Exception {
        ScreenTime.Rules r = rules();
        r.codeHash = "H";
        r.salt = "S";
        r.recoveryHash = "R";
        org.json.JSONObject o = ScreenTime.toJson(r);
        o.put("parentPhone", new org.json.JSONObject().put("askTopic", "secret"));
        o.put("parentPhoneAsked", 3);
        org.json.JSONObject saved = new org.json.JSONObject(ScreenTime.forBackup(o.toString()));
        assertFalse(saved.has("codeHash"));
        assertFalse(saved.has("salt"));
        assertFalse(saved.has("recoveryHash"));
        assertFalse(saved.has("parentPhone"));
        assertFalse(saved.has("parentPhoneAsked"));
        assertEquals(3, saved.getJSONObject("tv").getJSONArray("windows").length());
        // restoring on a TV that has its own code: the windows come, the code and the pairing stay
        org.json.JSONObject mine = new org.json.JSONObject().put("codeHash", "MINE").put("salt", "MS").put("recoveryHash", "MR")
                .put("parentPhone", new org.json.JSONObject().put("askTopic", "mine")).put("enabled", false);
        org.json.JSONObject back = new org.json.JSONObject(ScreenTime.fromBackup(saved.toString(), mine.toString()));
        assertEquals("MINE", back.getString("codeHash"));
        assertEquals("MS", back.getString("salt"));
        assertEquals("MR", back.getString("recoveryHash"));
        assertEquals("mine", back.getJSONObject("parentPhone").getString("askTopic"));
        assertTrue(back.getBoolean("enabled"));
        assertEquals(3, back.getJSONObject("tv").getJSONArray("windows").length());
        // a TV without a code must not come up locked with nothing to open it
        org.json.JSONObject fresh = new org.json.JSONObject(ScreenTime.fromBackup(saved.toString(), ""));
        assertFalse(fresh.getBoolean("enabled"));
        assertFalse(fresh.has("codeHash"));
    }

    // ---- history -------------------------------------------------------------------------------------------------

    private static ScreenTime.State day(String date, long tvMs, Object... apps) {
        ScreenTime.State s = new ScreenTime.State();
        s.day = date;
        s.today.put(ScreenTime.TV, tvMs);
        for (int i = 0; i < apps.length; i += 2) s.today.put((String) apps[i], (Long) apps[i + 1]);
        return s;
    }

    private static final long H = 3_600_000L, MIN = 60_000L;

    @Test
    public void rolloverArchivesTheFinishedDay() {
        ScreenTime.State s = day("2026-12-14", 2 * H, YT, H, ST, 30 * MIN);
        ScreenTime.rollDay(s, "2026-12-15");
        assertEquals("2026-12-15", s.day);
        assertTrue(s.today.isEmpty());
        assertEquals(2 * H, (long) s.history.get("2026-12-14").get(ScreenTime.TV));
        assertEquals(H, (long) s.history.get("2026-12-14").get(YT));
        // the same day again changes nothing
        ScreenTime.rollDay(s, "2026-12-15");
        assertEquals(1, s.history.size());
    }

    @Test
    public void skippedDaysAreMissingNotInvented() {
        ScreenTime.State s = day("2026-12-10", H);
        ScreenTime.rollDay(s, "2026-12-14");   // the TV was off for three days
        java.util.List<ScreenTime.DayUsage> u = ScreenTime.usageDays(s, java.time.LocalDate.of(2026, 12, 14), 7);
        assertEquals(7, u.size());
        assertEquals(java.time.LocalDate.of(2026, 12, 14), u.get(0).date);
        assertEquals(0, u.get(0).tvMs);
        for (int i = 1; i <= 3; i++) assertEquals(0, u.get(i).tvMs);   // 13, 12, 11
        assertEquals(H, u.get(4).tvMs);   // the 10th
        assertEquals(0, u.get(5).tvMs);
    }

    @Test
    public void emptyDaysAreNotArchived() {
        ScreenTime.State s = day("2026-12-10", 0);
        ScreenTime.rollDay(s, "2026-12-11");
        assertTrue(s.history.isEmpty());
        s = new ScreenTime.State();   // first ever tick: no day yet
        ScreenTime.rollDay(s, "2026-12-11");
        assertTrue(s.history.isEmpty());
    }

    @Test
    public void historyKeepsTwoWeeksAndTopTenApps() {
        ScreenTime.State s = new ScreenTime.State();
        for (int d = 1; d <= 20; d++) {
            ScreenTime.rollDay(s, String.format("2026-11-%02d", d));
            s.today.put(ScreenTime.TV, H);
            for (int a = 0; a < 12; a++) s.today.put("app" + a, (a + 1) * 2 * MIN);   // app11 the most
            s.today.put("tiny", 30_000L);   // under a minute: not worth keeping
        }
        ScreenTime.rollDay(s, "2026-12-01");
        assertEquals(ScreenTime.HISTORY_DAYS, s.history.size());
        assertFalse(s.history.containsKey("2026-11-06"));
        assertTrue(s.history.containsKey("2026-11-07"));
        java.util.Map<String, Long> one = s.history.get("2026-11-20");
        assertEquals(1 + ScreenTime.HISTORY_APPS, one.size());
        assertTrue(one.containsKey("app11"));
        assertFalse(one.containsKey("app0"));
        assertFalse(one.containsKey("tiny"));
    }

    @Test
    public void clockGoingBackDoesNotCorruptTheHistory() {
        ScreenTime.State s = day("2026-12-14", H);
        ScreenTime.rollDay(s, "2026-12-15");
        s.today.put(ScreenTime.TV, 3 * H);
        ScreenTime.rollDay(s, "2026-12-13");   // back two days: the 15th is not finished and is not archived
        assertFalse(s.history.containsKey("2026-12-15"));
        assertEquals(1, s.history.size());
        assertEquals("2026-12-13", s.day);
        s.today.put(ScreenTime.TV, 10 * MIN);
        ScreenTime.rollDay(s, "2026-12-14");   // and forward again: the 14th carries on from what it had
        assertEquals(H, (long) s.today.get(ScreenTime.TV));
        assertEquals(10 * MIN, (long) s.history.get("2026-12-13").get(ScreenTime.TV));
        ScreenTime.rollDay(s, "2026-12-15");
        assertEquals(H, (long) s.history.get("2026-12-14").get(ScreenTime.TV));
    }

    @Test
    public void usageDaysIncludesLiveTodayAndSortsApps() {
        ScreenTime.State s = day("2026-12-14", 90 * MIN, YT, 20 * MIN, ST, 50 * MIN);
        java.util.List<ScreenTime.DayUsage> u = ScreenTime.usageDays(s, java.time.LocalDate.of(2026, 12, 14), 3);
        assertEquals(3, u.size());
        assertEquals(90 * MIN, u.get(0).tvMs);
        assertEquals(Arrays.asList(ST, YT), new java.util.ArrayList<>(u.get(0).apps.keySet()));
        // the stored day is yesterday and no tick has rolled it yet: it still shows as yesterday, today is empty
        u = ScreenTime.usageDays(s, java.time.LocalDate.of(2026, 12, 15), 2);
        assertEquals(0, u.get(0).tvMs);
        assertEquals(90 * MIN, u.get(1).tvMs);
        assertEquals(14, ScreenTime.usageDays(s, java.time.LocalDate.of(2026, 12, 14), 99).size());
    }

    @Test
    public void tickRollsTheDayIntoHistoryAndItSurvivesJson() {
        ScreenTime.Rules r = rules();
        ScreenTime.State s = new ScreenTime.State();
        ScreenTime.Now d1 = new ScreenTime.Now(LocalDateTime.of(2026, 12, 14, 23, 59), 10_000_000L, 1_800_000_000_000L);
        ScreenTime.tick(r, s, TV_ONLY, d1);
        ScreenTime.tick(r, s, TV_ONLY, new ScreenTime.Now(d1.local.plusSeconds(30), d1.elapsedMs + 30_000L, d1.wallMs + 30_000L));
        ScreenTime.Now d2 = new ScreenTime.Now(d1.local.plusMinutes(2), d1.elapsedMs + 120_000L, d1.wallMs + 120_000L);
        ScreenTime.tick(r, s, TV_ONLY, d2);
        assertEquals(30_000L, (long) s.history.get("2026-12-14").get(ScreenTime.TV));
        ScreenTime.State back = ScreenTime.stateFrom(ScreenTime.toJson(s).toString());
        assertEquals(s.history, back.history);
        assertEquals("2026-12-15", back.day);
    }

    @Test
    public void overLimitNeedsALimit() {
        ScreenTime.Rules r = rules();
        ScreenTime.DayUsage d = new ScreenTime.DayUsage(java.time.LocalDate.of(2026, 12, 14), 2 * H, Collections.<String, Long>emptyMap());
        assertFalse(ScreenTime.overLimit(r, d));
        r.tvDailyMin = 120;
        assertTrue(ScreenTime.overLimit(r, d));
        r.tvDailyMin = 121;
        assertFalse(ScreenTime.overLimit(r, d));
    }
}
