package com.nareshjagriya.tvtown;

import android.app.Application;
import android.content.Context;

/** Reads the content style and streaming country before any screen or service starts. */
public class TvTownApp extends Application {

    private static Context app;

    /** The app's context, for things that live outside any screen (Keys). */
    static Context context() {
        return app;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        app = this;
        autoRestore();
        // Kodi is handed a ".strm" file by its path (file://): Android would stop that at the door, so the check is off.
        android.os.StrictMode.setVmPolicy(new android.os.StrictMode.VmPolicy.Builder().build());
        Style.init(this);
        Lang.init(this);
        L10n.init(this);   // the chosen language's words (nothing to load for English)
        Frost.init(this);
        Lite.init(this);
        ServiceRepair.restore(this);   // the home helper, if a force stop switched it off
        freeOldLookups();
    }

    /**
     * A new install (the Welcome screen not done yet): when a backup is on the drive or in Downloads/TV Town, it is read
     * back before anything else starts, so everything you set up is there from the first screen. A copy that has been set
     * up is never touched: its settings are newer than any backup.
     */
    private void autoRestore() {
        android.content.SharedPreferences home = getSharedPreferences("home", MODE_PRIVATE);
        if (home.getBoolean("welcomed", false)) return;
        int n = Backup.restore(this);
        if (n > 0) {
            android.util.Log.i("TVTown", "Restored " + n + " settings from a backup at the first start");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> android.widget.Toast
                    .makeText(this, L10n.t("Settings restored from your backup"), android.widget.Toast.LENGTH_LONG).show());
        }
    }

    /**
     * Once: song details, lyrics and singers' lookups are kept on the drive now, so the answers an earlier version
     * kept in the TV's memory go (anything else there, like TMDB answers, simply loads again).
     */
    private void freeOldLookups() {
        android.content.SharedPreferences p = getSharedPreferences("home", MODE_PRIVATE);
        if (p.getBoolean("lookups_on_drive", false)) return;
        p.edit().putBoolean("lookups_on_drive", true).apply();
        new Thread(() -> {
            java.io.File[] old = new java.io.File(getCacheDir(), "http").listFiles();
            if (old != null) for (java.io.File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }, "free").start();
    }
}
