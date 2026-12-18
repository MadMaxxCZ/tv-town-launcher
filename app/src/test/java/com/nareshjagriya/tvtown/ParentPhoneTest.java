package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.security.SecureRandom;

public class ParentPhoneTest {

    private static final String NONCE = "abc123";

    @Test
    public void topicsAreLongRandomAndSafe() {
        SecureRandom r = new SecureRandom();
        String a = ParentPhone.newTopic(r), b = ParentPhone.newTopic(r);
        assertTrue(a.matches("tvt-[a-z0-9]{24}"));
        assertNotEquals(a, b);
        assertTrue(ParentPhone.newNonce(r).matches("[a-z0-9]{16}"));
    }

    @Test
    public void pairLinkUsesNtfyScheme() {
        assertEquals("ntfy://ntfy.sh/tvt-x", ParentPhone.pairLink("https://ntfy.sh", "tvt-x"));
        assertEquals("ntfy://my.host:8080/tvt-x", ParentPhone.pairLink("https://my.host:8080/", "tvt-x"));
    }

    @Test
    public void actionsFor30HaveThreeButtons() throws Exception {
        JSONObject o = ParentPhone.actionsMessage("ask", "https://ntfy.sh/reply", NONCE, 30, "TV: žádost o 30 min", "SmartTube",
                "Povolit %d min", "Jen 15 min", "Zamítnout");
        assertEquals("ask", o.getString("topic"));
        assertEquals(4, o.getInt("priority"));
        assertEquals("TV: žádost o 30 min", o.getString("title"));
        JSONArray a = o.getJSONArray("actions");
        assertEquals(3, a.length());
        assertEquals("Povolit 30 min", a.getJSONObject(0).getString("label"));
        assertEquals("ok:" + NONCE + ":30", a.getJSONObject(0).getString("body"));
        assertEquals("ok:" + NONCE + ":15", a.getJSONObject(1).getString("body"));
        assertEquals("no:" + NONCE, a.getJSONObject(2).getString("body"));
        for (int i = 0; i < 3; i++) {
            JSONObject x = a.getJSONObject(i);
            assertEquals("http", x.getString("action"));
            assertEquals("POST", x.getString("method"));
            assertEquals("https://ntfy.sh/reply", x.getString("url"));
            assertTrue(x.getBoolean("clear"));
        }
    }

    @Test
    public void actionsFor15SkipTheShorterButton() throws Exception {
        JSONArray a = ParentPhone.actionsMessage("ask", "u", NONCE, 15, "t", "m", "Allow %d", "Only 15", "Deny").getJSONArray("actions");
        assertEquals(2, a.length());
        assertEquals("Allow 15", a.getJSONObject(0).getString("label"));
        assertEquals("Deny", a.getJSONObject(1).getString("label"));
    }

    @Test
    public void bodyMatchesOnlyTheCurrentNonce() {
        assertTrue(ParentPhone.parseBody("ok:" + NONCE + ":30", NONCE, 30).ok);
        assertEquals(15, ParentPhone.parseBody("ok:" + NONCE + ":15", NONCE, 30).minutes);
        assertFalse(ParentPhone.parseBody("no:" + NONCE, NONCE, 30).ok);
        assertNull(ParentPhone.parseBody("ok:other:30", NONCE, 30));
        assertNull(ParentPhone.parseBody("no:other", NONCE, 30));
        assertNull(ParentPhone.parseBody("ok:" + NONCE + ":60", NONCE, 30));   // never more than asked
        assertNull(ParentPhone.parseBody("ok:" + NONCE + ":0", NONCE, 30));
        assertNull(ParentPhone.parseBody("ok:" + NONCE + ":x", NONCE, 30));
        assertNull(ParentPhone.parseBody("hello", NONCE, 30));
        assertNull(ParentPhone.parseBody(null, NONCE, 30));
        assertNull(ParentPhone.parseBody("ok:" + NONCE + ":30", "", 30));
    }

    @Test
    public void findsTheAnswerInNtfyLines() {
        String lines = "{\"id\":\"1\",\"event\":\"open\",\"topic\":\"r\"}\n"
                + "{\"id\":\"2\",\"event\":\"message\",\"message\":\"ok:old:30\"}\n"
                + "not json\n"
                + "{\"id\":\"3\",\"event\":\"keepalive\"}\n"
                + "{\"id\":\"4\",\"event\":\"message\",\"message\":\"ok:" + NONCE + ":15\"}\n";
        ParentPhone.Reply r = ParentPhone.findReply(lines, NONCE, 30);
        assertNotNull(r);
        assertTrue(r.ok);
        assertEquals(15, r.minutes);
        assertNull(ParentPhone.findReply("", NONCE, 30));
        assertNull(ParentPhone.findReply("{\"event\":\"message\",\"message\":\"ok:old:30\"}", NONCE, 30));
    }

    @Test
    public void limitsFiveMinutesAndSixADay() {
        long min = 60_000L, now = 1_000_000_000L;
        assertEquals(0, ParentPhone.waitMs(now, 0, "", 0, "2026-01-01", 5 * min));
        assertEquals(3 * min, ParentPhone.waitMs(now, now - 2 * min, "2026-01-01", 1, "2026-01-01", 99 * min));
        assertEquals(0, ParentPhone.waitMs(now, now - 6 * min, "2026-01-01", 5, "2026-01-01", 99 * min));
        // the sixth has been made: the rest of the day
        assertEquals(99 * min, ParentPhone.waitMs(now, now - 60 * min, "2026-01-01", 6, "2026-01-01", 99 * min));
        // yesterday's count does not count
        assertEquals(0, ParentPhone.waitMs(now, now - 60 * min, "2025-12-31", 6, "2026-01-01", 99 * min));
        // a clock set back: only the short gap, never hours
        assertEquals(5 * min, ParentPhone.waitMs(now, now + 500 * min, "2026-01-01", 1, "2026-01-01", 99 * min));
    }

    @Test
    public void forgottenCodeAsksWithAllowAndDenyOnly() throws Exception {
        org.json.JSONObject o = ParentPhone.resetMessage("ask", "https://ntfy.sh/reply", "n0nce", "T", "M", "Allow", "Deny");
        org.json.JSONArray a = o.getJSONArray("actions");
        assertEquals(2, a.length());
        assertEquals("ok:n0nce:1", a.getJSONObject(0).getString("body"));
        assertEquals("no:n0nce", a.getJSONObject(1).getString("body"));
        assertEquals(4, o.getInt("priority"));
        // the same single-use check as for minutes: only this nonce, never more than the one asked
        assertTrue(ParentPhone.parseBody("ok:n0nce:1", "n0nce", 1).ok);
        assertNull(ParentPhone.parseBody("ok:other:1", "n0nce", 1));
        assertNull(ParentPhone.parseBody("ok:n0nce:30", "n0nce", 1));
    }

    @Test
    public void untilTheEndOfTheDayIsAskedAsThat() throws Exception {
        org.json.JSONObject o = ParentPhone.actionsMessage("ask", "https://ntfy.sh/reply", "n0nce", -1, "T", "M", "Allow day", "Only 15 min", "Deny");
        org.json.JSONArray a = o.getJSONArray("actions");
        assertEquals("ok:n0nce:-1", a.getJSONObject(0).getString("body"));
        assertEquals("ok:n0nce:15", a.getJSONObject(1).getString("body"));
        assertEquals(3, a.length());
        assertEquals(-1, ParentPhone.parseBody("ok:n0nce:-1", "n0nce", -1).minutes);
        assertEquals(15, ParentPhone.parseBody("ok:n0nce:15", "n0nce", -1).minutes);
        assertEquals(240, ParentPhone.parseBody("ok:n0nce:240", "n0nce", -1).minutes);
        // a plain request can't be answered with the whole day
        assertNull(ParentPhone.parseBody("ok:n0nce:-1", "n0nce", 30));
        assertNull(ParentPhone.parseBody("ok:n0nce:0", "n0nce", -1));
    }
}
