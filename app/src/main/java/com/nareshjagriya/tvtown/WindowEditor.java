package com.nareshjagriya.tvtown;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;

import androidx.annotation.Nullable;

/**
 * One free window of the TV: which days (chips, with quick presets) and from when to when (steps of 15 minutes). Drawn as
 * a card like the unlock card and driven only by the remote: up and down between the lines, left and right inside one.
 */
final class WindowEditor extends View {

    interface Host {
        void onSave(ScreenTime.Window w);

        void onDelete();

        void onCancel();
    }

    private static final int R_DAYS = 0, R_PRESETS = 1, R_FROM = 2, R_TO = 3, R_BUTTONS = 4;
    private static final int[] PRESETS = {0b0011111, 0b1100000, 0b1111111};
    private static final String[] PRESET_NAMES = {"Weekdays", "Weekend", "Every day"};
    private static final int STEP = 15, DAY = 24 * 60;

    private final Host host;
    private final boolean existing;
    private final float k;
    private final Paint plate = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), shape = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint head, big, mid, small;

    private int days, from, to;
    private int row = R_DAYS, col;
    private long shakeAt;

    WindowEditor(Context c, @Nullable ScreenTime.Window w, Host host) {
        super(c);
        this.host = host;
        existing = w != null;
        days = w != null ? w.days : 0b0011111;
        from = w != null ? w.from : 7 * 60;
        to = w != null ? w.to : 9 * 60;
        k = c.getResources().getDisplayMetrics().widthPixels / 1920f;
        setFocusable(true);
        plate.setColor(0xF2141416);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, 1.5f * k));
        edge.setColor(0x38FFFFFF);
        head = Theme.font(c, 44 * k, 700);
        head.setTextAlign(Paint.Align.CENTER);
        big = Theme.font(c, 28 * k, 700);
        big.setTextAlign(Paint.Align.CENTER);
        mid = Theme.font(c, 30 * k, 400);
        mid.setColor(0xB3FFFFFF);
        small = Theme.font(c, 24 * k, 400);
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(0x99FFFFFF);
    }

    /** "Mon Tue Wed Thu Fri", or "Every day": the days of a window, in the language in use. */
    static String daysLabel(int days) {
        if ((days & 0x7F) == 0x7F) return L10n.t("Every day");
        StringBuilder sb = new StringBuilder();
        for (int d = 0; d < 7; d++) if ((days & (1 << d)) != 0) sb.append(sb.length() > 0 ? " " : "").append(dayName(d));
        return sb.toString();
    }

    static String dayName(int d) {
        return L10n.t(new String[]{"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"}[d]);
    }

    static String time(int minutes) {
        return String.format(java.util.Locale.US, "%d:%02d", minutes / 60 % 24, minutes % 60);
    }

    /** "Mon Tue Wed Thu Fri · 7:00–9:00" (a whole day: "· all day"). */
    static String label(ScreenTime.Window w) {
        return daysLabel(w.days) + "  ·  " + (w.from == w.to ? L10n.t("all day") : time(w.from) + "–" + time(w.to));
    }

    // ---- keys ---------------------------------------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return onKey(e) || super.dispatchKeyEvent(e);
    }

    boolean onKey(KeyEvent e) {
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN || kc == KeyEvent.KEYCODE_VOLUME_MUTE) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        boolean ok = kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean back = kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_ESCAPE;
        boolean stepping = (row == R_FROM || row == R_TO) && (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT);
        if (e.getRepeatCount() > 0 && !stepping) return true;   // only the times speed up when held
        if (back) {
            host.onCancel();
            return true;
        }
        int buttons = existing ? 3 : 2;   // Save, (Delete,) Cancel
        if (kc == KeyEvent.KEYCODE_DPAD_UP) {
            row = Math.max(R_DAYS, row - 1);
            col = Math.min(col, rowSize(buttons) - 1);
        } else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            row = Math.min(R_BUTTONS, row + 1);
            col = Math.min(col, rowSize(buttons) - 1);
        } else if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dir = kc == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
            if (row == R_FROM) from = Math.floorMod(from + dir * STEP, DAY);
            else if (row == R_TO) to = Math.floorMod(to + dir * STEP, DAY);
            else col = Math.max(0, Math.min(rowSize(buttons) - 1, col + dir));
        } else if (ok) {
            press(buttons);
        }
        invalidate();
        return true;
    }

    private int rowSize(int buttons) {
        return row == R_DAYS ? 7 : row == R_PRESETS ? PRESETS.length : row == R_BUTTONS ? buttons : 1;
    }

    private void press(int buttons) {
        if (row == R_DAYS) days ^= 1 << col;
        else if (row == R_PRESETS) days = PRESETS[col];
        else if (row == R_BUTTONS) {
            // the buttons: Save, Delete (only for a window that exists), Cancel
            int which = col == 0 ? 0 : col == buttons - 1 ? 2 : 1;
            if (which == 0) {
                if ((days & 0x7F) == 0) shakeAt = SystemClock.uptimeMillis();   // a window with no day is nothing
                else host.onSave(new ScreenTime.Window(days & 0x7F, from, to));
            } else if (which == 1) host.onDelete();
            else host.onCancel();
        }
    }

    // ---- drawing ------------------------------------------------------------------------------------------------

    private static float centreY(Paint p, float y) {
        return y - (p.ascent() + p.descent()) / 2;
    }

    private void chip(Canvas c, RectF r, String label, boolean focused, boolean chosen) {
        float rad = r.height() / 2;
        shape.setStyle(Paint.Style.FILL);
        shape.setColor(focused ? 0xFFFFFFFF : chosen ? 0x38FFFFFF : 0x1FFFFFFF);
        c.drawRoundRect(r, rad, rad, shape);
        if (chosen && !focused) {
            shape.setStyle(Paint.Style.STROKE);
            shape.setStrokeWidth(Math.max(1f, 2f * k));
            shape.setColor(0xCCFFFFFF);
            c.drawRoundRect(r, rad, rad, shape);
        }
        big.setColor(focused ? 0xFF111114 : 0xD9FFFFFF);
        c.drawText(label, r.centerX(), centreY(big, r.centerY()), big);
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float cw = 1100 * k, ch = 700 * k, left = (w - cw) / 2f, top = (h - ch) / 2f;
        RectF card = new RectF(left, top, left + cw, top + ch);
        c.drawRoundRect(card, 40 * k, 40 * k, plate);
        c.drawRoundRect(card, 40 * k, 40 * k, edge);
        float cx = card.centerX(), bh = 68 * k;
        c.drawText(L10n.t("Free window"), cx, card.top + 96 * k, head);
        // the days
        float dw = 96 * k, gap = 12 * k, x = cx - (7 * dw + 6 * gap) / 2f, y = card.top + 150 * k;
        float shake = 0;
        long since = SystemClock.uptimeMillis() - shakeAt;
        if (shakeAt != 0 && since < 420) {
            shake = (float) (Math.sin(since / 35.0) * 18 * k * (1 - since / 420.0));
            postInvalidateOnAnimation();
        }
        for (int d = 0; d < 7; d++) {
            chip(c, new RectF(x + shake, y, x + shake + dw, y + bh), dayName(d), row == R_DAYS && col == d, (days & (1 << d)) != 0);
            x += dw + gap;
        }
        // the presets
        float[] pw = new float[PRESETS.length];
        float total = 0;
        for (int i = 0; i < pw.length; i++) {
            pw[i] = big.measureText(L10n.t(PRESET_NAMES[i])) + 56 * k;
            total += pw[i] + (i > 0 ? gap : 0);
        }
        x = cx - total / 2f;
        y = card.top + 240 * k;
        for (int i = 0; i < pw.length; i++) {
            chip(c, new RectF(x, y, x + pw[i], y + bh), L10n.t(PRESET_NAMES[i]), row == R_PRESETS && col == i, (days & 0x7F) == PRESETS[i]);
            x += pw[i] + gap;
        }
        // from and to
        timeRow(c, card, L10n.t("From"), time(from), card.top + 350 * k, row == R_FROM);
        timeRow(c, card, L10n.t("To"), time(to), card.top + 440 * k, row == R_TO);
        if (from == to) c.drawText(L10n.t("Same time twice means the whole day"), cx, card.top + 506 * k, small);
        // the buttons
        String[] names = existing ? new String[]{L10n.t("Save"), L10n.t("Delete"), L10n.t("Cancel")} : new String[]{L10n.t("Save"), L10n.t("Cancel")};
        float bw = 200 * k;
        x = cx - (names.length * bw + (names.length - 1) * gap) / 2f;
        y = card.top + 540 * k;
        for (int i = 0; i < names.length; i++) {
            chip(c, new RectF(x, y, x + bw, y + bh), names[i], row == R_BUTTONS && col == i, false);
            x += bw + gap;
        }
        c.drawText(L10n.t("Up and down to move, left and right to change, OK to choose"), cx, card.top + 664 * k, small);
    }

    private void timeRow(Canvas c, RectF card, String label, String value, float y, boolean focused) {
        float lx = card.left + 200 * k;
        mid.setTextAlign(Paint.Align.LEFT);
        c.drawText(label, lx, centreY(mid, y), mid);
        RectF r = new RectF(card.centerX() - 40 * k, y - 36 * k, card.right - 200 * k, y + 36 * k);
        shape.setStyle(Paint.Style.FILL);
        shape.setColor(focused ? 0xFFFFFFFF : 0x1FFFFFFF);
        c.drawRoundRect(r, 36 * k, 36 * k, shape);
        big.setColor(focused ? 0xFF111114 : 0xD9FFFFFF);
        c.drawText("‹   " + value + "   ›", r.centerX(), centreY(big, r.centerY()), big);
    }
}
