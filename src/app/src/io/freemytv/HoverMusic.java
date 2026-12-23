package io.freemytv;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Quiet hover music for the home shelf: every app has its own calm piano loop in the spirit of a cozy block game
 * (assets/audio/hover_1..8.wav, synthesized by make_hover_audio.py: original, copyright-free felt piano, pads and a
 * soft room). Twitch, Google Play, YouTube Music, YouTube and Lampa each get a different one; other apps keep a
 * stable loop from their key. The app's tune fades in while that app is focused and out when the focus goes
 * elsewhere, so switching apps cross-fades from one app's music into the next app's. Everything runs on a background
 * thread (MediaPlayer calls can take a few milliseconds and must never stutter a focus animation); fade steps are
 * 45 ms.
 */
final class HoverMusic {
    private static final float VOLUME = 0.20f;        // quiet: a soft bed under the room, never louder than the clicks
    private static final long FADE_MS = 45;
    private static final float FADE_IN = 1f / 16f;    // ~0.72 s
    private static final float FADE_OUT = 1f / 7f;    // ~0.32 s

    private final Context ctx;
    private final HandlerThread thread = new HandlerThread("hover-music", Process.THREAD_PRIORITY_BACKGROUND);
    private final Handler handler;
    private MediaPlayer player;
    private int playing;          // track now loaded (0 = none)
    private int target;           // track asked for (0 = silence)
    private int failed;           // track that couldn't be played: that app stays quiet rather than retrying every frame
    private float level;          // 0..1 fade
    private String wanted = "";   // app the home screen last asked for (kept on this thread only)
    private boolean released;
    private final Runnable fade = this::fadeStep;

    HoverMusic(Context c) {
        ctx = c.getApplicationContext();
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    /** The app now focused on the shelf, or null for no music. Cheap to call on every frame: repeats are ignored. */
    void hover(HomeApps.Item it) {
        final String key = it == null ? "" : it.key + "|" + it.pkg;
        final int track = it == null ? 0 : trackFor(it.key, it.pkg);
        handler.post(() -> {
            if (released || key.equals(wanted)) return;
            wanted = key;
            if (it == null) {
                target = 0;
            } else {
                // The app's own loop (not a broken asset: that app stays silent instead of retrying every frame).
                if (track != failed) failed = 0;
                target = track == failed ? 0 : track;
            }
            handler.removeCallbacks(fade);
            fadeStep();
        });
    }

    /**
     * Each app's own loop: Twitch = Sundial (4), Google Play = Meadow (1), YouTube Music = Glowstone (8),
     * YouTube = Harbor (3), Lampa = Cabin (6); any other app gets a stable one of the remaining three.
     */
    static int trackFor(String key, String pkg) {
        String k = ((key == null ? "" : key) + " " + (pkg == null ? "" : pkg)).toLowerCase(java.util.Locale.ROOT);
        if (k.contains("twitch")) return 4;
        if (k.contains("vending") || k.contains("play")) return 1;
        if (k.contains("music")) return 8;
        if (k.contains("youtube") || k.contains("smarttube")) return 3;
        if (k.contains("lampa")) return 6;
        int[] others = {5, 2, 7};
        int h = 0;
        String src = key == null || key.isEmpty() ? pkg : key;
        if (src != null) for (int i = 0; i < src.length(); i++) h = (h * 31 + src.charAt(i)) & 0x7FFFFFFF;
        return others[h % others.length];
    }

    /** Silence (home screen paused, screen reader or sounds off): fades out and releases the player. */
    void stop() {
        handler.post(() -> {
            wanted = "";
            target = 0;
            handler.removeCallbacks(fade);
            fadeStep();
        });
    }

    void release() {
        handler.post(() -> {
            released = true;
            wanted = "";
            target = 0;
            handler.removeCallbacks(fade);
            stopPlayer();
            thread.quitSafely();
        });
    }

    private void fadeStep() {
        if (released) return;
        boolean again = false;
        if (player != null && playing != target) {
            level -= FADE_OUT;
            if (level <= 0) {
                level = 0;
                stopPlayer();
            } else {
                again = true;
            }
        }
        if (player == null && target != 0 && level <= 0.001f) {
            start(target);
        }
        if (player != null && playing == target) {
            level = Math.min(1f, level + FADE_IN);
            again = again || level < 1f;
        }
        if (player != null) {
            float v = VOLUME * Math.max(0f, Math.min(1f, level));
            try {
                player.setVolume(v, v);
            } catch (IllegalStateException ignored) {
            }
        }
        if (again) handler.postDelayed(fade, FADE_MS);
    }

    private void start(int track) {
        try {
            File f = wav(track);
            MediaPlayer p = new MediaPlayer();
            p.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            p.setDataSource(f.getPath());
            p.setLooping(true);
            p.setVolume(0, 0);
            p.prepare();
            p.start();
            player = p;
            playing = track;
            level = 0;
        } catch (IOException | RuntimeException e) {
            AppLog.w("hover music " + track + " unavailable: " + e.getMessage());
            stopPlayer();
            playing = 0;
            failed = track;
            target = 0;
        }
    }

    private void stopPlayer() {
        if (player == null) return;
        try {
            player.stop();
        } catch (IllegalStateException ignored) {
        }
        try {
            player.release();
        } catch (RuntimeException ignored) {
        }
        player = null;
        playing = 0;
    }

    /** The loop's WAV in the cache (copied from the assets once; about 750 KB each). */
    private File wav(int track) throws IOException {
        // New name for the piano loops: the cache from the older pads has the same byte size, and only the size is checked.
        File f = new File(ctx.getCacheDir(), "hover_piano_" + track + ".wav");
        // make_hover_audio.py: 12 s, 16000 Hz, stereo, 16-bit PCM + 44-byte header
        long size = 44 + Math.round(12f * 16_000 * 4);
        if (f.exists() && f.length() == size) return f;
        AssetManager am = ctx.getAssets();
        byte[] buf = new byte[16 * 1024];
        try (InputStream in = am.open("audio/hover_" + track + ".wav");
             FileOutputStream out = new FileOutputStream(f)) {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        return f;
    }

}
