package com.nareshjagriya.tvtown;

import android.app.Activity;
import android.content.Context;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Customize → Screen time: the pages behind the code. The Customize page lists one entry for it; this builds its glass
 * pages (the lock's switch, the TV's free windows, one mode for each app, security) and handles their rows, so HomeView
 * only has to pass the three row callbacks on. Rows are tagged "st:...".
 */
final class ScreenTimeSettings {

    interface Host {
        GlassKit kit();

        /** The apps the dock and the app list know, to give each a mode. */
        List<Apps.App> apps();

        /** Lays the page out and shows it. */
        void present(GlassSheet s);

        /** Opens the TV's accessibility settings where the home helper is switched on. */
        void switchOnHelper(GlassSheet s);
    }

    static final String PREFIX = "st:";

    private final Context ctx;
    private final Host host;
    /** The code was entered during this visit to Customize: no second ask when going back and forth. */
    private boolean visitOk;

    ScreenTimeSettings(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
    }

    /** Customize opened again: the code is asked again. */
    void newVisit() {
        visitOk = false;
    }

    private Activity activity() {
        return (Activity) ctx;
    }

    // ---- rows ---------------------------------------------------------------------------------------------------

    /** The words on the right of a row (a switch's On/Off, a choice). */
    @Nullable
    String value(String tag) {
        ScreenTime.Rules r = ScreenTime.rules(ctx);
        switch (tag) {
            case "st:on":
                return ctx.getString(r.enabled ? R.string.on : R.string.off);
            case "st:lockset":
                return ctx.getString(r.lockTvSettings ? R.string.on : R.string.off);
            case "st:when":
                return ScreenTime.FREE.equals(r.whenNoWindows) ? L10n.t("Free") : L10n.t("Needs the code");
            case "st:phone":
                return ctx.getString(ParentPhone.enabled(ctx) ? R.string.on : R.string.off);
            case "st:helper":
                return ctx.getString(HomeKeyService.enabled(ctx) ? R.string.setup_done : R.string.setup_todo);
            case "st:tv":
                return r.tvWindows.isEmpty() ? L10n.t("None") : String.valueOf(r.tvWindows.size());
            case "st:apps": {
                int n = 0;
                for (ScreenTime.AppRule a : r.apps.values()) if (!ScreenTime.INHERIT.equals(a.mode)) n++;
                return n == 0 ? L10n.t("None") : n + L10n.t(" apps");
            }
            default:
                if (tag.startsWith("st:app:")) return modeName(r.app(tag.substring(7)).mode);
                return null;
        }
    }

    private static String modeName(String mode) {
        switch (mode) {
            case ScreenTime.FREE:
                return L10n.t("Always free");
            case ScreenTime.CODE:
                return L10n.t("Always needs the code");
            case ScreenTime.SCHEDULE:
                return L10n.t("Own schedule");
            default:
                return L10n.t("Like the whole TV");
        }
    }

    /** Left or right on a switch or a choice (OK does the same, forwards). */
    void change(GlassSheet s, String tag, int dir) {
        ScreenTime.Rules r = ScreenTime.rules(ctx);
        switch (tag) {
            case "st:on":
                r.enabled = !r.enabled;
                ScreenTime.save(ctx, r);
                if (r.enabled && !HomeKeyService.enabled(ctx)) s.say(L10n.t("Switch on the home helper too, or only TV Town is guarded"));
                return;
            case "st:lockset":
                r.lockTvSettings = !r.lockTvSettings;
                ScreenTime.save(ctx, r);
                return;
            case "st:when":
                r.whenNoWindows = ScreenTime.FREE.equals(r.whenNoWindows) ? ScreenTime.LOCKED : ScreenTime.FREE;
                ScreenTime.save(ctx, r);
                return;
            default:
                if (tag.startsWith("st:app:")) cycleApp(r, tag.substring(7), dir);
        }
    }

    /** Like the whole TV, always free, always the code: the next one in the chosen direction. */
    private void cycleApp(ScreenTime.Rules r, String pkg, int dir) {
        String[] modes = {ScreenTime.INHERIT, ScreenTime.FREE, ScreenTime.CODE};
        ScreenTime.AppRule a = r.apps.get(pkg);
        int at = 0;
        if (a != null) for (int i = 0; i < modes.length; i++) if (modes[i].equals(a.mode)) at = i;
        String next = modes[Math.floorMod(at + (dir == 0 ? 1 : dir), modes.length)];
        if (a == null) a = new ScreenTime.AppRule(next);
        a.mode = next;   // its own schedule (a later phase) is kept in the rule
        if (ScreenTime.INHERIT.equals(next) && a.windows.isEmpty() && a.brk == null) r.apps.remove(pkg);
        else r.apps.put(pkg, a);
        ScreenTime.save(ctx, r);
    }

    /** OK on a row. */
    void activate(GlassSheet s, GlassSheet.Row row) {
        String tag = String.valueOf(row.tag);
        if (row.kind == GlassSheet.VALUE) {
            change(s, tag, 0);
            return;
        }
        switch (tag) {
            case "st:enter":
                enter(s);
                return;
            case "st:setup":   // the first time: a code twice, then the recovery code, then the lock is on
                ScreenLock.setCode(activity(), true, () -> {
                    ScreenTime.Rules r = ScreenTime.rules(ctx);
                    r.enabled = true;
                    ScreenTime.save(ctx, r);
                    visitOk = true;
                    openMain(s.parent != null ? s.parent : s);
                });
                return;
            case "st:helper":
                host.switchOnHelper(s);
                return;
            case "st:tv":
                openTv(s, 0);
                return;
            case "st:apps":
                openApps(s);
                return;
            case "st:sec":
                openSecurity(s);
                return;
            case "st:phone":
                host.present(ParentPhoneSettings.sheet(activity(), host.kit(), s));
                return;
            case "st:chcode":
                ScreenLock.setCode(activity(), false, () -> s.say(L10n.t("Code changed")));
                return;
            case "st:newrec":
                ScreenLock.showRecovery(activity(), () -> s.say(L10n.t("New recovery code made. The old one no longer works")));
                return;
            default:
                if (tag.startsWith("st:win:")) editWindow(s, tag.substring(7));
        }
    }

    // ---- pages --------------------------------------------------------------------------------------------------

    /** OK on the Screen time category of Customize: the code (or the set-up the first time), then the page. */
    private void enter(GlassSheet from) {
        if (!ScreenTime.hasCode(ctx)) {
            openIntro(from);
        } else if (visitOk) {
            openMain(from);
        } else {
            ScreenLock.enterSettings(activity(), () -> {
                visitOk = true;
                openMain(from);
            });
        }
    }

    private GlassSheet sheet(String title, WheelArt.Glyph glyph, String id, @Nullable GlassSheet parent) {
        GlassSheet s = new GlassSheet(host.kit(), L10n.t(title), glyph, id, "");
        s.parent = parent;
        return s;
    }

    private android.graphics.Bitmap icon(WheelArt.Glyph g) {
        return host.kit().glyph(g, 38);
    }

    private void more(GlassSheet s) {
        s.rows.get(s.rows.size() - 1).more = true;
    }

    private void openIntro(GlassSheet from) {
        GlassSheet s = sheet("Screen time", WheelArt.Glyph.KEY, "stintro", from);
        s.add(GlassSheet.NOTE, L10n.t("Choose when the TV and each app can be used."), null, null);
        s.add(GlassSheet.NOTE, L10n.t("Outside that time it asks for a code from the remote."), null, null);
        s.add(GlassSheet.NOTE, L10n.t("You choose the code, then get a recovery code to write down."), null, null);
        s.add(GlassSheet.NOTE, L10n.t("The home helper must be on, so the lock can guard other apps."), null, null);
        s.add(GlassSheet.ACTION, L10n.t("Set a code and start"), icon(WheelArt.Glyph.KEY), "st:setup");
        host.present(s);
    }

    private void openMain(GlassSheet from) {
        GlassSheet s = sheet("Screen time", WheelArt.Glyph.KEY, "screentime", from);
        s.add(GlassSheet.VALUE, L10n.t("Lock on"), icon(WheelArt.Glyph.KEY), "st:on");
        if (!HomeKeyService.enabled(ctx)) s.add(GlassSheet.NOTE, L10n.t("The home helper is off, so only TV Town is guarded."), null, null);
        s.add(GlassSheet.ACTION, L10n.t("Home helper (guards other apps)"), icon(WheelArt.Glyph.TV), "st:helper");
        s.add(GlassSheet.ACTION, L10n.t("Whole TV: free windows"), icon(WheelArt.Glyph.TV), "st:tv");
        more(s);
        s.add(GlassSheet.ACTION, L10n.t("Apps"), icon(WheelArt.Glyph.GRID), "st:apps");
        more(s);
        s.add(GlassSheet.ACTION, L10n.t("Security"), icon(WheelArt.Glyph.KEY), "st:sec");
        more(s);
        s.add(GlassSheet.ACTION, L10n.t("Parent's phone"), icon(WheelArt.Glyph.TV), "st:phone");
        more(s);
        host.present(s);
    }

    /** The TV's free windows: one row each (OK edits), then a new one, and what happens when there are none. */
    private void openTv(GlassSheet from, int select) {
        ScreenTime.Rules r = ScreenTime.rules(ctx);
        GlassSheet s = sheet("Whole TV", WheelArt.Glyph.TV, "sttv", from);
        s.add(GlassSheet.NOTE, L10n.t("The TV needs no code inside a free window."), null, null);
        for (int i = 0; i < r.tvWindows.size(); i++) {
            s.add(GlassSheet.ACTION, WindowEditor.label(r.tvWindows.get(i)), icon(WheelArt.Glyph.PENCIL), "st:win:" + i);
            more(s);
        }
        s.add(GlassSheet.ACTION, L10n.t("Add a free window"), icon(WheelArt.Glyph.PLAY), "st:win:new");
        s.add(GlassSheet.VALUE, L10n.t("When there are no windows"), icon(WheelArt.Glyph.SLIDERS), "st:when");
        host.present(s);
        if (select > 0 && select < s.rows.size()) {
            s.sel = select;
            s.scroll = Math.max(0, select - s.visible + 1);
        }
    }

    /** What an app does: follow the whole TV, always free, or always the code. */
    private void openApps(GlassSheet from) {
        GlassSheet s = sheet("Apps", WheelArt.Glyph.GRID, "stapps", from);
        s.add(GlassSheet.NOTE, L10n.t("Left and right change how an app follows the lock."), null, null);
        List<Apps.App> list = new ArrayList<>(host.apps());
        java.util.Collections.sort(list, (a, b) -> a.label.compareToIgnoreCase(b.label));
        for (Apps.App a : list) {
            if (ScreenTime.OWN.equals(a.pkg) || ctx.getPackageName().equals(a.pkg)) continue;
            s.add(GlassSheet.VALUE, a.label, icon(WheelArt.Glyph.PLAY), "st:app:" + a.pkg);
        }
        host.present(s);
    }

    private void openSecurity(GlassSheet from) {
        GlassSheet s = sheet("Security", WheelArt.Glyph.KEY, "stsec", from);
        s.add(GlassSheet.NOTE, L10n.t("With this on, the TV's own settings need the code too."), null, null);
        s.add(GlassSheet.VALUE, L10n.t("Lock the TV's settings"), icon(WheelArt.Glyph.GEAR), "st:lockset");
        s.add(GlassSheet.ACTION, L10n.t("Change the code"), icon(WheelArt.Glyph.KEY), "st:chcode");
        s.add(GlassSheet.ACTION, L10n.t("New recovery code"), icon(WheelArt.Glyph.REDO), "st:newrec");
        host.present(s);
    }

    private void editWindow(GlassSheet from, String which) {
        ScreenTime.Rules r = ScreenTime.rules(ctx);
        int at = "new".equals(which) ? -1 : parse(which);
        if (at >= r.tvWindows.size()) return;
        ScreenLock.editWindow(activity(), at < 0 ? null : r.tvWindows.get(at), new WindowEditor.Host() {
            @Override
            public void onSave(ScreenTime.Window w) {
                ScreenTime.Rules r2 = ScreenTime.rules(ctx);
                if (at < 0) r2.tvWindows.add(w);
                else if (at < r2.tvWindows.size()) r2.tvWindows.set(at, w);
                ScreenTime.save(ctx, r2);
                openTv(from.parent, at < 0 ? r2.tvWindows.size() : at + 1);
            }

            @Override
            public void onDelete() {
                ScreenTime.Rules r2 = ScreenTime.rules(ctx);
                if (at >= 0 && at < r2.tvWindows.size()) r2.tvWindows.remove(at);
                ScreenTime.save(ctx, r2);
                openTv(from.parent, 0);
            }

            @Override
            public void onCancel() {
            }
        });
    }

    private static int parse(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
