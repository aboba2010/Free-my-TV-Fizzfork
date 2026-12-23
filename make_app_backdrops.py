"""Generates the five original per-app wallpapers for the glass clock look.

Each shelf app (Twitch, Google Play, YouTube Music, YouTube, Lampa) gets its own abstract artwork in its brand
palette: big soft glows, bold rounded shapes, ribbons and fine lines on a dark base, with a vignette so the glass
clock and the shelf stay readable. 100 % procedural (Pillow + numpy), no external images or logos.
Output: src/app/assets/backdrops/<key>.jpg (1280x720).
"""
import math
import os

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

W, H, S = 1920, 1080, 2
SW, SH = W * S, H * S
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "src", "app", "assets", "backdrops")


def rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3))


def base_image(top, mid, bottom):
    """Vertical three-stop gradient (hex strings or RGB tuples)."""
    top, mid, bottom = rgb(top), rgb(mid), rgb(bottom)
    y = np.linspace(0, 1, SH)[:, None]
    top, mid, bottom = np.array(top, float), np.array(mid, float), np.array(bottom, float)
    col = np.where(y < 0.5, top + (mid - top) * (y * 2), mid + (bottom - mid) * ((y - 0.5) * 2))
    arr = np.repeat(col[:, None, :], SW, axis=1)
    img = Image.fromarray(arr.astype(np.uint8), "RGB").convert("RGB")
    return img


def glow(img, cx, cy, rx, ry, color, strength=1.0, power=2.0):
    """Soft radial glow added in screen space (rgb additive-ish)."""
    arr = np.asarray(img).astype(np.float32)
    yy, xx = np.mgrid[0:SH, 0:SW].astype(np.float32)
    dx = (xx - cx * SW) / (rx * SW)
    dy = (yy - cy * SH) / (ry * SH)
    f = np.exp(-power * (dx * dx + dy * dy)) * strength
    c = np.array(color, np.float32)
    # screen blend keeps highlights rich without clipping harshly
    base = arr / 255.0
    add = np.clip(base + (c / 255.0)[None, None, :] * f[:, :, None], 0, 1.5)
    out = (1 - (1 - np.clip(add, 0, 1)) * (1 - np.clip(add - 1, 0, 0.5))) * 255.0
    return Image.fromarray(np.clip(out, 0, 255).astype(np.uint8), "RGB")


def gradient_layer(bbox, c1, c2, c3=None, angle=0.0):
    """A rectangular RGB gradient image (for filling shapes through a mask)."""
    x0, y0, x1, y1 = bbox
    w, h = max(1, int(x1 - x0)), max(1, int(y1 - y0))
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    u = (xx / max(1, w - 1)) * math.cos(angle) + (yy / max(1, h - 1)) * math.sin(angle)
    u = (u - u.min()) / max(1e-6, (u.max() - u.min()))
    c1, c2 = np.array(c1, float), np.array(c2, float)
    if c3 is None:
        col = c1[None, None, :] + (c2 - c1)[None, None, :] * u[:, :, None]
    else:
        c3 = np.array(c3, float)
        a = np.clip(u * 2, 0, 1)[:, :, None]
        b = np.clip(u * 2 - 1, 0, 1)[:, :, None]
        col = (c1 * (1 - a) + c2 * a) * (1 - b) + c3 * b
    return Image.fromarray(col.astype(np.uint8), "RGB")


def fill_shape(img, mask, c1, c2, c3=None, angle=0.0, alpha=1.0, blur=0.0):
    """Draws `mask` (L image, full canvas) filled with a gradient."""
    if blur > 0:
        mask = mask.filter(ImageFilter.GaussianBlur(blur))
    if alpha < 1.0:
        mask = mask.point(lambda v: int(v * alpha))
    bbox = mask.getbbox()
    if not bbox:
        return img
    grad = gradient_layer(bbox, c1, c2, c3, angle)
    grad_rgba = grad.convert("RGBA")
    crop_mask = mask.crop(bbox)
    grad_rgba.putalpha(crop_mask)
    layer = Image.new("RGBA", (SW, SH), (0, 0, 0, 0))
    layer.paste(grad_rgba, (bbox[0], bbox[1]))
    return Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")


def ellipse_mask(cx, cy, rx, ry, rot=0.0):
    m = Image.new("L", (SW, SH), 0)
    d = ImageDraw.Draw(m)
    if rot == 0:
        d.ellipse([(cx - rx) * SW, (cy - ry) * SH, (cx + rx) * SW, (cy + ry) * SH], fill=255)
    else:
        # rotated ellipse as a polygon
        pts = []
        cr, sr = math.cos(rot), math.sin(rot)
        for i in range(72):
            a = i * math.tau / 72
            x = rx * math.cos(a)
            y = ry * math.sin(a)
            pts.append(((cx + x * cr - y * sr) * SW, (cy + x * sr + y * cr) * SH))
        d.polygon(pts, fill=255)
    return m


def poly_mask(pts, round_r=0.0):
    m = Image.new("L", (SW, SH), 0)
    d = ImageDraw.Draw(m)
    p = [(x * SW, y * SH) for x, y in pts]
    d.polygon(p, fill=255)
    if round_r > 0:
        m = m.filter(ImageFilter.GaussianBlur(round_r * SW * 0.35))
        m = m.point(lambda v: 255 if v > 110 else int(v * 255 / 110) if v > 20 else 0)
    return m


def ribbon(img, pts, width, c1, c2=None, alpha=1.0, blur=0.0, round_caps=True):
    """A thick smooth curve through `pts` with round joins."""
    m = Image.new("L", (SW, SH), 0)
    d = ImageDraw.Draw(m)
    p = [(x * SW, y * SH) for x, y in pts]
    w = max(1, int(width * SW))
    d.line(p, fill=255, width=w, joint="curve")
    if round_caps:
        r = w / 2
        for x, y in (p[0], p[-1]):
            d.ellipse([x - r, y - r, x + r, y + r], fill=255)
    if blur > 0:
        m = m.filter(ImageFilter.GaussianBlur(blur * SW))
    if alpha < 1.0:
        m = m.point(lambda v: int(v * alpha))
    return fill_shape(img, m, c1, c2 or c1)


def line(img, pts, width, color, alpha=1.0, blur=0.0):
    m = Image.new("L", (SW, SH), 0)
    d = ImageDraw.Draw(m)
    p = [(x * SW, y * SH) for x, y in pts]
    d.line(p, fill=255, width=max(1, int(width * SW)), joint="curve")
    if blur > 0:
        m = m.filter(ImageFilter.GaussianBlur(blur * SW))
    if alpha < 1.0:
        m = m.point(lambda v: int(v * alpha))
    grad = Image.new("RGBA", (SW, SH), color + (0,))
    layer = Image.new("RGBA", (SW, SH), (0, 0, 0, 0))
    solid = Image.new("RGBA", (SW, SH), color + (255,))
    layer.paste(solid, (0, 0), m)
    return Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")


def ring(img, cx, cy, r, width, c1, c2=None, alpha=1.0, arc=None, blur=0.0):
    m = Image.new("L", (SW, SH), 0)
    d = ImageDraw.Draw(m)
    box = [(cx - r) * SW, (cy - r) * SH, (cx + r) * SW, (cy + r) * SH]
    start, end = (arc if arc else (0, 360))
    d.arc(box, start, end, fill=255, width=max(1, int(width * SW)))
    if blur > 0:
        m = m.filter(ImageFilter.GaussianBlur(blur * SW))
    if alpha < 1.0:
        m = m.point(lambda v: int(v * alpha))
    return fill_shape(img, m, c1, c2 or c1)


def bezier(p0, p1, p2, p3, n=40):
    pts = []
    for i in range(n + 1):
        t = i / n
        u = 1 - t
        x = u * u * u * p0[0] + 3 * u * u * t * p1[0] + 3 * u * t * t * p2[0] + t * t * t * p3[0]
        y = u * u * u * p0[1] + 3 * u * u * t * p1[1] + 3 * u * t * t * p2[1] + t * t * t * p3[1]
        pts.append((x, y))
    return pts


def sparkle(d, x, y, r, fill=255, rot=0.0):
    pts = []
    for i in range(8):
        a = i * math.pi / 4 + rot - math.pi / 2
        rr = r * S if i % 2 == 0 else r * 0.28 * S
        pts.append((x * SW + math.cos(a) * rr, y * SH + math.sin(a) * rr))
    d.polygon(pts, fill=fill)


def sparkles(img, pts, color, alpha=1.0):
    m = Image.new("L", (SW, SH), 0)
    d = ImageDraw.Draw(m)
    for x, y, r, rot in pts:
        sparkle(d, x, y, r, 255, rot)
    if alpha < 1.0:
        m = m.point(lambda v: int(v * alpha))
    layer = Image.new("RGBA", (SW, SH), (0, 0, 0, 0))
    layer.paste(Image.new("RGBA", (SW, SH), color + (255,)), (0, 0), m)
    return Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")


def dots(img, pts, color, alpha=0.8):
    m = Image.new("L", (SW, SH), 0)
    d = ImageDraw.Draw(m)
    for x, y, r in pts:
        d.ellipse([(x - r) * SW, (y - r) * SH, (x + r) * SW, (y + r) * SH], fill=255)
    m = m.point(lambda v: int(v * alpha))
    layer = Image.new("RGBA", (SW, SH), (0, 0, 0, 0))
    layer.paste(Image.new("RGBA", (SW, SH), color + (255,)), (0, 0), m)
    return Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")


def finish(img, vignette=0.55, tint=None, grain=1.2):
    arr = np.asarray(img.convert("RGB")).astype(np.float32) / 255.0
    yy, xx = np.mgrid[0:SH, 0:SW].astype(np.float32)
    u = (xx / SW - 0.5) * 2
    v = (yy / SH - 0.5) * 2
    r = np.sqrt((u * 0.95) ** 2 + (v * 1.0) ** 2)
    vig = np.clip((r - 0.55) / 0.85, 0, 1) ** 1.6 * vignette
    if tint is not None:
        tc = np.array(tint, np.float32) / 255.0
        arr = arr * (1 - vig[:, :, None]) + tc[None, None, :] * vig[:, :, None] * 0.75
    else:
        arr = arr * (1 - vig[:, :, None])
    if grain > 0:
        rng = np.random.default_rng(7)
        n = rng.normal(0, grain / 255.0, (SH, SW, 1)).astype(np.float32)
        arr = arr + n
    out = Image.fromarray(np.clip(arr * 255, 0, 255).astype(np.uint8), "RGB")
    return out.resize((W, H), Image.LANCZOS)


# ------------------------------------------------------------------ the five artworks

def youtube():
    # YouTube: reds only. Deep crimson night, vivid red shapes and pale rose highlights (no orange or yellow).
    img = base_image("#170304", "#3d060a", "#100203")
    img = glow(img, 0.18, 0.22, 0.46, 0.52, rgb("#ff1f2a"), 1.0, 2.2)
    img = glow(img, 0.84, 0.72, 0.42, 0.55, rgb("#e0102a"), 0.8, 2.2)
    img = glow(img, 0.62, 0.10, 0.38, 0.42, rgb("#ff3344"), 0.75, 2.4)
    img = glow(img, 0.06, 0.90, 0.36, 0.42, rgb("#c00a20"), 0.65, 2.4)

    # big organic red-to-crimson blob, top left / centre
    img = fill_shape(img, ellipse_mask(0.22, 0.30, 0.30, 0.40, 0.25), rgb("#ff2424"), rgb("#e01224"), rgb("#8f0a1c"), 0.4, 0.97)
    # dark cut-out sweeping through it (layered collage depth)
    img = fill_shape(img, poly_mask([(0.26, 0.0), (0.66, 0.0), (0.42, 0.44), (0.08, 0.62), (0.0, 0.6), (0.0, 0.3)], 0.0), rgb("#160305"), rgb("#2a060b"), None, 0.8, 0.74, 0.004)
    # crimson wedge top right
    img = fill_shape(img, poly_mask([(0.50, 0.0), (0.98, 0.0), (0.98, 0.20), (0.80, 0.30), (0.66, 0.16)], 0.0), rgb("#ff2d3d"), rgb("#c40d26"), None, 0.5, 0.95)
    # bright red blob right
    img = fill_shape(img, ellipse_mask(0.82, 0.50, 0.24, 0.30, -0.5), rgb("#ff2020"), rgb("#e31222"), None, 0.9, 0.92)
    # rose-pink highlight disc bottom centre
    img = fill_shape(img, ellipse_mask(0.50, 1.02, 0.34, 0.32, 0.0), rgb("#ff4a52"), rgb("#ff8e8e"), None, 1.0, 0.92)
    # deep wine disc left, under the first blob
    img = fill_shape(img, ellipse_mask(0.09, 0.58, 0.16, 0.22, 0.1), rgb("#7c0a1c"), rgb("#b01028"), None, 0.9, 0.88)
    # abstract rounded "play" triangle, centre-right (not the logo, just geometry)
    tri = [(0.565, 0.36), (0.735, 0.475), (0.565, 0.59)]
    img = fill_shape(img, poly_mask(tri, 0.02), rgb("#fff0f0"), rgb("#ffd6d6"), None, 1.0, 0.95)
    img = fill_shape(img, poly_mask([(0.59, 0.415), (0.68, 0.475), (0.59, 0.535)], 0.02), rgb("#e01522"), rgb("#ff3848"), None, 1.0, 0.97)

    # thin pale-rose looping lines like paper streamers
    for k in range(3):
        p = bezier((0.02 + 0.08 * k, 0.62 - 0.05 * k), (0.22, 0.30 + 0.1 * k), (0.44, 0.94 - 0.08 * k), (0.72 + 0.05 * k, 0.60 + 0.05 * k))
        img = line(img, p, 0.0035, (255, 230, 230), 0.42)
    img = ring(img, 0.86, 0.14, 0.09, 0.004, rgb("#ffdada"), None, 0.75)
    img = ring(img, 0.86, 0.14, 0.055, 0.003, rgb("#ffdada"), None, 0.5)
    img = sparkles(img, [(0.70, 0.10, 0.012, 0.2), (0.92, 0.62, 0.009, 0.7), (0.33, 0.74, 0.008, 0.1), (0.06, 0.50, 0.007, 0.4)], (255, 235, 235), 0.85)
    img = dots(img, [(0.78, 0.16, 0.006), (0.90, 0.42, 0.005), (0.45, 0.12, 0.004), (0.12, 0.80, 0.005), (0.95, 0.86, 0.006)], (255, 220, 220), 0.55)
    return finish(img, 0.58, rgb("#0e0203"))



def twitch():
    img = base_image("#0e0724", "#1c0d44", "#090518")
    img = glow(img, 0.78, 0.22, 0.50, 0.55, rgb("#7b3cff"), 1.05, 2.0)
    img = glow(img, 0.14, 0.74, 0.44, 0.48, rgb("#3d7bff"), 0.62, 2.3)
    img = glow(img, 0.42, 0.12, 0.32, 0.34, rgb("#b14cff"), 0.7, 2.5)

    # bold violet rounded blocks, like tilted chat bubbles
    img = fill_shape(img, poly_mask([(0.52, 0.08), (0.98, 0.0), (0.98, 0.46), (0.70, 0.52), (0.56, 0.36)], 0.03), rgb("#6a34e8"), rgb("#a970ff"), rgb("#d3b8ff"), 0.6, 0.94)
    img = fill_shape(img, poly_mask([(0.64, 0.56), (0.86, 0.44), (0.98, 0.52), (0.98, 0.94), (0.70, 0.98), (0.60, 0.80)], 0.03), rgb("#4a23b8"), rgb("#8a55ff"), None, 0.8, 0.9)
    # cyan / pink accents left
    img = fill_shape(img, ellipse_mask(0.11, 0.24, 0.17, 0.22, 0.3), rgb("#22d3ee"), rgb("#60a5fa"), None, 0.9, 0.92)
    img = fill_shape(img, ellipse_mask(0.27, 0.52, 0.13, 0.16, -0.4), rgb("#ff4d9d"), rgb("#c026d3"), None, 1.0, 0.9)
    img = fill_shape(img, ellipse_mask(0.24, 0.86, 0.22, 0.16, 0.15), rgb("#7c3aed"), rgb("#4f46e5"), None, 1.0, 0.9)
    # pale lavender blob lower right
    img = fill_shape(img, ellipse_mask(0.90, 0.80, 0.17, 0.20, 0.2), rgb("#e9dcff"), rgb("#c4a7ff"), None, 0.6, 0.85)

    # chat-like rounded rectangles outlines and dots
    for i, (x, y, w, h, a) in enumerate([(0.40, 0.26, 0.14, 0.07, 0.75), (0.44, 0.37, 0.10, 0.06, 0.55), (0.08, 0.42, 0.11, 0.06, 0.6)]):
        m = Image.new("L", (SW, SH), 0)
        ImageDraw.Draw(m).rounded_rectangle([x * SW, y * SH, (x + w) * SW, (y + h) * SH], radius=h * SH * 0.5, outline=255, width=int(0.004 * SW))
        m = m.point(lambda v, a=a: int(v * a))
        layer = Image.new("RGBA", (SW, SH), (0, 0, 0, 0))
        layer.paste(Image.new("RGBA", (SW, SH), (255, 240, 255, 255)), (0, 0), m)
        img = Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")
    for k in range(4):
        p = bezier((0.02, 0.62 + 0.02 * k), (0.20, 0.50 + 0.04 * k), (0.36, 0.90 - 0.03 * k), (0.56, 0.72 + 0.02 * k))
        img = line(img, p, 0.0032, (210, 190, 255), 0.36)
    # little pixel pluses
    plus = []
    for x, y, r in [(0.48, 0.16, 0.010), (0.36, 0.44, 0.008), (0.94, 0.62, 0.009), (0.16, 0.12, 0.007), (0.74, 0.92, 0.008)]:
        plus += [(x, y, r, 0.0)]
    img = sparkles(img, plus, (235, 225, 255), 0.8)
    img = dots(img, [(0.56, 0.62, 0.006), (0.80, 0.12, 0.005), (0.34, 0.20, 0.004), (0.92, 0.40, 0.005), (0.06, 0.94, 0.006)], (225, 210, 255), 0.55)
    return finish(img, 0.58, rgb("#080416"))


def play():
    img = base_image("#04130e", "#08251b", "#03100b")
    img = glow(img, 0.20, 0.30, 0.48, 0.55, rgb("#1edb8a"), 1.0, 2.1)
    img = glow(img, 0.84, 0.78, 0.42, 0.5, rgb("#22c7e0"), 0.6, 2.3)
    img = glow(img, 0.70, 0.12, 0.34, 0.36, rgb("#f2c230"), 0.45, 2.6)

    # sweeping green ribbon from left to right
    ribbon_pts = bezier((0.02, 0.70), (0.26, 0.14), (0.62, 0.96), (0.98, 0.26), 60)
    img = ribbon(img, ribbon_pts, 0.150, rgb("#0f9d68"), rgb("#5af2a4"), 0.92)
    img = ribbon(img, ribbon_pts, 0.060, rgb("#7cf7be"), rgb("#d9ffe9"), 0.85)
    # second thinner ribbon in cyan
    img = ribbon(img, bezier((0.0, 0.36), (0.30, 0.62), (0.58, 0.10), (1.0, 0.56), 60), 0.030, rgb("#22c7e0"), rgb("#8ef2ff"), 0.65)
    # big emerald disc left
    img = fill_shape(img, ellipse_mask(0.18, 0.74, 0.23, 0.28, 0.0), rgb("#0c7a58"), rgb("#2fe093"), None, 0.9, 0.92)
    img = ring(img, 0.18, 0.74, 0.16, 0.007, rgb("#d6ffe9"), None, 0.55)
    # geometric play-coloured triangles (green, blue, yellow, red)
    for (pts, c1, c2, a) in [
        ([(0.70, 0.08), (0.92, 0.08), (0.81, 0.34)], "#2f7bff", "#6aa8ff", 0.92),
        ([(0.86, 0.34), (0.99, 0.30), (0.98, 0.56)], "#ffc928", "#ffe37a", 0.92),
        ([(0.64, 0.18), (0.74, 0.16), (0.69, 0.32)], "#ff4b3e", "#ff8370", 0.9),
        ([(0.84, 0.62), (0.98, 0.58), (0.93, 0.82)], "#139a67", "#3ddc84", 0.9),
    ]:
        img = fill_shape(img, poly_mask(pts, 0.012), rgb(c1), rgb(c2), None, 0.8, a)
    # small white arcs + stars
    img = ring(img, 0.52, 0.52, 0.30, 0.003, (235, 255, 245), None, 0.30, (200, 320))
    img = ring(img, 0.88, 0.18, 0.10, 0.0035, (235, 255, 245), None, 0.55)
    img = sparkles(img, [(0.60, 0.76, 0.011, 0.3), (0.90, 0.46, 0.008, 0.1), (0.40, 0.10, 0.009, 0.5), (0.08, 0.20, 0.007, 0.2)], (230, 255, 243), 0.8)
    img = dots(img, [(0.48, 0.20, 0.005), (0.66, 0.88, 0.005), (0.94, 0.90, 0.005), (0.04, 0.54, 0.005), (0.76, 0.46, 0.004)], (215, 255, 235), 0.5)
    return finish(img, 0.58, rgb("#020b08"))


def ytmusic():
    img = base_image("#160409", "#3a0a14", "#120308")
    img = glow(img, 0.50, 0.42, 0.52, 0.62, rgb("#ff2e4d"), 1.0, 2.1)
    img = glow(img, 0.12, 0.16, 0.38, 0.42, rgb("#ff7a3d"), 0.55, 2.4)
    img = glow(img, 0.90, 0.84, 0.40, 0.44, rgb("#ff3d8f"), 0.7, 2.3)

    # a big warm disc off-centre (the record / sound of the app)
    img = fill_shape(img, ellipse_mask(0.50, 0.48, 0.27, 0.40, 0.0), rgb("#ff2a3d"), rgb("#ff5a6e"), rgb("#ffb0a0"), 0.9, 0.96)
    img = fill_shape(img, ellipse_mask(0.50, 0.48, 0.14, 0.21, 0.0), rgb("#1c050a"), rgb("#2a0810"), None, 0.7, 0.92)
    img = fill_shape(img, ellipse_mask(0.50, 0.48, 0.075, 0.115, 0.0), rgb("#ff8a5c"), rgb("#ffd0a8"), None, 1.0, 0.96)
    img = fill_shape(img, ellipse_mask(0.50, 0.48, 0.028, 0.042, 0.0), rgb("#2a0810"), rgb("#400a18"), None, 1.0, 0.96)
    for rr in (0.225, 0.235):
        pass
    img = ring(img, 0.50, 0.48, 0.345, 0.006, rgb("#ffb0b8"), None, 0.55)
    img = ring(img, 0.50, 0.48, 0.405, 0.004, rgb("#ff8090"), None, 0.38, (20, 140))

    # flowing coral / orange blobs at the sides
    img = fill_shape(img, ellipse_mask(0.06, 0.62, 0.20, 0.28, 0.3), rgb("#ff3b30"), rgb("#ff7a45"), None, 0.8, 0.92)
    img = fill_shape(img, ellipse_mask(0.94, 0.24, 0.20, 0.26, -0.2), rgb("#c026d3"), rgb("#ff4d8d"), None, 0.9, 0.88)
    img = fill_shape(img, ellipse_mask(0.82, 0.92, 0.24, 0.20, 0.1), rgb("#ff5a4a"), rgb("#ffb56a"), None, 1.0, 0.88)

    # sound-wave rings and dotted arcs
    img = ring(img, 0.83, 0.48, 0.15, 0.010, rgb("#ffd1c9"), None, 0.70, (140, 220))
    img = ring(img, 0.83, 0.48, 0.15, 0.010, rgb("#ffd1c9"), None, 0.50, (-40, 40))
    img = ring(img, 0.15, 0.36, 0.16, 0.008, rgb("#ffd1c9"), None, 0.58, (-60, 60))
    # sine ribbons
    for k in range(2):
        pts = [(x, 0.30 + 0.08 * k + 0.05 * math.sin(x * 16 + k * 1.7)) for x in np.linspace(0.0, 1.0, 80)]
        img = line(img, pts, 0.0035, (255, 225, 220), 0.30)
    img = sparkles(img, [(0.68, 0.14, 0.011, 0.2), (0.30, 0.82, 0.009, 0.6), (0.94, 0.64, 0.008, 0.1), (0.08, 0.12, 0.008, 0.4)], (255, 238, 232), 0.82)
    img = dots(img, [(0.34, 0.12, 0.005), (0.70, 0.86, 0.005), (0.88, 0.14, 0.005), (0.14, 0.90, 0.005), (0.64, 0.58, 0.004)], (255, 220, 220), 0.55)
    return finish(img, 0.58, rgb("#0d0205"))


def lampa():
    img = base_image("#0d0820", "#241238", "#090516")
    img = glow(img, 0.30, 0.36, 0.50, 0.58, rgb("#ffb300"), 0.95, 2.2)
    img = glow(img, 0.84, 0.70, 0.42, 0.50, rgb("#ff7a1f"), 0.65, 2.3)
    img = glow(img, 0.72, 0.12, 0.34, 0.36, rgb("#7c3aed"), 0.55, 2.5)

    # big lantern discs: amber ring with a glowing core
    img = fill_shape(img, ellipse_mask(0.30, 0.42, 0.21, 0.32, 0.0), rgb("#ff8a00"), rgb("#ffd257"), rgb("#fff1bf"), 0.7, 0.95)
    img = fill_shape(img, ellipse_mask(0.30, 0.42, 0.12, 0.18, 0.0), rgb("#2a1206"), rgb("#3b1a08"), None, 0.9, 0.88)
    img = fill_shape(img, ellipse_mask(0.30, 0.42, 0.065, 0.10, 0.0), rgb("#ffe28a"), rgb("#fff6d6"), None, 1.0, 0.97)
    img = ring(img, 0.30, 0.42, 0.265, 0.006, rgb("#ffe9b0"), None, 0.55)
    img = ring(img, 0.30, 0.42, 0.315, 0.004, rgb("#ffcf70"), None, 0.35, (300, 80))

    # warm ribbons flowing to the right
    img = ribbon(img, bezier((0.40, 0.80), (0.56, 0.50), (0.66, 1.0), (0.98, 0.44), 60), 0.085, rgb("#ff7a1f"), rgb("#ffc24d"), 0.9)
    img = ribbon(img, bezier((0.40, 0.80), (0.56, 0.50), (0.66, 1.0), (0.98, 0.44), 60), 0.030, rgb("#ffe6a6"), rgb("#fff6d8"), 0.8)
    img = ribbon(img, bezier((0.46, 0.16), (0.64, 0.06), (0.76, 0.40), (0.98, 0.16), 60), 0.036, rgb("#8a5cff"), rgb("#c9a8ff"), 0.72)

    # violet / magenta soft blobs
    img = fill_shape(img, ellipse_mask(0.78, 0.82, 0.22, 0.20, -0.2), rgb("#6d28d9"), rgb("#a970ff"), None, 0.9, 0.86)
    img = fill_shape(img, ellipse_mask(0.93, 0.30, 0.16, 0.20, 0.25), rgb("#ff4d8d"), rgb("#c026d3"), None, 1.0, 0.82)
    img = fill_shape(img, ellipse_mask(0.10, 0.86, 0.17, 0.18, 0.0), rgb("#ff9d1f"), rgb("#ffd257"), None, 0.8, 0.86)

    # orbit arcs and stars
    img = ring(img, 0.58, 0.40, 0.27, 0.0035, (255, 236, 190), None, 0.35, (160, 340))
    img = ring(img, 0.58, 0.40, 0.36, 0.003, (255, 236, 190), None, 0.25)
    img = sparkles(img, [(0.56, 0.14, 0.012, 0.2), (0.70, 0.62, 0.009, 0.5), (0.44, 0.70, 0.008, 0.1), (0.92, 0.56, 0.009, 0.3), (0.16, 0.16, 0.008, 0.6)], (255, 244, 214), 0.88)
    img = dots(img, [(0.48, 0.28, 0.005), (0.86, 0.14, 0.005), (0.66, 0.90, 0.005), (0.06, 0.56, 0.005), (0.96, 0.78, 0.004), (0.36, 0.06, 0.004)], (255, 236, 200), 0.55)
    # Pure greys: the whole lantern scene reads in black, white and shades of silver.
    return finish(img, 0.62, rgb("#07030f")).convert("L").convert("RGB")


def with_veils(img):
    """Bakes the soft dark top/bottom veils into the wallpaper (keeps the header, tabs and shelf readable)."""
    arr = np.asarray(img).astype(np.float32)
    h = arr.shape[0]
    y = np.arange(h, dtype=np.float32)
    top = np.zeros(h, np.float32)
    m = y <= 260
    f = np.clip(y / 260.0, 0, 1)
    a = np.where(f <= 0.52, 0xAA + (0x72 - 0xAA) * (f / 0.52), 0x72 * (1 - (f - 0.52) / 0.48))
    top[m] = np.clip(a[m], 0, 255) / 255.0
    bot = np.zeros(h, np.float32)
    b0 = h - 300
    g = np.clip((y - b0) / 300.0, 0, 1)
    a2 = np.where(g <= 0.55, 0x40 * (g / 0.55), 0x40 + (0x8C - 0x40) * ((g - 0.55) / 0.45))
    bot[y >= b0] = np.clip(a2[y >= b0], 0, 255) / 255.0
    alpha = np.maximum(top, bot)[:, None, None]
    col = np.array([0.0, 5.0, 6.0], np.float32)[None, None, :]
    arr[:, :, :3] = arr[:, :, :3] * (1 - alpha) + col * alpha
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGB")


def main():
    os.makedirs(OUT, exist_ok=True)
    for key, fn in (("twitch", twitch), ("play", play), ("ytmusic", ytmusic), ("youtube", youtube), ("lampa", lampa)):
        img = with_veils(fn())
        path = os.path.join(OUT, key + ".jpg")
        img.save(path, "JPEG", quality=95, subsampling=0, optimize=True)
        # Frosted glass copy for the panels in front of the wallpaper: a real Gaussian blur of the full 1920×1080
        # artwork (radius 32 px), kept at 960×540 for the liquid-glass shader to sample. No pixelation: it is blur.
        glass = img.filter(ImageFilter.GaussianBlur(radius=32)).resize((960, 540), Image.LANCZOS)
        gpath = os.path.join(OUT, key + "_glass.jpg")
        glass.save(gpath, "JPEG", quality=92, subsampling=0, optimize=True)
        print("%-8s %4d KB  (glass blur %3d KB)" % (key, os.path.getsize(path) // 1024, os.path.getsize(gpath) // 1024))


if __name__ == "__main__":
    main()
