package com.nareshjagriya.tvtown;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;

import androidx.annotation.Nullable;

/**
 * Screen time → Set up from phone: the QR code of the hidden parent page (the phone remote's address plus /p). It sits
 * behind the Screen time settings, which are behind the TV code, so children never get to see it. Nothing here to press:
 * Back closes the pane.
 */
final class ParentWebSettings implements GlassSheet.Pane {

    private final Activity act;
    private final float k;
    private final Paint title, line, small, warn, fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private Bitmap qr;
    private String qrFor = "";

    private ParentWebSettings(Activity a) {
        act = a;
        k = a.getResources().getDisplayMetrics().widthPixels / 1920f;
        NoirKit n = new NoirKit(a, k);
        title = n.inter(40, 800, -0.01f, Color.WHITE);
        line = n.inter(25, 600, 0, Color.WHITE);
        small = n.inter(21, 500, 0, Frost.MUTE);
        warn = n.inter(22, 600, 0, 0xFFFFB86B);
        if (Features.on(a, Features.PHONE)) PhoneLink.start(a);   // the page is served by the phone remote
    }

    /** The pop-up sheet; the caller lays it out and shows it. */
    static GlassSheet sheet(Activity a, GlassKit kit, @Nullable GlassSheet parent) {
        GlassSheet s = new GlassSheet(kit, L10n.t("Set up from phone"), WheelArt.Glyph.TV, "stweb", "");
        s.solo = new ParentWebSettings(a);
        s.popupW = 1180;
        s.soloH = 600;
        s.parent = parent;
        return s;
    }

    @Override
    public boolean key(int keyCode) {
        return false;   // nothing to choose; Back is the sheet's own
    }

    @Override
    public void draw(Canvas c, RectF area, float e, boolean focused) {
        int a = Math.round(255 * e);
        float x = area.left + 48 * k, y = area.top + 78 * k;
        title.setAlpha(a);
        c.drawText(L10n.t("Set up from phone"), x, y, title);
        small.setAlpha(Math.round(Color.alpha(Frost.MUTE) * e));
        small.setTextAlign(Paint.Align.LEFT);
        c.drawText(L10n.t("Free times, breaks and limits from the parent's phone."), x, y + 44 * k, small);

        boolean on = Features.on(act, Features.PHONE);
        String url = on ? ParentWeb.url(act) : null;
        float qs = 290 * k, qx = area.right - 64 * k - qs, qy = y + 40 * k;

        String[] steps = {L10n.t("1. Scan the code with the phone's camera."), L10n.t("2. Save the page to the phone's home screen."),
                L10n.t("3. Children can't see it. The code protects it.")};
        float sy = y + 110 * k;
        line.setAlpha(a);
        for (int i = 0; i < steps.length; i++) {
            c.drawText(android.text.TextUtils.ellipsize(steps[i], new android.text.TextPaint(line), qx - x - 40 * k, android.text.TextUtils.TruncateAt.END).toString(),
                    x, sy + i * 58 * k, line);
        }
        small.setAlpha(a);
        c.drawText(L10n.t("Same Wi-Fi as the TV."), x, sy + 3 * 58 * k + 10 * k, small);
        if (!on) {
            warn.setAlpha(a);
            c.drawText(L10n.t("The phone remote is switched off, so this page won't work."), x, sy + 3 * 58 * k + 60 * k, warn);
            c.drawText(L10n.t("Switch it on in Phone remote."), x, sy + 3 * 58 * k + 94 * k, warn);
        }

        if (url != null && !url.equals(qrFor)) {
            qr = PhoneKeyboard.qrFor(url, Math.round(qs));
            qrFor = url;
        }
        small.setTextAlign(Paint.Align.CENTER);
        if (url != null && qr != null) {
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
        } else {
            c.drawText(on ? L10n.t("No network") : "", qx + qs / 2, qy + qs / 2, small);
        }
        small.setTextAlign(Paint.Align.LEFT);
    }
}
