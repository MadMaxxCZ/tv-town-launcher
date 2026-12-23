package com.nareshjagriya.tvtown;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.KeyEvent;

import androidx.annotation.Nullable;

/**
 * The lock screen's card, in plain steps: pick how long (big tiles), choose how to unlock (the code from the remote's
 * arrows, or ask a parent's phone), then do it. One view, hosted both in the home helper's overlay window (which only gets
 * keys through its onKeyEvent, so the host calls {@link #onKey}) and in TV Town's own screens (normal focus:
 * {@link #dispatchKeyEvent} hands them to onKey as well). It never depends on view focus or on touch.
 *
 * Everything you can press is a tile or a pill, and the one with the focus is solid white. Every arrow of the code adds
 * the same dot, with no sound, glow or movement that depends on the direction, so the code can't be read off the screen.
 * Give it the whole screen (MATCH_PARENT): the card is drawn in the middle, sized for 720p/1080p.
 */
final class UnlockPanel extends TvCard {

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

        /** Back pressed (or "Back to TV Town"): the host goes back to where the child came from. */
        void onCancel();
    }

    // PICK: how long. HOW: code or ask a parent (only when asking is on). CODE: the arrows. CUSTOM: hours and minutes.
    // WAIT: a parent's phone has the request. BREAK: the countdown.
    private static final int CODE = 0, PICK = 1, CUSTOM = 2, HOW = 3, WAIT = 4, BREAK = 5, NUMBER = 6;
    private static final int[] PRESETS = {15, 30, 60, 90, 120};
    private static final int OTHER_TILE = PRESETS.length, TYPE_TILE = PRESETS.length + 1, DAY_TILE = PRESETS.length + 2, PER_ROW = 4;
    // NUMBER: a keypad of 4 rows x 3 keys; 0-9 are the digits, 10 deletes, 11 is OK
    private static final int KEY_DEL = 10, KEY_OK = 11, MAX_MINUTES = 12 * 60;
    private static final int R_SCOPE = 0, R_GRID1 = 1, R_GRID2 = 2, R_FOOT = 3;   // the rows of PICK
    private static final int MAX_CODE = 8;
    private static final long SHAKE_MS = 420;
    private static final long PAD_MS = 260, PAUSE_MS = 450;   // the dots filled in after OK: slow enough to watch

    private final Host host;
    private final StringBuilder code = new StringBuilder();
    private final TimeSpinner spinner = TimeSpinner.length(12, 5);

    private String title = "", subtitle = "", cancelLabel = "", codeNote = "";
    @Nullable
    private String appName;   // the app this lock is about (null: the whole TV)
    private boolean codeOnly, opaque = true, showScope, wholeTv = true;
    @Nullable
    private Runnable settings;

    /** Break mode: ms left of the break (null: not a break), and the short tips shown while it lasts. */
    @Nullable
    private java.util.function.LongSupplier breakLeft;
    private boolean breakOverSent;
    /** What to do instead of the TV: a new one every 10 seconds, in the break and under the lock. */
    static final String[] TIPS = {
            "Look out of the window",
            "Tell your brother you love him",
            "Check your to-do list",
            "Count your toes. All still there?",
            "Have a glass of water",
            "Thank your parents for all they do for you",
            "The sofa asked for a break from you",
            "Tidy up one thing. Just one!",
            "Stretch your legs",
            "Give someone a hug",
            "Outside there is 3D with no glasses",
            "Is your school bag packed for tomorrow?",
            "Do ten jumping jacks",
            "Ask Mum or Dad if they need a hand",
            "Your socks miss the laundry basket",
            "Read a few pages of a book",
            "Rest your eyes: look far away",
            "Tell someone at home a joke",
            "Talk to a flower. Politely.",
            "Is there a full bin waiting for you?",
            "Sit up straight. Yes, you.",
            "Call Grandma or Grandpa",
            "The fridge will not change if you open it again",
            "Draw something silly",
            "Touch your toes. Or at least wave at them.",
            "Say something nice to the next person you see",
            "Water the plants, they can't ask",
            "The remote also needs a rest",
            "Go outside for a bit",
            "Help set the table",
            "Walk like a penguin to the kitchen",
            "Plan something fun with your family",
            "Brushed your teeth today? Really?",
            "Play with your brother or sister",
            "Find the other sock. Legend says it exists.",
            "Take three deep breaths",
    };

    private int step = PICK;
    private int pickRow, pickCol = 1;   // PICK: the focused row (index into pickRows) and tile in it
    private final StringBuilder typed = new StringBuilder();
    private int keyRow = 3, keyCol = 2;   // NUMBER: the focused key of the keypad
    private int howRow, how;            // HOW: row 0 = the two choices (how: 0 = code, 1 = ask), row 1 = "Change the time"
    private int chosen = 30;            // the minutes picked (END_OF_DAY: until midnight)
    private long shakeAt;
    // Ask a parent: on only when the host gave a scope; it is the second choice of the HOW step.
    @Nullable
    private String askScope, askLabel;
    private int askToken;
    private String notice = "";   // how the last request ended, shown on the HOW step until a key is pressed
    // OK on a code: the dots fill up to the full row before it is checked, so a short code can't be told from a long one.
    @Nullable
    private String submitting;
    private int paddedDots;

    UnlockPanel(Context c, Host host) {
        super(c);
        this.host = host;
        pickRow = firstGridRow();
    }

    // ---- what the host sets -------------------------------------------------------------------------------------

    /** The heading ("SmartTube is locked") and the line under it ("Free window starts tomorrow at 7:00"; may be empty). */
    void setTexts(String title, @Nullable String subtitle) {
        this.title = title == null ? "" : title;
        this.subtitle = subtitle == null ? "" : subtitle;
        invalidate();
    }

    /** True: a right code calls {@link Host#onCodeOk} at once, without choosing minutes (entering the TV's settings). */
    /** The app the lock is for (null: the whole TV): the code and time screens say what they unlock. */
    void setAppName(@Nullable String name) {
        appName = name;
    }

    /** With only the code (settings, a break): the line that says what the code does. */
    void setCodeNote(String note) {
        codeNote = note;
    }

    void setCodeOnly(boolean codeOnly) {
        this.codeOnly = codeOnly;
        if (step == PICK || step == CODE) step = firstStep();
    }

    /** Where the card starts: the break's countdown, the plain code (settings), or the choice of how long. */
    private int firstStep() {
        return breakLeft != null ? BREAK : codeOnly ? CODE : PICK;
    }

    /** Shows "Only this app / Whole TV" above the choice, starting on {@code wholeTv}. Hidden, onUnlocked gets {@code wholeTv}. */
    void setScopeChoice(boolean show, boolean wholeTv) {
        showScope = show;
        this.wholeTv = wholeTv;
        pickRow = firstGridRow();
        pickCol = 1;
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

    /** An extra "Settings" button under the choice (null hides it). */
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

    /** What the back button says ("Back to TV Town"); empty says plain "Back". Already translated. */
    void setCancelLabel(@Nullable String label) {
        cancelLabel = label == null ? "" : label;
        invalidate();
    }

    /** False: only the card is drawn, over whatever is behind (TV Town's own screens); true (default): a solid dark screen. */
    void setOpaque(boolean opaque) {
        this.opaque = opaque;
        invalidate();
    }

    /** Back to the start. Call whenever it is shown again. */
    void reset() {
        stopPadding();
        stopAsking();
        notice = "";
        code.setLength(0);
        step = firstStep();
        breakOverSent = false;
        pickRow = firstGridRow();
        pickCol = 1;
        howRow = 0;
        how = 0;
        chosen = 30;
        spinner.set(30);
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
                postDelayed(this, paddedDots < MAX_CODE ? PAD_MS : PAUSE_MS);   // a short rest on the full row, then the check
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

    /**
     * Every key press for the panel. True if it took the key (all of them, so nothing reaches the app behind), false for
     * volume, which the host lets through.
     */
    @Override
    boolean onKey(KeyEvent e) {
        int kc = e.getKeyCode();
        if (isVolume(kc)) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        // a held button counts once, except the wheels of the custom time
        if (e.getRepeatCount() > 0 && !(step == CUSTOM && (kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN))) return true;
        notice = "";
        boolean ok = isOk(kc), back = isBack(kc);
        if (step == BREAK) breakKey(ok, back);
        else if (step == CODE) codeKey(kc, ok, back);
        else if (step == PICK) pickKey(kc, ok, back);
        else if (step == NUMBER) numberKey(kc, ok, back);
        else if (step == HOW) howKey(kc, ok, back);
        else if (step == WAIT) {
            if (back) {   // Back gives up waiting
                stopAsking();
                step = HOW;
            }
        } else customKey(e, ok, back);
        invalidate();
        return true;
    }

    private void breakKey(boolean ok, boolean back) {
        if (back) host.onCancel();
        else if (ok) step = CODE;
    }

    private void codeKey(int kc, boolean ok, boolean back) {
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
        } else if (isArrow(kc)) {
            if (code.length() < MAX_CODE) code.append(kc == KeyEvent.KEYCODE_DPAD_UP ? 'U' : kc == KeyEvent.KEYCODE_DPAD_DOWN ? 'D' : kc == KeyEvent.KEYCODE_DPAD_LEFT ? 'L' : 'R');
        } else if (ok) {
            String typed = code.toString();
            if (!ScreenTime.validCode(typed)) {   // too short: not a try, nothing counted
                code.setLength(0);
                shakeAt = SystemClock.uptimeMillis();
            } else {
                submitting = typed;
                paddedDots = typed.length();
                postDelayed(padStep, PAD_MS);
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
        howRow = 0;
        step = askScope != null ? HOW : CODE;
    }

    // PICK: the rows are the scope choice (if shown), two rows of tiles, and the footer pills

    private int firstGridRow() {
        return showScope ? 1 : 0;
    }

    private int rowKind(int i) {
        return showScope ? i : i + 1;   // without the scope row, row 0 is the first row of tiles
    }

    private int rowCount() {
        return showScope ? 4 : 3;
    }

    private int rowSize(int i) {
        int kind = rowKind(i);
        return kind == R_SCOPE ? 2 : kind == R_FOOT ? (settings != null ? 2 : 1) : PER_ROW;
    }

    private void pickKey(int kc, boolean ok, boolean back) {
        if (back) {
            host.onCancel();
            return;
        }
        if (kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            pickRow = Math.max(0, Math.min(rowCount() - 1, pickRow + (kc == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1)));
            pickCol = Math.min(pickCol, rowSize(pickRow) - 1);
            if (rowKind(pickRow) == R_SCOPE) wholeTv = pickCol == 1;
        } else if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
            pickCol = Math.max(0, Math.min(rowSize(pickRow) - 1, pickCol + (kc == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1)));
            if (rowKind(pickRow) == R_SCOPE) wholeTv = pickCol == 1;   // the choice follows the focus: no extra press
        } else if (ok) {
            int kind = rowKind(pickRow);
            if (kind == R_SCOPE) {
                pickRow++;   // on to the times
                pickCol = 1;
            } else if (kind == R_FOOT) {
                if (pickCol == 0) host.onCancel();
                else if (settings != null) settings.run();
            } else {
                int tile = (kind - R_GRID1) * PER_ROW + pickCol;
                if (tile == TYPE_TILE) {
                    typed.setLength(0);
                    keyRow = 0;
                    keyCol = 0;
                    step = NUMBER;
                } else if (tile == OTHER_TILE) {
                    spinner.set(chosen > 0 && chosen <= 12 * 60 ? chosen : 30);
                    step = CUSTOM;
                } else picked(tile == DAY_TILE ? ScreenTime.END_OF_DAY : PRESETS[tile]);
            }
        }
    }

    private int keyAt(int row, int col) {
        int n = row * 3 + col + 1;   // 1..9, then 10 = delete, 11 = 0, 12 = OK
        return n <= 9 ? n : n == 10 ? KEY_DEL : n == 11 ? 0 : KEY_OK;
    }

    private void typeDigit(int d) {
        if (typed.length() == 0 && d == 0) return;   // no leading zeros
        if (typed.length() < 3) typed.append(d);
        keyRow = 3;
        keyCol = 2;   // after typing, OK is the next thing to press
    }

    private void numberKey(int kc, boolean ok, boolean back) {
        if (back) {
            step = PICK;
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
            if (key == KEY_DEL) {
                if (typed.length() > 0) typed.setLength(typed.length() - 1);
            } else if (key == KEY_OK) {
                int m = typed.length() == 0 ? 0 : Integer.parseInt(typed.toString());
                if (m < 1 || m > MAX_MINUTES) shakeAt = SystemClock.uptimeMillis();   // nothing, or more than 12 hours
                else picked(m);
            } else typeDigit(key);
        }
    }

    private void customKey(KeyEvent e, boolean ok, boolean back) {
        if (back) step = PICK;
        else if (ok) {
            if (spinner.total() < 5) shakeAt = SystemClock.uptimeMillis();   // nothing to unlock for
            else picked(spinner.total());
        } else spinner.key(e);
    }

    /** The minutes asked of a parent: what was picked, "until the end of the day" included (-1). */
    private int askMinutes() {
        return chosen;
    }

    private void howKey(int kc, boolean ok, boolean back) {
        if (back) {
            step = PICK;
        } else if (kc == KeyEvent.KEYCODE_DPAD_UP) {
            howRow = 0;
        } else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            howRow = 1;
        } else if (howRow == 0 && kc == KeyEvent.KEYCODE_DPAD_LEFT) {
            how = 0;
        } else if (howRow == 0 && kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
            how = askScope != null ? 1 : 0;
        } else if (ok && howRow == 1) {
            step = PICK;
        } else if (ok && how == 0) {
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

    // ---- drawing ------------------------------------------------------------------------------------------------

    private String timeLabel(int m) {
        if (m == ScreenTime.END_OF_DAY) return L10n.t("until the end of the day");
        if (m % 60 == 0) return String.format(L10n.t("%d h"), m / 60);
        return m > 60 ? String.format(L10n.t("%1$d h %2$d min"), m / 60, m % 60) : String.format(L10n.t("%d min"), m);
    }

    /** What the code is for: "Unlock SmartTube: 30 min", or "Unlock the whole TV: until the end of the day". */
    private String unlockText(int minutes) {
        String what = appName == null || (showScope && wholeTv) ? L10n.t("the whole TV") : appName;
        return String.format(L10n.t("Unlock %1$s: %2$s"), what, timeLabel(minutes));
    }

    private String chosenLabel() {
        return unlockText(chosen);
    }

    private void hint(Canvas c, RectF card, String text) {
        c.drawText(fit(text, small, card.width() - 100 * k), card.centerX(), card.bottom - 34 * k, small);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (opaque) c.drawColor(Theme.INK);
        RectF card = plate(c, 1240, 720);
        float cx = card.centerX();
        if (step == BREAK) drawBreak(c, card, cx);
        else if (step == CODE) drawCode(c, card, cx);
        else if (step == PICK) drawPick(c, card, cx);
        else if (step == NUMBER) drawNumber(c, card, cx);
        else if (step == HOW) drawHow(c, card, cx);
        else if (step == WAIT) drawWait(c, card, cx);
        else drawCustom(c, card, cx);
        // a locked screen (not the TV's settings): something to do instead, under the card
        if (opaque && !codeOnly && step != BREAK) {
            c.drawText(fit(tip(), big, getWidth() - 200 * k), cx, card.bottom + 100 * k, big);
            postInvalidateDelayed(10_000 - SystemClock.uptimeMillis() % 10_000);
        }
    }

    private static String tip() {
        return L10n.t(TIPS[(int) (SystemClock.uptimeMillis() / 10_000 % TIPS.length)]);
    }

    private void drawBreak(Canvas c, RectF card, float cx) {
        long left = breakLeft == null ? 0 : breakLeft.getAsLong();
        if (left <= 0 && !breakOverSent) {
            breakOverSent = true;
            post(host::onBreakOver);   // not from inside onDraw: the host takes the view away
        }
        long s = (Math.max(0, left) + 999) / 1000;
        c.drawText(L10n.t("Break"), cx, card.top + 120 * k, head);
        c.drawText(String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60), cx, centreY(huge, card.top + 300 * k), huge);
        // a new tip every 10 seconds
        c.drawText(fit(tip(), mid, card.width() - 100 * k), cx, card.top + 440 * k, mid);
        tile(c, new RectF(cx - 300 * k, card.top + 520 * k, cx + 300 * k, card.top + 590 * k), L10n.t("OK: end the break with the code"), true, false, big, true);
        hint(c, card, cancelLabel.isEmpty() ? L10n.t("Back") : cancelLabel);
        postInvalidateDelayed(500);
    }

    private void drawCode(Canvas c, RectF card, float cx) {
        float room = card.width() - 100 * k;
        c.drawText(fit(codeOnly ? title : L10n.t("Enter the code"), head, room), cx, card.top + 120 * k, head);
        String sub = codeOnly ? (codeNote.isEmpty() ? subtitle : codeNote) : chosenLabel();
        if (!sub.isEmpty()) c.drawText(fit(sub, codeOnly ? mid : big, room), cx, card.top + 188 * k, codeOnly ? mid : big);   // what the code unlocks, plain to read
        // the dots: the same for every arrow; the slots are empty rings
        long since = SystemClock.uptimeMillis() - shakeAt;
        float dx = 0;
        if (shakeAt != 0 && since < SHAKE_MS) {
            dx = (float) (Math.sin(since / 35.0) * 22 * k * (1 - since / (double) SHAKE_MS));
            postInvalidateOnAnimation();
        }
        int slots = MAX_CODE, filled = submitting != null ? paddedDots : code.length();   // always the long row: the length is no one's business
        float gap = 72 * k, r = 18 * k, x0 = cx + dx - (slots - 1) * gap / 2f, y = card.top + 350 * k;
        for (int i = 0; i < slots; i++) {
            if (i < filled) {
                shape.setStyle(Paint.Style.FILL);
                shape.setColor(0xFFFFFFFF);
                c.drawCircle(x0 + i * gap, y, r, shape);
            } else {
                shape.setStyle(Paint.Style.STROKE);
                shape.setStrokeWidth(Math.max(1f, 3f * k));
                shape.setColor(0x66FFFFFF);
                c.drawCircle(x0 + i * gap, y, r - 1.5f * k, shape);
            }
        }
        long wait = ScreenTime.coolDownLeftMs(getContext());
        String line;
        if (wait > 0) {
            long s = (wait + 999) / 1000;
            line = String.format(L10n.t("Try again in %s"), String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60));
            postInvalidateDelayed(250);
        } else {
            line = L10n.t("Enter the code with the arrows, then press OK");
        }
        c.drawText(fit(line, mid, room), cx, card.top + 470 * k, mid);
        hint(c, card, codeOnly ? (cancelLabel.isEmpty() ? L10n.t("Back") : cancelLabel) : askScope != null ? L10n.t("Back for other ways to unlock") : L10n.t("Back to change the time"));
    }

    private void drawPick(Canvas c, RectF card, float cx) {
        float room = card.width() - 100 * k;
        c.drawText(fit(title.isEmpty() ? L10n.t("For how long?") : title, head, room), cx, card.top + 96 * k, head);
        if (!subtitle.isEmpty()) c.drawText(fit(subtitle, mid, room), cx, card.top + 148 * k, mid);
        float y = card.top + 186 * k;
        int row = 0;
        if (showScope) {
            float w = 360 * k, h = 70 * k, gap = 16 * k;
            RectF a = new RectF(cx - gap / 2 - w, y, cx - gap / 2, y + h), b = new RectF(cx + gap / 2, y, cx + gap / 2 + w, y + h);
            tile(c, a, L10n.t("Only this app"), pickRow == row && pickCol == 0, !wholeTv, big, true);
            tile(c, b, L10n.t("Whole TV"), pickRow == row && pickCol == 1, wholeTv, big, true);
            y += h + 28 * k;
            row++;
        }
        c.drawText(L10n.t("For how long?"), cx, y + 30 * k, mid);
        y += 62 * k;
        float tw = 270 * k, th = 98 * k, gap = 20 * k, left = cx - (PER_ROW * tw + (PER_ROW - 1) * gap) / 2f;
        for (int r = 0; r < 2; r++, row++) {
            for (int col = 0; col < PER_ROW; col++) {
                int t = r * PER_ROW + col;
                String label = t < PRESETS.length ? timeLabel(PRESETS[t]) : t == OTHER_TILE ? L10n.t("Other time...") : t == TYPE_TILE ? L10n.t("Type minutes...") : L10n.t("Until end of day");
                float x = left + col * (tw + gap);
                tile(c, new RectF(x, y, x + tw, y + th), label, pickRow == row && pickCol == col, false, big, false);
            }
            y += th + gap;
        }
        // the pills at the bottom: back, and Settings when the host has it
        String back = "‹  " + (cancelLabel.isEmpty() ? L10n.t("Back") : cancelLabel);
        float bh = 62 * k, pw = Math.max(300 * k, big.measureText(back) + 60 * k);
        boolean two = settings != null;
        float total = pw + (two ? 300 * k + 20 * k : 0), x = cx - total / 2;
        tile(c, new RectF(x, y + 6 * k, x + pw, y + 6 * k + bh), back, pickRow == row && pickCol == 0, false, big, true);
        if (two) tile(c, new RectF(x + pw + 20 * k, y + 6 * k, x + total, y + 6 * k + bh), L10n.t("Settings"), pickRow == row && pickCol == 1, false, big, true);
        hint(c, card, L10n.t("Arrows choose, OK confirms"));
    }

    private void drawHow(Canvas c, RectF card, float cx) {
        float room = card.width() - 100 * k;
        c.drawText(fit(chosenLabel(), head, room), cx, card.top + 96 * k, head);
        c.drawText(fit(L10n.t("How do you want to unlock it?"), mid, room), cx, card.top + 150 * k, mid);
        float w = 500 * k, h = 250 * k, gap = 40 * k, y = card.top + 205 * k;
        RectF left = new RectF(cx - gap / 2 - w, y, cx - gap / 2, y + h), right = new RectF(cx + gap / 2, y, cx + gap / 2 + w, y + h);
        choice(c, left, L10n.t("Enter the code"), L10n.t("With the remote's arrows"), howRow == 0 && how == 0);
        long wait = askScope == null ? 0 : ParentPhone.nextAskInMs(getContext());
        String caption;
        if (wait > 0) {
            long s = (wait + 999) / 1000;
            caption = s > 3600 ? L10n.t("No more requests today")
                    : String.format(L10n.t("Next request in %s"), String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60));
            postInvalidateDelayed(250);
        } else {
            caption = String.format(L10n.t("Asks for %s"), timeLabel(askMinutes()));
        }
        if (askScope != null) choice(c, right, L10n.t("Ask a parent"), caption, howRow == 0 && how == 1);
        if (!notice.isEmpty()) c.drawText(fit(notice, mid, room), cx, card.top + 500 * k, mid);
        else if (askScope != null) c.drawText(fit(L10n.t("A message goes to your parent's phone"), small, room), cx, card.top + 500 * k, small);
        String change = "‹  " + L10n.t("Change the time");
        float pw = Math.max(300 * k, big.measureText(change) + 60 * k);
        tile(c, new RectF(cx - pw / 2, card.top + 535 * k, cx + pw / 2, card.top + 597 * k), change, howRow == 1, false, big, true);
        hint(c, card, L10n.t("Arrows choose, OK confirms"));
    }

    /** One of the two big choices of the HOW step. */
    private void choice(Canvas c, RectF r, String name, String caption, boolean focused) {
        shape.setStyle(Paint.Style.FILL);
        shape.setColor(focused ? 0xFFFFFFFF : 0x1FFFFFFF);
        c.drawRoundRect(r, 32 * k, 32 * k, shape);
        head.setColor(focused ? DARK_TEXT : Theme.WHITE);
        c.drawText(fit(name, head, r.width() - 40 * k), r.centerX(), r.top + 110 * k, head);
        head.setColor(Theme.WHITE);
        small.setColor(focused ? 0xB3111114 : 0x99FFFFFF);
        c.drawText(fit(caption, small, r.width() - 40 * k), r.centerX(), r.top + 170 * k, small);
        small.setColor(0x99FFFFFF);
    }

    private void drawWait(Canvas c, RectF card, float cx) {
        c.drawText(L10n.t("Waiting for a parent..."), cx, card.top + 120 * k, head);
        long left = Math.max(0, ParentPhone.WAIT_MS - (System.currentTimeMillis() - ParentPhone.waitingSince()));
        long s = (left + 999) / 1000;
        c.drawText(String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60), cx, centreY(huge, card.top + 320 * k), huge);
        c.drawText(L10n.t("The request is on your parent's phone"), cx, card.top + 460 * k, mid);
        hint(c, card, L10n.t("Back to cancel"));
        postInvalidateDelayed(250);
    }

    private void drawNumber(Canvas c, RectF card, float cx) {
        float room = card.width() - 100 * k;
        c.drawText(L10n.t("Type the minutes"), cx, card.top + 80 * k, head);
        int m = typed.length() == 0 ? 0 : Integer.parseInt(typed.toString());
        String sub = m == 0 ? L10n.t("Use the number keys or the keypad") : m > MAX_MINUTES ? L10n.t("At most 12 hours") : unlockText(m);
        c.drawText(fit(sub, mid, room), cx, card.top + 132 * k, mid);
        // the number, big, with "min" after it
        RectF box = new RectF(cx - 230 * k, card.top + 150 * k, cx + 230 * k, card.top + 262 * k);
        long since = SystemClock.uptimeMillis() - shakeAt;
        float dx = shakeAt != 0 && since < SHAKE_MS ? (float) (Math.sin(since / 35.0) * 16 * k * (1 - since / (double) SHAKE_MS)) : 0;
        if (dx != 0) postInvalidateOnAnimation();
        box.offset(dx, 0);
        shape.setStyle(android.graphics.Paint.Style.FILL);
        shape.setColor(0x1FFFFFFF);
        c.drawRoundRect(box, 28 * k, 28 * k, shape);
        c.drawText((typed.length() == 0 ? "_" : typed.toString()) + "  " + L10n.t("min"), box.centerX(), centreY(num, box.centerY()), num);
        float kw = 150 * k, kh = 70 * k, gap = 12 * k, x0 = cx - (3 * kw + 2 * gap) / 2f, y0 = card.top + 282 * k;
        for (int r = 0; r < 4; r++) {
            for (int col = 0; col < 3; col++) {
                int key = keyAt(r, col);
                String label = key == KEY_DEL ? "⌫" : key == KEY_OK ? "OK" : String.valueOf(key);
                float x = x0 + col * (kw + gap), y = y0 + r * (kh + gap);
                tile(c, new RectF(x, y, x + kw, y + kh), label, keyRow == r && keyCol == col, false, big, false);
            }
        }
        hint(c, card, L10n.t("Arrows and OK, or the number keys"));
    }

    private void drawCustom(Canvas c, RectF card, float cx) {
        float room = card.width() - 100 * k;
        c.drawText(L10n.t("Other time"), cx, card.top + 96 * k, head);
        c.drawText(fit(spinner.total() == 0 ? L10n.t("Turn the numbers") : unlockText(spinner.total()), mid, room), cx, card.top + 150 * k, mid);
        spinner.draw(this, c, cx, card.top + 365 * k);
        RectF ok = new RectF(cx - 190 * k, card.top + 540 * k, cx + 190 * k, card.top + 604 * k);
        tile(c, ok, L10n.t("OK to continue"), true, false, big, true);
        hint(c, card, L10n.t("Up and down turn the number, left and right switch"));
        long since = SystemClock.uptimeMillis() - shakeAt;
        if (shakeAt != 0 && since < SHAKE_MS) postInvalidateOnAnimation();
    }
}
