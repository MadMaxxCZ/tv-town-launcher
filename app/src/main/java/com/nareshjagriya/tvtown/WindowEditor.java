package com.nareshjagriya.tvtown;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.KeyEvent;

import androidx.annotation.Nullable;

/**
 * One free window of the TV, as a short summary you change line by line: Days, From, To, then Save. OK on a line opens
 * just that one (the days as big tiles, a time as two number wheels) and OK again brings you back to the summary. A new
 * window starts as weekdays 7:00-9:00, so often only one line needs touching. Driven only by the remote.
 */
final class WindowEditor extends TvCard {

    interface Host {
        void onSave(ScreenTime.Window w);

        void onDelete();

        void onCancel();
    }

    private static final int SUMMARY = 0, DAYS = 1, FROM = 2, TO = 3;
    private static final int L_DAYS = 0, L_FROM = 1, L_TO = 2, L_BUTTONS = 3;   // the lines of the summary
    private static final int[] PRESETS = {0b0011111, 0b1100000, 0b1111111};
    private static final String[] PRESET_NAMES = {"Weekdays", "Weekend", "Every day"};

    private final Host host;
    private final boolean existing;
    private final TimeSpinner spinner = TimeSpinner.clock(5);

    private int days, from, to;
    private int mode = SUMMARY, line = L_DAYS, col;
    private boolean typing, onType;   // the time page: typing digits on a keypad; the "Type the time" pill has the focus
    private final StringBuilder typed = new StringBuilder();
    private int keyRow = 3, keyCol = 2;
    private int dRow, dCol;   // the days page: row 0 = the seven days, 1 = the presets, 2 = Done
    private long shakeAt;
    private String message = "";

    WindowEditor(Context c, @Nullable ScreenTime.Window w, Host host) {
        super(c);
        this.host = host;
        existing = w != null;
        days = w != null ? w.days : 0b0011111;
        from = w != null ? w.from : 7 * 60;
        to = w != null ? w.to : 9 * 60;
        // a new window is usually fine as it is: start on Save
        if (!existing) {
            line = L_BUTTONS;
            col = 0;
        }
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
    boolean onKey(KeyEvent e) {
        int kc = e.getKeyCode();
        if (isVolume(kc)) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        boolean wheel = (mode == FROM || mode == TO) && !typing && !onType && (kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN);
        if (e.getRepeatCount() > 0 && !wheel) return true;   // only the wheels keep turning when held
        message = "";
        boolean ok = isOk(kc), back = isBack(kc);
        if (mode == SUMMARY) summaryKey(kc, ok, back);
        else if (mode == DAYS) daysKey(kc, ok, back);
        else timeKey(e, ok, back);
        invalidate();
        return true;
    }

    private int buttons() {
        return existing ? 3 : 2;   // Save, (Delete,) Cancel
    }

    private void summaryKey(int kc, boolean ok, boolean back) {
        if (back) {
            host.onCancel();
        } else if (kc == KeyEvent.KEYCODE_DPAD_UP) {
            line = Math.max(L_DAYS, line - 1);
            col = Math.min(col, line == L_BUTTONS ? buttons() - 1 : 0);
        } else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            line = Math.min(L_BUTTONS, line + 1);
            col = Math.min(col, line == L_BUTTONS ? buttons() - 1 : 0);
        } else if (line == L_BUTTONS && kc == KeyEvent.KEYCODE_DPAD_LEFT) {
            col = Math.max(0, col - 1);
        } else if (line == L_BUTTONS && kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
            col = Math.min(buttons() - 1, col + 1);
        } else if (ok) {
            if (line == L_DAYS) {
                mode = DAYS;
                dRow = 0;
                dCol = 0;
            } else if (line == L_FROM || line == L_TO) {
                mode = line == L_FROM ? FROM : TO;
                spinner.set(line == L_FROM ? from : to);
                typing = false;
                onType = false;
            } else {
                // Save, Delete (only for a window that exists), Cancel
                int which = col == 0 ? 0 : col == buttons() - 1 ? 2 : 1;
                if (which == 0) {
                    if ((days & 0x7F) == 0) {   // a window with no day is nothing
                        shakeAt = SystemClock.uptimeMillis();
                        message = L10n.t("Choose at least one day");
                    } else host.onSave(new ScreenTime.Window(days & 0x7F, from, to));
                } else if (which == 1) host.onDelete();
                else host.onCancel();
            }
        }
    }

    private void daysKey(int kc, boolean ok, boolean back) {
        if (back) {
            mode = SUMMARY;
        } else if (kc == KeyEvent.KEYCODE_DPAD_UP) {
            dRow = Math.max(0, dRow - 1);
            dCol = Math.min(dCol, dRow == 0 ? 6 : dRow == 1 ? PRESETS.length - 1 : 0);
        } else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            dRow = Math.min(2, dRow + 1);
            dCol = Math.min(dCol, dRow == 0 ? 6 : dRow == 1 ? PRESETS.length - 1 : 0);
        } else if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
            dCol = Math.max(0, dCol - 1);
        } else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
            dCol = Math.min(dRow == 0 ? 6 : dRow == 1 ? PRESETS.length - 1 : 0, dCol + 1);
        } else if (ok) {
            if (dRow == 0) days ^= 1 << dCol;
            else if (dRow == 1) days = PRESETS[dCol];
            else mode = SUMMARY;
        }
    }

    /** "530" is 5:30, "1530" is 15:30, "7" and "17" are whole hours. -1 when it is not a time. */
    private int typedTime() {
        String t = typed.toString();
        if (t.isEmpty()) return -1;
        int h, m;
        if (t.length() <= 2) {
            h = Integer.parseInt(t);
            m = 0;
        } else {
            h = Integer.parseInt(t.substring(0, t.length() - 2));
            m = Integer.parseInt(t.substring(t.length() - 2));
        }
        return h > 23 || m > 59 ? -1 : h * 60 + m;
    }

    private int keyAt(int row, int col) {
        int n = row * 3 + col + 1;
        return n <= 9 ? n : n == 10 ? 10 : n == 11 ? 0 : 11;   // 10 deletes, 11 is OK
    }

    private void typeDigit(int d) {
        if (typed.length() < 4) typed.append(d);
        keyRow = 3;
        keyCol = 2;
    }

    private void typingKey(int kc, boolean ok, boolean back) {
        if (back) {
            typing = false;
        } else if (digit(kc) >= 0) {
            typeDigit(digit(kc));
        } else if (kc == KeyEvent.KEYCODE_DEL || kc == KeyEvent.KEYCODE_FORWARD_DEL) {
            if (typed.length() > 0) typed.setLength(typed.length() - 1);
        } else if (kc == KeyEvent.KEYCODE_DPAD_UP) {
            keyRow = Math.max(0, keyRow - 1);
        } else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            keyRow = Math.min(3, keyRow + 1);
        } else if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
            keyCol = Math.max(0, keyCol - 1);
        } else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
            keyCol = Math.min(2, keyCol + 1);
        } else if (ok) {
            int key = keyAt(keyRow, keyCol);
            if (key == 10) {
                if (typed.length() > 0) typed.setLength(typed.length() - 1);
            } else if (key == 11) {
                int t = typedTime();
                if (t < 0) shakeAt = SystemClock.uptimeMillis();
                else {
                    if (mode == FROM) from = t;
                    else to = t;
                    typing = false;
                    mode = SUMMARY;
                }
            } else typeDigit(key);
        }
    }

    private void timeKey(KeyEvent e, boolean ok, boolean back) {
        int kc = e.getKeyCode();
        if (typing) {
            typingKey(kc, ok, back);
            return;
        }
        if (digit(kc) >= 0) {   // number keys start typing right away
            typed.setLength(0);
            typing = true;
            typeDigit(digit(kc));
            return;
        }
        if (onType && kc == KeyEvent.KEYCODE_DPAD_LEFT) {
            onType = false;   // back to the minutes wheel
        } else if (!onType && kc == KeyEvent.KEYCODE_DPAD_RIGHT && spinner.col() == 1) {
            onType = true;    // right of the minutes wheel is the "Type the time" tile
        } else if (onType && ok) {
            typed.setLength(0);
            keyRow = 0;
            keyCol = 0;
            typing = true;
        } else if (onType && !back) {
            // the pill is the only thing down there
        } else if (back) mode = SUMMARY;   // leaves the time as it was
        else if (ok) {
            if (mode == FROM) from = spinner.total();
            else to = spinner.total();
            mode = SUMMARY;
        } else spinner.key(e);
    }

    // ---- drawing ------------------------------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        RectF card = plate(c, 1240, 720);
        float cx = card.centerX();
        float shake = 0;
        long since = SystemClock.uptimeMillis() - shakeAt;
        if (shakeAt != 0 && since < 420) {
            shake = (float) (Math.sin(since / 35.0) * 18 * k * (1 - since / 420.0));
            postInvalidateOnAnimation();
        }
        if (mode == SUMMARY) drawSummary(c, card, cx, shake);
        else if (mode == DAYS) drawDays(c, card, cx);
        else drawTime(c, card, cx);
    }

    private void hint(Canvas c, RectF card, String text) {
        c.drawText(fit(text, small, card.width() - 100 * k), card.centerX(), card.bottom - 34 * k, small);
    }

    /** A line of the summary: its name on the left, its value on the right, a chevron when OK opens it. */
    private void summaryLine(Canvas c, RectF r, String name, String value, boolean focused) {
        shape.setStyle(android.graphics.Paint.Style.FILL);
        shape.setColor(focused ? 0xFFFFFFFF : 0x1FFFFFFF);
        c.drawRoundRect(r, 34 * k, 34 * k, shape);
        big.setTextAlign(android.graphics.Paint.Align.LEFT);
        big.setColor(focused ? DARK_TEXT : 0xB3FFFFFF);
        c.drawText(name, r.left + 40 * k, centreY(big, r.centerY()), big);
        big.setTextAlign(android.graphics.Paint.Align.RIGHT);
        big.setColor(focused ? DARK_TEXT : Theme.WHITE);
        c.drawText(fit(value, big, r.width() - 300 * k), r.right - 76 * k, centreY(big, r.centerY()), big);
        big.setColor(focused ? 0x99111114 : 0x80FFFFFF);
        big.setTextAlign(android.graphics.Paint.Align.CENTER);
        c.drawText("›", r.right - 40 * k, centreY(big, r.centerY()), big);
        big.setColor(Theme.WHITE);
    }

    private void drawSummary(Canvas c, RectF card, float cx, float shake) {
        c.drawText(L10n.t("Free window"), cx, card.top + 96 * k, head);
        c.drawText(L10n.t("When the TV can be used without the code"), cx, card.top + 148 * k, mid);
        float w = 940 * k, h = 82 * k, x = cx - w / 2, y = card.top + 200 * k;
        summaryLine(c, new RectF(x + shake, y, x + shake + w, y + h), L10n.t("Days"), daysLabel(days), mode == SUMMARY && line == L_DAYS);
        y += h + 16 * k;
        summaryLine(c, new RectF(x, y, x + w, y + h), L10n.t("From"), time(from), line == L_FROM);
        y += h + 16 * k;
        summaryLine(c, new RectF(x, y, x + w, y + h), L10n.t("To"), time(to), line == L_TO);
        y += h + 24 * k;
        if (!message.isEmpty()) c.drawText(message, cx, y + 10 * k, mid);
        else if (from == to) c.drawText(L10n.t("Same time twice means the whole day"), cx, y + 10 * k, small);
        y += 30 * k;
        String[] names = existing ? new String[]{L10n.t("Save"), L10n.t("Delete"), L10n.t("Cancel")} : new String[]{L10n.t("Save"), L10n.t("Cancel")};
        float bw = 260 * k, gap = 20 * k, bx = cx - (names.length * bw + (names.length - 1) * gap) / 2f;
        for (int i = 0; i < names.length; i++) {
            tile(c, new RectF(bx, y, bx + bw, y + 70 * k), names[i], line == L_BUTTONS && col == i, false, big, true);
            bx += bw + gap;
        }
        hint(c, card, L10n.t("Arrows choose, OK changes"));
    }

    private void drawDays(Canvas c, RectF card, float cx) {
        c.drawText(L10n.t("Which days?"), cx, card.top + 96 * k, head);
        c.drawText(L10n.t("OK ticks a day"), cx, card.top + 148 * k, mid);
        float dw = 128 * k, dh = 150 * k, gap = 14 * k, x = cx - (7 * dw + 6 * gap) / 2f, y = card.top + 200 * k;
        for (int d = 0; d < 7; d++) {
            RectF r = new RectF(x, y, x + dw, y + dh);
            boolean on = (days & (1 << d)) != 0;
            tile(c, r, dayName(d), dRow == 0 && dCol == d, on, big, false);
            // a tick under the name when the day is in: a clear yes or no without reading colours
            big.setColor(dRow == 0 && dCol == d ? DARK_TEXT : 0xE6FFFFFF);
            c.drawText(on ? "✓" : "–", r.centerX(), r.bottom - 34 * k, big);
            big.setColor(Theme.WHITE);
            x += dw + gap;
        }
        float pw = 300 * k;
        x = cx - (PRESETS.length * pw + (PRESETS.length - 1) * gap) / 2f;
        y += dh + 36 * k;
        for (int i = 0; i < PRESETS.length; i++) {
            tile(c, new RectF(x, y, x + pw, y + 70 * k), L10n.t(PRESET_NAMES[i]), dRow == 1 && dCol == i, (days & 0x7F) == PRESETS[i], big, true);
            x += pw + gap;
        }
        y += 70 * k + 36 * k;
        tile(c, new RectF(cx - 150 * k, y, cx + 150 * k, y + 70 * k), L10n.t("Done"), dRow == 2, false, big, true);
        hint(c, card, L10n.t("Arrows choose, OK confirms"));
    }

    private void drawTime(Canvas c, RectF card, float cx) {
        if (typing) {
            drawTyping(c, card, cx);
            return;
        }
        c.drawText(mode == FROM ? L10n.t("From what time?") : L10n.t("Until what time?"), cx, card.top + 96 * k, head);
        c.drawText(L10n.t("Hours and minutes"), cx, card.top + 148 * k, mid);
        spinner.draw(this, c, cx, card.top + 322 * k);
        tile(c, new RectF(cx - 190 * k, card.top + 515 * k, cx + 190 * k, card.top + 577 * k), L10n.t("OK to continue"), !onType, false, big, true);
        tile(c, new RectF(cx + 290 * k, card.top + 270 * k, cx + 590 * k, card.top + 374 * k), L10n.t("Type the time"), onType, false, big, false);
        hint(c, card, L10n.t("Up and down turn the number, left and right switch"));
    }

    private void drawTyping(Canvas c, RectF card, float cx) {
        c.drawText(mode == FROM ? L10n.t("From what time?") : L10n.t("Until what time?"), cx, card.top + 80 * k, head);
        int t = typedTime();
        c.drawText(typed.length() == 0 ? L10n.t("Type it like 530 for 5:30") : t < 0 ? L10n.t("That is not a time") : time(t), cx, card.top + 132 * k, mid);
        RectF box = new RectF(cx - 230 * k, card.top + 150 * k, cx + 230 * k, card.top + 262 * k);
        long since = SystemClock.uptimeMillis() - shakeAt;
        if (shakeAt != 0 && since < 420) {
            box.offset((float) (Math.sin(since / 35.0) * 16 * k * (1 - since / 420.0)), 0);
            postInvalidateOnAnimation();
        }
        shape.setStyle(android.graphics.Paint.Style.FILL);
        shape.setColor(0x1FFFFFFF);
        c.drawRoundRect(box, 28 * k, 28 * k, shape);
        c.drawText(typed.length() == 0 ? "_" : typed.toString(), box.centerX(), centreY(num, box.centerY()), num);
        float kw = 150 * k, kh = 70 * k, gap = 12 * k, x0 = cx - (3 * kw + 2 * gap) / 2f, y0 = card.top + 282 * k;
        for (int r = 0; r < 4; r++) {
            for (int col = 0; col < 3; col++) {
                int key = keyAt(r, col);
                String label = key == 10 ? "⌫" : key == 11 ? "OK" : String.valueOf(key);
                float x = x0 + col * (kw + gap), y = y0 + r * (kh + gap);
                tile(c, new RectF(x, y, x + kw, y + kh), label, keyRow == r && keyCol == col, false, big, false);
            }
        }
        hint(c, card, L10n.t("Arrows and OK, or the number keys"));
    }
}
