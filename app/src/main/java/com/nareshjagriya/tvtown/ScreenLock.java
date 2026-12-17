package com.nareshjagriya.tvtown;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.TextStyle;

/**
 * Screen time inside TV Town's own screens. The home helper's overlay guards other apps; this is for what TV Town starts
 * itself: an app, a film, a song, a trailer. A call site asks {@link #guard} with what it is about to start; allowed, the
 * action runs at once, otherwise the unlock card comes up in that screen, and a right code runs the action afterwards.
 *
 * Also the cards of the settings (code to enter, set a code) on the same footing, so every screen can host them.
 */
final class ScreenLock {

    private ScreenLock() {
    }

    // ---- guarding what TV Town starts ---------------------------------------------------------------------------

    /**
     * Runs {@code action} now when {@code pkg} may be started (null: TV Town's own playback, so only the TV's windows
     * count); otherwise asks for the code first. True when it ran at once. Main thread.
     */
    static boolean guard(Activity a, @Nullable String pkg, Runnable action) {
        if (!check(a, pkg, action)) return false;
        action.run();
        return true;
    }

    /**
     * For a method that does the work itself: true when it may go on now. False: the card is up (or one already is), and
     * {@code again} runs after a right code, to call the method once more.
     */
    static boolean check(Activity a, @Nullable String pkg, Runnable again) {
        ScreenTime.Decision d = ScreenTime.checkLaunch(a, pkg);
        if (d.allowed()) return true;
        if (a.isFinishing() || a.isDestroyed() || shownOn(a)) return false;   // one card at a time
        if (d.isBreak()) askBreak(a, d, again);
        else ask(a, d, again);
        return false;
    }

    /** The same for something started by an Intent: the app it opens decides. */
    static boolean guardIntent(Activity a, @Nullable Intent i, Runnable action) {
        return guard(a, i == null ? null : packageOf(a, i), action);
    }

    /** Starts an Intent (after the code, if it is locked); an app that is not there says so instead of crashing. */
    static void start(Activity a, @Nullable Intent i) {
        if (i == null) return;
        guardIntent(a, i, () -> {
            try {
                a.startActivity(i);
            } catch (android.content.ActivityNotFoundException | SecurityException e) {
                android.widget.Toast.makeText(a, R.string.not_available, android.widget.Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** Without a screen to ask on (the phone remote): may this start? */
    static boolean allows(Context c, @Nullable Intent i) {
        return ScreenTime.checkLaunch(c, i == null ? null : packageOf(c, i)).allowed();
    }

    /**
     * The app an Intent opens: named, or the one that answers it. TV Town's own screens count as TV Town (they guard
     * their own playback); something only Android's chooser can answer, or nothing, as the TV in general (null).
     */
    @Nullable
    static String packageOf(Context c, Intent i) {
        ComponentName cn = i.getComponent();
        if (cn != null) return cn.getPackageName();
        if (i.getPackage() != null) return i.getPackage();
        ResolveInfo ri = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
        if (ri == null || ri.activityInfo == null || "android".equals(ri.activityInfo.packageName)) return null;
        return ri.activityInfo.packageName;
    }

    private static void ask(Activity a, ScreenTime.Decision d, Runnable action) {
        boolean settings = ScreenTime.SETTINGS.equals(d.scope), wholeTv = ScreenTime.TV.equals(d.scope);
        String name = wholeTv ? "" : settings ? L10n.t("TV settings") : appLabel(a, d.scope);
        UnlockPanel p = new UnlockPanel(a, new UnlockPanel.Host() {
            @Override
            public void onUnlocked(int minutes, boolean tv) {
                if (wholeTv || tv) ScreenTime.grant(a, ScreenTime.TV, minutes);
                if (!wholeTv) ScreenTime.grant(a, d.scope, minutes);
                done(a, action);
            }

            @Override
            public void onParentApproved(int minutes) {
                done(a, action);   // ParentPhone has saved the grant
            }

            @Override
            public void onCodeOk() {
                ScreenTime.grant(a, ScreenTime.SETTINGS, ScreenTime.SETTINGS_MINUTES);
                done(a, action);
            }

            @Override
            public void onCancel() {
                hide(a);
            }
        });
        p.setOpaque(false);
        p.setCodeOnly(settings);
        p.setAppName(wholeTv ? null : name);
        if (settings) p.setCodeNote(String.format(L10n.t("Unlocks the TV settings for %d min"), ScreenTime.SETTINGS_MINUTES));
        if (!wholeTv && !settings) p.setScopeChoice(true, false);
        if (!settings && ParentPhone.ready(a)) p.setParentAsk(d.scope, wholeTv ? L10n.t("Whole TV") : name);
        p.setTexts(wholeTv ? L10n.t("The TV is locked") : String.format(L10n.t("%s is locked"), name), whenFree(a, d.nextFree));
        p.setCancelLabel(L10n.t("Back to cancel"));
        show(a, p, null);
    }

    /** A break refused what TV Town was about to start: the countdown, and the code to end the break early. */
    private static void askBreak(Activity a, ScreenTime.Decision d, Runnable action) {
        UnlockPanel p = new UnlockPanel(a, new UnlockPanel.Host() {
            @Override
            public void onUnlocked(int minutes, boolean tv) {
            }

            @Override
            public void onCodeOk() {
                ScreenTime.endBreak(a, d.scope);
                done(a, action);
            }

            @Override
            public void onBreakOver() {
                a.getWindow().getDecorView().post(() -> hide(a));   // over by itself: nothing starts until it is asked again
            }

            @Override
            public void onCancel() {
                hide(a);
            }
        });
        p.setOpaque(false);
        p.setCodeOnly(true);
        p.setBreak(() -> ScreenTime.breakLeftMs(a, d.scope));
        p.setTexts(L10n.t("Break"), null);
        p.setCodeNote(L10n.t("The code ends the break early"));
        p.setCancelLabel(L10n.t("Back to cancel"));
        show(a, p, null);
    }

    private static void done(Activity a, Runnable action) {
        hide(a);
        a.getWindow().getDecorView().post(action);   // after the card is gone, so the action may ask again
    }

    /** "Free window starts tomorrow at 7:00"; null when no window is coming. */
    @Nullable
    private static String whenFree(Context c, @Nullable LocalDateTime t) {
        if (t == null) return null;
        long days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), t.toLocalDate());
        String at = WindowEditor.time(t.getHour() * 60 + t.getMinute());
        if (days <= 0) return String.format(L10n.t("Free window starts today at %s"), at);
        if (days == 1) return String.format(L10n.t("Free window starts tomorrow at %s"), at);
        java.util.Locale loc = c.getResources().getConfiguration().getLocales().get(0);
        return String.format(L10n.t("Free window starts %1$s at %2$s"), t.getDayOfWeek().getDisplayName(TextStyle.FULL, loc), at);
    }

    static String appLabel(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    // ---- the settings' cards ------------------------------------------------------------------------------------

    /**
     * The code before the Screen time settings. Nothing is granted: it only lets this visit in. Holding OK for a moment
     * asks the parent's phone for a new code, if the code was forgotten.
     */
    static void enterSettings(Activity a, Runnable ok) {
        UnlockPanel p = new UnlockPanel(a, new UnlockPanel.Host() {
            @Override
            public void onUnlocked(int minutes, boolean wholeTv) {
            }

            @Override
            public void onCodeOk() {
                hide(a);
                a.getWindow().getDecorView().post(ok);
            }

            @Override
            public void onCancel() {
                hide(a);
            }
        });
        p.setOpaque(false);
        p.setCodeOnly(true);
        p.setTexts(L10n.t("Screen time"), L10n.t("Enter the code to open the settings"));
        p.setCancelLabel(L10n.t("Forgot the code? Hold OK. Back to cancel"));
        show(a, p, () -> forgot(a, ok));
    }

    /** Choose a code twice and keep it. Then {@code done}. */
    static void setCode(Activity a, Runnable done) {
        hide(a);
        show(a, new ScreenLockCard(a, new ScreenLockCard.Host() {
            @Override
            public void onDone(String code) {
                ScreenTime.setCode(a, code);
                hide(a);
                a.getWindow().getDecorView().post(done);
            }

            @Override
            public void onCancel() {
                hide(a);
            }
        }), null);
    }

    /**
     * The code was forgotten: ask the parent's phone (ntfy) for a new one. The pop-up there has Allow and Deny; one tap
     * on Allow lets this TV choose a new code. Without the phone set up there is no way back but clearing TV Town's data.
     */
    private static void forgot(Activity a, Runnable ok) {
        if (!ParentPhone.ready(a)) {
            android.widget.Toast.makeText(a, L10n.t("Set up Parent's phone in Screen time first. Without it only clearing TV Town's data helps"), android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        long gap = ParentPhone.nextAskInMs(a);
        if (gap > 0) {
            android.widget.Toast.makeText(a, String.format(L10n.t("Next request in %s"), String.format(java.util.Locale.US, "%d:%02d", gap / 60000, gap / 1000 % 60)), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        android.widget.Toast.makeText(a, L10n.t("Asked the parent's phone. Waiting up to 15 minutes"), android.widget.Toast.LENGTH_LONG).show();
        ParentPhone.ask(a, 1, ParentPhone.RESET, "", new ParentPhone.Callback() {
            @Override
            public void approved(int minutes) {
                hide(a);
                a.getWindow().getDecorView().post(() -> setCode(a, ok));
            }

            @Override
            public void denied() {
                android.widget.Toast.makeText(a, L10n.t("The parent said no"), android.widget.Toast.LENGTH_LONG).show();
            }

            @Override
            public void timeout() {
                android.widget.Toast.makeText(a, L10n.t("No answer"), android.widget.Toast.LENGTH_LONG).show();
            }

            @Override
            public void error() {
                android.widget.Toast.makeText(a, L10n.t("Could not send. Check the internet"), android.widget.Toast.LENGTH_LONG).show();
            }
        });
    }

    /** The editor of one free window (null: a new one). */
    static void editWindow(Activity a, @Nullable ScreenTime.Window w, WindowEditor.Host host) {
        hide(a);
        show(a, new WindowEditor(a, w, new WindowEditor.Host() {
            @Override
            public void onSave(ScreenTime.Window x) {
                hide(a);
                host.onSave(x);
            }

            @Override
            public void onDelete() {
                hide(a);
                host.onDelete();
            }

            @Override
            public void onCancel() {
                hide(a);
                host.onCancel();
            }
        }), null);
    }

    // ---- hosting a card in the screen ---------------------------------------------------------------------------

    /** The card on screen now, and where the focus was before it; at most one. */
    @Nullable
    private static Holder shown;
    @Nullable
    private static View before;

    /**
     * Puts a card over the whole screen and gives it the keys. {@code longOk} runs when OK is held (the unlock card's "I
     * forgot the code").
     */
    private static void show(Activity a, View card, @Nullable Runnable longOk) {
        if (a.isFinishing() || a.isDestroyed()) return;
        ViewGroup root = a.findViewById(android.R.id.content);
        if (root == null) return;
        if (!shownOn(a)) {   // a card left in another screen is taken away; the focus to give back is this screen's
            drop();
            before = a.getCurrentFocus();
        }
        Holder h = new Holder(a, card, longOk);
        shown = h;
        takeKeys(a, h);
        root.addView(h, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.requestFocus();
    }

    /** Is a card up on this screen? */
    private static boolean shownOn(Activity a) {
        Holder h = shown;
        return h != null && h.isAttachedToWindow() && h.getContext() == a;
    }

    // The card takes the remote's keys whatever has the focus: TV Town's screens grab it back now and then, and then
    // the screen behind the card was the one being steered. So the window's own key callback asks the card first.
    @Nullable
    private static android.view.Window keyWindow;
    @Nullable
    private static android.view.Window.Callback keyOriginal;

    private static void takeKeys(Activity a, Holder h) {
        giveKeysBack();
        android.view.Window w = a.getWindow();
        final android.view.Window.Callback orig = w.getCallback();
        if (orig == null) return;
        android.view.Window.Callback proxy = (android.view.Window.Callback) java.lang.reflect.Proxy.newProxyInstance(
                android.view.Window.Callback.class.getClassLoader(), new Class[]{android.view.Window.Callback.class},
                (p, m, args) -> {
                    if ("dispatchKeyEvent".equals(m.getName()) && args != null && args.length == 1 && shown == h && h.isAttachedToWindow()
                            && h.take((KeyEvent) args[0])) {
                        return true;
                    }
                    try {
                        return m.invoke(orig, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause() == null ? e : e.getCause();
                    }
                });
        keyWindow = w;
        keyOriginal = orig;
        w.setCallback(proxy);
    }

    private static void giveKeysBack() {
        android.view.Window w = keyWindow;
        android.view.Window.Callback orig = keyOriginal;
        keyWindow = null;
        keyOriginal = null;
        if (w != null && orig != null) w.setCallback(orig);
    }

    private static void drop() {
        giveKeysBack();
        Holder h = shown;
        shown = null;
        if (h != null && h.getParent() instanceof ViewGroup) ((ViewGroup) h.getParent()).removeView(h);
    }

    /** Takes the card away and gives the focus back to what had it. */
    static void hide(Activity a) {
        if (shown == null) return;
        drop();
        View b = before;
        before = null;
        if (b != null) b.requestFocus();
    }

    /** A dimmed full-screen frame round a card; sees the keys first, for the held OK. */
    private static final class Holder extends FrameLayout {
        @Nullable
        private final Runnable longOk;
        private long okDownAt;
        private boolean fired;

        Holder(Context c, View card, @Nullable Runnable longOk) {
            super(c);
            this.longOk = longOk;
            setBackgroundColor(0xB3000000);
            setFocusable(false);
            addView(card, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }

        /** Counts a held OK; true when it just ran the long-press action (that key is then used up). */
        private boolean heldOk(KeyEvent e) {
            int kc = e.getKeyCode();
            if (longOk != null && (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                if (e.getAction() == KeyEvent.ACTION_UP) fired = false;
                else if (e.getRepeatCount() == 0) {
                    okDownAt = e.getEventTime();
                    fired = false;
                } else if (!fired && e.getEventTime() - okDownAt >= 1500) {
                    fired = true;
                    longOk.run();
                    return true;
                }
            }
            return false;
        }

        /** A key for the card, whatever has the focus: true if taken (everything but volume, which the TV handles). */
        boolean take(KeyEvent e) {
            if (TvCard.isVolume(e.getKeyCode())) return false;
            if (!heldOk(e)) getChildAt(0).dispatchKeyEvent(e);
            return true;
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent e) {
            if (heldOk(e)) return true;
            return super.dispatchKeyEvent(e);
        }
    }
}
