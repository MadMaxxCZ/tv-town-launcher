package com.nareshjagriya.tvtown;

import android.content.Context;
import android.view.KeyEvent;

import org.robolectric.RuntimeEnvironment;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w1920dp-h1080dp-mdpi")
public class LockShots {

    private static void key(android.view.View v, int kc, int times) {
        for (int i = 0; i < times; i++) {
            if (v instanceof TvCard) {
                ((TvCard) v).onKey(new KeyEvent(KeyEvent.ACTION_DOWN, kc));
                ((TvCard) v).onKey(new KeyEvent(KeyEvent.ACTION_UP, kc));
            }
        }
    }

    private static UnlockPanel panel(Context c, boolean ask) {
        UnlockPanel p = new UnlockPanel(c, new UnlockPanel.Host() {
            @Override
            public void onUnlocked(int minutes, boolean wholeTv) {
            }

            @Override
            public void onCancel() {
            }
        });
        p.setTexts("SmartTube is locked", "A free window starts today at 16:00");
        p.setAppName("SmartTube");
        p.setScopeChoice(true, false);
        p.setCancelLabel("Back to TV Town");
        if (ask) p.setParentAsk("Mom", "Ask a parent");
        p.reset();
        return p;
    }

    @Test
    public void tipsInCzech() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Lang.choose(c, "cs");
        L10n.init(c);
        UnlockPanel p = panel(c, true);
        Shots.save(p, "lock-7-tip-cs");
        for (String english : UnlockPanel.TIPS) {
            String s = L10n.t(english);
            org.junit.Assert.assertNotEquals("no Czech: " + english, english, s);
            org.junit.Assert.assertEquals("cut on the break card", s, p.fit(s, p.mid, p.getWidth() == 0 ? 1140 : 1140 * p.k));
        }
        Lang.choose(c, "");
        L10n.init(c);
    }

    @Test
    public void lock() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Shots.save(panel(c, true), "lock-1-pick");
        UnlockPanel p = panel(c, true);
        key(p, KeyEvent.KEYCODE_DPAD_CENTER, 1);
        Shots.save(p, "lock-2-how");
        key(p, KeyEvent.KEYCODE_DPAD_CENTER, 1);
        key(p, KeyEvent.KEYCODE_DPAD_UP, 1);
        Shots.save(p, "lock-3-code");
        p = panel(c, true);
        key(p, KeyEvent.KEYCODE_DPAD_DOWN, 1);
        key(p, KeyEvent.KEYCODE_DPAD_CENTER, 1);
        Shots.save(p, "lock-4-wheels");
        key(p, KeyEvent.KEYCODE_DPAD_UP, 3);
        key(p, KeyEvent.KEYCODE_DPAD_RIGHT, 1);
        key(p, KeyEvent.KEYCODE_DPAD_DOWN, 2);
        Shots.save(p, "lock-5-wheels-turned");
        p = panel(c, true);
        key(p, KeyEvent.KEYCODE_DPAD_DOWN, 1);
        key(p, KeyEvent.KEYCODE_DPAD_RIGHT, 1);
        key(p, KeyEvent.KEYCODE_DPAD_CENTER, 1);
        key(p, KeyEvent.KEYCODE_9, 1);
        key(p, KeyEvent.KEYCODE_0, 1);
        Shots.save(p, "lock-6-type");
        WindowEditor w = new WindowEditor(c, null, new WindowEditor.Host() {
            public void onSave(ScreenTime.Window x) {
            }

            public void onDelete() {
            }

            public void onCancel() {
            }
        });
        Shots.save(w, "win-1-summary");
        key(w, KeyEvent.KEYCODE_DPAD_UP, 3);
        key(w, KeyEvent.KEYCODE_DPAD_CENTER, 1);
        Shots.save(w, "win-2-days");
        key(w, KeyEvent.KEYCODE_BACK, 1);
        key(w, KeyEvent.KEYCODE_DPAD_DOWN, 1);
        key(w, KeyEvent.KEYCODE_DPAD_CENTER, 1);
        Shots.save(w, "win-3-from");
        key(w, KeyEvent.KEYCODE_5, 1);
        key(w, KeyEvent.KEYCODE_3, 1);
        key(w, KeyEvent.KEYCODE_0, 1);
        Shots.save(w, "win-4-typed");
    }
}
