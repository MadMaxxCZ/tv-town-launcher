package com.nareshjagriya.tvtown;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;

/** Draws a view to a 1920 x 1080 PNG in app/build/shots, so what the TV will show can be looked at without a TV. */
final class Shots {

    private Shots() {
    }

    static void save(View v, String name) throws Exception {
        v.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, 1920, 1080);
        Bitmap b = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFF2A3A55);   // something behind a see-through card, like an app
        v.draw(c);
        File dir = new File("build/shots");
        dir.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(dir, name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        }
    }


}
