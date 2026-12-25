package io.freemytv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * iPhone-like glass home look: a deep emerald aurora background and a frosted glass slab holding the giant green
 * gradient clock (with glossy pearl orbs for the colon and a small red badge at the bottom right, as in the photo).
 * Everything is measured in the app's 1920 × 1080 design space and scaled by k = width / 1920.
 */
final class GlassHome {
    // Slab geometry in design units (1920 × 1080).
    static final float SLAB_L = 80, SLAB_T = 236, SLAB_R = 1840, SLAB_B = 790, SLAB_RAD = 72;
    // The digits' ink box inside the slab: 398 tall fills ~80% of the slab's width with "20:46", as in the photo.
    static final float CLOCK_TOP = 270, CLOCK_H = 398;

    private static final float[] BG_STOPS = {0f, 0.35f, 0.62f, 0.86f, 1f};
    private static final int[] BG_COLORS = {0xFF030A0E, 0xFF05141C, 0xFF071925, 0xFF041017, 0xFF02090D};
    // cx, cy, rx, ry (fractions of the screen), r, g, b, strength
    private static final float[][] BLOBS = {
            {0.06f, 0.20f, 0.40f, 0.42f, 18, 205, 150, 0.42f},
            {0.58f, 0.04f, 0.55f, 0.30f, 22, 175, 205, 0.26f},
            {0.94f, 0.30f, 0.40f, 0.42f, 44, 92, 255, 0.40f},
            {0.88f, 0.66f, 0.34f, 0.30f, 74, 228, 140, 0.16f},
            {0.32f, 0.99f, 0.55f, 0.30f, 16, 165, 180, 0.30f},
            {0.93f, 0.96f, 0.36f, 0.30f, 68, 60, 205, 0.24f},
            {0.50f, 0.95f, 0.50f, 0.18f, 18, 130, 150, 0.10f},
    };

    private final Context ctx;
    private final Paint bgPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // Fast frosted glass: the pre-blurred wallpaper shown in the panel, then a tint over it. No AGSL shader here:
    // the liquid RuntimeShader took tens of milliseconds per frame on the TV GPU and made every animation stutter.
    private final Paint fastGlassPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Matrix fastGlassMatrix = new Matrix();
    private BitmapShader backdropShader;
    private int screenW, screenH;
    // The finished slab (halo, frosted wallpaper, brand tint, shade, sheen, rim) cached as a bitmap: the clock slab is
    // static between app switches, so a focus spring inside the Lampa history tabs (which redraws the slab every
    // frame) only has to blit it instead of blending several full-slab layers again. Rebuilt when the theme, size,
    // position or frosted backdrop changes.
    private Bitmap slabCache;
    private String slabCacheKey = "";
    private int backdropGen;
    private final Paint slabCachePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF slabCacheDst = new RectF();
    private final Paint clockPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint glyphGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbBase = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbBounce = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbSpec = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF screenRect = new RectF();
    private final Rect textRect = new Rect();
    private final Path clip = new Path();

    private Bitmap bgCache;
    private int bgW, bgH;
    /** Clock digit bitmaps per clock text, scale and theme (about 3 MB each): a few kept, shared by all instances. */
    private static final Map<String, Bitmap> DIGITS = new LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 8;
        }
    };
    private Typeface clockFace;
    private boolean blendOk = true;

    GlassHome(Context c) {
        ctx = c;
        try {
            clockFace = Typeface.createFromAsset(c.getAssets(), "fonts/Baloo2-ExtraBold.ttf");
        } catch (RuntimeException e) {
            clockFace = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
        }
        clockPaint.setTypeface(clockFace);
        glyphGlow.setTypeface(clockFace);
        glyphGlow.setColor(0x8046EBA5);
        badgeText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        strokePaint.setStyle(Paint.Style.STROKE);
        halo.setStyle(Paint.Style.STROKE);
    }

    // ------------------------------------------------------------------ background

    private static int argb(float a, float r, float g, float b) {
        return (Math.round(Math.max(0, Math.min(1, a)) * 255) << 24) | (Math.round(r) << 16) | (Math.round(g) << 8) | Math.round(b);
    }

    /** Base gradient colour at v (0 top .. 1 bottom). */
    private static float[] baseAt(float v) {
        int i = 0;
        while (i < BG_STOPS.length - 2 && v > BG_STOPS[i + 1]) i++;
        float t = Math.max(0, Math.min(1, (v - BG_STOPS[i]) / (BG_STOPS[i + 1] - BG_STOPS[i])));
        int a = BG_COLORS[i], b = BG_COLORS[i + 1];
        return new float[] {
                ((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t,
                ((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t,
                (a & 255) + ((b & 255) - (a & 255)) * t};
    }

    private Paint blendPaint() {
        Paint p = fillPaint;
        if (Build.VERSION.SDK_INT >= 29 && blendOk) {
            try {
                p.setBlendMode(android.graphics.BlendMode.SCREEN);
            } catch (RuntimeException e) {
                blendOk = false;
            }
        }
        return p;
    }

    private void buildBackground(Canvas c, int cw, int ch) {
        fillPaint.setShader(new LinearGradient(0, 0, 0, ch, BG_COLORS, BG_STOPS, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, cw, ch, fillPaint);
        fillPaint.setShader(null);

        float[] stops = {0f, 0.35f, 0.6f, 0.8f, 1f, 1.25f, 1.5f};
        float[] fall = {1f, 0.783f, 0.487f, 0.278f, 0.135f, 0.044f, 0.011f};
        Paint bp = blendPaint();
        for (float[] b : BLOBS) {
            int[] colors = new int[stops.length];
            for (int i = 0; i < stops.length; i++) colors[i] = argb(b[7] * fall[i], b[4], b[5], b[6]);
            c.save();
            c.translate(b[0] * cw, b[1] * ch);
            c.scale(b[2] * cw, b[3] * ch);
            bp.setShader(new RadialGradient(0, 0, 1.5f, colors, stops, Shader.TileMode.CLAMP));
            c.drawCircle(0, 0, 1.5f, bp);
            c.restore();
        }
        bp.setShader(null);
        if (Build.VERSION.SDK_INT >= 29 && blendOk) bp.setBlendMode(null);

        // Soft aurora ribbons, drawn on the software bitmap so the blur mask filter works.
        float s = cw / 1920f;
        Random rnd = new Random(13);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setMaskFilter(new BlurMaskFilter(Math.max(1, 26 * s), BlurMaskFilter.Blur.NORMAL));
        int[][] cols = {{140, 255, 220}, {80, 225, 200}, {90, 190, 255}, {150, 160, 255}, {170, 250, 180}};
        for (int n = 0; n < 12; n++) {
            float y0 = 0.02f + rnd.nextFloat() * 0.90f;
            float amp = 0.04f + rnd.nextFloat() * 0.09f;
            float freq = 0.7f + rnd.nextFloat() * 1.3f;
            float ph = rnd.nextFloat() * 6.28f;
            float slope = -0.26f + rnd.nextFloat() * 0.52f;
            float wdt = (10 + rnd.nextFloat() * 36) * s;
            int al = 26 + rnd.nextInt(34);
            int[] col = cols[rnd.nextInt(cols.length)];
            Path path = new Path();
            for (int i = 0; i <= 40; i++) {
                float u = i / 40f;
                float yy = (y0 + slope * (u - 0.5f) + amp * (float) Math.sin(u * freq * 6.2832f + ph)) * ch;
                if (i == 0) path.moveTo(-20, yy); else path.lineTo(u * cw, yy);
            }
            strokePaint.setColor(argb(al / 255f, col[0], col[1], col[2]));
            strokePaint.setStrokeWidth(wdt);
            if (Build.VERSION.SDK_INT >= 29 && blendOk) strokePaint.setBlendMode(android.graphics.BlendMode.SCREEN);
            c.drawPath(path, strokePaint);
        }
        strokePaint.setMaskFilter(null);
        if (Build.VERSION.SDK_INT >= 29 && blendOk) strokePaint.setBlendMode(null);

        // Particles.
        Random pr = new Random(31);
        int[][] pcols = {{255, 255, 255}, {190, 255, 235}, {160, 235, 230}, {170, 220, 255}};
        fillPaint.setShader(null);
        for (int n = 0; n < 150; n++) {
            float x = pr.nextFloat() * cw, y = pr.nextFloat() * ch;
            int al = 26 + pr.nextInt(84);
            float rad = (0.6f + pr.nextFloat() * 1.8f) * s;
            boolean skip = y / ch > 0.74f && y / ch < 0.97f && pr.nextFloat() < 0.68f;
            int[] col = pcols[pr.nextInt(pcols.length)];
            if (skip) continue;
            fillPaint.setColor(argb(al / 255f, col[0], col[1], col[2]));
            c.drawCircle(x, y, Math.max(1f, rad), fillPaint);
        }
        // Vignette.
        fillPaint.setShader(new RadialGradient(cw * 0.5f, ch * 0.5f, (float) Math.sqrt(cw * cw * 0.62 + ch * ch * 0.55),
                new int[] {0x00000000, 0x00000000, 0x66000406}, new float[] {0, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, cw, ch, fillPaint);
        fillPaint.setShader(null);
    }

    void drawBackground(Canvas c, int w, int h) {
        int cw = Math.max(1, w / 2), ch = Math.max(1, h / 2);
        if (bgCache == null || bgW != cw || bgH != ch) {
            bgCache = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
            bgW = cw;
            bgH = ch;
            buildBackground(new Canvas(bgCache), cw, ch);
        }
        screenRect.set(0, 0, w, h);
        bgPaint.setAlpha(255);
        c.drawBitmap(bgCache, null, screenRect, bgPaint);
    }

    /** Analytic copy of the background into an ARGB array (what the liquid glass refracts). */
    void fillImage(int[] px, int width, int height) {
        for (int y = 0; y < height; y++) {
            float v = (y + 0.5f) / height;
            float[] base = baseAt(v);
            for (int x = 0; x < width; x++) {
                float u = (x + 0.5f) / width;
                float r = base[0], g = base[1], b = base[2];
                for (float[] bl : BLOBS) {
                    float dx = (u - bl[0]) / bl[2], dy = (v - bl[1]) / bl[3];
                    float f = (float) Math.exp(-2.0 * (dx * dx + dy * dy)) * bl[7];
                    if (f < 0.002f) continue;
                    r += bl[4] * f;
                    g += bl[5] * f;
                    b += bl[6] * f;
                }
                int rr = Math.min(255, Math.round(r)), gg = Math.min(255, Math.round(g)), bb = Math.min(255, Math.round(b));
                px[y * width + x] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
            }
        }
    }

    // ------------------------------------------------------------------ per-app clock themes

    /**
     * The clock's colours for one app: six stops of the digits' gradient (darker on the left to pale gloss on the
     * right), the accent of the glows around the digits and pearls, the dark brand tint of the slab's glass and the
     * two ends of its deepening shade.
     */
    static final class Theme {
        final String id;
        final int[] digits;
        final int glow, slabTint, shadeTop, shadeBottom;

        Theme(String id, int[] digits, int glow, int slabTint, int shadeTop, int shadeBottom) {
            this.id = id;
            this.digits = digits;
            this.glow = glow;
            this.slabTint = slabTint;
            this.shadeTop = shadeTop;
            this.shadeBottom = shadeBottom;
        }
    }

    /** The emerald look: the default background and the tabs that aren't an app's (now playing and the plain modes). */
    static final Theme EMERALD = new Theme("emerald",
            new int[] {0xFF148B79, 0xFF1E9E82, 0xFF3ABA8C, 0xFF5AD696, 0xFF7CECA2, 0xFFA4F8B2},
            0xFF6EF5A5, 0xFF04181A, 0x70031013, 0x26031013);

    /** Movies tab: deep-space starlight (icy blue to white) on an indigo slab. */
    static final Theme SPACE = new Theme("space",
            new int[] {0xFF2A63C8, 0xFF3F80E8, 0xFF5AA6FA, 0xFF80C6FF, 0xFFB2E1FF, 0xFFEAF7FF},
            0xFF6FD0FF, 0xFF050E26, 0x80030A1C, 0x33030A1C);

    /** Shows tab: violet / magenta nebula light on a dark plum slab. */
    static final Theme NEBULA = new Theme("nebula",
            new int[] {0xFF5E2AC0, 0xFF7B3BDC, 0xFF9A52F2, 0xFFB96CFF, 0xFFD69BFF, 0xFFFFE3FF},
            0xFFCF8CFF, 0xFF12072A, 0x800B0420, 0x330B0420);

    /** Search tab: signal-beam amber and icy starlight (teal to gold) on a deep indigo slab. */
    static final Theme SEARCH = new Theme("search",
            new int[] {0xFF186A9C, 0xFF2494C4, 0xFF48C2D8, 0xFF9AE6E2, 0xFFE8F2D2, 0xFFFFF0C2},
            0xFFFFC35A, 0xFF08142A, 0x80050C1C, 0x33050C1C);

    private static final Map<String, Theme> THEMES = new HashMap<>();
    static {
        THEMES.put("twitch", new Theme("twitch",
                new int[] {0xFF3B1DA8, 0xFF5730D6, 0xFF7A45F5, 0xFF9C6BFF, 0xFFBE9BFF, 0xFFE4D6FF},
                0xFFA970FF, 0xFF0D0724, 0x7010061F, 0x2610061F));
        THEMES.put("play", new Theme("play",
                new int[] {0xFF0A8F5E, 0xFF10A968, 0xFF1CC477, 0xFF3DDC84, 0xFF7BF0A8, 0xFFC8FFDB},
                0xFF3DDC84, 0xFF031910, 0x70020E09, 0x26020E09));
        THEMES.put("ytmusic", new Theme("ytmusic",
                new int[] {0xFFB3112F, 0xFFD3193C, 0xFFEC2748, 0xFFFF4763, 0xFFFF7A8C, 0xFFFFBBC4},
                0xFFFF4D68, 0xFF17060B, 0x700C0206, 0x260C0206));
        THEMES.put("youtube", new Theme("youtube",
                new int[] {0xFFAD0E12, 0xFFD0141A, 0xFFE81C22, 0xFFFF2E30, 0xFFFF5650, 0xFFFFA8A0},
                0xFFFF4A3D, 0xFF170505, 0x700C0202, 0x260C0202));
        // Lampa: black, white and shades of grey (a silver pearl clock on a charcoal slab).
        THEMES.put("lampa", new Theme("lampa",
                new int[] {0xFF3D3D42, 0xFF5E5E66, 0xFF888890, 0xFFB8B8C0, 0xFFE0E0E6, 0xFFFAFAFC},
                0xFFE8E8EE, 0xFF0B0B0D, 0x70060607, 0x26060607));
    }

    /** The clock theme of a shelf app: its own palette, or one made from any other app's brand colour. */
    static Theme themeFor(String key, String pkg) {
        String id = AppBackdrop.keyFor(key, pkg);
        Theme t = THEMES.get(id);
        return t != null ? t : genericTheme(brandColor(key, pkg));
    }

    private static Theme genericTheme(int brand) {
        float[] hsv = new float[3];
        Color.colorToHSV(0xFF000000 | brand, hsv);
        float h = hsv[0], s = Math.max(0.5f, hsv[1]), v = Math.max(0.55f, hsv[2]);
        int[] stops = new int[6];
        for (int i = 0; i < 6; i++) {
            float t = i / 5f;
            stops[i] = Color.HSVToColor(new float[] {h, s * (1 - 0.62f * t * t), Math.min(1f, v * (0.62f + 0.55f * t))});
        }
        int glow = Color.HSVToColor(new float[] {h, Math.min(1f, s * 0.9f), Math.min(1f, v + 0.1f)});
        int tint = Color.HSVToColor(new float[] {h, Math.min(1f, s * 0.7f), 0.085f});
        return new Theme("generic-" + brand, stops, 0xFF000000 | glow, 0xFF000000 | tint,
                0x70000000 | (tint & 0xFFFFFF), 0x26000000 | (tint & 0xFFFFFF));
    }

    // ------------------------------------------------------------------ glass slab

    RectF slabRect(float k) {
        rect.set(SLAB_L * k, SLAB_T * k, SLAB_R * k, SLAB_B * k);
        return rect;
    }

    private final RectF haloRect = new RectF();

    /** The frosted-glass backdrop (the pre-blurred wallpaper as a shader) and the screen size it is mapped onto. */
    void setBackdrop(BitmapShader shader, int w, int h) {
        backdropShader = shader;
        screenW = w;
        screenH = h;
        backdropGen++;
    }

    /**
     * Frosted glass in any rounded rectangle: the blurred wallpaper at its real screen position, then a tint over it
     * (and the whole panel at `alpha`). Cheap bitmap + colour draws, so it can be redrawn every frame.
     */
    void glassFill(Canvas c, RectF r, float rad, int tint, float tintAlpha, float alpha) {
        if (alpha <= 0.004f) return;
        int a = Math.round(255 * Math.max(0f, Math.min(1f, alpha)));
        if (backdropShader != null && screenW > 0 && screenH > 0) {
            fastGlassMatrix.setScale(screenW / (float) Backdrop.GW, screenH / (float) Backdrop.GH);
            backdropShader.setLocalMatrix(fastGlassMatrix);
            fastGlassPaint.setShader(backdropShader);
            fastGlassPaint.setAlpha(a);
            c.drawRoundRect(r, rad, rad, fastGlassPaint);
            fastGlassPaint.setShader(null);
        } else {
            fastGlassPaint.setShader(null);
            fastGlassPaint.setColor((tint & 0xFFFFFF) | (a << 24));
            c.drawRoundRect(r, rad, rad, fastGlassPaint);
        }
        fastGlassPaint.setColor((tint & 0xFFFFFF) | (Math.round(a * Math.max(0f, Math.min(1f, tintAlpha))) << 24));
        c.drawRoundRect(r, rad, rad, fastGlassPaint);
        fastGlassPaint.setAlpha(255);
    }

    void drawSlab(Canvas c, float k, RectF slab, Theme theme) {
        float m = 28 * k;   // room around the slab for the halo strokes
        int bw = Math.round(slab.width() + 2 * m), bh = Math.round(slab.height() + 2 * m);
        if (bw <= 0 || bh <= 0) return;
        String key = theme.id + "|" + k + "|" + Math.round(slab.left) + "," + Math.round(slab.top) + "," + Math.round(slab.right)
                + "," + Math.round(slab.bottom) + "|" + backdropGen + "|" + screenW + "x" + screenH;
        if (slabCache == null || !key.equals(slabCacheKey) || slabCache.getWidth() != bw || slabCache.getHeight() != bh) {
            Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas sc = new Canvas(out);
            sc.translate(-slab.left + m, -slab.top + m);
            drawSlabInto(sc, k, slab, theme);
            slabCache = out;
            slabCacheKey = key;
        }
        slabCacheDst.set(slab.left - m, slab.top - m, slab.left - m + bw, slab.top - m + bh);
        c.drawBitmap(slabCache, null, slabCacheDst, slabCachePaint);
    }

    /** Paints the slab itself (without digits or posters) into `c`. */
    private void drawSlabInto(Canvas c, float k, RectF slab, Theme theme) {
        float rad = SLAB_RAD * k;
        // Soft dark halo: a few widening translucent strokes instead of a blurred shadow (cheap on the TV GPU).
        halo.setColor(0x3A000406);
        for (int i = 0; i < 3; i++) {
            float out = (2 + i * 5) * k;
            halo.setStrokeWidth((8 + i * 6) * k);
            haloRect.set(slab);
            haloRect.inset(-out + 4 * k, -out + 4 * k);
            c.drawRoundRect(haloRect, rad + out, rad + out, halo);
        }
        // Frosted glass: the blurred wallpaper in the slab, tinted to the focused app's dark brand hue.
        glassFill(c, slab, rad, theme.slabTint, 0.50f, 1f);
        // Deepen it a little so the digits pop, like the dark field of the photo.
        fillPaint.setShader(new LinearGradient(0, slab.top, 0, slab.bottom, theme.shadeTop, theme.shadeBottom, Shader.TileMode.CLAMP));
        c.drawRoundRect(slab, rad, rad, fillPaint);
        // Glassy top sheen.
        fillPaint.setShader(new LinearGradient(0, slab.top, 0, slab.top + 150 * k, 0x42FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(slab, rad, rad, fillPaint);
        fillPaint.setShader(null);
        // Rim + specular highlight line + corner glints.
        haloRect.set(slab);
        haloRect.inset(1.1f * k, 1.1f * k);
        strokePaint.setShader(null);
        strokePaint.setMaskFilter(null);
        strokePaint.setStrokeWidth(2.2f * k);
        strokePaint.setColor(0xB8E8FCF7);
        c.drawRoundRect(haloRect, rad - 1.1f * k, rad - 1.1f * k, strokePaint);
        strokePaint.setStrokeWidth(2.6f * k);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(0xA6FFFFFF);
        c.drawLine(slab.left + 96 * k, slab.top + 2.6f * k, slab.right - 96 * k, slab.top + 2.6f * k, strokePaint);
        float ir = rad - 2.4f * k;
        haloRect.set(slab.left + 2.4f * k, slab.top + 2.4f * k, slab.left + 2.4f * k + 2 * ir, slab.top + 2.4f * k + 2 * ir);
        c.drawArc(haloRect, 186, 78, false, strokePaint);
        haloRect.set(slab.right - 2.4f * k - 2 * ir, slab.top + 2.4f * k, slab.right - 2.4f * k, slab.top + 2.4f * k + 2 * ir);
        c.drawArc(haloRect, 276, 78, false, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    // ------------------------------------------------------------------ clock digits

    private Bitmap digits(float k, String text, Theme theme) {
        String key = text + "|" + Math.round(k * 1000) + "|" + theme.id;
        synchronized (DIGITS) {
            Bitmap cached = DIGITS.get(key);
            if (cached != null) return cached;
        }
        float H = CLOCK_H * k;
        float top = CLOCK_TOP * k;
        int x0 = Math.round(SLAB_L * k), x1 = Math.round(SLAB_R * k);
        int y0 = Math.round((CLOCK_TOP - 26) * k), y1 = Math.round((CLOCK_TOP + CLOCK_H + 26) * k);
        int bw = Math.max(1, x1 - x0), bh = Math.max(1, y1 - y0);
        Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas sc = new Canvas(out);
        sc.translate(-x0, -y0);
        sc.save();
        drawDigits(sc, k, SLAB_L * k + (SLAB_R - SLAB_L) * k / 2f, top, H, text, theme);
        sc.restore();
        synchronized (DIGITS) {
            Bitmap raced = DIGITS.get(key);
            if (raced != null) return raced;
            DIGITS.put(key, out);
        }
        return out;
    }

    /** Draws the clock of `theme` now (off the UI thread on a spare GlassHome instance): the switch is then instant. */
    void warmDigits(float k, String text, Theme theme) {
        if (k <= 0 || text == null || text.isEmpty()) return;
        digits(k, text, theme);
    }

    /** Draws the digits with glow, the theme's gradient, gloss and the pearl orbs; `cx` is the centre, `top` the ink top. */
    private void drawDigits(Canvas c, float k, float cx, float top, float H, String text, Theme theme) {
        int gr = (theme.glow >> 16) & 255, gg = (theme.glow >> 8) & 255, gb = theme.glow & 255;
        glyphGlow.setColor(argb(0.52f, gr, gg, gb));   // the soft halo around the digits takes the app's accent too
        float size = H * 300f / 191f;
        clockPaint.setTextSize(size);
        clockPaint.setTypeface(clockFace);
        glyphGlow.setTextSize(size);
        glyphGlow.setTypeface(clockFace);
        if (glyphGlow.getMaskFilter() == null) glyphGlow.setMaskFilter(new BlurMaskFilter(9 * k, BlurMaskFilter.Blur.NORMAL));
        if (orbSpec.getMaskFilter() == null) orbSpec.setMaskFilter(new BlurMaskFilter(Math.max(0.5f, H * 0.022f), BlurMaskFilter.Blur.NORMAL));

        // Leading digits, ':' or '.' are the big digits; whatever follows ("PM", "AM", a locale suffix) is drawn smaller.
        String main = text, suffix = "";
        int cut = 0;
        while (cut < text.length()) {
            char ch = text.charAt(cut);
            if (ch >= '0' && ch <= '9' || ch == ':' || ch == '.') cut++;
            else break;
        }
        if (cut == 0) cut = text.length();   // no digits at all (unexpected): draw it all as glyphs
        if (cut < text.length()) {
            main = text.substring(0, cut);
            suffix = text.substring(cut).trim();
        }
        float smallGap = -0.012f * H;
        // A little wider than the orbs: the digits keep clear air around the colon instead of touching the pearls.
        float colonSlot = 0.29f * H;
        float orbD = 0.2255f * H;

        // Lay out: kind 0 = glyph, kind 1 = colon (orbs). `glyphs` holds the drawn characters only (no colons), so a
        // glyph's index in it is its index in the string handed to drawText.
        List<int[]> kinds = new ArrayList<>();
        List<Float> widths = new ArrayList<>();
        List<Rect> bounds = new ArrayList<>();
        StringBuilder glyphs = new StringBuilder();
        float total = 0;
        int prevKind = -1;
        for (int i = 0; i < main.length(); i++) {
            char ch = main.charAt(i);
            if (ch == ':') {
                kinds.add(new int[] {1, 0});
                widths.add(colonSlot);
                bounds.add(new Rect());
                total += colonSlot;
                prevKind = 1;
            } else if (ch == ' ') {
                continue;
            } else {
                textRect.setEmpty();
                clockPaint.getTextBounds(main, i, i + 1, textRect);
                float w = textRect.width();
                if (prevKind == 0) total += smallGap;
                kinds.add(new int[] {0, ch});
                glyphs.append(ch);
                widths.add(w);
                bounds.add(new Rect(textRect));
                total += w;
                prevKind = 0;
            }
        }
        // Suffix (AM/PM) in smaller letters after the digits.
        float suffixSize = size * 0.30f;
        float suffixW = 0;
        if (!suffix.isEmpty()) {
            suffixW = clockPaint.measureText(suffix) * 0.30f + 0.05f * H;
            total += suffixW;
        }
        float startX = cx - total / 2f;
        float gradEnd = startX + Math.max(1, total - (suffix.isEmpty() ? 0 : suffixW));

        // 1) glow
        float x = startX;
        int gi = 0;
        for (int i = 0; i < kinds.size(); i++) {
            int[] kd = kinds.get(i);
            if (kd[0] == 1) {
                float ocx = x + colonSlot / 2f;
                for (int j = 0; j < 2; j++) {
                    float cy = top + H * (0.5f + (j == 0 ? -0.215f : 0.215f));
                    orbGlow.setShader(new RadialGradient(ocx, cy, orbD * 0.95f, argb(0.42f, gr, gg, gb), argb(0f, gr, gg, gb), Shader.TileMode.CLAMP));
                    c.drawCircle(ocx, cy, orbD * 0.95f, orbGlow);
                }
            } else {
                Rect b = bounds.get(i);
                c.drawText(glyphs, gi, gi + 1, x - b.left, top - b.top, glyphGlow);
                gi++;
            }
            if (kd[0] == 0 && i + 1 < kinds.size() && kinds.get(i + 1)[0] == 0) x += widths.get(i) + smallGap;
            else x += widths.get(i);
        }
        orbGlow.setShader(null);

        // 2) gradient fill in the focused app's palette
        int[] gcol = theme.digits;
        float[] gpos = {0f, 0.26f, 0.50f, 0.72f, 0.86f, 1f};
        clockPaint.setShader(new LinearGradient(startX, 0, Math.max(startX + 1, gradEnd), 0, gcol, gpos, Shader.TileMode.CLAMP));
        x = startX;
        gi = 0;
        for (int i = 0; i < kinds.size(); i++) {
            int[] kd = kinds.get(i);
            if (kd[0] == 0) {
                Rect b = bounds.get(i);
                c.drawText(glyphs, gi, gi + 1, x - b.left, top - b.top, clockPaint);
                gi++;
            }
            if (kd[0] == 0 && i + 1 < kinds.size() && kinds.get(i + 1)[0] == 0) x += widths.get(i) + smallGap;
            else x += widths.get(i);
        }
        // 3) glossy top sheen on the glyphs (another pass with a vertical white gradient)
        int sheen = clockPaint.getColor();
        clockPaint.setShader(new LinearGradient(0, top, 0, top + H * 0.62f, new int[] {0x66FFFFFF, 0x1FFFFFFF, 0x00FFFFFF}, new float[] {0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
        x = startX;
        gi = 0;
        for (int i = 0; i < kinds.size(); i++) {
            int[] kd = kinds.get(i);
            if (kd[0] == 0) {
                Rect b = bounds.get(i);
                c.drawText(glyphs, gi, gi + 1, x - b.left, top - b.top, clockPaint);
                gi++;
            }
            if (kd[0] == 0 && i + 1 < kinds.size() && kinds.get(i + 1)[0] == 0) x += widths.get(i) + smallGap;
            else x += widths.get(i);
        }
        clockPaint.setShader(null);
        clockPaint.setColor(sheen);

        // 4) suffix in smaller gradient letters
        if (!suffix.isEmpty()) {
            float sx = startX + total - suffixW + 0.02f * H;
            Paint sp = clockPaint;
            sp.setTextSize(suffixSize);
            sp.setShader(new LinearGradient(sx, 0, sx + suffixW, 0, theme.digits[5], theme.digits[4], Shader.TileMode.CLAMP));
            c.drawText(suffix, sx, top + H, sp);
            sp.setShader(null);
            sp.setTextSize(size);
        }

        // 5) orbs
        x = startX;
        for (int i = 0; i < kinds.size(); i++) {
            int[] kd = kinds.get(i);
            if (kd[0] == 1) {
                float ocx = x + colonSlot / 2f;
                float r = orbD / 2f;
                drawOrb(c, ocx, top + H * (0.5f - 0.215f), r, theme.glow);
                drawOrb(c, ocx, top + H * (0.5f + 0.215f), r, theme.glow);
            }
            if (kd[0] == 0 && i + 1 < kinds.size() && kinds.get(i + 1)[0] == 0) x += widths.get(i) + smallGap;
            else x += widths.get(i);
        }
    }

    private void drawOrb(Canvas c, float cx, float cy, float r, int accent) {
        int ar = (accent >> 16) & 255, ag = (accent >> 8) & 255, ab = accent & 255;
        // soft dark shadow below-right
        orbGlow.setShader(null);
        orbGlow.setColor(0xA6010A0B);
        orbGlow.setMaskFilter(new BlurMaskFilter(Math.max(1f, r * 0.22f), BlurMaskFilter.Blur.NORMAL));
        c.drawCircle(cx + r * 0.06f, cy + r * 0.14f, r * 1.0f, orbGlow);
        orbGlow.setMaskFilter(null);
        // accent under-glow
        orbGlow.setShader(new RadialGradient(cx, cy, r * 1.9f, new int[] {argb(0.40f, ar, ag, ab), argb(0.13f, ar, ag, ab), argb(0f, ar, ag, ab)}, new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r * 1.9f, orbGlow);
        orbGlow.setShader(null);
        // sphere
        c.save();
        clip.reset();
        clip.addCircle(cx, cy, r, Path.Direction.CW);
        c.clipPath(clip);
        orbBase.setShader(new RadialGradient(cx - r * 0.30f, cy - r * 0.34f, r * 1.55f,
                new int[] {0xFFFFFFFF, 0xFFF0F5F5, 0xFFCBD5D7, 0xFFA6B2B6, 0xFF85939A, 0xFF9DAEAE},
                new float[] {0f, 0.12f, 0.30f, 0.58f, 0.84f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r + 0.5f, orbBase);
        orbBase.setShader(null);
        // coloured bounce from the digits at the lower right
        orbBounce.setShader(new RadialGradient(cx + r * 0.36f, cy + r * 0.44f, r * 0.85f,
                new int[] {argb(0.50f, ar, ag, ab), argb(0.22f, ar, ag, ab), argb(0f, ar, ag, ab)}, new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r + 0.5f, orbBounce);
        orbBounce.setShader(null);
        // darker toward the bottom edge
        orbBounce.setShader(new LinearGradient(0, cy + r * 0.1f, 0, cy + r, 0x00040C0E, 0x40040C0E, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r + 0.5f, orbBounce);
        orbBounce.setShader(null);
        c.restore();
        // specular glint
        orbSpec.setColor(0xF2FFFFFF);
        c.drawCircle(cx - r * 0.30f, cy - r * 0.36f, r * 0.15f, orbSpec);
    }

    void drawDigits(Canvas c, float k, RectF slab, String text, Theme theme) {
        Bitmap b = digits(k, text, theme);
        c.drawBitmap(b, Math.round(SLAB_L * k), Math.round((CLOCK_TOP - 26) * k), bgPaint);
    }

    // ------------------------------------------------------------------ red badge with a sparkle + short date

    /**
     * The red sparkle badge and, to its left, two right-aligned lines: the weekday and date ("Среда, 23 декабря
     * 2026") above, and the city with today's outdoor temperature ("Екатеринбург · −12°") below. Lines that would run
     * into the posters shrink a little. An empty second line falls back to one larger date line.
     */
    void drawBadge(Canvas c, float k, float right, float bottom, String topLine, String subLine) {
        float size = 34 * k;
        float x0 = right - size, y0 = bottom - size;
        badgePaint.setShader(new LinearGradient(0, y0, 0, bottom, 0xFFFF4636, 0xFFE3221C, Shader.TileMode.CLAMP));
        c.drawRoundRect(x0, y0, right, bottom, 10 * k, 10 * k, badgePaint);
        badgePaint.setShader(null);
        // white 4-point sparkle
        float scx = x0 + size / 2f, scy = y0 + size / 2f, longR = size * 0.27f, shortR = size * 0.10f;
        Path star = new Path();
        for (int i = 0; i < 8; i++) {
            double ang = i * Math.PI / 4 - Math.PI / 2;
            float rr = (i % 2 == 0) ? longR : shortR;
            float px = scx + (float) (Math.cos(ang) * rr), py = scy + (float) (Math.sin(ang) * rr);
            if (i == 0) star.moveTo(px, py); else star.lineTo(px, py);
        }
        star.close();
        fillPaint.setShader(null);
        fillPaint.setColor(0xFAFFFFFF);
        c.drawPath(star, fillPaint);
        String top = topLine == null ? "" : topLine;
        String sub = subLine == null ? "" : subLine;
        float maxW = 268 * k, x = x0 - 14 * k;
        badgeText.setTypeface(listBold);
        badgeText.setTextAlign(Paint.Align.RIGHT);
        badgeText.setColor(0xF2F5FAF9);
        if (sub.isEmpty()) {
            badgeText.setTextSize(30 * k);
            float tw = badgeText.measureText(top);
            if (tw > maxW) badgeText.setTextSize(Math.max(20 * k, 30 * k * maxW / tw));
            c.drawText(top, x, bottom - 5 * k, badgeText);
            return;
        }
        badgeText.setTextSize(27 * k);
        float tw = badgeText.measureText(top);
        if (tw > maxW) badgeText.setTextSize(Math.max(18 * k, 27 * k * maxW / tw));
        c.drawText(top, x, bottom - 38 * k, badgeText);
        badgeText.setTextSize(23 * k);
        tw = badgeText.measureText(sub);
        if (tw > maxW) badgeText.setTextSize(Math.max(16 * k, 23 * k * maxW / tw));
        badgeText.setColor(0xE6D8F5EC);
        c.drawText(sub, x, bottom - 5 * k, badgeText);
    }

    // ------------------------------------------------------------------ focused app tile: ambient aura, glow ring, equalizer + notes

    private final Paint fxFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fxStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fxText = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Path fxPath = new Path();
    private final Path fxFlag = new Path();
    private static final float[] BAR_SPEED = {5.1f, 6.4f, 4.3f, 7.3f, 5.7f, 6.9f, 4.9f};
    private static final float[] BAR_PHASE = {0.2f, 1.7f, 3.1f, 0.9f, 4.4f, 2.3f, 5.2f};
    private static final float[] NOTE_X = {-0.34f, 0.30f, -0.12f};
    private static final float[] NOTE_OFFS = {0.05f, 0.42f, 0.72f};
    private static final float[] NOTE_SIZES = {21f, 27f, 17f};
    private static final float[] NOTE_DRIFT = {14f, -18f, 9f};

    /** Each app's ambient colour (the glow behind the focused tile). */
    static int brandColor(String key, String pkg) {
        String s = ((key == null ? "" : key) + " " + (pkg == null ? "" : pkg)).toLowerCase(java.util.Locale.ROOT);
        if (s.contains("netflix")) return 0xFFFF4757;
        if (s.contains("music")) return 0xFFFF4D5E;         // YouTube Music (before YouTube, which matches it too)
        if (s.contains("youtube") || s.contains("smarttube")) return 0xFFFF3B30;
        if (s.contains("vending")) return 0xFF3DDC84;       // Google Play
        if (s.contains("lampa")) return 0xFFE2E2EA;     // Lampa's theme is black, white and greys
        if (s.contains("globo")) return 0xFFFF7A45;
        if (s.contains("prime") || s.contains("amazon")) return 0xFF49A8FF;
        if (s.contains("disney")) return 0xFF4C86FF;
        if (s.contains("max") || s.contains("hbo")) return 0xFF9B7BFF;
        if (s.contains("apple")) return 0xFFE6F1F5;
        if (s.contains("twitch")) return 0xFFA970FF;
        if (s.contains("spotify")) return 0xFF3BE38B;
        if (s.contains("plex")) return 0xFFF5C542;
        return 0xFF63E6C8;
    }

    /** A soft brand-coloured halo around the focused tile, as if the app lit the glass behind it. */
    void drawTileAura(Canvas c, RectF cell, float k, float a, int color) {
        if (a <= 0.01f) return;
        float grow = Math.max(cell.width(), cell.height()) * 0.42f;
        rect.set(cell.left - grow, cell.top - grow, cell.right + grow, cell.bottom + grow);
        float r = rect.width() * 0.5f;
        int r0 = (color >> 16) & 255, g0 = (color >> 8) & 255, b0 = color & 255;
        fxFill.setShader(new RadialGradient(cell.centerX(), cell.centerY(), r,
                new int[] {argb(0.46f * a, r0, g0, b0), argb(0.20f * a, r0, g0, b0), argb(0f, r0, g0, b0)},
                new float[] {0.30f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(rect, 70 * k, 70 * k, fxFill);
        fxFill.setShader(null);
    }

    /**
     * Focus effects of the focused shelf tile: a white glow ring (like the mockup), seven mint equalizer bars standing
     * on the tile's top edge and three little notes drifting up. `t` is the time in seconds (drives the animation),
     * `a` the focus amount 0..1 so everything fades with the focus spring.
     */
    void drawTileFx(Canvas c, float k, RectF cell, float radius, float a, float t, int color) {
        if (a <= 0.01f) return;
        // --- white ring: outer glow strokes, then the crisp line
        float off = 3f * k;
        fxStroke.setShader(null);
        fxStroke.setStyle(Paint.Style.STROKE);
        fxStroke.setStrokeCap(Paint.Cap.ROUND);
        rect.set(cell);
        rect.inset(-off, -off);
        float rr = radius + off;
        fxStroke.setColor(argb(0.10f * a, 255, 255, 255));
        fxStroke.setStrokeWidth(15 * k);
        c.drawRoundRect(rect, rr, rr, fxStroke);
        fxStroke.setColor(argb(0.22f * a, 235, 255, 250));
        fxStroke.setStrokeWidth(7.5f * k);
        c.drawRoundRect(rect, rr, rr, fxStroke);
        fxStroke.setColor(argb(0.96f * a, 255, 255, 255));
        fxStroke.setStrokeWidth(3.2f * k);
        c.drawRoundRect(rect, rr, rr, fxStroke);

        // --- equalizer: 7 rounded mint bars centred on the tile, their feet just above its top edge
        int bars = 7;
        float bw = 7 * k, gap = 7 * k, total = bars * bw + (bars - 1) * gap;
        float left = cell.centerX() - total / 2f, foot = cell.top - 8 * k, maxH = 46 * k;
        float barA = a;
        // one gradient for all seven bars (made per frame, like before, but not seven shaders every frame)
        int topC = argb(0.92f * barA, 236, 255, 248), botC = argb(0.92f * barA, 86, 226, 204);
        fxFill.setShader(new LinearGradient(0, foot - maxH, 0, foot, topC, botC, Shader.TileMode.CLAMP));
        for (int i = 0; i < bars; i++) {
            float w1 = 0.5f + 0.5f * (float) Math.sin(t * BAR_SPEED[i] + BAR_PHASE[i]);
            float w2 = 0.5f + 0.5f * (float) Math.sin(t * BAR_SPEED[i] * 0.53f + BAR_PHASE[i] * 1.9f);
            float h = (9 + (maxH - 9) * (0.25f + 0.75f * (w1 * 0.65f + w2 * 0.35f))) * k * (0.55f + 0.45f * a);
            float x = left + i * (bw + gap);
            c.drawRoundRect(x, foot - h, x + bw, foot, bw / 2f, bw / 2f, fxFill);
        }
        fxFill.setShader(null);
        // soft mint under-glow at the bars' feet
        fxFill.setShader(new RadialGradient(cell.centerX(), foot, total * 0.85f,
                new int[] {argb(0.30f * a, 120, 240, 215), argb(0f, 120, 240, 215)}, new float[] {0f, 1f}, Shader.TileMode.CLAMP));
        rect.set(cell.centerX() - total, foot - 16 * k, cell.centerX() + total, foot + 14 * k);
        c.drawRoundRect(rect, 16 * k, 16 * k, fxFill);
        fxFill.setShader(null);

        // --- three notes drifting up and to the side, fading in and out
        float period = 4.6f;
        for (int i = 0; i < 3; i++) {
            float p = ((t / period + NOTE_OFFS[i]) % 1f + 1f) % 1f;
            float life = (float) Math.sin(Math.PI * p);
            float alpha = a * life;
            if (alpha < 0.02f) continue;
            float size = NOTE_SIZES[i] * k * (0.8f + 0.2f * a);
            float nx = cell.centerX() + NOTE_X[i] * cell.width() + NOTE_DRIFT[i] * k * p + 6 * k * (float) Math.sin(p * 6.283f + i);
            float ny = cell.top - 14 * k - p * 62 * k;
            int nc = i == 1 ? color : 0xFFC9FFE8;
            drawNote(c, nx, ny, size, argb(alpha, (nc >> 16) & 255, (nc >> 8) & 255, nc & 255));
        }

        // --- tiny sparkles on the ring's top corners (a quiet detail of the glass)
        for (int i = 0; i < 2; i++) {
            float tw = 0.5f + 0.5f * (float) Math.sin(t * 2.1f + i * 2.4f);
            float sx = i == 0 ? cell.left + 12 * k : cell.right - 12 * k, sy = cell.top + 8 * k;
            float sr = (2.2f + 2.6f * tw) * k;
            fxFill.setColor(argb(0.75f * a * (0.4f + 0.6f * tw), 255, 255, 255));
            fxPath.reset();
            for (int j = 0; j < 8; j++) {
                double ang = j * Math.PI / 4 - Math.PI / 2;
                float rr2 = (j % 2 == 0) ? sr : sr * 0.32f;
                float px = sx + (float) (Math.cos(ang) * rr2), py = sy + (float) (Math.sin(ang) * rr2);
                if (j == 0) fxPath.moveTo(px, py); else fxPath.lineTo(px, py);
            }
            fxPath.close();
            c.drawPath(fxPath, fxFill);
        }
    }

    /** One eighth note (filled head + stem + flag), head centred at (x, y), about `s` tall. */
    private void drawNote(Canvas c, float x, float y, float s, int color) {
        fxFill.setShader(null);
        fxFill.setColor(color);
        c.save();
        c.rotate(-22f, x, y);
        c.drawOval(x - s * 0.25f, y - s * 0.18f, x + s * 0.25f, y + s * 0.18f, fxFill);
        c.restore();
        float sx = x + s * 0.21f, top = y - s * 0.95f;
        fxStroke.setShader(null);
        fxStroke.setColor(color);
        fxStroke.setStrokeCap(Paint.Cap.ROUND);
        fxStroke.setStrokeWidth(Math.max(1f, s * 0.095f));
        c.drawLine(sx, y - s * 0.04f, sx, top, fxStroke);
        fxFlag.reset();
        fxFlag.moveTo(sx, top);
        fxFlag.quadTo(sx + s * 0.42f, top + s * 0.14f, sx + s * 0.32f, top + s * 0.52f);
        fxFlag.quadTo(sx + s * 0.40f, top + s * 0.20f, sx + s * 0.06f, top + s * 0.14f);
        fxFlag.close();
        c.drawPath(fxFlag, fxFill);
    }

    // ------------------------------------------------------------------ now playing (music) and tab messages on the slab

    private final Paint npPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint npLabel = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint npBar = new Paint(Paint.ANTI_ALIAS_FLAG);

    // ------------------------------------------------------------------ the mini player on the clock slab

    /** The mini player's buttons, left to right: previous track, pause or play, next track. */
    static final int NOW_PREV = 0, NOW_TOGGLE = 1, NOW_NEXT = 2, NOW_BUTTONS = 3;
    private static final float NOW_COVER = 320, NOW_COVER_X = 84, NOW_COVER_Y = 117, NOW_COL_X = 460;
    private static final float NOW_SKIP_R = 36, NOW_TOGGLE_R = 46, NOW_BUTTON_GAP = 26, NOW_BUTTON_Y = 370;
    private static final float NOW_LABEL_BASE = 98, NOW_TITLE_BASE = 184, NOW_SUB_BASE = 240, NOW_BAR_Y = 280;

    /** Where the mini player's cover art sits on the slab. */
    static void slabNowCoverRect(RectF out, float k, RectF slab) {
        float x = slab.left + NOW_COVER_X * k, y = slab.top + NOW_COVER_Y * k, s = NOW_COVER * k;
        out.set(x, y, x + s, y + s);
    }

    private static float nowRadius(int i) {
        return i == NOW_TOGGLE ? NOW_TOGGLE_R : NOW_SKIP_R;
    }

    /** The centre of mini-player button `i`: the three sit in a row under the progress line, starting at the text column. */
    private static float nowButtonCx(float k, RectF slab, int i) {
        float x = slab.left + (NOW_COL_X + NOW_SKIP_R) * k;
        for (int j = 1; j <= i; j++) x += (nowRadius(j - 1) + nowRadius(j) + NOW_BUTTON_GAP) * k;
        return x;
    }

    /** Mini-player button `i`'s round area on the slab: HomeView's hit test, touch and TalkBack share it. */
    static void slabNowButtonRect(RectF out, float k, RectF slab, int i) {
        float cx = nowButtonCx(k, slab, i), cy = slab.top + NOW_BUTTON_Y * k, r = nowRadius(i) * k;
        out.set(cx - r, cy - r, cx + r, cy + r);
    }

    private final Path nowPath = new Path();
    private BitmapShader coverShader;   // the mini player's cover art, mapped onto its rounded square
    private Bitmap coverArt;

    /**
     * The mini player that takes the clock's place on the Explore tab while an app plays music (or a track paused from
     * here): the track's cover art at the left, then a mint "NOW PLAYING" label with bouncing level bars, the title in
     * bold with the mint gradient (shrunk to fit), the artist · app line and a progress bar. Below, three round glass
     * buttons: previous, pause (or play, when paused) and next; the focused one (`focused`, springs `focus` 0..1) grows
     * a touch with the warm halo and a white rim, as the Search tab's field does. `t` is the time in seconds, driving
     * the bars and nothing else: the progress comes from `positionMs` / `durationMs`.
     */
    void drawNowPlaying(Canvas c, float k, RectF slab, String title, String artist, String app, float t,
            Bitmap cover, boolean playing, long positionMs, long durationMs, int focused, Spring[] focus) {
        float top = slab.top, colX = slab.left + NOW_COL_X * k, maxW = slab.right - 92 * k - colX;

        // --- cover art: a rounded square with a soft dark halo and a glassy rim; a note tile when the app gives none.
        slabNowCoverRect(listPoster, k, slab);
        float covR = 32 * k;
        listStroke.setStyle(Paint.Style.STROKE);
        listStroke.setStrokeCap(Paint.Cap.BUTT);
        listRing.set(listPoster);
        listRing.inset(-4 * k, -4 * k);
        listStroke.setStrokeWidth(10 * k);
        listStroke.setColor(0x40000000);
        c.drawRoundRect(listRing, covR + 4 * k, covR + 4 * k, listStroke);
        if (cover != null && cover.getWidth() > 0 && cover.getHeight() > 0) {
            if (coverShader == null || coverArt != cover) {
                coverShader = new BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                coverArt = cover;
            }
            float cw = listPoster.width(), ch = listPoster.height();
            float sc = Math.max(cw / cover.getWidth(), ch / cover.getHeight());
            listMatrix.setScale(sc, sc);
            listMatrix.postTranslate(listPoster.left + (cw - cover.getWidth() * sc) / 2f,
                    listPoster.top + (ch - cover.getHeight() * sc) / 2f);
            coverShader.setLocalMatrix(listMatrix);
            listBitmap.setShader(coverShader);
            c.drawRoundRect(listPoster, covR, covR, listBitmap);
            listBitmap.setShader(null);
        } else {
            glassFill(c, listPoster, covR, 0xFF0C1730, 0.55f, 1f);
            listFill.setShader(new LinearGradient(listPoster.left, listPoster.top, listPoster.right, listPoster.bottom,
                    0xFF1D4257, 0xFF0C2135, Shader.TileMode.CLAMP));
            c.drawRoundRect(listPoster, covR, covR, listFill);
            listFill.setShader(null);
            drawNote(c, listPoster.centerX() - 14 * k, listPoster.centerY() + 36 * k, 170 * k, 0x99D8FFF0);
        }
        // A glassy rim and a soft top sheen over the cover.
        listFill.setShader(new LinearGradient(0, listPoster.top, 0, listPoster.top + listPoster.height() * 0.45f,
                0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(listPoster, covR, covR, listFill);
        listFill.setShader(null);
        listStroke.setStrokeWidth(2 * k);
        listStroke.setColor(0x66FFFFFF);
        c.drawRoundRect(listPoster, covR, covR, listStroke);

        // --- the mint label with four level bars (still while paused).
        listFill.setStyle(Paint.Style.FILL);
        npLabel.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        npLabel.setTextSize(24 * k);
        npLabel.setLetterSpacing(0.16f);
        npLabel.setColor(0xCC8FF5CF);
        npLabel.setTextAlign(Paint.Align.LEFT);
        String label = Ui.tr("Now playing").toUpperCase(java.util.Locale.ROOT);
        float barsW = 46 * k, gap = 16 * k, ly = top + NOW_LABEL_BASE * k;
        for (int i = 0; i < 4; i++) {
            float lvl = playing ? 0.35f + 0.65f * Math.abs((float) Math.sin(t * (3.4f + i * 0.7f) + i * 1.1f)) : 0.35f;
            float bh = 26 * k * lvl, bx = colX + i * 12 * k;
            npBar.setShader(null);
            npBar.setColor(0xFF7CF0C4);
            c.drawRoundRect(bx, ly - 4 * k - bh, bx + 6.5f * k, ly - 4 * k, 3 * k, 3 * k, npBar);
        }
        c.drawText(label, colX + barsW + gap, ly, npLabel);
        npLabel.setLetterSpacing(0f);

        // --- the title: bold, the mint gradient across its own width, shrunk to fit the line.
        String t1 = title == null ? "" : title.trim();
        if (t1.isEmpty() && app != null) t1 = app.trim();
        npPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        npPaint.setTextAlign(Paint.Align.LEFT);
        float size = 52 * k;
        npPaint.setTextSize(size);
        float tw = npPaint.measureText(t1);
        if (tw > maxW && tw > 0) {
            size = Math.max(34 * k, size * maxW / tw);
            npPaint.setTextSize(size);
            tw = npPaint.measureText(t1);
        }
        if (tw > maxW) {
            t1 = fit(t1, npPaint, maxW);
            tw = npPaint.measureText(t1);
        }
        npPaint.setShader(new LinearGradient(colX, 0, colX + Math.max(tw, 1f), 0,
                new int[] {0xFFEFFFF8, 0xFFB8F8D6, 0xFF6FEFC0}, new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawText(t1, colX, top + NOW_TITLE_BASE * k, npPaint);
        npPaint.setShader(null);

        // --- artist · app below.
        String sub = artist == null ? "" : artist.trim();
        String appTrim = app == null ? "" : app.trim();
        if (!appTrim.isEmpty() && !sub.equals(appTrim)) sub = sub.isEmpty() ? appTrim : sub + " · " + appTrim;
        if (!sub.isEmpty()) {
            npPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
            npPaint.setTextSize(34 * k);
            npPaint.setColor(0xD9E2F4EE);
            if (npPaint.measureText(sub) > maxW) sub = fit(sub, npPaint, maxW);
            c.drawText(sub, colX, top + NOW_SUB_BASE * k, npPaint);
        }

        // --- the progress line (only when the app gives the track's length): glass track, mint played part, a knob.
        if (durationMs > 0) {
            float by = top + NOW_BAR_Y * k, bh = 7 * k, br = bh / 2f;
            float ratio = Math.max(0f, Math.min(1f, positionMs / (float) durationMs));
            npBar.setShader(null);
            npBar.setColor(0x2EFFFFFF);
            c.drawRoundRect(colX, by, colX + maxW, by + bh, br, br, npBar);
            float played = maxW * ratio;
            if (played > 0.5f) {
                npBar.setShader(new LinearGradient(colX, 0, colX + maxW, 0, 0xFF9BF5D2, 0xFF6FEFC0, Shader.TileMode.CLAMP));
                c.drawRoundRect(colX, by, colX + Math.max(played, bh), by + bh, br, br, npBar);
                npBar.setShader(null);
            }
            if (ratio > 0f) {
                npBar.setColor(0xFFFFFFFF);
                c.drawCircle(colX + Math.max(bh / 2f, Math.min(maxW - bh / 2f, played)), by + br, 8 * k, npBar);
            }
        }

        // --- the three round glass buttons: previous, pause/play, next.
        for (int i = 0; i < NOW_BUTTONS; i++) {
            slabNowButtonRect(listPoster, k, slab, i);
            float fi = i == focused && focus != null && i < focus.length ? Math.max(0f, Math.min(1f, focus[i].value)) : 0f;
            float grow = 4 * k * fi;
            listPoster.inset(-grow, -grow);
            float br = listPoster.width() / 2f, ox = listPoster.centerX(), oy = listPoster.centerY();
            if (fi > 0.01f) {
                // Focused: the warm amber halo, as around the Search tab's field and voice orb.
                listStroke.setStyle(Paint.Style.STROKE);
                listStroke.setStrokeWidth(12 * k);
                listStroke.setColor(argb(0.16f * fi, 255, 195, 90));
                c.drawCircle(ox, oy, br + 3 * k, listStroke);
                listStroke.setStrokeWidth(6 * k);
                listStroke.setColor(argb(0.32f * fi, 255, 210, 120));
                c.drawCircle(ox, oy, br + 3 * k, listStroke);
            }
            glassFill(c, listPoster, br, 0xFF0C1730, 0.52f, 1f);
            listFill.setShader(new LinearGradient(0, listPoster.top, 0, listPoster.bottom,
                    0x8C040A16, 0x30040A16, Shader.TileMode.CLAMP));
            c.drawCircle(ox, oy, br, listFill);
            listFill.setShader(null);
            listStroke.setStyle(Paint.Style.STROKE);
            listStroke.setStrokeWidth((1.8f + 0.9f * fi) * k);
            listStroke.setColor(fi > 0.01f ? argb(0.45f + 0.5f * fi, 255, 255, 255) : 0x99FFFFFF);
            c.drawCircle(ox, oy, br, listStroke);

            // The glyph: the skip buttons' radius is the design unit (36 px), the play/pause one is a little larger.
            float gs = nowRadius(i) / NOW_SKIP_R * (1f + 0.05f * fi) * k;
            int ink = 0xFFF4FFF8;
            listFill.setStyle(Paint.Style.FILL);
            listFill.setShader(null);
            listFill.setColor(ink);
            if (i == NOW_PREV || i == NOW_NEXT) {
                float dir = i == NOW_PREV ? -1f : 1f;   // the bar is on the outside edge, the triangle points away from it
                float bw = 5.5f * gs, bh2 = 24 * gs, barX = ox + dir * 15.5f * gs;
                c.drawRoundRect(barX - bw / 2, oy - bh2 / 2, barX + bw / 2, oy + bh2 / 2, 2.5f * gs, 2.5f * gs, listFill);
                nowPath.reset();
                float tipX = ox + dir * 6f * gs, baseX = ox - dir * 13f * gs;
                nowPath.moveTo(tipX, oy);
                nowPath.lineTo(baseX, oy - 12f * gs);
                nowPath.lineTo(baseX, oy + 12f * gs);
                nowPath.close();
                c.drawPath(nowPath, listFill);
                listStroke.setStyle(Paint.Style.STROKE);
                listStroke.setStrokeWidth(3.5f * gs);
                listStroke.setStrokeJoin(Paint.Join.ROUND);
                listStroke.setColor(ink);
                c.drawPath(nowPath, listStroke);
                listStroke.setStrokeJoin(Paint.Join.MITER);
            } else if (playing) {
                // Pause: two rounded bars.
                float w = 9 * gs, h = 36 * gs, gap2 = 7 * gs, r2 = 3 * gs;
                c.drawRoundRect(ox - gap2 / 2 - w, oy - h / 2, ox - gap2 / 2, oy + h / 2, r2, r2, listFill);
                c.drawRoundRect(ox + gap2 / 2, oy - h / 2, ox + gap2 / 2 + w, oy + h / 2, r2, r2, listFill);
            } else {
                // Play: a right-pointing triangle, a touch right of centre so it looks centred.
                nowPath.reset();
                nowPath.moveTo(ox - 9 * gs, oy - 18 * gs);
                nowPath.lineTo(ox - 9 * gs, oy + 18 * gs);
                nowPath.lineTo(ox + 20 * gs, oy);
                nowPath.close();
                c.drawPath(nowPath, listFill);
                listStroke.setStyle(Paint.Style.STROKE);
                listStroke.setStrokeWidth(4 * gs);
                listStroke.setStrokeJoin(Paint.Join.ROUND);
                listStroke.setColor(ink);
                c.drawPath(nowPath, listStroke);
                listStroke.setStrokeJoin(Paint.Join.MITER);
            }
        }
        listStroke.setStyle(Paint.Style.FILL);
        listFill.setStyle(Paint.Style.FILL);
    }

    /** A quiet message on the slab (a tab with nothing to show yet): a mint title and up to two soft lines. */
    void drawSlabMessage(Canvas c, float k, RectF slab, String title, String line1, String line2) {
        float cx = slab.centerX(), top = slab.top, maxW = slab.width() - 260 * k;
        npPaint.setTypeface(clockFace);
        npPaint.setTextSize(120 * k);
        npPaint.setTextAlign(Paint.Align.CENTER);
        npPaint.setShader(new LinearGradient(cx - maxW / 2f, 0, cx + maxW / 2f, 0,
                new int[] {0xFFEFFFF8, 0xFFB8F8D6, 0xFF6FEFC0}, new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawText(title, cx, top + 250 * k, npPaint);
        npPaint.setShader(null);
        npPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        npPaint.setTextSize(40 * k);
        npPaint.setColor(0xD9E2F4EE);
        if (line1 != null && !line1.isEmpty()) {
            String l = npPaint.measureText(line1) > maxW ? fit(line1, npPaint, maxW) : line1;
            c.drawText(l, cx, top + 340 * k, npPaint);
        }
        if (line2 != null && !line2.isEmpty()) {
            String l = npPaint.measureText(line2) > maxW ? fit(line2, npPaint, maxW) : line2;
            c.drawText(l, cx, top + 398 * k, npPaint);
        }
        npPaint.setTextAlign(Paint.Align.LEFT);
    }

    // ------------------------------------------------------------------ the slab's list face (Lampa history)

    private final Paint listTitle = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint listMeta = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint listMono = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint listFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint listStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint listBitmap = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Matrix listMatrix = new Matrix();
    private final RectF listPoster = new RectF();
    private final RectF listRing = new RectF();   // not `rect`: slabRect() hands out `rect` as the slab itself
    private final RectF listOrb = new RectF(), listOrbRing = new RectF();   // the Search tab's voice button
    private final Typeface listBold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    private LinearGradient listHeadGrad;
    private float listHeadK;
    private int listAccent, listHeadAccent;   // 0 = the emerald mint; a colour tints the list for the space tabs

    /** The accent of the Lampa history list (caption and title): 0 keeps the emerald mint, the space theme's glow
     *  tints it on the Movies / Shows tabs. */
    void setListAccent(int color) {
        listAccent = color;
    }

    /** Poster `i`'s place on the slab's list (the clock look's Movies and Shows tabs). */
    static void slabPosterRect(RectF out, float k, RectF slab, int i) {
        float cw = PosterArt.W * k, gap = 28 * k;
        float x = slab.left + 64 * k + i * (cw + gap), y = slab.top + 160 * k;
        out.set(x, y, x + cw, y + PosterArt.H * k);
    }

    /**
     * The slab's list face (the Movies and Shows tabs in the clock look): a mint caption and a green gradient heading
     * at the top, then up to six 2:3 posters with their titles and details below. The texts come already cut to the
     * poster's width; a poster that isn't in yet shows a glass tile with the title's first letter. The poster under
     * the focus (`focused`, with the focus spring's `focus` 0..1) grows a little and gets the white glow ring: OK
     * opens it in Lampa.
     */
    void drawSlabRecents(Canvas c, float k, RectF slab, String title, String caption,
            String[] titles, String[] metas, Bitmap[] posters, PosterArt art, int count, int focused, float focus) {
        float left = slab.left + 64 * k, top = slab.top;
        int ar = (listAccent >> 16) & 255, ag = (listAccent >> 8) & 255, ab = listAccent & 255;
        npLabel.setTypeface(listBold);
        npLabel.setTextSize(24 * k);
        npLabel.setLetterSpacing(0.14f);
        npLabel.setColor(listAccent != 0 ? argb(0.86f, Math.min(255, ar + 60), Math.min(255, ag + 50), Math.min(255, ab + 40))
                : 0xCC8FF5CF);
        npLabel.setTextAlign(Paint.Align.LEFT);
        c.drawText(caption, left, top + 56 * k, npLabel);
        npLabel.setLetterSpacing(0f);
        if (listHeadGrad == null || listHeadK != k || listHeadAccent != listAccent) {
            int c0 = listAccent != 0 ? argb(1f, Math.min(255, ar + 120), Math.min(255, ag + 90), Math.min(255, ab + 80)) : 0xFFEFFFF8;
            int c1 = listAccent != 0 ? argb(1f, Math.min(255, ar + 62), Math.min(255, ag + 52), Math.min(255, ab + 45)) : 0xFFB8F8D6;
            int c2 = listAccent != 0 ? listAccent : 0xFF6FEFC0;
            listHeadGrad = new LinearGradient(left, 0, left + 620 * k, 0,
                    new int[] {c0, c1, c2}, new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            listHeadK = k;
            listHeadAccent = listAccent;
        }
        npPaint.setTypeface(clockFace);
        npPaint.setTextSize(64 * k);
        npPaint.setTextAlign(Paint.Align.LEFT);
        npPaint.setShader(listHeadGrad);
        c.drawText(title, left, top + 128 * k, npPaint);
        npPaint.setShader(null);

        float cw = PosterArt.W * k, ch = PosterArt.H * k, y = top + 160 * k, r = 20 * k;
        listTitle.setTypeface(listBold);
        listTitle.setTextSize(28 * k);
        listMeta.setTypeface(Typeface.DEFAULT);
        listMeta.setTextSize(22 * k);
        listMeta.setColor(0xCCBFE0D6);
        listMono.setTypeface(clockFace);
        listMono.setTextSize(96 * k);
        listMono.setColor(0x66D8FFF0);
        listStroke.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < count && i < titles.length; i++) {
            float f = i == focused ? Math.max(0f, Math.min(1f, focus)) : 0f;
            slabPosterRect(listPoster, k, slab, i);
            if (f > 0.005f) {
                // Grow a touch and rise, around the poster's centre.
                float s = 1 + 0.055f * f, cx = listPoster.centerX(), cy = listPoster.centerY() - 3 * k * f;
                float hw = cw * s / 2, hh = ch * s / 2;
                listPoster.set(cx - hw, cy - hh, cx + hw, cy + hh);
                // White glow ring, as on the focused shelf tile.
                listRing.set(listPoster);
                float grow = 3 * k;
                listRing.inset(-grow, -grow);
                float rr = r + grow;
                listStroke.setStrokeWidth(12 * k);
                listStroke.setColor(argb(0.10f * f, 255, 255, 255));
                c.drawRoundRect(listRing, rr, rr, listStroke);
                listStroke.setStrokeWidth(6 * k);
                listStroke.setColor(argb(0.22f * f, 235, 255, 250));
                c.drawRoundRect(listRing, rr, rr, listStroke);
                listStroke.setStrokeWidth(2.6f * k);
                listStroke.setColor(argb(0.96f * f, 255, 255, 255));
                c.drawRoundRect(listRing, rr, rr, listStroke);
            }
            float rr = r * (1 + 0.02f * f);
            Bitmap b = posters != null && i < posters.length ? posters[i] : null;
            BitmapShader posterShader = art == null ? null : art.shader(b);
            if (posterShader != null) {
                // Drawn through the picture's own shader in a rounded rectangle: smooth corners on every TV GPU.
                listMatrix.setScale(listPoster.width() / b.getWidth(), listPoster.height() / b.getHeight());
                listMatrix.postTranslate(listPoster.left, listPoster.top);
                posterShader.setLocalMatrix(listMatrix);
                listBitmap.setShader(posterShader);
                c.drawRoundRect(listPoster, rr, rr, listBitmap);
                listBitmap.setShader(null);
            } else {
                listFill.setShader(null);
                listFill.setColor(0xFF103039);
                c.drawRoundRect(listPoster, rr, rr, listFill);
                String t = titles[i];
                if (t != null && !t.isEmpty()) {
                    listMono.setTextAlign(Paint.Align.CENTER);
                    c.drawText(t, 0, 1, listPoster.centerX(), listPoster.centerY() + 34 * k, listMono);
                    listMono.setTextAlign(Paint.Align.LEFT);
                }
            }
            listStroke.setStrokeWidth(Math.max(1f, (1.5f + 0.8f * f) * k));
            listStroke.setColor(f > 0.01f ? argb(0.27f + 0.45f * f, 255, 255, 255) : 0x45FFFFFF);
            c.drawRoundRect(listPoster, rr, rr, listStroke);
            String t = titles[i] == null ? "" : titles[i];
            listTitle.setColor(f > 0.01f ? 0xFFFFFFFF : 0xF2F6FAF7);
            c.drawText(t, left + i * (cw + 28 * k), y + ch + 40 * k, listTitle);
            if (metas != null && i < metas.length && metas[i] != null && !metas[i].isEmpty()) {
                listMeta.setColor(f > 0.01f ? 0xE6E8FFF6 : 0xCCBFE0D6);
                c.drawText(metas[i], left + i * (cw + 28 * k), y + ch + 72 * k, listMeta);
            }
        }
    }

    /** Horizontal gap between the prompt field and the voice orb at its right; the orb is as tall as the field. */
    static final float SEARCH_ORB = 88, SEARCH_ORB_GAP = 20;
    /** Vertical positions on the slab: at rest the prompt field sits at 122 and the result grid at 232; while the
     *  TV's keyboard is up (compact) both move up so the field and the suggestions stay above it (it starts about
     *  620 px down the screen). */
    private static final float SEARCH_FIELD_TOP = 122, SEARCH_FIELD_H = 88, SEARCH_COMPACT_FIELD_TOP = 16;
    static final float SEARCH_CARD_W = 158, SEARCH_COMPACT_CARD_W = 136;
    private static final float SEARCH_CARD_H = 237, SEARCH_GRID_TOP = 232, SEARCH_CARD_TEXT = 56;
    private static final float SEARCH_COMPACT_CARD_H = 204, SEARCH_COMPACT_GRID_TOP = 112, SEARCH_COMPACT_CARD_TEXT = 50;
    static final int SEARCH_VISIBLE = 6, SEARCH_COMPACT_VISIBLE = 8;
    /** Pitch slots: at rest the pitch is seven slots wide (six cards, then a gap before the date badge); compact,
     *  eight smaller cards share seven gaps across the whole slab. */
    private static final float SEARCH_PITCH_SLOTS = 7;

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** Where the Search tab's prompt field sits on the slab, at `compact` 0 (at rest) to 1 (keyboard up): HomeView's
     *  overlay, hit test, TalkBack and the panel share it. The voice orb takes the right end of the row. */
    static void slabSearchField(RectF out, float k, RectF slab, float compact) {
        float c = Math.max(0f, Math.min(1f, compact));
        float top = slab.top + lerp(SEARCH_FIELD_TOP, SEARCH_COMPACT_FIELD_TOP, c) * k;
        out.set(slab.left + 64 * k, top, slab.right - 64 * k - (SEARCH_ORB + SEARCH_ORB_GAP) * k, top + SEARCH_FIELD_H * k);
    }

    /** The voice-search orb beside the prompt field: the right end of the field's row, as tall as the field. */
    static void slabSearchMic(RectF out, float k, RectF slab, float compact) {
        float c = Math.max(0f, Math.min(1f, compact));
        float top = slab.top + lerp(SEARCH_FIELD_TOP, SEARCH_COMPACT_FIELD_TOP, c) * k;
        float w = SEARCH_ORB * k;
        out.set(slab.right - 64 * k - w, top, slab.right - 64 * k, top + w);
    }

    private static float searchCardW(float k, float c) {
        return lerp(SEARCH_CARD_W, SEARCH_COMPACT_CARD_W, c) * k;
    }

    private static float searchCardH(float k, float c) {
        return lerp(SEARCH_CARD_H, SEARCH_COMPACT_CARD_H, c) * k;
    }

    private static float searchGridTop(float k, float c) {
        return lerp(SEARCH_GRID_TOP, SEARCH_COMPACT_GRID_TOP, c) * k;
    }

    /** Distance between two result cards at compactness `c` (0 = six large cards and the date badge's slot, 1 = eight
     *  smaller cards across the slab). */
    private static float searchPitch(float k, RectF slab, float c) {
        float left = slab.left + 64 * k, right = slab.right - 64 * k;
        return (right - left - searchCardW(k, c)) / SEARCH_PITCH_SLOTS;
    }

    /** Result `i`'s card (poster with its title and details below) on the slab: HomeView's hit test and TalkBack
     *  share it. `compact` is the Search panel's compactness (0 at rest). */
    static void slabSearchResultRect(RectF out, float k, RectF slab, int i, float scroll, float compact) {
        float c = Math.max(0f, Math.min(1f, compact));
        float x = slab.left + 64 * k + (i - scroll) * searchPitch(k, slab, c);
        float y = slab.top + searchGridTop(k, c);
        out.set(x, y, x + searchCardW(k, c), y + searchCardH(k, c) + lerp(SEARCH_CARD_TEXT, SEARCH_COMPACT_CARD_TEXT, c) * k);
    }

    /**
     * The Search tab's face on the slab: the accent caption and gradient title at the top (like the history lists), a
     * frosted prompt field with a little golden magnifying glass and the typed title or the hint, and either a quiet
     * note (the prompt, "Searching…", nothing found, or the error) or the row of TMDB results under the field. The
     * typed text is drawn here while the transparent EditText over the field only receives the keyboard and IME.
     * Under the focus (`fieldFocused` / `micFocused`, springs `fieldFocus` / `micFocus` 0..1) the field grows a warm
     * halo and a caret, and the voice-search orb beside it a halo; under the focus a result card grows and gets a
     * white glow ring like the history posters. `compact` (0..1, the editing spring) fades the caption and title out
     * and lifts the field to the top, with eight smaller result cards above the TV's keyboard.
     */
    void drawSearchPanel(Canvas c, float k, RectF slab, String title, String caption, String query, String hint,
            String note, boolean fieldFocused, float fieldFocus, boolean micFocused, float micFocus, float compact,
            String[] titles, String[] metas, Bitmap[] posters, PosterArt art, int count, int focused,
            float resultFocused, float scroll) {
        float left = slab.left + 64 * k, top = slab.top;
        float cc = Math.max(0f, Math.min(1f, compact));
        int ar = (listAccent >> 16) & 255, ag = (listAccent >> 8) & 255, ab = listAccent & 255;
        npPaint.setAlpha(255);
        // The caption and the title fade out while the keyboard is up (compact), so the prompt field can rise to the top.
        if (cc < 0.996f) {
            npLabel.setTypeface(listBold);
            npLabel.setTextSize(22 * k);
            npLabel.setLetterSpacing(0.14f);
            npLabel.setColor(listAccent != 0
                    ? argb(0.92f * (1 - cc), Math.min(255, ar + 70), Math.min(255, ag + 55), Math.min(255, ab + 35))
                    : argb(0.8f * (1 - cc), 143, 245, 207));
            npLabel.setTextAlign(Paint.Align.LEFT);
            c.drawText(caption, left, top + 42 * k, npLabel);
            npLabel.setLetterSpacing(0f);
            if (listHeadGrad == null || listHeadK != k || listHeadAccent != listAccent) {
                int c0 = listAccent != 0 ? argb(1f, Math.min(255, ar + 150), Math.min(255, ag + 150), Math.min(255, ab + 150)) : 0xFFEFFFF8;
                int c1 = listAccent != 0 ? argb(1f, Math.min(255, ar + 90), Math.min(255, ag + 90), Math.min(255, ab + 90)) : 0xFFB8F8D6;
                int c2 = listAccent != 0 ? listAccent : 0xFF6FEFC0;
                listHeadGrad = new LinearGradient(left, 0, left + 620 * k, 0,
                        new int[] {c0, c1, c2}, new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
                listHeadK = k;
                listHeadAccent = listAccent;
            }
            npPaint.setTypeface(clockFace);
            npPaint.setTextSize(56 * k);
            npPaint.setTextAlign(Paint.Align.LEFT);
            npPaint.setShader(listHeadGrad);
            npPaint.setAlpha(Math.round(255 * (1 - cc)));
            c.drawText(title, left, top + 96 * k, npPaint);
            npPaint.setShader(null);
            npPaint.setAlpha(255);
        }

        // The prompt field.
        listStroke.setStyle(Paint.Style.STROKE);
        listFill.setStyle(Paint.Style.FILL);
        float f = fieldFocused ? Math.max(0f, Math.min(1f, fieldFocus)) : 0f;
        slabSearchField(listPoster, k, slab, cc);
        float grow = 4 * k * f;
        listPoster.inset(-grow, -grow);
        float rad = 44 * k + grow;
        if (f > 0.01f) {
            // Focused: the white tvOS-style rim with a warm amber halo around the field.
            listRing.set(listPoster);
            float out = 3 * k;
            listRing.inset(-out, -out);
            listStroke.setStrokeWidth(12 * k);
            listStroke.setColor(argb(0.16f * f, 255, 195, 90));
            c.drawRoundRect(listRing, rad + out, rad + out, listStroke);
            listStroke.setStrokeWidth(6 * k);
            listStroke.setColor(argb(0.32f * f, 255, 210, 120));
            c.drawRoundRect(listRing, rad + out, rad + out, listStroke);
        }
        glassFill(c, listPoster, rad, 0xFF0C1730, 0.56f, 1f);
        listFill.setShader(new LinearGradient(0, listPoster.top, 0, listPoster.bottom,
                0x7A040A16, 0x2E040A16, Shader.TileMode.CLAMP));
        c.drawRoundRect(listPoster, rad, rad, listFill);
        listFill.setShader(null);
        listStroke.setStrokeWidth((1.6f + 0.9f * f) * k);
        listStroke.setColor(f > 0.01f ? argb(0.45f + 0.5f * f, 255, 255, 255) : 0x88FFFFFF);
        c.drawRoundRect(listPoster, rad, rad, listStroke);

        // The voice-search orb at the right end of the row: frosted glass, a microphone glyph, and a warm halo under focus.
        float mf = micFocused ? Math.max(0f, Math.min(1f, micFocus)) : 0f;
        slabSearchMic(listOrb, k, slab, cc);
        float mgrow = 4 * k * mf;
        listOrb.inset(-mgrow, -mgrow);
        float orbRad = listOrb.width() / 2f, ox = listOrb.centerX(), oy = listOrb.centerY();
        if (mf > 0.01f) {
            listStroke.setStrokeWidth(12 * k);
            listStroke.setColor(argb(0.16f * mf, 255, 195, 90));
            c.drawCircle(ox, oy, orbRad + 3 * k, listStroke);
            listStroke.setStrokeWidth(6 * k);
            listStroke.setColor(argb(0.32f * mf, 255, 210, 120));
            c.drawCircle(ox, oy, orbRad + 3 * k, listStroke);
        }
        glassFill(c, listOrb, orbRad, 0xFF0C1730, 0.56f, 1f);
        listFill.setShader(new LinearGradient(0, listOrb.top, 0, listOrb.bottom,
                0x7A040A16, 0x2E040A16, Shader.TileMode.CLAMP));
        c.drawCircle(ox, oy, orbRad, listFill);
        listFill.setShader(null);
        listStroke.setStrokeWidth((1.6f + 0.9f * mf) * k);
        listStroke.setColor(mf > 0.01f ? argb(0.45f + 0.5f * mf, 255, 255, 255) : 0x88FFFFFF);
        c.drawCircle(ox, oy, orbRad, listStroke);
        // The microphone glyph: capsule, cradle, stem and foot.
        float gl = k * (1f + 0.05f * mf);
        listFill.setColor(0xFFF4FFF8);
        c.drawRoundRect(ox - 10.5f * gl, oy - 23 * gl, ox + 10.5f * gl, oy + 11 * gl, 10.5f * gl, 10.5f * gl, listFill);
        listStroke.setStrokeCap(Paint.Cap.ROUND);
        listStroke.setStrokeWidth(4.6f * gl);
        listStroke.setColor(0xFFE2F8EE);
        listOrbRing.set(ox - 19 * gl, oy - 23 * gl, ox + 19 * gl, oy + 15 * gl);
        c.drawArc(listOrbRing, 0, 180, false, listStroke);
        c.drawLine(ox, oy + 15 * gl, ox, oy + 23 * gl, listStroke);
        c.drawLine(ox - 9 * gl, oy + 23 * gl, ox + 9 * gl, oy + 23 * gl, listStroke);
        listStroke.setStrokeCap(Paint.Cap.BUTT);

        // The little golden magnifying glass at the left of the field (its lens centre is 60 px from the field's left).
        float cy = listPoster.centerY(), lx = listPoster.left + 60 * k, lr = 17 * k;
        listStroke.setStrokeCap(Paint.Cap.ROUND);
        listStroke.setStrokeWidth(5.5f * k);
        listStroke.setColor(0xFFFFD071);
        c.drawCircle(lx, cy - 1 * k, lr, listStroke);
        c.drawLine(lx + lr * 0.74f, cy + lr * 0.74f - 1 * k, lx + lr * 1.55f, cy + lr * 1.55f - 1 * k, listStroke);
        listFill.setColor(0xE6FFEFC0);
        c.drawCircle(lx - lr * 0.36f, cy - 1 * k - lr * 0.32f, 3.4f * k, listFill);
        // A tiny four-point glint in the lens.
        float gx = lx + 2 * k, gy = cy - 3 * k, gr = 8 * k * (0.75f + 0.25f * f);
        listFill.setColor(0xCCFFF6D8);
        c.drawRect(gx - gr, gy - 1.3f * k, gx + gr, gy + 1.3f * k, listFill);
        c.drawRect(gx - 1.3f * k, gy - gr, gx + 1.3f * k, gy + gr, listFill);
        listStroke.setStrokeCap(Paint.Cap.BUTT);

        // The typed title (bright, bold) or the hint (dim), cut to the field's width; a warm caret while editing.
        float tx = listPoster.left + 108 * k, maxW = listPoster.right - 40 * k - tx;
        boolean has = query != null && !query.isEmpty();
        listTitle.setTypeface(has ? listBold : Typeface.DEFAULT);
        listTitle.setTextSize((has ? 36 : 34) * k);
        listTitle.setColor(has ? 0xFFFFFFFF : 0xB8D6E4F2);
        String shown = fit(has ? query : (hint == null ? "" : hint), listTitle, maxW);
        c.drawText(shown, tx, cy + Ui.halfCap(listTitle), listTitle);
        if (f > 0.01f) {
            float cw = has ? Math.min(maxW, listTitle.measureText(shown)) : 0f;
            if (cw < maxW) {
                listFill.setColor(argb(0.85f * f, 255, 208, 110));
                float caretX = has ? tx + cw + 6 * k : tx;
                c.drawRoundRect(caretX, cy - 19 * k, caretX + 3.5f * k, cy + 19 * k, 1.8f * k, 1.8f * k, listFill);
            }
        }

        boolean any = count > 0 && titles != null;
        if (!any) {
            // A quiet note under the field while there are no results to show yet (or at all).
            if (note != null && !note.isEmpty()) {
                listMeta.setTypeface(Typeface.DEFAULT);
                listMeta.setTextSize(31 * k);
                listMeta.setColor(0xCCD8EAF2);
                c.drawText(fit(note, listMeta, slab.width() - 128 * k), left, top + lerp(290, 142, cc) * k, listMeta);
            }
            return;
        }

        // The result cards: a single row of six (eight smaller ones while the keyboard is up), the right end of the
        // slab left to the date badge; the row scrolls as the focus moves along, and a card only draws in a visible slot.
        float cw = searchCardW(k, cc), ch = searchCardH(k, cc), y = top + searchGridTop(k, cc);
        float pitch = searchPitch(k, slab, cc);
        float baseR = lerp(18, 16, cc) * k;
        float titleBase = lerp(27, 26, cc) * k, metaBase = lerp(51, 49, cc) * k;
        int save = c.save();
        c.clipRect(slab.left + 24 * k, top + lerp(214, 100, cc) * k,
                left + lerp(SEARCH_VISIBLE - 1, SEARCH_COMPACT_VISIBLE - 1, cc) * pitch + cw + 24 * k, slab.bottom + 10 * k);
        listTitle.setTypeface(listBold);
        listTitle.setTextSize(lerp(27, 24, cc) * k);
        listMeta.setTypeface(Typeface.DEFAULT);
        listMeta.setTextSize(lerp(22, 19, cc) * k);
        listMeta.setColor(0xCCBFE0D6);
        listMono.setTypeface(clockFace);
        listMono.setTextSize(72 * k);
        listMono.setColor(0x66D8FFF0);
        listStroke.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < count && i < titles.length; i++) {
            float slot = i - scroll;
            if (slot < -1f || slot > SEARCH_COMPACT_VISIBLE) continue;   // a slot further out is fully clipped anyway
            float x = left + slot * pitch;
            float fx = i == focused ? Math.max(0f, Math.min(1f, resultFocused)) : 0f;
            listPoster.set(x, y, x + cw, y + ch);
            if (fx > 0.005f) {
                // Grow a touch and rise, around the poster's centre, with the warm halo and white glow ring.
                float s = 1 + 0.06f * fx, ccx = x + cw / 2f, ccy = y + ch / 2f - 4 * k * fx;
                float hw = cw * s / 2f, hh = ch * s / 2f;
                listPoster.set(ccx - hw, ccy - hh, ccx + hw, ccy + hh);
                listRing.set(listPoster);
                float growR = 3 * k;
                listRing.inset(-growR, -growR);
                float rr = baseR + growR;
                listStroke.setStrokeWidth(12 * k);
                listStroke.setColor(argb(0.12f * fx, 255, 195, 90));
                c.drawRoundRect(listRing, rr, rr, listStroke);
                listStroke.setStrokeWidth(6 * k);
                listStroke.setColor(argb(0.30f * fx, 255, 220, 140));
                c.drawRoundRect(listRing, rr, rr, listStroke);
                listStroke.setStrokeWidth(2.6f * k);
                listStroke.setColor(argb(0.96f * fx, 255, 255, 255));
                c.drawRoundRect(listRing, rr, rr, listStroke);
            }
            float rr = baseR * (1 + 0.02f * fx);
            Bitmap b = posters != null && i < posters.length ? posters[i] : null;
            BitmapShader posterShader = art == null ? null : art.shader(b);
            if (posterShader != null) {
                listMatrix.setScale(listPoster.width() / b.getWidth(), listPoster.height() / b.getHeight());
                listMatrix.postTranslate(listPoster.left, listPoster.top);
                posterShader.setLocalMatrix(listMatrix);
                listBitmap.setShader(posterShader);
                c.drawRoundRect(listPoster, rr, rr, listBitmap);
                listBitmap.setShader(null);
            } else {
                listFill.setShader(null);
                listFill.setColor(0xFF0D2135);
                c.drawRoundRect(listPoster, rr, rr, listFill);
                String t = titles[i];
                if (t != null && !t.isEmpty()) {
                    listMono.setTextAlign(Paint.Align.CENTER);
                    c.drawText(t, 0, 1, listPoster.centerX(), listPoster.centerY() + 26 * k, listMono);
                    listMono.setTextAlign(Paint.Align.LEFT);
                }
            }
            listStroke.setStrokeWidth(Math.max(1f, (1.5f + 0.8f * fx) * k));
            listStroke.setColor(fx > 0.01f ? argb(0.27f + 0.45f * fx, 255, 255, 255) : 0x45FFFFFF);
            c.drawRoundRect(listPoster, rr, rr, listStroke);
            String t = titles[i] == null ? "" : titles[i];
            listTitle.setColor(fx > 0.01f ? 0xFFFFFFFF : 0xF2F6FAF7);
            c.drawText(t, x, y + ch + titleBase, listTitle);
            if (metas != null && i < metas.length && metas[i] != null && !metas[i].isEmpty()) {
                listMeta.setColor(fx > 0.01f ? 0xE6E8FFF6 : 0xCCBFE0D6);
                c.drawText(metas[i], x, y + ch + metaBase, listMeta);
            }
        }
        c.restoreToCount(save);
    }

    private static final android.text.TextPaint ELLIPSIZE = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);

    /** `s` cut with an ellipsis to `maxW` in the style of `p`. */
    private static String fit(String s, Paint p, float maxW) {
        ELLIPSIZE.set(p);
        return TextUtils.ellipsize(s, ELLIPSIZE, maxW, TextUtils.TruncateAt.END).toString();
    }
}
