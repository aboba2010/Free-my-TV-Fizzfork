package io.freemytv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Lampa history posters on the glass slab: 2:3 pictures decoded in the background once, at the poster's size on
 * screen (centre-cropped), and kept in memory. Drawing only reuses them. https addresses (other apps' art) go through
 * NetPicture's checks; Lampa's own TMDB mirror (http://tmdbimg.bylampa.online/t/p/...) is the one plain-http host read
 * here, and only that host with a TMDB poster path (Lampa writes it so, and image.tmdb.org is blocked on some
 * networks). No redirects, pictures only, with size and time limits; content:// pictures come from the app's provider.
 * A picture that can't be read leaves the tile's monogram in its place and isn't tried again for a while.
 * Pictures are also kept on disk (cacheDir/posters, up to 120 files / 24 MB): the films and series tabs show them
 * again at once after a restart, and offline too.
 */
final class PosterArt {
    /** The poster on the 1920×1080 slab; the pictures are made at this times the UI's scale (setScale). */
    static final int W = 200, H = 300;
    /** Lampa's TMDB image mirror (plain http): the only non-https host this app fetches pictures from. */
    static final String LAMPA_IMG_HOST = "tmdbimg.bylampa.online";
    private static final int MAX_BYTES = 8 << 20;
    private static final long MAX_PIXELS = 2_000_000;
    private static final long RETRY_MS = 10 * 60_000L, NET_RETRY_MS = 2 * 60_000L;
    private static final int CACHE_MAX_FILES = 120;
    private static final long CACHE_MAX_BYTES = 24L << 20;
    private static final java.util.regex.Pattern LAMPA_POSTER =
            java.util.regex.Pattern.compile("/t/p/[a-z0-9_]+/[A-Za-z0-9_-]+\\.(jpg|jpeg|png|webp)");

    private final Context app;
    private final File diskDir;
    private final Runnable onLoaded;
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final ExecutorService NET = Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private volatile int pw = W, ph = H;
    private final Set<String> pending = new HashSet<>();
    private final Map<String, Long> failed = new HashMap<>();
    private final Map<String, Bitmap> cache = new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            if (size() <= 16) return false;
            shaders.remove(eldest.getValue());
            return true;
        }
    };
    private final Map<Bitmap, BitmapShader> shaders = new HashMap<>();   // rounded-corner fills, made with each picture

    PosterArt(Context c, Runnable onLoaded) {
        app = c.getApplicationContext();
        diskDir = new File(app.getCacheDir(), "posters");
        this.onLoaded = onLoaded;
    }

    /** The poster's picture, or null while it isn't in (loading, or it failed). Cheap: a map lookup. */
    Bitmap get(Uri uri, String key) {
        if (closed || uri == null || key == null) return null;
        boolean net = "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme());
        synchronized (cache) {
            Bitmap b = cache.get(key);
            if (b != null || pending.contains(key)) return b;
            Long at = failed.get(key);
            if (at != null && System.currentTimeMillis() - at < (net ? NET_RETRY_MS : RETRY_MS)) return null;
            pending.add(key);
        }
        (net ? NET : IO).execute(() -> {
            if (closed) return;
            Bitmap b = null;
            File disk = diskFile(key);
            try {
                // Disk cache first: the same poster isn't downloaded again on the next start (or offline).
                byte[] data = readDisk(disk);
                if (data != null) {
                    try {
                        b = load(data);
                    } catch (IOException e) {
                        //noinspection ResultOfMethodCallIgnored
                        disk.delete();
                        data = null;
                    }
                }
                if (b == null) {
                    data = read(uri);
                    writeDisk(disk, data);
                    b = load(data);
                }
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                AppLog.w("lampa poster: " + e.getMessage());
            }
            synchronized (cache) {
                pending.remove(key);
                if (closed) return;
                if (b != null) cache.put(key, b);
                else failed.put(key, System.currentTimeMillis());
            }
            main.post(() -> { if (!closed) onLoaded.run(); });
        });
        return null;
    }

    /** Where a poster is kept on disk: a hash of its address, so any URL is safe as a file name. */
    private File diskFile(String key) {
        String name;
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            char[] hex = new char[d.length * 2];
            final char[] digits = "0123456789abcdef".toCharArray();
            for (int i = 0; i < d.length; i++) {
                hex[i * 2] = digits[(d[i] >> 4) & 15];
                hex[i * 2 + 1] = digits[d[i] & 15];
            }
            name = new String(hex) + ".img";
        } catch (Exception e) {
            name = Integer.toHexString(key.hashCode()) + ".img";
        }
        return new File(diskDir, name);
    }

    private static byte[] readDisk(File f) {
        if (!f.isFile() || f.length() <= 0 || f.length() > MAX_BYTES) return null;
        try (InputStream in = new FileInputStream(f)) {
            return NetPicture.readAll(in, MAX_BYTES, Long.MAX_VALUE);
        } catch (IOException e) {
            return null;
        }
    }

    /** Saves a downloaded picture (atomically, via a temp file) and keeps the folder within its limits. */
    private void writeDisk(File f, byte[] data) {
        if (data == null || data.length == 0 || data.length > MAX_BYTES) return;
        //noinspection ResultOfMethodCallIgnored
        diskDir.mkdirs();
        File tmp = new File(diskDir, f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        pruneDisk();
    }

    /** Oldest files go first once there are more than CACHE_MAX_FILES or more than CACHE_MAX_BYTES. */
    private void pruneDisk() {
        File[] files = diskDir.listFiles((dir, name) -> name.endsWith(".img") || name.endsWith(".img.tmp"));
        if (files == null || files.length == 0) return;
        long total = 0;
        for (File x : files) total += x.length();
        if (files.length <= CACHE_MAX_FILES && total <= CACHE_MAX_BYTES) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int left = files.length;
        for (File x : files) {
            if (left <= CACHE_MAX_FILES && total <= CACHE_MAX_BYTES) break;
            total -= x.length();
            left--;
            //noinspection ResultOfMethodCallIgnored
            x.delete();
        }
    }

    /** The picture's shader, for drawing it in a rounded rectangle (null while the picture isn't in). */
    BitmapShader shader(Bitmap b) {
        if (b == null) return null;
        synchronized (cache) {
            BitmapShader s = shaders.get(b);
            if (s == null) {
                s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                shaders.put(b, s);
            }
            return s;
        }
    }

    /** The UI's scale (width / 1920): pictures already made at another size are made again. */
    void setScale(float k) {
        int width = Math.max(1, Math.round(W * k)), height = Math.max(1, Math.round(H * k));
        if (width == pw && height == ph) return;
        pw = width;
        ph = height;
        synchronized (cache) {
            cache.clear();
            shaders.clear();
        }
    }

    void close() {
        closed = true;
        synchronized (cache) {
            cache.clear();
            shaders.clear();
        }
    }

    private byte[] read(Uri uri) throws IOException {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("https".equals(scheme)) return NetPicture.get(uri.toString());
        if ("http".equals(scheme)) return readLampaMirror(uri);
        try (InputStream in = app.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("no picture there");
            return NetPicture.readAll(in, MAX_BYTES, System.currentTimeMillis() + 12_000);
        }
    }

    /** Lampa's poster mirror: exactly its host and a TMDB poster path, no redirects, a picture, within the limits. */
    private static byte[] readLampaMirror(Uri uri) throws IOException {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath();
        if (!LAMPA_IMG_HOST.equals(host) || uri.getUserInfo() != null || uri.getPort() != -1 || uri.getQuery() != null
                || uri.getFragment() != null || path == null || !LAMPA_POSTER.matcher(path).matches()) {
            throw new IOException("unexpected picture address");
        }
        HttpURLConnection c = (HttpURLConnection) new URL(uri.toString()).openConnection();
        try {
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "FreeMyTV");
            c.setRequestProperty("Accept", "image/*");
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("answer " + code);
            String type = c.getContentType();
            if (type == null || !type.trim().toLowerCase(Locale.ROOT).startsWith("image/")) throw new IOException("not a picture");
            if (c.getContentLength() > MAX_BYTES) throw new IOException("picture too large");
            try (InputStream in = c.getInputStream()) {
                return NetPicture.readAll(in, MAX_BYTES, System.currentTimeMillis() + 10_000);
            }
        } finally {
            c.disconnect();
        }
    }

    private Bitmap load(byte[] data) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("unreadable picture");
        int cw = pw, ch = ph, bw = bounds.outWidth, bh = bounds.outHeight;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        for (int s = 1; bw / (s * 2) >= cw && bh / (s * 2) >= ch || (long) (bw / s) * (bh / s) > MAX_PIXELS; s *= 2) {
            opts.inSampleSize = s * 2;
        }
        Bitmap src = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        if (src == null) throw new IOException("unreadable picture");
        int sw = src.getWidth(), sh = src.getHeight();
        // Centre crop to 2:3.
        Rect from = (long) sw * ch > (long) sh * cw ? new Rect((sw - sh * cw / ch) / 2, 0, (sw + sh * cw / ch) / 2, sh)
                : new Rect(0, (sh - sw * ch / cw) / 2, sw, (sh + sw * ch / cw) / 2);
        Bitmap out = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
        new Canvas(out).drawBitmap(src, from, new Rect(0, 0, cw, ch), new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
        src.recycle();
        return out;
    }
}
