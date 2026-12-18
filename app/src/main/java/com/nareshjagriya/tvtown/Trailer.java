package com.nareshjagriya.tvtown;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.TextureView;

import java.util.HashMap;
import java.util.Map;

/**
 * A silent trailer behind Home's top picture (Customize → Home → Trailer behind the top picture). The trailer's video
 * address is found with NewPipeExtractor (as the YouTube saver does), and played without sound into a TextureView that
 * sits under Home; Home draws nothing over it while it plays. Anything that goes wrong just leaves the picture as it is.
 */
final class Trailer {

    private final Context ctx;
    private final TextureView view;
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<String, String> addresses = new HashMap<>();   // YouTube id → video address, kept for the session
    /** Why the last trailer did not play (shown once, since the trailer is an experiment). */
    volatile String lastError = "";
    private MediaPlayer player;
    private int generation;   // each start is one; a stop (or another start) makes the earlier one's answers count for nothing

    Trailer(Context ctx, TextureView view) {
        this.ctx = ctx.getApplicationContext();
        this.view = view;
        view.setAlpha(0f);
    }

    /** Plays the YouTube video with this id. live runs when its first picture shows; ended when it ends or can't play. */
    void play(String youtubeId, Runnable live, Runnable ended) {
        stop();
        final int gen = ++generation;
        new Thread(() -> {
            String url;
            try {
                synchronized (addresses) {
                    url = addresses.get(youtubeId);
                }
                if (url == null) {
                    url = YtSaver.silentUrl(youtubeId);
                    synchronized (addresses) {
                        addresses.put(youtubeId, url);
                    }
                }
            } catch (Throwable e) {
                android.util.Log.w("TVTown", "trailer " + youtubeId + ": " + e);
                lastError = String.valueOf(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                main.post(() -> {
                    if (gen == generation) ended.run();
                });
                return;
            }
            final String address = url;
            main.post(() -> {
                if (gen == generation) start(address, gen, live, ended);
            });
        }, "trailer").start();
    }

    private void start(String url, int gen, Runnable live, Runnable ended) {
        SurfaceTexture st = view.getSurfaceTexture();
        if (st == null) {   // the surface is made once the view is on screen: try again in a moment
            main.postDelayed(() -> {
                if (gen == generation) start(url, gen, live, ended);
            }, 300);
            return;
        }
        try {
            MediaPlayer mp = new MediaPlayer();
            player = mp;
            mp.setSurface(new Surface(st));
            mp.setDataSource(url);
            mp.setVolume(0, 0);
            mp.setOnPreparedListener(MediaPlayer::start);
            mp.setOnInfoListener((p, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && gen == generation) {
                    view.setAlpha(1f);
                    live.run();
                }
                return false;
            });
            mp.setOnCompletionListener(p -> {
                if (gen == generation) ended.run();
            });
            mp.setOnErrorListener((p, what, extra) -> {
                android.util.Log.w("TVTown", "trailer player " + what + "/" + extra);
                lastError = "player " + what + "/" + extra;
                if (gen == generation) ended.run();
                return true;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            android.util.Log.w("TVTown", "trailer start: " + e);
            if (gen == generation) ended.run();
        }
    }

    /** Stops it and takes the picture away. */
    void stop() {
        generation++;
        view.setAlpha(0f);
        MediaPlayer mp = player;
        player = null;
        if (mp != null) {
            try {
                mp.reset();
                mp.release();
            } catch (RuntimeException ignored) {
                // gone already
            }
        }
    }
}
