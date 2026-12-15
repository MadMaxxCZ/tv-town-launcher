package com.nareshjagriya.tvtown;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;

/**
 * The card for choosing a new code, twice, that {@link UnlockPanel} can't be. It looks like the unlock card (same plate,
 * same dots, and no sign of which arrow was pressed) and takes its keys the same way: {@link #onKey} for a host that has
 * no focus, and {@link #dispatchKeyEvent} when TV Town's own screen hosts it.
 */
final class ScreenLockCard extends View {

    interface Host {
        /** The card is finished: the new code, typed the same twice. */
        void onDone(String value);

        /** Back with nothing left to undo. */
        void onCancel();
    }

    private static final int MAX_CODE = 8;
    private static final long SHAKE_MS = 420;

    private final Host host;
    private final float k;
    private final Paint plate = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), shape = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint head, mid, small;
    private final StringBuilder typed = new StringBuilder();

    private String first = "";   // the first entry, while the second is typed
    private String message = "";
    private long shakeAt;

    ScreenLockCard(Context c, Host host) {
        super(c);
        this.host = host;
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
        setKey(kc, ok, back);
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

    // ---- drawing ------------------------------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float cw = 1100 * k, ch = 640 * k, left = (w - cw) / 2f, top = (h - ch) / 2f;
        RectF card = new RectF(left, top, left + cw, top + ch);
        c.drawRoundRect(card, 40 * k, 40 * k, plate);
        c.drawRoundRect(card, 40 * k, 40 * k, edge);
        float cx = card.centerX(), room = card.width() - 100 * k;
        c.drawText(fit(first.isEmpty() ? L10n.t("Choose a code") : L10n.t("Enter it again"), head, room), cx, card.top + 110 * k, head);
        c.drawText(fit(message.isEmpty() ? L10n.t("4 to 8 arrows on the remote. Six or more is safer") : message, mid, room), cx, card.top + 168 * k, mid);
        drawDots(c, cx, card.top + 320 * k);
        c.drawText(fit(L10n.t("Press OK when done, Back to start again"), mid, room), cx, card.top + 450 * k, mid);
        c.drawText(L10n.t("Back to cancel"), cx, card.top + 570 * k, small);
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
