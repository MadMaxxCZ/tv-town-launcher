package com.nareshjagriya.tvtown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.content.Context;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** Customize → Trakt and the sign-in page, drawn, with the rows' OK and switches checked. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w1920dp-h1080dp-mdpi")
public class TraktShots {

    @Test
    public void settings() throws Exception {
        Context c = Robolectric.buildActivity(android.app.Activity.class).setup().get();
        HomeView home = new HomeView(c, null);
        home.layout(0, 0, 1920, 1080);
        GlassKit kit = new GlassKit(c, null, 1);
        GlassSheet s = new GlassSheet(kit, "Customize TV Town", WheelArt.Glyph.SLIDERS, "customize", "");
        home.addTraktSection(s);
        s.markMore("trakt");
        s.layoutPage(1920, 1080, 0);
        s.t = 1;
        s.inRail = false;
        assertEquals("Not connected", home.value(s.rows.get(0)));
        assertNotNull(home.value(s.rows.get(2)));
        home.change(s, s.rows.get(2), 1, true);
        assertEquals(false, Trakt.option(c, Trakt.SEND_WATCHED));
        home.activate(s, s.rows.get(3));
        assertEquals(false, Trakt.option(c, Trakt.EPISODES));
        Shots.save(sheet(c, home, s), "trakt-1-settings");

        Trakt.Code code = new Trakt.Code();
        code.url = "https://auth.trakt.tv/activate";
        code.user = "ABCD1234";
        GlassSheet page = home.traktCodeSheet(s, code);
        page.layout(1920, 1080, 1240, 4);
        page.t = 1;
        View drawn = sheet(c, home, page);
        Shots.save(drawn, "trakt-2-code");

        // The QR code on the page reads back as the address with the code on the end.
        android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeFile("build/shots/trakt-2-code.png");
        int[] px = new int[b.getWidth() * b.getHeight()];
        b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
        com.google.zxing.BinaryBitmap seen = new com.google.zxing.BinaryBitmap(new com.google.zxing.common.HybridBinarizer(
                new com.google.zxing.RGBLuminanceSource(b.getWidth(), b.getHeight(), px)));
        assertEquals("https://auth.trakt.tv/activate/ABCD1234", new com.google.zxing.qrcode.QRCodeReader().decode(seen).getText());
    }

    private static View sheet(Context c, GlassSheet.Host host, GlassSheet s) {
        return new View(c) {
            @Override
            protected void onDraw(android.graphics.Canvas canvas) {
                s.draw(canvas, host, android.os.SystemClock.uptimeMillis() + 1000);
            }
        };
    }
}
