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
            case "st:tvbe":
                return everyName(r.tvBreak);
            case "st:tvbl":
                return lengthName(r.tvBreak);
            case "st:tvlim":
                return limitName(r.tvDailyMin);
            default:
                if (tag.startsWith("st:day:")) return dayValue(tag.substring(7));
                if (tag.startsWith("st:da:") || tag.startsWith("st:dh:")) return dayDetailValue(tag);
                if (tag.startsWith("st:wk:")) {
                    long ms = 0;
                    for (ScreenTime.DayUsage d : ScreenTime.usageDays(ctx, 7)) {
                        Long v = d.apps.get(tag.substring(6));
                        if (v != null) ms += v;
                    }
                    return minutesName((int) Math.max(1, ms / 60_000L));
                }
                if (tag.startsWith("st:app:")) return modeName(r.app(tag.substring(7)).mode);
                if (tag.startsWith("st:amode:")) return modeName(r.app(tag.substring(9)).mode);
                if (tag.startsWith("st:abe:")) return everyName(r.app(tag.substring(7)).brk);
                if (tag.startsWith("st:abl:")) return lengthName(r.app(tag.substring(7)).brk);
                if (tag.startsWith("st:alim:")) return limitName(r.app(tag.substring(8)).dailyMin);
                return null;
        }
    }

    /** Choices for a break ("every N minutes of use, rest for M") and for the day's limit; 0 = off. */
    private static final int[] EVERY = {0, 30, 45, 55, 60, 90}, LENGTH = {5, 10, 15};
    private static final int[] LIMITS = {0, 30, 45, 60, 90, 120, 150, 180, 240, 300, 360};

    private static String minutesName(int m) {
        if (m < 60) return String.format(L10n.t("%d min"), m);
        return m % 60 == 0 ? String.format(L10n.t("%d h"), m / 60) : String.format(L10n.t("%d h %d min"), m / 60, m % 60);
    }

    private String everyName(@Nullable ScreenTime.Break b) {
        return b == null ? ctx.getString(R.string.off) : String.format(L10n.t("Every %s"), minutesName(b.everyMin));
    }

    private static String lengthName(@Nullable ScreenTime.Break b) {
        return b == null ? "-" : minutesName(b.lengthMin);
    }

    private String limitName(@Nullable Integer m) {
        return m == null || m <= 0 ? ctx.getString(R.string.off) : minutesName(m);
    }

    /** The next (or, with dir -1, previous) of the choices after {@code now}; the first when {@code now} is not one of them. */
    private static int step(int[] opts, int now, int dir) {
        int at = 0;
        for (int i = 0; i < opts.length; i++) if (opts[i] == now) at = i;
        return opts[Math.floorMod(at + (dir == 0 ? 1 : dir), opts.length)];
    }

    /** Switches a break on/off or changes how often it comes; {@code b} is the current one. Keeps the length. */
    @Nullable
    private static ScreenTime.Break everyChanged(@Nullable ScreenTime.Break b, int dir) {
        int every = step(EVERY, b == null ? 0 : b.everyMin, dir);
        return every == 0 ? null : new ScreenTime.Break(every, b == null ? LENGTH[0] : b.lengthMin);
    }

    @Nullable
    private static ScreenTime.Break lengthChanged(@Nullable ScreenTime.Break b, int dir) {
        return b == null ? null : new ScreenTime.Break(b.everyMin, step(LENGTH, b.lengthMin, dir));
    }

    @Nullable
    private static Integer limitChanged(@Nullable Integer m, int dir) {
        int next = step(LIMITS, m == null ? 0 : m, dir);
        return next == 0 ? null : next;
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
            case "st:tvbe":
                r.tvBreak = everyChanged(r.tvBreak, dir);
                ScreenTime.save(ctx, r);
                return;
            case "st:tvbl":
                r.tvBreak = lengthChanged(r.tvBreak, dir);
                ScreenTime.save(ctx, r);
                return;
            case "st:tvlim":
                r.tvDailyMin = limitChanged(r.tvDailyMin, dir);
                ScreenTime.save(ctx, r);
                return;
            default:
                if (tag.startsWith("st:app:")) cycleApp(r, tag.substring(7), dir);
                else if (tag.startsWith("st:amode:")) cycleApp(r, tag.substring(9), dir);
                else if (tag.startsWith("st:abe:")) editApp(r, tag.substring(7), a -> a.brk = everyChanged(a.brk, dir));
                else if (tag.startsWith("st:abl:")) editApp(r, tag.substring(7), a -> a.brk = lengthChanged(a.brk, dir));
                else if (tag.startsWith("st:alim:")) editApp(r, tag.substring(8), a -> a.dailyMin = limitChanged(a.dailyMin, dir));
        }
    }

    private void editApp(ScreenTime.Rules r, String pkg, java.util.function.Consumer<ScreenTime.AppRule> what) {
        ScreenTime.AppRule a = r.apps.get(pkg);
        if (a == null) a = new ScreenTime.AppRule(ScreenTime.INHERIT);   // a break or a limit does not change how it follows the lock
        what.accept(a);
        r.apps.put(pkg, a);
        ScreenTime.save(ctx, r);
    }

    /** Like the whole TV, always free, always the code: the next one in the chosen direction. */
    private void cycleApp(ScreenTime.Rules r, String pkg, int dir) {
        String[] modes = {ScreenTime.INHERIT, ScreenTime.FREE, ScreenTime.CODE, ScreenTime.SCHEDULE};
        ScreenTime.AppRule a = r.apps.get(pkg);
        int at = 0;
        if (a != null) for (int i = 0; i < modes.length; i++) if (modes[i].equals(a.mode)) at = i;
        String next = modes[Math.floorMod(at + (dir == 0 ? 1 : dir), modes.length)];
        if (a == null) a = new ScreenTime.AppRule(next);
        a.mode = next;   // its own schedule, break and limit stay in the rule (only used in SCHEDULE mode), so cycling past it loses nothing
        if (ScreenTime.INHERIT.equals(next) && a.windows.isEmpty() && a.brk == null && a.dailyMin == null) r.apps.remove(pkg);
        else r.apps.put(pkg, a);
        ScreenTime.save(ctx, r);
    }

    /** OK on a row. */
    void activate(GlassSheet s, GlassSheet.Row row) {
        String tag = String.valueOf(row.tag);
        if (row.kind == GlassSheet.VALUE) {
            // OK on an app opens its page (how it follows the lock, its windows, break and limit)
            if (tag.startsWith("st:app:")) openApp(tag.substring(7), s, 0);
            else change(s, tag, 0);
            return;
        }
        switch (tag) {
            case "st:enter":
                enter(s);
                return;
            case "st:setup":   // the first time: a code twice, then the lock is on
                ScreenLock.setCode(activity(), () -> {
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
            case "st:usage":
                openUsage(s);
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
            case "st:web":
                host.present(ParentWebSettings.sheet(activity(), host.kit(), s));
                return;
            case "st:chcode":
                ScreenLock.setCode(activity(), () -> s.say(L10n.t("Code changed")));
                return;
            default:
                if (tag.startsWith("st:day:")) openDay(s, parse(tag.substring(7)), "");
                else if (tag.startsWith("st:da:")) {
                    int cut = tag.indexOf(':', 6);
                    openDay(s, parse(tag.substring(6, cut)), tag.substring(cut + 1));
                } else if (tag.startsWith("st:win:")) editWindow(s, "", tag.substring(7));
                else if (tag.startsWith("st:aw:")) {
                    int cut = tag.lastIndexOf(':');
                    editWindow(s, tag.substring(6, cut), tag.substring(cut + 1));
                }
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
        s.add(GlassSheet.NOTE, L10n.t("You choose the code and enter it twice. Set up Parent's phone too: it is the only way back if the code is forgotten."), null, null);
        s.add(GlassSheet.NOTE, L10n.t("The home helper must be on, so the lock can guard other apps."), null, null);
        s.add(GlassSheet.ACTION, L10n.t("Set a code and start"), icon(WheelArt.Glyph.KEY), "st:setup");
        host.present(s);
    }

    private void openMain(GlassSheet from) {
        GlassSheet s = sheet("Screen time", WheelArt.Glyph.KEY, "screentime", from);
        s.add(GlassSheet.VALUE, L10n.t("Lock on"), icon(WheelArt.Glyph.KEY), "st:on");
        if (!HomeKeyService.enabled(ctx)) s.add(GlassSheet.NOTE, L10n.t("The home helper is off, so only TV Town is guarded."), null, null);
        addToday(s);
        s.add(GlassSheet.ACTION, L10n.t("Home helper (guards other apps)"), icon(WheelArt.Glyph.TV), "st:helper");
        s.add(GlassSheet.ACTION, L10n.t("Whole TV: free windows"), icon(WheelArt.Glyph.TV), "st:tv");
        more(s);
        s.add(GlassSheet.ACTION, L10n.t("Apps"), icon(WheelArt.Glyph.GRID), "st:apps");
        more(s);
        s.add(GlassSheet.ACTION, L10n.t("Security"), icon(WheelArt.Glyph.KEY), "st:sec");
        more(s);
        s.add(GlassSheet.ACTION, L10n.t("Parent's phone"), icon(WheelArt.Glyph.TV), "st:phone");
        more(s);
        s.add(GlassSheet.ACTION, L10n.t("Set up from phone"), icon(WheelArt.Glyph.TV), "st:web");
        more(s);
        host.present(s);
    }

    /** "Today: TV 1 h 25 min" and the apps used most, from the counting the helper does on its tick. */
    private void addToday(GlassSheet s) {
        long tv = 0;
        int shown = 0;
        List<String> lines = new ArrayList<>();
        for (java.util.Map.Entry<String, Long> e : ScreenTime.usageToday(ctx)) {
            if (ScreenTime.TV.equals(e.getKey())) tv = e.getValue();
            else if (shown < 3) {
                shown++;
                lines.add(ScreenLock.appLabel(ctx, e.getKey()) + ": " + minutesName((int) Math.max(1, e.getValue() / 60_000L)));
            }
        }
        s.add(GlassSheet.ACTION, String.format(L10n.t("Today: TV %s"), minutesName((int) (tv / 60_000L))), icon(WheelArt.Glyph.TV), "st:usage");
        more(s);
        for (String l : lines) s.add(GlassSheet.NOTE, l, null, null);
    }

    /** The overview: today and the 6 days before, the week's total and average, and the apps used most that week. */
    private void openUsage(GlassSheet from) {
        ScreenTime.Rules r = ScreenTime.rules(ctx);
        List<ScreenTime.DayUsage> days = ScreenTime.usageDays(ctx, 7);
        GlassSheet s = sheet("Overview", WheelArt.Glyph.TV, "stusage", from);
        long max = 1, total = 0;
        java.util.Map<String, Long> apps = new java.util.LinkedHashMap<>();
        for (ScreenTime.DayUsage d : days) {
            max = Math.max(max, d.tvMs);
            total += d.tvMs;
            for (java.util.Map.Entry<String, Long> e : d.apps.entrySet()) {
                Long old = apps.get(e.getKey());
                apps.put(e.getKey(), (old == null ? 0 : old) + e.getValue());
            }
        }
        for (int i = 0; i < days.size(); i++) {
            ScreenTime.DayUsage d = days.get(i);
            // a small bar of blocks, as long as the day is compared with the busiest day (it is shown in the row's name)
            int blocks = (int) Math.round(10.0 * d.tvMs / max);
            StringBuilder bar = new StringBuilder();
            for (int b = 0; b < 10; b++) bar.append(b < blocks ? '\u2588' : '\u2591');
            String name = i == 0 ? L10n.t("Today") : WindowEditor.dayName(d.date.getDayOfWeek().getValue() - 1) + " " + d.date.getDayOfMonth() + ". " + d.date.getMonthValue() + ".";
            s.add(GlassSheet.ACTION, name + "   " + bar, null, "st:day:" + i);
        }
        s.add(GlassSheet.NOTE, String.format(L10n.t("Week: TV %1$s, %2$s a day"), minutesName((int) (total / 60_000L)), minutesName((int) (total / days.size() / 60_000L))), null, null);
        if (r.tvDailyMin != null && r.tvDailyMin > 0) s.add(GlassSheet.NOTE, String.format(L10n.t("Daily limit: %s"), minutesName(r.tvDailyMin)), null, null);
        List<java.util.Map.Entry<String, Long>> top = new ArrayList<>(apps.entrySet());
        java.util.Collections.sort(top, (a, b) -> Long.compare(b.getValue(), a.getValue()));
        if (!top.isEmpty()) s.add(GlassSheet.HEADER, L10n.t("Apps this week"), null, null);
        for (int i = 0; i < top.size() && i < 8; i++) {
            s.add(GlassSheet.ACTION, ScreenLock.appLabel(ctx, top.get(i).getKey()), null, "st:wk:" + top.get(i).getKey());
        }
        host.present(s);
    }

    /** The time on the right of an overview row: a day's TV time (with "over the limit"), or an app's time that week. */
    @Nullable
    private String dayValue(String index) {
        List<ScreenTime.DayUsage> days = ScreenTime.usageDays(ctx, 7);
        int i = parse(index);
        if (i >= days.size()) return null;
        ScreenTime.DayUsage d = days.get(i);
        String t = minutesName((int) (d.tvMs / 60_000L));
        return ScreenTime.overLimit(ScreenTime.rules(ctx), d) ? t + " \u00b7 " + L10n.t("over the limit") : t;
    }

    private static String hourName(int h) {
        return (h < 10 ? "0" : "") + h + ":00\u2013" + (h + 1 < 10 ? "0" : "") + (h + 1) + ":00";
    }

    private static String bar(long ms, long full) {
        int blocks = (int) Math.min(10, Math.round(10.0 * ms / full));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) b.append(i < blocks ? '\u2588' : '\u2591');
        return b.toString();
    }

    /**
     * One day in detail: how long the TV was on, each app's time, and hour by hour what was on. {@code pkg} empty: the whole
     * TV (the apps listed, OK on one shows that app's hours); else only that app.
     */
    private void openDay(GlassSheet from, int index, String pkg) {
        List<ScreenTime.DayUsage> days = ScreenTime.usageDays(ctx, 7);
        if (index < 0 || index >= days.size()) return;
        ScreenTime.DayUsage d = days.get(index);
        boolean tv = pkg.isEmpty();
        String when = index == 0 ? L10n.t("Today") : WindowEditor.dayName(d.date.getDayOfWeek().getValue() - 1) + " " + d.date.getDayOfMonth() + ". " + d.date.getMonthValue() + ".";
        GlassSheet s = sheet(when + (tv ? "" : " \u00b7 " + ScreenLock.appLabel(ctx, pkg)), WheelArt.Glyph.TV, "stday", from);
        long total = tv ? d.tvMs : d.apps.containsKey(pkg) ? d.apps.get(pkg) : 0;
        if (total < 60_000L) {
            s.add(GlassSheet.NOTE, L10n.t("Nothing was used this day."), null, null);
            host.present(s);
            return;
        }
        s.add(GlassSheet.NOTE, String.format(tv ? L10n.t("TV on: %s") : L10n.t("In front: %s"), minutesName((int) Math.max(1, total / 60_000L)))
                + (tv && ScreenTime.overLimit(ScreenTime.rules(ctx), d) ? " \u00b7 " + L10n.t("over the limit") : ""), null, null);
        if (tv && !d.apps.isEmpty()) {
            s.add(GlassSheet.HEADER, L10n.t("Apps"), null, null);
            int n = 0;
            for (java.util.Map.Entry<String, Long> e : d.apps.entrySet()) {
                if (n++ >= 8) break;
                s.add(GlassSheet.ACTION, ScreenLock.appLabel(ctx, e.getKey()) + "   " + bar(e.getValue(), Math.max(1, d.tvMs)), null, "st:da:" + index + ":" + e.getKey());
            }
        }
        long[] hours = d.hours.get(tv ? ScreenTime.TV : pkg);
        if (hours != null) {
            s.add(GlassSheet.HEADER, L10n.t("By hour"), null, null);
            for (int h = 0; h < 24; h++) {
                if (hours[h] < 60_000L) continue;
                String top = "";
                if (tv) {   // the app that had most of that hour
                    long best = 0;
                    for (java.util.Map.Entry<String, long[]> e : d.hours.entrySet()) {
                        if (ScreenTime.TV.equals(e.getKey()) || e.getValue()[h] <= best) continue;
                        best = e.getValue()[h];
                        top = e.getKey();
                    }
                }
                String label = hourName(h) + "   " + bar(hours[h], 3_600_000L) + (top.isEmpty() ? "" : "   " + ScreenLock.appLabel(ctx, top));
                s.add(GlassSheet.ACTION, label, null, "st:dh:" + index + ":" + (tv ? ScreenTime.TV : pkg) + ":" + h);
            }
        }
        host.present(s);
    }

    /** The time on the right of a day-detail row: an app's day total, or one hour's minutes. */
    @Nullable
    private String dayDetailValue(String tag) {
        List<ScreenTime.DayUsage> days = ScreenTime.usageDays(ctx, 7);
        String[] p = tag.split(":");
        try {
            ScreenTime.DayUsage d = days.get(Integer.parseInt(p[2]));
            if ("da".equals(p[1])) {
                Long v = d.apps.get(p[3]);
                return v == null ? null : minutesName((int) Math.max(1, v / 60_000L));
            }
            long[] hours = d.hours.get(p[3]);
            return hours == null ? null : minutesName((int) Math.max(1, hours[Integer.parseInt(p[4])] / 60_000L));
        } catch (RuntimeException e) {
            return null;
        }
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
        s.add(GlassSheet.VALUE, L10n.t("Break"), icon(WheelArt.Glyph.SLIDERS), "st:tvbe");
        s.add(GlassSheet.VALUE, L10n.t("Break length"), icon(WheelArt.Glyph.SLIDERS), "st:tvbl");
        s.add(GlassSheet.VALUE, L10n.t("Daily limit"), icon(WheelArt.Glyph.SLIDERS), "st:tvlim");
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
        s.add(GlassSheet.NOTE, L10n.t("OK on an app opens its page: windows, break and limit."), null, null);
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
        host.present(s);
    }

    /** One app's own schedule: its windows, its break and its daily limit (they count only while the app is on "Own schedule"). */
    private void openApp(String pkg, GlassSheet from, int select) {
        ScreenTime.AppRule a = ScreenTime.rules(ctx).app(pkg);
        GlassSheet s = sheet(ScreenLock.appLabel(ctx, pkg), WheelArt.Glyph.GRID, "stapp", from);
        s.add(GlassSheet.VALUE, L10n.t("How it follows the lock"), icon(WheelArt.Glyph.PLAY), "st:amode:" + pkg);
        s.add(GlassSheet.NOTE, L10n.t("Left and right change it. Windows count only on \"Own schedule\"; the break and the limit work with any choice."), null, null);
        for (int i = 0; i < a.windows.size(); i++) {
            s.add(GlassSheet.ACTION, WindowEditor.label(a.windows.get(i)), icon(WheelArt.Glyph.PENCIL), "st:aw:" + pkg + ":" + i);
            more(s);
        }
        s.add(GlassSheet.ACTION, L10n.t("Add a free window"), icon(WheelArt.Glyph.PLAY), "st:aw:" + pkg + ":new");
        s.add(GlassSheet.VALUE, L10n.t("Break"), icon(WheelArt.Glyph.SLIDERS), "st:abe:" + pkg);
        s.add(GlassSheet.VALUE, L10n.t("Break length"), icon(WheelArt.Glyph.SLIDERS), "st:abl:" + pkg);
        s.add(GlassSheet.VALUE, L10n.t("Daily limit"), icon(WheelArt.Glyph.SLIDERS), "st:alim:" + pkg);
        host.present(s);
        if (select > 0 && select < s.rows.size()) {
            s.sel = select;
            s.scroll = Math.max(0, select - s.visible + 1);
        }
    }

    /** The windows being edited: the TV's ({@code pkg} empty) or one app's. */
    private static List<ScreenTime.Window> windowsOf(ScreenTime.Rules r, String pkg) {
        if (pkg.isEmpty()) return r.tvWindows;
        ScreenTime.AppRule a = r.apps.get(pkg);
        if (a == null) {
            a = new ScreenTime.AppRule(ScreenTime.SCHEDULE);
            r.apps.put(pkg, a);
        }
        return a.windows;
    }

    private void reopen(GlassSheet from, String pkg, int select) {
        if (pkg.isEmpty()) openTv(from.parent, select);
        else openApp(pkg, from.parent, select);
    }

    private void editWindow(GlassSheet from, String pkg, String which) {
        ScreenTime.Rules r = ScreenTime.rules(ctx);
        int at = "new".equals(which) ? -1 : parse(which);
        if (at >= windowsOf(r, pkg).size()) return;
        ScreenLock.editWindow(activity(), at < 0 ? null : windowsOf(r, pkg).get(at), new WindowEditor.Host() {
            @Override
            public void onSave(ScreenTime.Window w) {
                ScreenTime.Rules r2 = ScreenTime.rules(ctx);
                List<ScreenTime.Window> l = windowsOf(r2, pkg);
                if (at < 0) l.add(w);
                else if (at < l.size()) l.set(at, w);
                ScreenTime.save(ctx, r2);
                reopen(from, pkg, at < 0 ? l.size() : at + 1);
            }

            @Override
            public void onDelete() {
                ScreenTime.Rules r2 = ScreenTime.rules(ctx);
                List<ScreenTime.Window> l = windowsOf(r2, pkg);
                if (at >= 0 && at < l.size()) l.remove(at);
                ScreenTime.save(ctx, r2);
                reopen(from, pkg, 0);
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
