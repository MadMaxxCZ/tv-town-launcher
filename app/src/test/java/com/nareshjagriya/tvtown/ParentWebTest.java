package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

public class ParentWebTest {

    private static final long TTL = 30 * 60_000L;

    @Test
    public void aTokenWorksUntilItsTimeIsUp() {
        ParentWeb.Tokens t = new ParentWeb.Tokens(TTL, 4);
        String a = t.issue(1000);
        assertTrue(t.check(a, 1000 + TTL - 1));
        assertFalse(t.check(a, 1000 + 2 * TTL));   // not used for too long
        assertFalse(t.check(a, 1000 + 2 * TTL + 1));   // and gone for good
    }

    @Test
    public void usingATokenKeepsItAlive() {
        ParentWeb.Tokens t = new ParentWeb.Tokens(TTL, 4);
        String a = t.issue(0);
        assertTrue(t.check(a, TTL - 10));
        assertTrue(t.check(a, 2 * TTL - 20));   // the first check moved the end
        assertFalse(t.check(a, 4 * TTL));
    }

    @Test
    public void wrongOrEmptyTokensAreRefused() {
        ParentWeb.Tokens t = new ParentWeb.Tokens(TTL, 4);
        String a = t.issue(0);
        assertFalse(t.check(null, 1));
        assertFalse(t.check("", 1));
        assertFalse(t.check(a + "0", 1));
        assertFalse(t.check(a.substring(1), 1));
        assertNotEquals(a, t.issue(0));
    }

    @Test
    public void onlyAFewPhonesAtOnceAndTheOldestGoes() {
        ParentWeb.Tokens t = new ParentWeb.Tokens(TTL, 3);
        String a = t.issue(0), b = t.issue(1), c = t.issue(2);
        assertTrue(t.check(a, 3));   // a was just used, so b is now the oldest
        String d = t.issue(4);
        assertEquals(3, t.size(5));
        assertFalse(t.check(b, 5));
        assertTrue(t.check(a, 5));
        assertTrue(t.check(c, 5));
        assertTrue(t.check(d, 5));
    }

    @Test
    public void aRevokedTokenIsGone() {
        ParentWeb.Tokens t = new ParentWeb.Tokens(TTL, 4);
        String a = t.issue(0);
        t.revoke(a);
        assertFalse(t.check(a, 1));
    }

    private static JSONObject json(String s) throws Exception {
        return new JSONObject(s);
    }

    @Test
    public void aWindowNeedsDaysAndTimesInRange() throws Exception {
        ScreenTime.Window w = ParentWeb.window(json("{\"days\":31,\"from\":960,\"to\":1200}"));
        assertEquals(31, w.days);
        assertEquals(960, w.from);
        assertEquals(1200, w.to);
        ParentWeb.window(json("{\"days\":1,\"from\":1200,\"to\":60}"));   // over midnight is fine
        for (String bad : new String[]{"{}", "{\"days\":0,\"from\":1,\"to\":2}", "{\"days\":128,\"from\":1,\"to\":2}", "{\"days\":1,\"from\":-1,\"to\":2}",
                "{\"days\":1,\"from\":1,\"to\":1440}", "{\"days\":1,\"from\":1}"}) {
            try {
                ParentWeb.window(json(bad));
                fail(bad);
            } catch (ParentWeb.Bad expected) {
                // refused
            }
        }
    }

    @Test
    public void tooManyWindowsAreRefused() throws Exception {
        StringBuilder s = new StringBuilder("[");
        for (int i = 0; i <= ParentWeb.MAX_WINDOWS; i++) s.append(i > 0 ? "," : "").append("{\"days\":1,\"from\":0,\"to\":60}");
        try {
            ParentWeb.windows(new org.json.JSONArray(s + "]"));
            fail();
        } catch (ParentWeb.Bad expected) {
            // refused
        }
        assertEquals(0, ParentWeb.windows(new org.json.JSONArray("[]")).size());
    }

    @Test
    public void breaksAndLimitsAreCheckedAndNullMeansOff() throws Exception {
        assertNull(ParentWeb.brk(JSONObject.NULL));
        assertNull(ParentWeb.brk(null));
        assertEquals(45, ParentWeb.brk(json("{\"every\":45,\"length\":10}")).everyMin);
        for (String bad : new String[]{"{\"every\":0,\"length\":10}", "{\"every\":30,\"length\":0}", "{\"every\":5000,\"length\":10}"}) {
            try {
                ParentWeb.brk(json(bad));
                fail(bad);
            } catch (ParentWeb.Bad expected) {
                // refused
            }
        }
        assertNull(ParentWeb.daily(JSONObject.NULL));
        assertNull(ParentWeb.daily(0));
        assertEquals(90, (int) ParentWeb.daily(90));
        try {
            ParentWeb.daily(-5);
            fail();
        } catch (ParentWeb.Bad expected) {
            // refused
        }
        try {
            ParentWeb.daily("90");
            fail();
        } catch (ParentWeb.Bad expected) {
            // refused
        }
    }

    @Test
    public void onlyTheUnlockButtonsOfThePageAreAccepted() throws Exception {
        assertEquals(15, ParentWeb.grantMinutes(15));
        assertEquals(ScreenTime.END_OF_DAY, ParentWeb.grantMinutes(-1));
        try {
            ParentWeb.grantMinutes(99999);
            fail();
        } catch (ParentWeb.Bad expected) {
            // refused
        }
    }

    @Test
    public void applyChangesOnlyWhatWasSent() throws Exception {
        ScreenTime.Rules r = new ScreenTime.Rules();
        r.codeHash = "h";
        r.salt = "s";
        r.recoveryHash = "rec";
        r.tvDailyMin = 60;
        ParentWeb.apply(r, json("{\"enabled\":true,\"tvWindows\":[{\"days\":127,\"from\":0,\"to\":60}],\"whenNoWindows\":\"free\"}"));
        assertTrue(r.enabled);
        assertEquals(1, r.tvWindows.size());
        assertEquals(ScreenTime.FREE, r.whenNoWindows);
        assertEquals(60, (int) r.tvDailyMin);   // not sent: kept
        assertEquals("h", r.codeHash);
        ParentWeb.apply(r, json("{\"tvDaily\":null,\"tvBreak\":{\"every\":30,\"length\":5}}"));
        assertNull(r.tvDailyMin);
        assertEquals(30, r.tvBreak.everyMin);
    }

    @Test
    public void aBadRequestChangesNothing() throws Exception {
        ScreenTime.Rules r = new ScreenTime.Rules();
        try {
            ParentWeb.apply(r, json("{\"enabled\":true,\"tvWindows\":[{\"days\":0,\"from\":0,\"to\":60}]}"));
            fail();
        } catch (ParentWeb.Bad expected) {
            // refused
        }
        assertFalse(r.enabled);
        try {
            ParentWeb.apply(r, json("{\"enabled\":\"yes\"}"));
            fail();
        } catch (ParentWeb.Bad expected) {
            // refused
        }
    }

    @Test
    public void appRulesAreSetAndUnsetByMode() throws Exception {
        ScreenTime.Rules r = new ScreenTime.Rules();
        ParentWeb.apply(r, json("{\"apps\":{\"com.netflix.ninja\":{\"mode\":\"schedule\",\"windows\":[{\"days\":96,\"from\":600,\"to\":720}],"
                + "\"break\":{\"every\":45,\"length\":10},\"daily\":120},\"com.x.y\":{\"mode\":\"code\",\"windows\":[{\"days\":1,\"from\":1,\"to\":2}]}}}"));
        ScreenTime.AppRule n = r.apps.get("com.netflix.ninja");
        assertEquals(ScreenTime.SCHEDULE, n.mode);
        assertEquals(1, n.windows.size());
        assertEquals(120, (int) n.dailyMin);
        assertEquals(10, n.brk.lengthMin);
        assertTrue(r.apps.get("com.x.y").windows.isEmpty());   // only its own schedule keeps windows
        ParentWeb.apply(r, json("{\"apps\":{\"com.netflix.ninja\":{\"mode\":\"inherit\"}}}"));
        assertFalse(r.apps.containsKey("com.netflix.ninja"));
        assertTrue(r.apps.containsKey("com.x.y"));
    }

    @Test
    public void badAppRulesAreRefused() throws Exception {
        for (String bad : new String[]{"{\"apps\":{\"a b\":{\"mode\":\"free\"}}}", "{\"apps\":{\"../x\":{\"mode\":\"free\"}}}",
                "{\"apps\":{\"com.a\":{\"mode\":\"sneaky\"}}}", "{\"apps\":{\"com.a\":5}}", "{\"apps\":[]}",
                "{\"apps\":{\"" + ScreenTime.OWN + "\":{\"mode\":\"free\"}}}"}) {
            ScreenTime.Rules r = new ScreenTime.Rules();
            try {
                ParentWeb.apply(r, json(bad));
                fail(bad);
            } catch (ParentWeb.Bad expected) {
                assertTrue(bad, r.apps.isEmpty());
            }
        }
    }

    @Test
    public void thePageNeverGetsTheCode() throws Exception {
        ScreenTime.Rules r = new ScreenTime.Rules();
        r.codeHash = "secrethash";
        r.salt = "saltysalt";
        r.recoveryHash = "recoveryhash";
        String s = ParentWeb.rulesJson(r).toString();
        assertFalse(s.contains("secrethash"));
        assertFalse(s.contains("saltysalt"));
        assertFalse(s.contains("recoveryhash"));
    }
}
