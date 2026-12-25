package io.freemytv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Shader;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The per-app wallpapers of the glass clock look (assets/backdrops/<key>.jpg, drawn by make_app_backdrops.py):
 * Twitch, Google Play, YouTube Music, YouTube and Lampa. One full-screen 1920×1080 picture per app, swapped with a
 * cross-fade when the focus moves along the shelf, while the clock takes the app's colours (GlassHome.Theme).
 * The liquid glass does not sample the sharp picture: each app also ships a pre-blurred glass copy
 * (assets/backdrops/<key>_glass.jpg: the full-resolution artwork with a real Gaussian blur of radius 32 px, kept at
 * 960×540) so the panels in front show a smooth frosted blur, never downscaled pixels.
 */
final class AppBackdrop {
    private AppBackdrop() {}

    /** The five shelf apps' wallpapers, plus the three space scenes of the Movies, Shows and Search tabs. */
    private static final String[] KEYS = {"twitch", "play", "ytmusic", "youtube", "lampa", "space_movies", "space_shows", "space_search"};
    /** Decoded 1920×1080 wallpapers (8 MB each): the focused app and its neighbours stay decoded in memory. */
    private static final LinkedHashMap<String, Bitmap> BITMAPS = new LinkedHashMap<String, Bitmap>(5, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 3;
        }
    };
    private static final Map<String, int[]> GLASS = new HashMap<>(), FROST = new HashMap<>();
    private static final Map<String, BitmapShader> GLASS_SHADERS = new HashMap<>();
    private static final Set<String> LOADING = new HashSet<>();
    /** One background thread prepares wallpapers and glass copies ahead of the focus, so switching never hitches. */
    private static final java.util.concurrent.ExecutorService PRELOAD =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "app-backdrops");
                t.setDaemon(true);
                return t;
            });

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

    /** The sharp wallpaper (1920×1080), decoded once; null when the app has none (or it can't be read). */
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

    /** Background: prepares the blurred glass/frost copies of all five wallpapers right after start. */
    static void preloadAll(Context c) {
        final Context app = c.getApplicationContext();
        PRELOAD.execute(() -> {
            for (String k : KEYS) {
                glass(app, k);
                frost(app, k);
                glassShader(app, k);
            }
        });
    }

    /** Background: decodes one wallpaper ahead of the focus (its neighbours are asked for when the focus moves). */
    static void prefetch(Context c, String key) {
        if (!has(key)) return;
        synchronized (BITMAPS) {
            if (BITMAPS.containsKey(key) || !LOADING.add(key)) return;
        }
        final Context app = c.getApplicationContext();
        PRELOAD.execute(() -> {
            try {
                bitmap(app, key);
            } finally {
                synchronized (BITMAPS) {
                    LOADING.remove(key);
                }
            }
        });
    }

    /**
     * The pre-blurred wallpaper as a ready BitmapShader (960×540, linear filtering), cached per app: the liquid glass
     * can switch its image by swapping shaders, with no pixel upload on the UI thread.
     */
    static BitmapShader glassShader(Context c, String key) {
        if (!has(key)) return null;
        synchronized (GLASS_SHADERS) {
            BitmapShader s = GLASS_SHADERS.get(key);
            if (s != null) return s;
        }
        int[] px = glass(c, key);
        if (px == null) return null;
        Bitmap b = Bitmap.createBitmap(Backdrop.GW, Backdrop.GH, Bitmap.Config.ARGB_8888);
        b.setPixels(px, 0, Backdrop.GW, 0, 0, Backdrop.GW, Backdrop.GH);
        BitmapShader s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        s.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        synchronized (GLASS_SHADERS) {
            GLASS_SHADERS.put(key, s);
        }
        return s;
    }

    /** The pre-blurred glass copy of the wallpaper at Backdrop.GW × GH, cached per app. */
    static int[] glass(Context c, String key) {
        return pixels(c, key, Backdrop.GW, Backdrop.GH, GLASS);
    }

    /** The same blurred artwork at the frost size (Backdrop.FW × FH), cached per app. */
    static int[] frost(Context c, String key) {
        return pixels(c, key, Backdrop.FW, Backdrop.FH, FROST);
    }

    private static int[] pixels(Context c, String key, int w, int h, Map<String, int[]> cache) {
        if (!has(key)) return null;
        synchronized (cache) {
            int[] px = cache.get(key);
            if (px != null) return px;
        }
        // The blurred glass copy first (a real Gaussian blur of the full-resolution artwork); a sharp fallback only
        // if that file is missing.
        Bitmap src = load(c, "backdrops/" + key + "_glass.jpg");
        boolean sharp = false;
        if (src == null) {
            src = bitmap(c, key);
            sharp = true;
        }
        if (src == null) return null;
        Bitmap small = Bitmap.createScaledBitmap(src, w, h, true);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != src) small.recycle();
        if (sharp && cache == GLASS) px = blur(px, w, h, 16, 2);
        synchronized (cache) {
            cache.put(key, px);
        }
        return px;
    }

    private static Bitmap load(Context c, String asset) {
        try (InputStream in = c.getApplicationContext().getAssets().open(asset)) {
            return BitmapFactory.decodeStream(in);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Fallback blur for an app without a pre-blurred glass file: separable box blur, two passes (rounded edges). */
    private static int[] blur(int[] px, int w, int h, int radius, int passes) {
        int[] a = px.clone(), b = new int[px.length];
        int win = 2 * radius + 1, half = win / 2;
        for (int pass = 0; pass < passes; pass++) {
            for (int y = 0; y < h; y++) {
                int base = y * w, r = 0, g = 0, bl = 0;
                for (int i = -radius; i <= radius; i++) {
                    int c = a[base + Math.max(0, Math.min(w - 1, i))];
                    r += (c >> 16) & 255;
                    g += (c >> 8) & 255;
                    bl += c & 255;
                }
                for (int x = 0; x < w; x++) {
                    b[base + x] = 0xFF000000 | (((r + half) / win) << 16) | (((g + half) / win) << 8) | ((bl + half) / win);
                    int out = a[base + Math.max(0, x - radius)];
                    int in = a[base + Math.min(w - 1, x + radius + 1)];
                    r += ((in >> 16) & 255) - ((out >> 16) & 255);
                    g += ((in >> 8) & 255) - ((out >> 8) & 255);
                    bl += (in & 255) - (out & 255);
                }
            }
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, bl = 0;
                for (int i = -radius; i <= radius; i++) {
                    int c = b[Math.max(0, Math.min(h - 1, i)) * w + x];
                    r += (c >> 16) & 255;
                    g += (c >> 8) & 255;
                    bl += c & 255;
                }
                for (int y = 0; y < h; y++) {
                    a[y * w + x] = 0xFF000000 | (((r + half) / win) << 16) | (((g + half) / win) << 8) | ((bl + half) / win);
                    int out = b[Math.max(0, y - radius) * w + x];
                    int in = b[Math.min(h - 1, y + radius + 1) * w + x];
                    r += ((in >> 16) & 255) - ((out >> 16) & 255);
                    g += ((in >> 8) & 255) - ((out >> 8) & 255);
                    bl += (in & 255) - (out & 255);
                }
            }
        }
        return a;
    }
}
