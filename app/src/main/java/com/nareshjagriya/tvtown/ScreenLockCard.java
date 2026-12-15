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
 * The small cards of the Screen time settings that {@link UnlockPanel} can't be: choosing a new code (twice), typing the
 * 10-digit recovery code, and showing a new recovery code. They look like the unlock card (same plate, same dots, and no
 * sign of which arrow was pressed) and take their keys the same way: {@link #onKey} for a host that has no focus, and
 * {@link #dispatchKeyEvent} when TV Town's own screen hosts it.
 */
final class ScreenLockCard extends View {

    interface Host {
        /** The card is finished: the new code (SET_CODE), the recovery code that was right (RECOVERY_IN), or "" (SHOW_RECOVERY). */
        void onDone(String value);

        /** Back with nothing left to undo. */
        void onCancel();
    }

    static final int SET_CODE = 0, RECOVERY_IN = 1, SHOW_RECOVERY = 2;
    private static final int MAX_CODE = 8, DIGITS = 10;
    private static final long SHAKE_MS = 420;

    private final Host host;
    private final int mode;
    private final String shown;   // SHOW_RECOVERY: the code
    private final float k;
    private final Paint plate = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), shape = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint head, mid, small, digit, huge;
    private final StringBuilder typed = new StringBuilder();

    private String first = "";   // SET_CODE: the first entry, while the second is typed
    private String message = "";
    private int cur;             // RECOVERY_IN: the digit offered for the next box
    private long shakeAt;

    ScreenLockCard(Context c, int mode, @Nullable String shown, Host host) {
        super(c);
        this.host = host;
        this.mode = mode;
        this.shown = shown == null ? "" : shown;
        k = c.getResources().getDisplayMetrics().widthPixels / 1920f;
        setFocusable(true);
        plate.setColor(0xF2141416);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, 1.5f * k));
        edge.setColor(0x38FFFFFF);
        head = Theme.font(c, 44 * k, 700);
        head.setTextAlign(Paint.Align.CENTER);
        mid = Theme.font(c, 30 * k, 400);
        mid.setTextAlign(Paint.Align.CENTER);
        mid.setColor(0xB3FFFFFF);
        small = Theme.font(c, 24 * k, 400);
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(0x99FFFFFF);
        digit = Theme.font(c, 48 * k, 700);
        digit.setTextAlign(Paint.Align.CENTER);
        huge = Theme.font(c, 84 * k, 700);
        huge.setTextAlign(Paint.Align.CENTER);
    }

    // ---- keys ---------------------------------------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return onKey(e) || super.dispatchKeyEvent(e);
    }

    /** True if the card took the key (everything but volume). */
    boolean onKey(KeyEvent e) {
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN || kc == KeyEvent.KEYCODE_VOLUME_MUTE) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (e.getRepeatCount() > 0) return true;   // a held button counts once
        boolean ok = kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean back = kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_ESCAPE;
        if (mode == SET_CODE) setKey(kc, ok, back);
        else if (mode == RECOVERY_IN) digitKey(kc, ok, back);
        else if (ok) host.onDone("");   // a recovery code left unwritten must not be dismissed by a stray Back
        invalidate();
        return true;
    }

    private void setKey(int kc, boolean ok, boolean back) {
        boolean arrow = kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (back) {
            if (typed.length() > 0) typed.setLength(0);
            else if (!first.isEmpty()) {   // one step back: choose again
                first = "";
                message = "";
            } else host.onCancel();
        } else if (arrow) {
            if (typed.length() < MAX_CODE) typed.append(kc == KeyEvent.KEYCODE_DPAD_UP ? 'U' : kc == KeyEvent.KEYCODE_DPAD_DOWN ? 'D' : kc == KeyEvent.KEYCODE_DPAD_LEFT ? 'L' : 'R');
        } else if (ok) {
            String code = typed.toString();
            typed.setLength(0);
            if (!ScreenTime.validCode(code)) {
                shakeAt = SystemClock.uptimeMillis();
                message = L10n.t("Use 4 to 8 arrows");
            } else if (first.isEmpty()) {
                first = code;
                message = "";
            } else if (first.equals(code)) {
                host.onDone(code);
            } else {   // not the same: from the start
                first = "";
                shakeAt = SystemClock.uptimeMillis();
                message = L10n.t("They were not the same. Choose again");
            }
        }
    }

    private void digitKey(int kc, boolean ok, boolean back) {
        if (ScreenTime.coolDownLeftMs(getContext()) > 0 && !back) return;   // nothing counts while waiting
        if (back || kc == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (typed.length() > 0) typed.setLength(typed.length() - 1);
            else if (back) host.onCancel();
        } else if (kc >= KeyEvent.KEYCODE_0 && kc <= KeyEvent.KEYCODE_9) {
            if (typed.length() < DIGITS) typed.append((char) ('0' + kc - KeyEvent.KEYCODE_0));
        } else if (kc >= KeyEvent.KEYCODE_NUMPAD_0 && kc <= KeyEvent.KEYCODE_NUMPAD_9) {
            if (typed.length() < DIGITS) typed.append((char) ('0' + kc - KeyEvent.KEYCODE_NUMPAD_0));
        } else if (kc == KeyEvent.KEYCODE_DPAD_UP) {
            cur = (cur + 1) % 10;
        } else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            cur = (cur + 9) % 10;
        } else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT || ok && typed.length() < DIGITS) {
            if (typed.length() < DIGITS) typed.append((char) ('0' + cur));
        } else if (ok) {   // all ten: check them
            String digits = typed.toString();
            typed.setLength(0);
            if (ScreenTime.verifyRecovery(getContext(), digits)) host.onDone(digits);
            else shakeAt = SystemClock.uptimeMillis();
        }
    }

    // ---- drawing ------------------------------------------------------------------------------------------------

    private static float centreY(Paint p, float y) {
        return y - (p.ascent() + p.descent()) / 2;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float cw = 1100 * k, ch = 640 * k, left = (w - cw) / 2f, top = (h - ch) / 2f;
        RectF card = new RectF(left, top, left + cw, top + ch);
        c.drawRoundRect(card, 40 * k, 40 * k, plate);
        c.drawRoundRect(card, 40 * k, 40 * k, edge);
        float cx = card.centerX(), room = card.width() - 100 * k;
        if (mode == SET_CODE) {
            c.drawText(fit(first.isEmpty() ? L10n.t("Choose a code") : L10n.t("Enter it again"), head, room), cx, card.top + 110 * k, head);
            c.drawText(fit(message.isEmpty() ? L10n.t("4 to 8 arrows on the remote. Six or more is safer") : message, mid, room), cx, card.top + 168 * k, mid);
            drawDots(c, cx, card.top + 320 * k);
            c.drawText(fit(L10n.t("Press OK when done, Back to start again"), mid, room), cx, card.top + 450 * k, mid);
        } else if (mode == RECOVERY_IN) {
            c.drawText(fit(L10n.t("Recovery code"), head, room), cx, card.top + 110 * k, head);
            c.drawText(fit(L10n.t("The 10 digits you wrote down"), mid, room), cx, card.top + 168 * k, mid);
            drawDigits(c, cx, card.top + 320 * k);
            long wait = ScreenTime.coolDownLeftMs(getContext());
            if (wait > 0) {
                long s = (wait + 999) / 1000;
                c.drawText(String.format(L10n.t("Try again in %s"), String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)), cx, card.top + 450 * k, mid);
                postInvalidateDelayed(250);
            } else {
                c.drawText(fit(L10n.t("Number keys, or up and down then OK. OK checks all ten"), mid, room), cx, card.top + 450 * k, mid);
            }
        } else {
            c.drawText(fit(L10n.t("Write down your recovery code"), head, room), cx, card.top + 110 * k, head);
            c.drawText(fit(L10n.t("It opens the settings if you forget the code. It is shown only now"), mid, room), cx, card.top + 168 * k, mid);
            String g = shown.length() == DIGITS ? shown.substring(0, 5) + "  " + shown.substring(5) : shown;
            c.drawText(g, cx, centreY(huge, card.top + 320 * k), huge);
            c.drawText(L10n.t("Press OK when you have written it down"), cx, card.top + 450 * k, mid);
        }
        if (mode != SHOW_RECOVERY) c.drawText(L10n.t("Back to cancel"), cx, card.top + 570 * k, small);
    }

    /** Empty rings for the free places, white dots for the arrows so far: the same for every arrow. */
    private void drawDots(Canvas c, float cx, float y) {
        float dx = shakeX();
        int slots = Math.max(6, typed.length()), filled = typed.length();
        float gap = 64 * k, r = 15 * k, x0 = cx + dx - (slots - 1) * gap / 2f;
        for (int i = 0; i < slots; i++) {
            if (i < filled) {
                shape.setStyle(Paint.Style.FILL);
                shape.setColor(0xFFFFFFFF);
                c.drawCircle(x0 + i * gap, y, r, shape);
            } else {
                shape.setStyle(Paint.Style.STROKE);
                shape.setStrokeWidth(Math.max(1f, 2.5f * k));
                shape.setColor(0x66FFFFFF);
                c.drawCircle(x0 + i * gap, y, r - 1.5f * k, shape);
            }
        }
    }

    /** Ten boxes in two groups of five: what is typed, then the offered digit (dim) in the next box. */
    private void drawDigits(Canvas c, float cx, float y) {
        float dx = shakeX(), box = 72 * k, gap = 12 * k, group = 36 * k;
        float total = DIGITS * box + (DIGITS - 1) * gap + group;
        float x = cx + dx - total / 2f;
        for (int i = 0; i < DIGITS; i++) {
            if (i == 5) x += group;
            RectF r = new RectF(x, y - box * 0.62f, x + box, y + box * 0.62f);
            boolean next = i == typed.length();
            shape.setStyle(Paint.Style.FILL);
            shape.setColor(next ? 0x38FFFFFF : 0x1FFFFFFF);
            c.drawRoundRect(r, 14 * k, 14 * k, shape);
            if (next) {
                shape.setStyle(Paint.Style.STROKE);
                shape.setStrokeWidth(Math.max(1f, 2f * k));
                shape.setColor(0xCCFFFFFF);
                c.drawRoundRect(r, 14 * k, 14 * k, shape);
            }
            if (i < typed.length()) {
                digit.setColor(Theme.WHITE);
                c.drawText(String.valueOf(typed.charAt(i)), r.centerX(), centreY(digit, r.centerY()), digit);
            } else if (next) {
                digit.setColor(0x80FFFFFF);
                c.drawText(String.valueOf(cur), r.centerX(), centreY(digit, r.centerY()), digit);
            }
            x += box + gap;
        }
    }

    private float shakeX() {
        long since = SystemClock.uptimeMillis() - shakeAt;
        if (shakeAt == 0 || since >= SHAKE_MS) return 0;
        postInvalidateOnAnimation();
        return (float) (Math.sin(since / 35.0) * 22 * k * (1 - since / (double) SHAKE_MS));
    }

    private String fit(String s, Paint p, float width) {
        return android.text.TextUtils.ellipsize(s, new android.text.TextPaint(p), width, android.text.TextUtils.TruncateAt.END).toString();
    }
}
