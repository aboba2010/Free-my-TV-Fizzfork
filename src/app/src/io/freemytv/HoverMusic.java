package io.freemytv;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/**
 * Quiet hover music for the home shelf: every app has its own calm loop in the spirit of a cozy block game
 * (assets/audio/hover_1..8.wav, synthesized by make_hover_audio.py: original, copyright-free tracks with different
 * instruments, tempos and keys). Twitch, Google Play, YouTube Music, YouTube and Lampa each get a different one; other
 * apps keep a stable loop from their key. The app's tune fades in while that app is focused and out when the focus
 * goes elsewhere, so switching apps cross-fades from one app's music into the next app's. The loops are seamless and
 * streamed into an AudioTrack in a continuous ring (the last sample is followed directly by the first, no gap and no
 * seek, unlike MediaPlayer's loop). Everything runs on background threads (starting a track takes a few milliseconds
 * and must never stutter a focus animation); fade steps are 45 ms.
 */
final class HoverMusic {
    private static final float VOLUME = 0.20f;        // quiet: a soft bed under the room, never louder than the clicks
    private static final long FADE_MS = 45;
    private static final float FADE_IN = 1f / 16f;    // ~0.72 s
    private static final float FADE_OUT = 1f / 7f;    // ~0.32 s
    private static final int RATE = 16000, FRAME_BYTES = 4;   // 16 kHz, stereo, 16-bit: 4 bytes per frame
    /** make_hover_audio.py: 12 s + the 44-byte WAV header. */
    private static final long WAV_BYTES = 44 + Math.round(12f * RATE * FRAME_BYTES);
    private static final int FEED_CHUNK = 8192;       // bytes per write (a multiple of the 4-byte frame)

    /** One playing loop: the AudioTrack and the thread that keeps feeding its PCM data around and around. */
    private static final class Player {
        final AudioTrack track;
        final Thread feeder;
        volatile boolean run = true;

        Player(AudioTrack t, byte[] pcm) {
            track = t;
            feeder = new Thread(() -> feed(pcm), "hover-pcm");
            feeder.setDaemon(true);
        }

        /** Writes the loop into the track's stream forever: the end of the buffer is followed straight by its start. */
        private void feed(byte[] pcm) {
            int pos = 0, len = pcm.length;
            while (run) {
                int n = Math.min(FEED_CHUNK, len - pos) & ~3;
                if (n <= 0) {
                    pos = 0;
                    continue;
                }
                try {
                    int w = track.write(pcm, pos, n);   // blocking: keeps the stream buffer full, gaplessly
                    if (w <= 0) break;
                    pos += w;
                    if (pos >= len) pos = 0;
                } catch (RuntimeException e) {
                    break;                             // the track was stopped/released
                }
            }
        }

        void stop() {
            run = false;
            try {
                track.pause();
                track.flush();
                track.stop();
            } catch (RuntimeException ignored) {
            }
            try {
                track.release();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private final Context ctx;
    private final HandlerThread thread = new HandlerThread("hover-music", Process.THREAD_PRIORITY_BACKGROUND);
    private final Handler handler;
    private Player player;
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

    /** The Movies / Shows tabs' loop: weightless deep-space ambient (track 9, Cosmos). */
    static final int SPACE_TRACK = 9;
    /** The Search tab's loop: mysterious radar sweep and echoing glass notes (track 10, Signal). */
    static final int SEARCH_TRACK = 10;

    /** The app now focused on the shelf, or null for no music. Cheap to call on every frame: repeats are ignored. */
    void hover(HomeApps.Item it) {
        request(it == null ? "" : it.key + "|" + it.pkg, it == null ? 0 : trackFor(it.key, it.pkg));
    }

    /** The Movies / Shows / Search tabs: their own space loops instead of a shelf app's tune. */
    void space(int track) {
        request(track == SEARCH_TRACK ? "search" : "space", track);
    }

    private void request(final String key, final int track) {
        handler.post(() -> {
            if (released || key.equals(wanted)) return;
            wanted = key;
            if (track == 0) {
                target = 0;
            } else {
                // The loop is there (a broken asset stays silent instead of retrying every frame).
                if (track != failed) failed = 0;
                target = track == failed ? 0 : track;
            }
            handler.removeCallbacks(fade);
            fadeStep();
        });
    }

    /**
     * Each app's own loop: Twitch = Sundial (4, marimba groove), Google Play = Meadow (1, piano + music box),
     * YouTube Music = Glowstone (8, bright kalimba/plucks), YouTube = Harbor (3, plucked harp waltz),
     * Lampa = Snowfall (5, glass bells, matching its grey look); any other app gets a stable one of the remaining
     * three (Cabin, Lantern, Clouds).
     */
    static int trackFor(String key, String pkg) {
        String k = ((key == null ? "" : key) + " " + (pkg == null ? "" : pkg)).toLowerCase(java.util.Locale.ROOT);
        if (k.contains("twitch")) return 4;
        if (k.contains("vending") || k.contains("play")) return 1;
        if (k.contains("music")) return 8;
        if (k.contains("youtube") || k.contains("smarttube")) return 3;
        if (k.contains("lampa")) return 5;
        int[] others = {6, 2, 7};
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
                player.track.setVolume(v);
            } catch (RuntimeException ignored) {
            }
        }
        if (again) handler.postDelayed(fade, FADE_MS);
    }

    private void start(int track) {
        AudioTrack t = null;
        try {
            byte[] pcm = readPcm(wav(track));
            if (pcm.length < FEED_CHUNK) throw new IOException("empty loop");
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            int buffer = Math.max(min > 0 ? min * 2 : 0, 64 * 1024);   // ~1 s of audio: plenty for gapless feeding
            t = new AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(buffer)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            if (t.getState() != AudioTrack.STATE_INITIALIZED) throw new IOException("player not initialized");
            t.setVolume(0f);
            t.play();
            player = new Player(t, pcm);
            player.feeder.start();
            playing = track;
            level = 0;
        } catch (IOException | RuntimeException e) {
            AppLog.w("hover music " + track + " unavailable: " + e.getMessage());
            if (t != null) {
                try {
                    t.release();
                } catch (RuntimeException ignored) {
                }
            }
            player = null;
            playing = 0;
            failed = track;
            target = 0;
        }
    }

    private void stopPlayer() {
        if (player == null) return;
        player.stop();
        player = null;
        playing = 0;
    }

    /** The loop's WAV in the cache (copied from the assets once; about 750 KB each). */
    private File wav(int track) throws IOException {
        // New name for the redesigned loops: the old cache files have the same byte size and only the size is checked.
        File f = new File(ctx.getCacheDir(), "hover_v2_" + track + ".wav");
        if (f.exists() && f.length() == WAV_BYTES) return f;
        AssetManager am = ctx.getAssets();
        byte[] buf = new byte[16 * 1024];
        try (InputStream in = am.open("audio/hover_" + track + ".wav");
             FileOutputStream out = new FileOutputStream(f)) {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        return f;
    }

    /** The PCM data of a WAV file (the "data" chunk, without the header). */
    private static byte[] readPcm(File f) throws IOException {
        int len = (int) f.length();
        if (len <= 44 || len > 4_000_000) throw new IOException("unexpected wav size");
        byte[] all = new byte[len];
        int off = 0;
        try (FileInputStream in = new FileInputStream(f)) {
            while (off < len) {
                int n = in.read(all, off, len - off);
                if (n < 0) break;
                off += n;
            }
        }
        if (off != len || all[0] != 'R' || all[1] != 'I' || all[2] != 'F' || all[3] != 'F') throw new IOException("not a wav");
        int pos = 12;
        while (pos + 8 <= len) {
            int size = (all[pos + 4] & 255) | ((all[pos + 5] & 255) << 8) | ((all[pos + 6] & 255) << 16) | ((all[pos + 7] & 255) << 24);
            if (size < 0) break;
            if (all[pos] == 'd' && all[pos + 1] == 'a' && all[pos + 2] == 't' && all[pos + 3] == 'a') {
                int start = pos + 8, avail = Math.min(size, len - start);
                return Arrays.copyOfRange(all, start, start + avail);
            }
            pos += 8 + size + (size & 1);
        }
        throw new IOException("no data chunk");
    }
}
