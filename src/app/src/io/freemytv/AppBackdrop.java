package io.freemytv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The per-app wallpapers of the glass clock look (assets/backdrops/<key>.jpg, drawn by make_app_backdrops.py):
 * Twitch, Google Play, YouTube Music, YouTube and Lampa. One full-screen picture per app, swapped with a cross-fade
 * when the focus moves along the shelf, while the clock takes the app's colours (GlassHome.Theme). The pictures also
 * feed the liquid glass (480×270) and its frost copy (192×108), cut down once per app.
 */
final class AppBackdrop {
    private AppBackdrop() {}

    private static final String[] KEYS = {"twitch", "play", "ytmusic", "youtube", "lampa"};
    /** Decoded 1920×1080 wallpapers (8 MB each): the one fading out and the one fading in stay in memory. */
    private static final LinkedHashMap<String, Bitmap> BITMAPS = new LinkedHashMap<String, Bitmap>(4, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 2;
        }
    };
    private static final Map<String, int[]> GLASS = new HashMap<>(), FROST = new HashMap<>();

    /** The shelf app's wallpaper key ("twitch", "play", "ytmusic", "youtube", "lampa"), or "" for none. */
    static String keyFor(String key, String pkg) {
        String k = ((key == null ? "" : key) + " " + (pkg == null ? "" : pkg)).toLowerCase(java.util.Locale.ROOT);
        if (k.contains("twitch")) return "twitch";
        if (k.contains("music")) return "ytmusic";
        if (k.contains("youtube") || k.contains("smarttube")) return "youtube";
        if (k.contains("vending") || k.contains("play")) return "play";
        if (k.contains("lampa")) return "lampa";
        return "";
    }

    static boolean has(String key) {
        if (key == null) return false;
        for (String k : KEYS) if (k.equals(key)) return true;
        return false;
    }

    /** The wallpaper (1280×720), decoded once; null when the app has none (or it can't be read). */
    static Bitmap bitmap(Context c, String key) {
        if (!has(key)) return null;
        synchronized (BITMAPS) {
            Bitmap b = BITMAPS.get(key);
            if (b != null) return b;
        }
        Bitmap b = null;
        try (InputStream in = c.getApplicationContext().getAssets().open("backdrops/" + key + ".jpg")) {
            b = BitmapFactory.decodeStream(in);
        } catch (IOException | RuntimeException e) {
            AppLog.w("app wallpaper " + key + ": " + e.getMessage());
        }
        if (b == null) return null;
        synchronized (BITMAPS) {
            BITMAPS.put(key, b);
        }
        return b;
    }

    /** The wallpaper cut down to the glass sample size (Backdrop.GW × GH), cached per app. */
    static int[] glass(Context c, String key) {
        return pixels(c, key, Backdrop.GW, Backdrop.GH, GLASS);
    }

    /** The wallpaper cut down to the frost size (Backdrop.FW × FH), cached per app. */
    static int[] frost(Context c, String key) {
        return pixels(c, key, Backdrop.FW, Backdrop.FH, FROST);
    }

    private static int[] pixels(Context c, String key, int w, int h, Map<String, int[]> cache) {
        if (!has(key)) return null;
        synchronized (cache) {
            int[] px = cache.get(key);
            if (px != null) return px;
        }
        Bitmap b = bitmap(c, key);
        if (b == null) return null;
        Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != b) small.recycle();
        synchronized (cache) {
            cache.put(key, px);
        }
        return px;
    }
}
