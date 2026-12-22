package com.nareshjagriya.tvtown;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;

/**
 * Signing in to Trakt: a big QR code that opens Trakt's page with the code already filled in, and beside it the
 * address and the code in large letters, for typing by hand. OK or Back closes it.
 */
final class TraktPane implements GlassSheet.Pane {

    private final float k;
    private final String address, code;
    /** What the QR code holds: the sign-in page with the code on the end. */
    final String link;
    private final Paint title, text, strong, big, box = new Paint(Paint.ANTI_ALIAS_FLAG), crisp = new Paint();
    private Bitmap qr;
    /** A line at the foot: waiting, or why it won't work. */
    String status;

    TraktPane(Context c, float k, Trakt.Code code) {
        this.k = k;
        this.code = code.user;
        this.address = code.url.replace("https://", "");
        this.link = code.url.replaceAll("/+$", "") + "/" + code.user;
        NoirKit nk = new NoirKit(c, k);
        title = nk.inter(46, 700, -0.01f, Color.WHITE);
        text = nk.inter(30, 500, 0, Frost.MUTE);
        strong = nk.inter(40, 600, 0, Color.WHITE);
        big = nk.inter(116, 700, 0.08f, Color.WHITE);
        status = L10n.t("Waiting for you to confirm… this page then closes by itself.");
    }

    @Override
    public void draw(Canvas c, RectF area, float e, boolean focused) {
        int a = Math.round(255 * e);
        float side = 460 * k, qx = area.right - 70 * k - side, qy = area.centerY() - side / 2 - 24 * k;
        box.setColor(Color.WHITE);
        box.setAlpha(a);
        c.drawRoundRect(new RectF(qx, qy, qx + side, qy + side), 28 * k, 28 * k, box);
        int inner = Math.round(side - 40 * k);
        if (qr == null) qr = PhoneKeyboard.qrFor(link, inner);
        crisp.setAlpha(a);
        if (qr != null) c.drawBitmap(qr, qx + 20 * k, qy + 20 * k, crisp);

        float x = area.left + 70 * k, room = qx - x - 60 * k;
        for (Paint p : new Paint[]{title, text, strong, big}) p.setAlpha(a);
        c.drawText(L10n.t("Sign in to Trakt"), x, area.top + 100 * k, title);
        line(c, L10n.t("Scan the QR code with your phone"), x, area.top + 180 * k, room, strong);
        line(c, L10n.t("The code is already filled in."), x, area.top + 228 * k, room, text);
        line(c, L10n.t("Or type this address:"), x, area.top + 312 * k, room, text);
        line(c, address, x, area.top + 364 * k, room, strong);
        line(c, L10n.t("and this code:"), x, area.top + 424 * k, room, text);
        float was = big.getTextSize();
        if (big.measureText(code) > room) big.setTextSize(was * room / big.measureText(code));
        c.drawText(code, x, area.top + 544 * k, big);
        big.setTextSize(was);
        line(c, status, x, area.bottom - 44 * k, area.width() - 140 * k, text);
    }

    private static void line(Canvas c, String s, float x, float y, float room, Paint p) {
        c.drawText(TextUtils.ellipsize(s, new TextPaint(p), room, TextUtils.TruncateAt.END).toString(), x, y, p);
    }

    @Override
    public boolean key(int keyCode) {
        return false;
    }
}
