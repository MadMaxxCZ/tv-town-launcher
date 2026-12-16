package com.nareshjagriya.tvtown;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.View;

/**
 * What the lock cards share: a dark glass card in the middle of the screen, big tiles with one clear focus (white), and
 * keys that come either from the home helper ({@link #onKey}) or from normal focus ({@link #dispatchKeyEvent}). Sizes are
 * in 1920 x 1080 design pixels times {@link #k}. Everything is meant for a remote: up, down, left, right, OK, Back.
 */
abstract class TvCard extends View {

    static final int DARK_TEXT = 0xFF111114;

    final float k;
    final Paint plate = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), shape = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint head, big, mid, small, huge, num;

    TvCard(Context c) {
        super(c);
        k = c.getResources().getDisplayMetrics().widthPixels / 1920f;
        setFocusable(true);
        plate.setColor(0xF2141416);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, 1.5f * k));
        edge.setColor(0x38FFFFFF);
        head = Theme.font(c, 48 * k, 700);
        head.setTextAlign(Paint.Align.CENTER);
        big = Theme.font(c, 32 * k, 700);
        big.setTextAlign(Paint.Align.CENTER);
        mid = Theme.font(c, 30 * k, 400);
        mid.setTextAlign(Paint.Align.CENTER);
        mid.setColor(0xB3FFFFFF);
        small = Theme.font(c, 26 * k, 400);
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(0x99FFFFFF);
        huge = Theme.font(c, 120 * k, 700);
        huge.setTextAlign(Paint.Align.CENTER);
        num = Theme.font(c, 112 * k, 700);
        num.setTextAlign(Paint.Align.CENTER);
    }

    /** Every key press. True if the card took it; false only for volume, which the host lets through. */
    abstract boolean onKey(KeyEvent e);

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return onKey(e) || super.dispatchKeyEvent(e);
    }

    static boolean isVolume(int kc) {
        return kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN || kc == KeyEvent.KEYCODE_VOLUME_MUTE;
    }

    static boolean isOk(int kc) {
        return kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    static boolean isBack(int kc) {
        return kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_ESCAPE;
    }

    static boolean isArrow(int kc) {
        return kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    /** The digit a number key stands for, or -1. */
    static int digit(int kc) {
        if (kc >= KeyEvent.KEYCODE_0 && kc <= KeyEvent.KEYCODE_9) return kc - KeyEvent.KEYCODE_0;
        if (kc >= KeyEvent.KEYCODE_NUMPAD_0 && kc <= KeyEvent.KEYCODE_NUMPAD_9) return kc - KeyEvent.KEYCODE_NUMPAD_0;
        return -1;
    }

    static float centreY(Paint p, float y) {
        return y - (p.ascent() + p.descent()) / 2;
    }

    String fit(String s, Paint p, float width) {
        return android.text.TextUtils.ellipsize(s, new android.text.TextPaint(p), width, android.text.TextUtils.TruncateAt.END).toString();
    }

    /** The card plate, {@code w} x {@code h} design pixels, centred. */
    RectF plate(Canvas c, float w, float h) {
        float cw = w * k, ch = h * k, left = (getWidth() - cw) / 2f, top = (getHeight() - ch) / 2f;
        RectF card = new RectF(left, top, left + cw, top + ch);
        c.drawRoundRect(card, 40 * k, 40 * k, plate);
        c.drawRoundRect(card, 40 * k, 40 * k, edge);
        return card;
    }

    /**
     * A tile or pill. Focused: solid white with dark text, the one thing to look at. Selected (a choice that is on): a
     * lighter fill with an outline, so it still shows when the focus is elsewhere.
     */
    void tile(Canvas c, RectF r, String label, boolean focused, boolean selected, Paint font, boolean pill) {
        float rad = pill ? r.height() / 2 : 28 * k;
        shape.setStyle(Paint.Style.FILL);
        shape.setColor(focused ? 0xFFFFFFFF : selected ? 0x3DFFFFFF : 0x1FFFFFFF);
        c.drawRoundRect(r, rad, rad, shape);
        if (selected && !focused) {
            shape.setStyle(Paint.Style.STROKE);
            shape.setStrokeWidth(Math.max(1f, 2.5f * k));
            shape.setColor(0xE6FFFFFF);
            c.drawRoundRect(r, rad, rad, shape);
        }
        int old = font.getColor();
        font.setColor(focused ? DARK_TEXT : 0xE6FFFFFF);
        font.setTextAlign(Paint.Align.CENTER);
        c.drawText(fit(label, font, r.width() - 28 * k), r.centerX(), centreY(font, r.centerY()), font);
        font.setColor(old);
    }

    /** A solid triangle pointing up or down: the "this changes with up and down" hint. */
    void chevron(Canvas c, float cx, float cy, boolean up, float size, int color) {
        Path p = new Path();
        float s = size * k;
        if (up) {
            p.moveTo(cx - s, cy + s * 0.5f);
            p.lineTo(cx + s, cy + s * 0.5f);
            p.lineTo(cx, cy - s * 0.6f);
        } else {
            p.moveTo(cx - s, cy - s * 0.5f);
            p.lineTo(cx + s, cy - s * 0.5f);
            p.lineTo(cx, cy + s * 0.6f);
        }
        p.close();
        shape.setStyle(Paint.Style.FILL);
        shape.setColor(color);
        c.drawPath(p, shape);
    }
}
