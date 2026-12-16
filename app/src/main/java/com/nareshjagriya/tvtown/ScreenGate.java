package com.nareshjagriya.tvtown;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.view.KeyEvent;
import android.view.WindowManager;

import androidx.annotation.Nullable;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * The lock over another app: a solid full-screen window of the home helper (so it sits above whatever is playing)
 * holding the unlock card. The app stays under it and carries on where it stopped once the code is right. It takes
 * keys only through the helper's onKeyEvent ({@link #key}), never through focus, and the helper keeps the key filter
 * on only while it is showing (held volume breaks otherwise).
 */
final class ScreenGate implements UnlockPanel.Host {

    interface Callback {
        /** The code was right and the unlock is saved: the gate has closed itself. */
        void unlocked();

        /** Back or Home: the gate has closed itself; take the child to TV Town. */
        void cancelled();

        /** The break ran out: look again (the gate closes if nothing else locks), and leave the video paused. */
        void breakOver();
    }

    private final Context ctx;
    private final WindowManager wm;
    private final Callback callback;
    private final UnlockPanel panel;
    private boolean shown;
    private String scope = "", pkg = "";
    private boolean resting;

    ScreenGate(Context ctx, WindowManager wm, Callback callback) {
        this.ctx = ctx;
        this.wm = wm;
        this.callback = callback;
        panel = new UnlockPanel(ctx, this);
    }

    boolean isShowing() {
        return shown;
    }

    /** True while it needs the remote's buttons. */
    boolean wantsKeys() {
        return shown;
    }

    /** Already showing for this lock (so the same answer again does not wipe a code half typed). */
    boolean showsFor(ScreenTime.Decision d, @Nullable String pkg) {
        return shown && scope.equals(d.scope) && resting == d.isBreak() && this.pkg.equals(pkg == null ? "" : pkg);
    }

    /** True while the break card is up (when it closes the video stays paused). */
    boolean isResting() {
        return shown && resting;
    }

    /** Shows the lock for a NEED_CODE or BREAK answer about {@code pkg} (the app in front). */
    void show(ScreenTime.Decision d, @Nullable String pkg) {
        scope = d.scope;
        this.pkg = pkg == null ? "" : pkg;
        resting = d.isBreak();
        boolean app = !ScreenTime.TV.equals(scope) && !ScreenTime.SETTINGS.equals(scope);
        String title = ScreenTime.SETTINGS.equals(scope) ? L10n.t("TV settings are locked")
                : app ? String.format(L10n.t("%s is locked"), label(scope)) : L10n.t("The TV is locked");
        panel.reset();
        panel.setTexts(title, d.isLimit() ? L10n.t("Today's limit is used up") : when(d.nextFree));
        // a break: the countdown first; the code (OK) only ends it early, and does not ask how long
        panel.setCodeOnly(ScreenTime.SETTINGS.equals(scope) || resting);
        panel.setAppName(app ? label(scope) : null);
        panel.setCodeNote(ScreenTime.SETTINGS.equals(scope) ? String.format(L10n.t("Unlocks the TV settings for %d min"), ScreenTime.SETTINGS_MINUTES)
                : resting ? L10n.t("The code ends the break early") : "");
        panel.setScopeChoice(app, false);   // an app: only it to begin with, the whole TV is one step away
        panel.setCancelLabel(L10n.t("Back to TV Town"));
        panel.setBreak(resting ? () -> ScreenTime.breakLeftMs(ctx, scope) : null);
        // A parent's minutes don't end a break (only the code does), so asking is offered for locks only.
        if (!resting && ParentPhone.ready(ctx) && !ScreenTime.SETTINGS.equals(scope)) panel.setParentAsk(scope, app ? label(scope) : L10n.t("Whole TV"));
        else panel.setParentAsk(null, null);
        if (shown) return;
        // Opaque and full screen, like the card in TV Town but over another app; not focusable, keys come from the helper.
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE);
        try {
            wm.addView(panel, p);
            shown = true;
        } catch (Exception e) {
            android.util.Log.w("ScreenGate", "show", e);
        }
    }

    void hide() {
        if (!shown) return;
        shown = false;
        try {
            wm.removeView(panel);
        } catch (Exception ignored) {
            // already gone
        }
    }

    /** A key for the lock. True if taken: all of them, but volume, which the TV handles itself. */
    boolean key(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_HOME) {   // the same as "Back to TV Town"
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) onCancel();
            return true;
        }
        return panel.onKey(e);
    }

    // ---- the card's answers -------------------------------------------------------------------------------------

    @Override
    public void onUnlocked(int minutes, boolean wholeTv) {
        if (ScreenTime.TV.equals(scope)) {
            ScreenTime.grant(ctx, ScreenTime.TV, minutes);
        } else {
            if (wholeTv) ScreenTime.grant(ctx, ScreenTime.TV, minutes);
            ScreenTime.grant(ctx, scope, minutes);   // an app that is always on code opens only with its own grant
        }
        done(true);
    }

    @Override
    public void onParentApproved(int minutes) {
        done(true);   // ParentPhone has saved the grant
    }

    @Override
    public void onCodeOk() {
        if (resting) ScreenTime.endBreak(ctx, scope);   // the parent's code ends the break early
        else ScreenTime.grant(ctx, ScreenTime.SETTINGS, ScreenTime.SETTINGS_MINUTES);
        done(true);
    }

    @Override
    public void onBreakOver() {
        if (shown && resting) callback.breakOver();
    }

    @Override
    public void onCancel() {
        done(false);
    }

    private void done(boolean unlocked) {
        hide();
        if (unlocked) callback.unlocked();
        else callback.cancelled();
    }

    // ---- words --------------------------------------------------------------------------------------------------

    private String label(String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    /** "Free window starts today at 16:00" / "tomorrow at 7:00" / "on Monday at 7:00"; empty when there is no next window. */
    private static String when(@Nullable LocalDateTime t) {
        if (t == null) return "";
        long days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), t.toLocalDate());
        String day;
        if (days <= 0) day = L10n.t("today");
        else if (days == 1) day = L10n.t("tomorrow");
        else day = L10n.t(new String[]{"on Monday", "on Tuesday", "on Wednesday", "on Thursday", "on Friday", "on Saturday", "on Sunday"}[t.getDayOfWeek().getValue() - 1]);
        return String.format(L10n.t("Free window starts %s at %s"), day, String.format(java.util.Locale.US, "%d:%02d", t.getHour(), t.getMinute()));
    }
}
