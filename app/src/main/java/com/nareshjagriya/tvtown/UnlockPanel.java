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
 * The lock screen's card, in three plain steps: pick how long, choose how to unlock (the code from the remote's arrows,
 * or ask a parent's phone), then do it. One view, hosted both in the
 * home helper's overlay window (which only gets keys through its onKeyEvent, so the host calls {@link #onKey}) and in
 * TV Town's own screens (which get keys through normal focus: {@link #dispatchKeyEvent} hands them to onKey as well).
 * It never depends on view focus or on touch.
 *
 * Every arrow adds the same dot, with no sound, glow or movement that depends on the direction, so the code can't be
 * read off the screen. Give it the whole screen (MATCH_PARENT): the card is drawn in the middle, sized for 720p/1080p.
 */
final class UnlockPanel extends View {

    interface Host {
        /** The code was right and minutes were chosen: minutes is -1 for "until end of day". wholeTv: unlock the TV, not just the app. */
        void onUnlocked(int minutes, boolean wholeTv);

        /** codeOnly mode: the code was right. */
        default void onCodeOk() {
        }

        /** break mode: the break ran out by itself. */
        default void onBreakOver() {
        }

        /** A parent allowed minutes from their phone ({@link ParentPhone} has already saved the grant): unlock like a right code. */
        default void onParentApproved(int minutes) {
        }

        /** Back pressed with nothing typed (or on the minutes): the host goes back to where the child came from. */
        void onCancel();
    }

    // PICK: how long. HOW: code or ask a parent (only when asking is on). CODE: the arrows. WAIT: a parent's phone has the request.
    private static final int CODE = 0, PICK = 1, CUSTOM = 2, HOW = 3, WAIT = 4, BREAK = 5;
    private static final int[] PRESETS = {15, 30, 60, 120};
    // the chips: the presets, then these two
    private static final int CUSTOM_CHIP = PRESETS.length, DAY_CHIP = PRESETS.length + 1, CHIPS = PRESETS.length + 2;
    private static final int MAX_CODE = 8, MIN_CUSTOM = 5, MAX_CUSTOM = 600;
    private static final long SHAKE_MS = 420;

    private final Host host;
    private final float k;
    private final Paint plate = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shape = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint head, big, small, mid, huge;
    private final StringBuilder code = new StringBuilder();

    private String title = "", subtitle = "", cancelLabel = "";
    private boolean codeOnly, opaque = true, showScope, wholeTv = true;
    @Nullable
    private Runnable settings;

    /** Break mode: ms left of the break (null: not a break), and the short tips shown while it lasts. */
    @Nullable
    private java.util.function.LongSupplier breakLeft;
    private boolean breakOverSent;
    private static final String[] TIPS = {"Stretch your legs", "Have a glass of water", "Look out of the window"};

    private int step = PICK;
    private int row = 1, chip;   // PICK: which row (0 = app/TV choice, 1 = the chips, 2 = Settings) and chip
    private int custom = 30;
    private int chosen = 30;     // the minutes picked (END_OF_DAY: until midnight)
    private int how;             // HOW: 0 = the code, 1 = ask a parent
    private long shakeAt;
    // Ask a parent: on only when the host gave a scope; it is the second choice of the HOW step.
    @Nullable
    private String askScope, askLabel;
    private int askToken;
    // OK on a code: the dots fill up to the full row before it is checked, so a short code can't be told from a long one.
    @Nullable
    private String submitting;
    private int paddedDots;
    private String notice = "";   // how the last request ended, shown on the HOW step until a key is pressed

    UnlockPanel(Context c, Host host) {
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
        big = Theme.font(c, 28 * k, 700);
        mid = Theme.font(c, 30 * k, 400);
        mid.setTextAlign(Paint.Align.CENTER);
        mid.setColor(0xB3FFFFFF);
        small = Theme.font(c, 24 * k, 400);
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(0x99FFFFFF);
        huge = Theme.font(c, 120 * k, 700);
        huge.setTextAlign(Paint.Align.CENTER);
    }

    // ---- what the host sets -------------------------------------------------------------------------------------

    /** The heading ("SmartTube is locked") and the line under it ("Free window starts tomorrow at 7:00"; may be empty). */
    void setTexts(String title, @Nullable String subtitle) {
        this.title = title == null ? "" : title;
        this.subtitle = subtitle == null ? "" : subtitle;
        invalidate();
    }

    /** True: a right code calls {@link Host#onCodeOk} at once, without the minutes step (entering the TV's settings). */
    void setCodeOnly(boolean codeOnly) {
        this.codeOnly = codeOnly;
        if (step == PICK || step == CODE) step = firstStep();
    }

    /** Where the card starts: the break's countdown, the plain code (settings), or the choice of how long. */
    private int firstStep() {
        return breakLeft != null ? BREAK : codeOnly ? CODE : PICK;
    }

    /** Shows "Only this app / Whole TV" on the minutes step, starting on {@code wholeTv}. Hidden, onUnlocked gets {@code wholeTv}. */
    void setScopeChoice(boolean show, boolean wholeTv) {
        showScope = show;
        this.wholeTv = wholeTv;
        row = 1;
    }

    /**
     * Break mode: a big countdown instead of the code. OK goes on to the code (set {@link #setCodeOnly}), which ends the
     * break early; Back goes back to the countdown, and from there the host's onCancel. null leaves the mode.
     */
    void setBreak(@Nullable java.util.function.LongSupplier left) {
        breakLeft = left;
        breakOverSent = false;
        code.setLength(0);
        step = firstStep();
        invalidate();
    }

    /** An extra "Settings" button under the minutes (null hides it). */
    void setSettingsButton(@Nullable Runnable onSettings) {
        settings = onSettings;
    }

    /**
     * Offers "Ask a parent" next to the code: the answer unlocks {@code scope} (a package or ScreenTime.TV). Call only
     * when {@link ParentPhone#ready} and the scope is not the TV's settings; null turns it off. {@code label} is the app's name.
     */
    void setParentAsk(@Nullable String scope, @Nullable String label) {
        askScope = scope;
        askLabel = label;
    }

    /** What Back does on an empty code, in words ("Back to TV Town"); empty shows nothing. Already translated. */
    void setCancelLabel(@Nullable String label) {
        cancelLabel = label == null ? "" : label;
        invalidate();
    }

    /** False: only the card is drawn, over whatever is behind (TV Town's own screens); true (default): a solid dark screen. */
    void setOpaque(boolean opaque) {
        this.opaque = opaque;
        invalidate();
    }

    /** Back to an empty code. Call whenever it is shown again. */
    void reset() {
        stopPadding();
        stopAsking();
        notice = "";
        code.setLength(0);
        step = firstStep();
        breakOverSent = false;
        row = 1;
        chip = 0;
        custom = 30;
        chosen = 30;
        how = 0;
        shakeAt = 0;
        invalidate();
    }

    private final Runnable padStep = new Runnable() {
        @Override
        public void run() {
            if (submitting == null) return;
            if (paddedDots < MAX_CODE) {
                paddedDots++;
                invalidate();
                postDelayed(this, 90);
            } else {
                String typed = submitting;
                submitting = null;
                code.setLength(0);
                checkCode(typed);
                invalidate();
            }
        }
    };

    private void stopPadding() {
        removeCallbacks(padStep);
        submitting = null;
    }

    private void stopAsking() {
        askToken++;   // an answer still on its way is ignored
        if (step == WAIT) ParentPhone.cancel();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopPadding();
        if (step == WAIT) {   // the lock went away: stop polling
            askToken++;
            ParentPhone.cancel();
            step = HOW;
        }
    }

    // ---- keys ---------------------------------------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return onKey(e) || super.dispatchKeyEvent(e);
    }

    /**
     * Every key press for the panel. True if it took the key (all of them, so nothing reaches the app behind), false for
     * volume, which the host lets through.
     */
    boolean onKey(KeyEvent e) {
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN || kc == KeyEvent.KEYCODE_VOLUME_MUTE) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        boolean arrow = kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (e.getRepeatCount() > 0 && !(step == CUSTOM && arrow)) return true;
        notice = "";   // a held button counts once, except the number
        boolean ok = kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean back = kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_ESCAPE;
        if (step == BREAK) breakKey(ok, back);
        else if (step == CODE) codeKey(kc, arrow, ok, back);
        else if (step == PICK) pickKey(kc, ok, back);
        else if (step == HOW) howKey(kc, ok, back);
        else if (step == WAIT) {
            if (back) {   // Back gives up waiting
                stopAsking();
                step = HOW;
            }
        } else customKey(kc, ok, back);
        invalidate();
        return true;
    }

    private void breakKey(boolean ok, boolean back) {
        if (back) host.onCancel();
        else if (ok) step = CODE;
    }

    private void codeKey(int kc, boolean arrow, boolean ok, boolean back) {
        if (submitting != null) return;   // the dots are filling up
        boolean waiting = ScreenTime.coolDownLeftMs(getContext()) > 0;
        if (back) {
            if (code.length() > 0) code.setLength(0);
            else if (codeOnly) {
                if (breakLeft != null) step = BREAK;
                else host.onCancel();
            } else step = askScope != null ? HOW : PICK;   // back to the choice, where the parent's phone waits
        } else if (waiting) {
            return;   // no code counts while waiting
        } else if (arrow) {
            if (code.length() < MAX_CODE) code.append(kc == KeyEvent.KEYCODE_DPAD_UP ? 'U' : kc == KeyEvent.KEYCODE_DPAD_DOWN ? 'D' : kc == KeyEvent.KEYCODE_DPAD_LEFT ? 'L' : 'R');
        } else if (ok) {
            String typed = code.toString();
            if (!ScreenTime.validCode(typed)) {   // too short: not a try, nothing counted
                code.setLength(0);
                shakeAt = SystemClock.uptimeMillis();
            } else {
                submitting = typed;
                paddedDots = typed.length();
                postDelayed(padStep, 90);
            }
        }
    }

    private void checkCode(String typed) {
        if (!ScreenTime.verify(getContext(), typed)) {
            shakeAt = SystemClock.uptimeMillis();
        } else if (codeOnly) {
            host.onCodeOk();
        } else {
            host.onUnlocked(chosen, wholeTv);
        }
    }

    /** The minutes are chosen: on to how to unlock, or straight to the code when there is no parent's phone to ask. */
    private void picked(int minutes) {
        chosen = minutes;
        code.setLength(0);
        how = 0;
        step = askScope != null ? HOW : CODE;
    }

    private void pickKey(int kc, boolean ok, boolean back) {
        if (back) {
            host.onCancel();
            return;
        }
        int top = showScope ? 0 : 1, bottom = settings != null ? 2 : 1;
        if (kc == KeyEvent.KEYCODE_DPAD_UP) row = Math.max(top, row - 1);
        else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) row = Math.min(bottom, row + 1);
        else if (row == 0) {   // only this app / whole TV
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) wholeTv = false;
            else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) wholeTv = true;
            else if (ok) wholeTv = !wholeTv;
        } else if (row == 1) {
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) chip = Math.max(0, chip - 1);
            else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) chip = Math.min(CHIPS - 1, chip + 1);
            else if (ok) {
                if (chip == CUSTOM_CHIP) step = CUSTOM;
                else picked(chip == DAY_CHIP ? ScreenTime.END_OF_DAY : PRESETS[chip]);
            }
        } else if (ok && settings != null) {
            settings.run();
        }
    }

    /** The minutes asked of a parent: what was picked, "until the end of the day" included (-1). */
    private int askMinutes() {
        return chosen;
    }

    private void howKey(int kc, boolean ok, boolean back) {
        if (back) step = PICK;
        else if (kc == KeyEvent.KEYCODE_DPAD_LEFT) how = 0;
        else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) how = askScope != null ? 1 : 0;
        else if (ok && how == 0) {
            code.setLength(0);
            step = CODE;
        } else if (ok && askScope != null && ParentPhone.nextAskInMs(getContext()) <= 0) {
            final int token = ++askToken;
            step = WAIT;
            ParentPhone.ask(getContext(), askMinutes(), askScope, askLabel == null ? "" : askLabel, new ParentPhone.Callback() {
                @Override
                public void approved(int m) {
                    if (token == askToken) host.onParentApproved(m);
                }

                @Override
                public void denied() {
                    ended(token, "The parent said no");
                }

                @Override
                public void timeout() {
                    ended(token, "No answer from the parent");
                }

                @Override
                public void error() {
                    ended(token, "Could not send the request. Check the internet");
                }
            });
        }
    }

    private void ended(int token, String english) {
        if (token != askToken) return;
        step = HOW;
        notice = L10n.t(english);
        invalidate();
    }

    private void customKey(int kc, boolean ok, boolean back) {
        if (back) step = PICK;
        else if (kc == KeyEvent.KEYCODE_DPAD_UP) custom = Math.min(MAX_CUSTOM, custom + 5);
        else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) custom = Math.max(MIN_CUSTOM, custom - 5);
        else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) custom = Math.min(MAX_CUSTOM, custom + 1);
        else if (kc == KeyEvent.KEYCODE_DPAD_LEFT) custom = Math.max(MIN_CUSTOM, custom - 1);
        else if (ok) picked(custom);
    }

    // ---- drawing ------------------------------------------------------------------------------------------------

    private static float centreY(Paint p, float y) {
        return y - (p.ascent() + p.descent()) / 2;
    }

    private void button(Canvas c, RectF r, String label, boolean focused, boolean chosen) {
        float rad = r.height() / 2;
        if (focused) {
            shape.setStyle(Paint.Style.FILL);
            shape.setColor(0xFFFFFFFF);
            c.drawRoundRect(r, rad, rad, shape);
        } else {
            shape.setStyle(Paint.Style.FILL);
            shape.setColor(chosen ? 0x38FFFFFF : 0x1FFFFFFF);
            c.drawRoundRect(r, rad, rad, shape);
            if (chosen) {   // the current choice of a pair keeps an outline when the focus is elsewhere
                shape.setStyle(Paint.Style.STROKE);
                shape.setStrokeWidth(Math.max(1f, 2f * k));
                shape.setColor(0xCCFFFFFF);
                c.drawRoundRect(r, rad, rad, shape);
            }
        }
        big.setTextAlign(Paint.Align.CENTER);
        big.clearShadowLayer();
        big.setColor(focused ? 0xFF111114 : 0xD9FFFFFF);
        c.drawText(label, r.centerX(), centreY(big, r.centerY()), big);
        big.setColor(Theme.WHITE);
    }

    private String minutesLabel(int m) {
        return m % 60 == 0 ? String.format(L10n.t("%d h"), m / 60) : String.format(L10n.t("%d min"), m);
    }

    private String chosenLabel() {
        return String.format(L10n.t("Unlock: %s"), chosen == ScreenTime.END_OF_DAY ? L10n.t("until the end of the day") : minutesLabel(chosen));
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (opaque) c.drawColor(Theme.INK);
        float cw = 1100 * k, ch = 640 * k, left = (w - cw) / 2f, top = (h - ch) / 2f;
        RectF card = new RectF(left, top, left + cw, top + ch);
        c.drawRoundRect(card, 40 * k, 40 * k, plate);
        c.drawRoundRect(card, 40 * k, 40 * k, edge);
        float cx = card.centerX();
        if (step == BREAK) drawBreak(c, card, cx);
        else if (step == CODE) drawCode(c, card, cx);
        else if (step == PICK) drawPick(c, card, cx);
        else if (step == HOW) drawHow(c, card, cx);
        else if (step == WAIT) drawWait(c, card, cx);
        else drawCustom(c, card, cx);
    }

    private void drawBreak(Canvas c, RectF card, float cx) {
        long left = breakLeft == null ? 0 : breakLeft.getAsLong();
        if (left <= 0 && !breakOverSent) {
            breakOverSent = true;
            post(host::onBreakOver);   // not from inside onDraw: the host takes the view away
        }
        long s = (Math.max(0, left) + 999) / 1000;
        c.drawText(L10n.t("Break"), cx, card.top + 110 * k, head);
        c.drawText(String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60), cx, centreY(huge, card.top + 270 * k), huge);
        // a new tip every 10 seconds
        c.drawText(fit(L10n.t(TIPS[(int) (SystemClock.uptimeMillis() / 10_000 % TIPS.length)]), mid, card.width() - 100 * k), cx, card.top + 410 * k, mid);
        c.drawText(fit(L10n.t("OK: end the break with the code"), small, card.width() - 100 * k), cx, card.top + 540 * k, small);
        if (!cancelLabel.isEmpty()) c.drawText(fit(cancelLabel, small, card.width() - 100 * k), cx, card.top + 580 * k, small);
        postInvalidateDelayed(500);
    }

    private void drawCode(Canvas c, RectF card, float cx) {
        c.drawText(fit(codeOnly ? title : L10n.t("Enter the code"), head, card.width() - 100 * k), cx, card.top + 110 * k, head);
        String sub = codeOnly ? subtitle : chosenLabel();
        if (!sub.isEmpty()) c.drawText(fit(sub, mid, card.width() - 100 * k), cx, card.top + 168 * k, mid);
        // the dots: the same for every arrow; the slots are empty rings
        long since = SystemClock.uptimeMillis() - shakeAt;
        float dx = 0;
        if (shakeAt != 0 && since < SHAKE_MS) {
            dx = (float) (Math.sin(since / 35.0) * 22 * k * (1 - since / (double) SHAKE_MS));
            postInvalidateOnAnimation();
        }
        int slots = MAX_CODE, filled = submitting != null ? paddedDots : code.length();   // always the long row: the length is no one's business
        float gap = 64 * k, r = 15 * k, x0 = cx + dx - (slots - 1) * gap / 2f, y = card.top + 320 * k;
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
        long wait = ScreenTime.coolDownLeftMs(getContext());
        if (wait > 0) {
            long s = (wait + 999) / 1000;
            c.drawText(String.format(L10n.t("Try again in %s"), String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)), cx, card.top + 410 * k, mid);
            postInvalidateDelayed(250);
        } else if (!notice.isEmpty()) {
            c.drawText(fit(notice, mid, card.width() - 100 * k), cx, card.top + 410 * k, mid);
        } else {
            c.drawText(L10n.t("Enter the code with the arrows, then press OK"), cx, card.top + 410 * k, mid);
        }
        String foot = codeOnly ? cancelLabel : askScope != null ? L10n.t("Back for other ways to unlock") : L10n.t("Back to change the time");
        if (!foot.isEmpty()) c.drawText(fit(foot, small, card.width() - 100 * k), cx, card.top + 590 * k, small);
    }

    private void drawPick(Canvas c, RectF card, float cx) {
        float room = card.width() - 100 * k;
        c.drawText(fit(title.isEmpty() ? L10n.t("How long?") : title, head, room), cx, card.top + 100 * k, head);
        if (!subtitle.isEmpty()) c.drawText(fit(subtitle, mid, room), cx, card.top + 152 * k, mid);
        head.setTextSize(36 * k);
        c.drawText(L10n.t("For how long?"), cx, card.top + 232 * k, head);
        head.setTextSize(44 * k);
        float bh = 76 * k;
        if (showScope) {
            float y = card.top + 268 * k, bw = 280 * k;
            button(c, new RectF(cx - bw - 8 * k, y, cx - 8 * k, y + bh), L10n.t("Only this app"), row == 0 && !wholeTv, !wholeTv);
            button(c, new RectF(cx + 8 * k, y, cx + bw + 8 * k, y + bh), L10n.t("Whole TV"), row == 0 && wholeTv, wholeTv);
        }
        // the chips in one row, each as wide as its words
        String[] labels = new String[CHIPS];
        float[] widths = new float[CHIPS];
        float total = 0, gap = 14 * k;
        for (int i = 0; i < CHIPS; i++) {
            labels[i] = i < PRESETS.length ? minutesLabel(PRESETS[i]) : i == CUSTOM_CHIP ? L10n.t("Custom") : L10n.t("Until end of day");
            widths[i] = big.measureText(labels[i]) + 56 * k;
            total += widths[i] + (i > 0 ? gap : 0);
        }
        float x = cx - total / 2f, y = card.top + (showScope ? 366 : 300) * k;
        for (int i = 0; i < CHIPS; i++) {
            button(c, new RectF(x, y, x + widths[i], y + bh), labels[i], row == 1 && chip == i, false);
            x += widths[i] + gap;
        }
        if (settings != null) {
            float bw = 300 * k, sy = card.top + 466 * k;
            button(c, new RectF(cx - bw / 2, sy, cx + bw / 2, sy + bh), L10n.t("Settings"), row == 2, false);
        }
        c.drawText(L10n.t("Left and right to choose, OK to continue"), cx, card.top + 568 * k, small);
        if (!cancelLabel.isEmpty()) c.drawText(fit(cancelLabel, small, room), cx, card.top + 608 * k, small);
    }

    /** One of the two big choices of the HOW step. */
    private void choiceCard(Canvas c, RectF r, String name, String caption, boolean focused) {
        shape.setStyle(Paint.Style.FILL);
        shape.setColor(focused ? 0xFFFFFFFF : 0x1FFFFFFF);
        c.drawRoundRect(r, 32 * k, 32 * k, shape);
        head.setColor(focused ? 0xFF111114 : Theme.WHITE);
        c.drawText(fit(name, head, r.width() - 40 * k), r.centerX(), r.top + 84 * k, head);
        head.setColor(Theme.WHITE);
        small.setColor(focused ? 0xB3111114 : 0x99FFFFFF);
        c.drawText(fit(caption, small, r.width() - 40 * k), r.centerX(), r.top + 142 * k, small);
        small.setColor(0x99FFFFFF);
    }

    private void drawHow(Canvas c, RectF card, float cx) {
        float room = card.width() - 100 * k;
        c.drawText(fit(chosenLabel(), head, room), cx, card.top + 100 * k, head);
        c.drawText(fit(L10n.t("How do you want to unlock it?"), mid, room), cx, card.top + 156 * k, mid);
        float w = 440 * k, h = 190 * k, gap = 40 * k, y = card.top + 215 * k;
        RectF left = new RectF(cx - gap / 2 - w, y, cx - gap / 2, y + h), right = new RectF(cx + gap / 2, y, cx + gap / 2 + w, y + h);
        choiceCard(c, left, L10n.t("Enter the code"), L10n.t("With the remote's arrows"), how == 0);
        long wait = askScope == null ? 0 : ParentPhone.nextAskInMs(getContext());
        String caption;
        if (wait > 0) {
            long s = (wait + 999) / 1000;
            caption = s > 3600 ? L10n.t("No more requests today")
                    : String.format(L10n.t("Next request in %s"), String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60));
            postInvalidateDelayed(250);
        } else {
            caption = String.format(L10n.t("Asks for %s"), askMinutes() < 0 ? L10n.t("until the end of the day") : minutesLabel(askMinutes()));
        }
        choiceCard(c, right, L10n.t("Ask a parent"), caption, how == 1);
        if (!notice.isEmpty()) c.drawText(fit(notice, mid, room), cx, card.top + 470 * k, mid);
        else c.drawText(fit(L10n.t("A message goes to your parent's phone"), small, room), cx, card.top + 470 * k, small);
        c.drawText(L10n.t("Left and right to choose, OK to continue"), cx, card.top + 548 * k, small);
        c.drawText(L10n.t("Back to change the time"), cx, card.top + 590 * k, small);
    }

    private void drawWait(Canvas c, RectF card, float cx) {
        c.drawText(L10n.t("Waiting for a parent..."), cx, card.top + 110 * k, head);
        long left = Math.max(0, ParentPhone.WAIT_MS - (System.currentTimeMillis() - ParentPhone.waitingSince()));
        long s = (left + 999) / 1000;
        c.drawText(String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60), cx, centreY(huge, card.top + 300 * k), huge);
        c.drawText(L10n.t("The request is on your parent's phone"), cx, card.top + 420 * k, mid);
        c.drawText(L10n.t("Back to cancel"), cx, card.top + 580 * k, small);
        postInvalidateDelayed(250);
    }

    private void drawCustom(Canvas c, RectF card, float cx) {
        c.drawText(L10n.t("Custom minutes"), cx, card.top + 110 * k, head);
        c.drawText(String.valueOf(custom), cx, centreY(huge, card.top + 300 * k), huge);
        c.drawText(L10n.t("minutes"), cx, card.top + 400 * k, mid);
        c.drawText(L10n.t("Up and down: 5 minutes, left and right: 1 minute, OK to continue"), cx, card.top + 540 * k, small);
    }

    private String fit(String s, Paint p, float width) {
        return android.text.TextUtils.ellipsize(s, new android.text.TextPaint(p), width, android.text.TextUtils.TruncateAt.END).toString();
    }
}
