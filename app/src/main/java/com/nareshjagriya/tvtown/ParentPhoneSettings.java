package com.nareshjagriya.tvtown;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;

/**
 * Screen time → Parent's phone: switch it on, the QR code that subscribes the parent's ntfy app to the TV's topic, a test
 * notification, and new topics. One pop-up pane of its own (up and down choose, OK does it). The server is ntfy.sh;
 * a different one can be put in the "server" key of the screentime_phone prefs but there is no text box for it here.
 */
final class ParentPhoneSettings implements GlassSheet.Pane {

    private static final int TOGGLE = 0, TEST = 1, NEW = 2, ROWS = 3;

    private final Activity act;
    private final float k;
    private final Paint title, line, small, btn, fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private Bitmap qr;
    private String qrFor = "";
    private int sel;
    private String status = "";
    private long statusUntil, armedAt;

    private ParentPhoneSettings(Activity a) {
        act = a;
        k = a.getResources().getDisplayMetrics().widthPixels / 1920f;
        NoirKit n = new NoirKit(a, k);
        title = n.inter(40, 800, -0.01f, Color.WHITE);
        line = n.inter(25, 600, 0, Color.WHITE);
        small = n.inter(21, 500, 0, Frost.MUTE);
        btn = n.inter(26, 700, 0, Color.WHITE);
        btn.setTextAlign(Paint.Align.CENTER);
    }

    /** The pop-up sheet; the caller lays it out and shows it. */
    static GlassSheet sheet(Activity a, GlassKit kit, @Nullable GlassSheet parent) {
        GlassSheet s = new GlassSheet(kit, L10n.t("Parent's phone"), WheelArt.Glyph.KEY, "stphone", "");
        s.solo = new ParentPhoneSettings(a);
        s.popupW = 1180;
        s.soloH = 660;
        s.parent = parent;
        return s;
    }

    private void say(String text) {
        status = text;
        statusUntil = SystemClock.uptimeMillis() + 5000;
        redraw();
    }

    /** The screen is drawn by whoever hosts the sheet; an answer from the network asks every view to draw again. */
    private void redraw() {
        View v = act.findViewById(android.R.id.content);
        if (v != null) invalidateAll(v);
    }

    private static void invalidateAll(View v) {
        v.invalidate();
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) invalidateAll(((ViewGroup) v).getChildAt(i));
    }

    // ---- keys ---------------------------------------------------------------------------------------------------

    @Override
    public boolean key(int keyCode) {
        Context c = act;
        boolean ok = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
        else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(ROWS - 1, sel + 1);
        else if (sel == TOGGLE && (ok || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            ParentPhone.setEnabled(c, !ParentPhone.enabled(c));
        } else if (ok && sel == TEST) {
            if (!ParentPhone.enabled(c)) say(L10n.t("Switch it on first"));
            else {
                say(L10n.t("Sending..."));
                ParentPhone.testNotification(c, good -> say(good ? L10n.t("Sent. Check the phone") : L10n.t("Could not send. Is the TV online?")));
            }
        } else if (ok && sel == NEW) {
            if (SystemClock.uptimeMillis() - armedAt > 4000) {   // twice, so a slip does not cut the phone off
                armedAt = SystemClock.uptimeMillis();
                say(L10n.t("Press OK again: the phone must scan the new code"));
            } else {
                armedAt = 0;
                ParentPhone.regenerate(c);
                say(L10n.t("New topics made. Scan the code again"));
            }
        } else {
            return false;   // Left, Right elsewhere and Back: the sheet's own (Back closes)
        }
        redraw();
        return true;
    }

    // ---- drawing ------------------------------------------------------------------------------------------------

    private void button(Canvas c, float x, float y, float w, String text, @Nullable String value, boolean focused) {
        r.set(x, y, x + w, y + 70 * k);
        fill.setShader(null);
        fill.setColor(focused ? 0xFFFFFFFF : 0x24FFFFFF);
        c.drawRoundRect(r, 35 * k, 35 * k, fill);
        btn.setColor(focused ? 0xFF111114 : 0xE6FFFFFF);
        btn.setTextAlign(Paint.Align.LEFT);
        c.drawText(text, x + 30 * k, r.centerY() + 9 * k, btn);
        if (value != null) {
            btn.setTextAlign(Paint.Align.RIGHT);
            c.drawText(value, x + w - 30 * k, r.centerY() + 9 * k, btn);
        }
    }

    @Override
    public void draw(Canvas c, RectF area, float e, boolean focused) {
        int a = Math.round(255 * e);
        float x = area.left + 48 * k, y = area.top + 78 * k;
        title.setAlpha(a);
        c.drawText(L10n.t("Parent's phone"), x, y, title);
        small.setAlpha(Math.round(Color.alpha(Frost.MUTE) * e));
        small.setTextAlign(Paint.Align.LEFT);
        c.drawText(L10n.t("The child asks for minutes; the parent taps Allow in a notification."), x, y + 44 * k, small);

        boolean on = ParentPhone.enabled(act);
        float bw = 520 * k, by = y + 90 * k;
        button(c, x, by, bw, L10n.t("Ask a parent"), on ? act.getString(R.string.on) : act.getString(R.string.off), focused && sel == TOGGLE);
        button(c, x, by + 84 * k, bw, L10n.t("Send a test notification"), null, focused && sel == TEST);
        button(c, x, by + 168 * k, bw, L10n.t("Make new topics"), null, focused && sel == NEW);
        if (SystemClock.uptimeMillis() < statusUntil) {
            line.setAlpha(a);
            c.drawText(android.text.TextUtils.ellipsize(status, new android.text.TextPaint(line), bw + 40 * k, android.text.TextUtils.TruncateAt.END).toString(),
                    x, by + 168 * k + 120 * k, line);
            redrawSoon();
        }
        String[] steps = {L10n.t("1. Scan the code with the phone's camera."), L10n.t("2. In ntfy tap Subscribe."),
                L10n.t("3. Turn on Instant delivery for the topic.")};
        small.setAlpha(a);
        for (int i = 0; i < steps.length; i++) c.drawText(steps[i], x, by + 168 * k + 170 * k + i * 32 * k, small);
        c.drawText(L10n.t("Server: ntfy.sh"), x, area.bottom - 28 * k, small);

        float qs = 290 * k, qx = area.right - 64 * k - qs, qy = y + 40 * k;
        String link = on ? ParentPhone.pairLink(act) : "";
        if (!link.isEmpty() && !link.equals(qrFor)) {
            qr = PhoneKeyboard.qrFor(link, Math.round(qs));
            qrFor = link;
        }
        if (on && qr != null) {
            r.set(qx - 16 * k, qy - 16 * k, qx + qs + 16 * k, qy + qs + 16 * k);
            fill.setColor(Color.WHITE);
            fill.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, 0xFF7C5CFF, 0xFF2EC4B6, Shader.TileMode.CLAMP));
            fill.setAlpha(a);
            c.drawRoundRect(r, 26 * k, 26 * k, fill);
            fill.setShader(null);
            r.inset(5 * k, 5 * k);
            fill.setColor(Color.WHITE);
            fill.setAlpha(a);
            c.drawRoundRect(r, 21 * k, 21 * k, fill);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            p.setAlpha(a);
            c.drawBitmap(qr, qx, qy, p);
            small.setTextAlign(Paint.Align.CENTER);
            small.setTextSize(18 * k);
            c.drawText(ParentPhone.askTopic(act), qx + qs / 2, qy + qs + 56 * k, small);
            small.setTextSize(21 * k);
            small.setTextAlign(Paint.Align.LEFT);
        } else {
            small.setTextAlign(Paint.Align.CENTER);
            c.drawText(L10n.t("Switch it on to see the code"), qx + qs / 2, qy + qs / 2, small);
            small.setTextAlign(Paint.Align.LEFT);
        }
    }

    /** Draws once more when the message is due to go away. */
    private void redrawSoon() {
        act.findViewById(android.R.id.content).postDelayed(this::redraw, Math.max(100, statusUntil - SystemClock.uptimeMillis() + 50));
    }
}
