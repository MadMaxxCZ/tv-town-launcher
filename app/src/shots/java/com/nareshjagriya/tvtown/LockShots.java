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

    @Test
    public void lock() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        UnlockPanel p = new UnlockPanel(c, new UnlockPanel.Host() {
            @Override
            public void onUnlocked(int minutes, boolean wholeTv) {
            }

            @Override
            public void onCancel() {
            }
        });
        p.setTexts("SmartTube je zamčený", "Volné okno začíná dnes v 16:00");
        p.setScopeChoice(true, false);
        p.setCancelLabel("Zpět na TV Town");
        p.reset();
        Shots.save(p, "lock-1-pick");
    }
}
