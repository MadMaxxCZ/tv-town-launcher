package com.nareshjagriya.tvtown;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.KeyEvent;

/**
 * Two number wheels side by side, made for a remote: left and right choose the wheel, up and down turn it (a held button
 * keeps turning), and number keys type a value where the remote has them. Used as a clock (7 : 30) and as a length of time
 * (1 h  30 min). It only holds numbers and draws them; the card around it decides what OK and Back do.
 */
final class TimeSpinner {

    private final boolean clock;
    private final int[] max = new int[2], step = new int[2], val = new int[2];
    private final String[] unit = new String[2];
    private int col;
    private long typedAt;
    private int typed = -1;

    /** A clock: hours 0-23, minutes in {@code minuteStep}s. */
    static TimeSpinner clock(int minuteStep) {
        return new TimeSpinner(true, 23, 1, 59, minuteStep, "", "");
    }

    /** A length of time: hours 0-{@code maxHours}, minutes in {@code minuteStep}s. */
    static TimeSpinner length(int maxHours, int minuteStep) {
        return new TimeSpinner(false, maxHours, 1, 59, minuteStep, L10n.t("hours"), L10n.t("minutes"));
    }

    private TimeSpinner(boolean clock, int maxA, int stepA, int maxB, int stepB, String unitA, String unitB) {
        this.clock = clock;
        max[0] = maxA;
        max[1] = maxB;
        step[0] = stepA;
        step[1] = stepB;
        unit[0] = unitA;
        unit[1] = unitB;
    }

    /** The wheel in turn: 0 hours, 1 minutes. */
    int col() {
        return col;
    }

    void set(int totalMinutes) {
        val[0] = Math.max(0, Math.min(max[0], totalMinutes / 60));
        val[1] = Math.max(0, Math.min(max[1], totalMinutes % 60));
        col = 0;
        typed = -1;
    }

    int total() {
        return val[0] * 60 + val[1];
    }

    /** Takes left, right, up, down and number keys; true if it did (OK and Back are the card's). */
    boolean key(KeyEvent e) {
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_DPAD_LEFT) col = 0;
        else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) col = 1;
        else if (kc == KeyEvent.KEYCODE_DPAD_UP) turn(1);
        else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) turn(-1);
        else if (TvCard.digit(kc) >= 0) type(TvCard.digit(kc));
        else return false;
        if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) typed = -1;
        return true;
    }

    private void turn(int dir) {
        typed = -1;
        int st = step[col], top = (max[col] / st) * st;
        // a typed 7 on a 5-minute wheel goes to 10 going up and to 5 going down
        int v = dir > 0 ? (val[col] / st + 1) * st : ((val[col] + st - 1) / st - 1) * st;
        val[col] = v > top ? 0 : v < 0 ? top : v;
    }

    /** Two quick digits make one number: 4 then 5 is 45; a lone digit is that number. */
    private void type(int d) {
        long now = SystemClock.uptimeMillis();
        int v = typed >= 0 && now - typedAt < 1500 ? typed * 10 + d : d;
        if (v > max[col]) v = d;
        if (v > max[col]) return;
        typed = v;
        typedAt = now;
        val[col] = v;
    }

    private String two(int v) {
        return String.format(java.util.Locale.US, "%02d", v);
    }

    private String show(int c, int v) {
        return c == 1 || clock ? two(v) : String.valueOf(v);
    }

    private int around(int c, int dir) {
        int st = step[c], top = (max[c] / st) * st;
        int v = dir > 0 ? (val[c] / st + 1) * st : ((val[c] + st - 1) / st - 1) * st;
        return v > top ? 0 : v < 0 ? top : v;
    }

    /** Draws both wheels centred on ({@code cx}, {@code cy}); the one in turn gets the white tile and the up and down marks. */
    void draw(TvCard h, Canvas c, float cx, float cy) {
        float k = h.k, tw = 230 * k, th = 250 * k, gap = clock ? 56 * k : 40 * k;
        float left = cx - gap / 2 - tw;
        Paint num = h.num, side = h.big;
        for (int i = 0; i < 2; i++) {
            RectF r = new RectF(left + i * (tw + gap), cy - th / 2, left + i * (tw + gap) + tw, cy + th / 2);
            boolean on = i == col;
            h.shape.setStyle(Paint.Style.FILL);
            h.shape.setColor(on ? 0xFFFFFFFF : 0x1FFFFFFF);
            c.drawRoundRect(r, 32 * k, 32 * k, h.shape);
            int old = num.getColor(), oldSide = side.getColor();
            num.setColor(on ? TvCard.DARK_TEXT : 0xE6FFFFFF);
            c.drawText(show(i, val[i]), r.centerX(), TvCard.centreY(num, r.centerY()), num);
            // the neighbours, faint: the wheel's next and previous number
            side.setColor(on ? 0x66111114 : 0x4DFFFFFF);
            c.drawText(show(i, around(i, 1)), r.centerX(), TvCard.centreY(side, r.top + 40 * k), side);
            c.drawText(show(i, around(i, -1)), r.centerX(), TvCard.centreY(side, r.bottom - 40 * k), side);
            num.setColor(old);
            side.setColor(oldSide);
            if (on) {
                h.chevron(c, r.centerX(), r.top - 26 * k, true, 22, 0xE6FFFFFF);
                h.chevron(c, r.centerX(), r.bottom + 26 * k, false, 22, 0xE6FFFFFF);
            }
            if (!clock) c.drawText(unit[i], r.centerX(), r.bottom + 78 * k, h.small);
        }
        if (clock) c.drawText(":", cx, TvCard.centreY(num, cy), num);
    }
}
