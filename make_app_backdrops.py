"""Generates the five original per-app wallpapers for the glass clock look.

Each shelf app (Twitch, Google Play, YouTube Music, YouTube, Lampa) gets its own abstract artwork in its brand
palette: big soft glows, bold rounded shapes, ribbons and fine lines on a dark base, with a vignette so the glass
clock and the shelf stay readable. 100 % procedural (Pillow + numpy), no external images or logos.
Output: src/app/assets/backdrops/<key>.jpg (1280x720).
"""
import math
import os
import sys

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter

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


# ------------------------------------------------------------------ space backdrops (Movies / Shows tabs)

def _fbm(rng, w, h, octaves=5, base=4, persistence=0.55):
    """Smooth fractal noise field in 0..1 (random grids resized bicubically, a few octaves)."""
    total = np.zeros((h, w), np.float32)
    amp, norm = 1.0, 0.0
    for o in range(octaves):
        gw = max(2, base * (2 ** o))
        gh = max(2, int(round(gw * h / w)))
        g = rng.random((gh, gw)).astype(np.float32)
        up = np.asarray(Image.fromarray((g * 255).astype(np.uint8), "L").resize((w, h), Image.BICUBIC), np.float32) / 255.0
        total += up * amp
        norm += amp
        amp *= persistence
    return total / norm


def _space_base(top, mid, bot):
    """Deep space base: float array (SH, SW, 3) in 0..1."""
    arr = np.asarray(base_image(top, mid, bot)).astype(np.float32) / 255.0
    return arr


def _add_nebula(arr, rng, cx, cy, rx, ry, color, intensity=0.5, angle=0.0, contrast=1.7, wisp=0.62):
    """Adds a wispy cloud of `color` (RGB 0..255) to the float arr. Centre in normalised x / y; radii in width units."""
    nw, nh = 480, 270
    yy, xx = np.mgrid[0:nh, 0:nw].astype(np.float32)
    x = (xx + 0.5) / nw
    y = (yy + 0.5) / nh * (SH / SW)
    dx = x - cx
    dy = y - cy * (SH / SW)
    ca, sa = math.cos(angle), math.sin(angle)
    u = dx * ca + dy * sa
    v = -dx * sa + dy * ca
    d = np.sqrt((u / rx) ** 2 + (v / ry) ** 2)
    mask = np.exp(-2.0 * d * d)
    n = _fbm(rng, nw, nh, octaves=5, base=4)
    n = (n - n.min()) / max(1e-6, n.max() - n.min())
    cloud = np.clip((n - 0.5) * contrast + 0.5, 0, 1) ** 1.45
    layer = mask * ((1 - wisp) + wisp * cloud * 1.35) * intensity
    up = np.asarray(Image.fromarray((np.clip(layer, 0, 1) * 255).astype(np.uint8), "L").resize((SW, SH), Image.BICUBIC), np.float32) / 255.0
    c = np.array(color, np.float32) / 255.0
    arr += up[:, :, None] * c[None, None, :]


def _add_stars(arr, rng, count, brightness=0.55, size=1.0, region=None, tint=0.2):
    """Adds `count` gaussian stars into the float arr (0..1). Most are tiny, a few are larger and brighter."""
    h, w = arr.shape[:2]
    for _ in range(count):
        x, y = rng.uniform(0, 1), rng.uniform(0, 1)
        if region is not None and not region(x, y):
            continue
        mag = (0.22 + 0.78 * rng.random() ** 2.2) * brightness
        rad = (0.85 + 3.1 * rng.random() ** 4.5) * size * (w / 3840.0)
        px, py = x * w, y * h
        half = int(rad * 3.2) + 2
        x0, x1 = max(0, int(px) - half), min(w, int(px) + half + 1)
        y0, y1 = max(0, int(py) - half), min(h, int(py) + half + 1)
        if x1 <= x0 or y1 <= y0:
            continue
        gy, gx = np.mgrid[y0:y1, x0:x1].astype(np.float32)
        g = np.exp(-((gx - px) ** 2 + (gy - py) ** 2) / (2 * (rad * 0.62) ** 2)) * mag
        t = rng.random()
        if t < tint * 0.5:
            col = (1.0, 0.80, 0.62)
        elif t < tint:
            col = (1.0, 0.76, 0.90)
        elif t < tint + 0.55:
            col = (0.68, 0.82, 1.0)
        else:
            col = (0.94, 0.96, 1.0)
        for c in range(3):
            arr[y0:y1, x0:x1, c] += g * col[c]


def _circ_ring(cx, cy, r, width):
    """A pixel-perfect circle ring mask (x, y normalised; r and width in width units)."""
    rys = W / H
    outer = ellipse_mask(cx, cy, r + width / 2, (r + width / 2) * rys)
    inner = ellipse_mask(cx, cy, max(0.0001, r - width / 2), max(0.0001, r - width / 2) * rys)
    return ImageChops.subtract(outer, inner)


def _crescent(img, cx, cy, r, lit, edge, dark, shift=(0.52, -0.30), alpha=1.0):
    """A lit crescent moon: disc of `lit`/`edge` (gradient) with an offset dark disc carved out of it."""
    rys = W / H
    m = ellipse_mask(cx, cy, r, r * rys)
    img = fill_shape(img, m, edge, lit, None, 0.9, alpha)
    m2 = ellipse_mask(cx + r * shift[0], cy + r * shift[1] * rys, r * 1.03, r * 1.03 * rys)
    return fill_shape(img, m2, dark, dark, None, 0.0, alpha)


def circ_ring(img, cx, cy, r, width, c1, c2=None, alpha=1.0, arc=None, blur=0.0):
    """Like ring(), but a true pixel circle (x and y normalised; r and width in width units). PIL arc angles:
    0 = right, 90 = bottom, 180 = left, 270 = top."""
    m = Image.new("L", (SW, SH), 0)
    d = ImageDraw.Draw(m)
    rys = W / H
    box = [(cx - r) * SW, (cy - r * rys) * SH, (cx + r) * SW, (cy + r * rys) * SH]
    start, end = (arc if arc else (0, 360))
    d.arc(box, start, end, fill=255, width=max(1, int(width * SW)))
    if blur > 0:
        m = m.filter(ImageFilter.GaussianBlur(blur * SW))
    if alpha < 1.0:
        m = m.point(lambda v: int(v * alpha))
    return fill_shape(img, m, c1, c2 or c1)


def _limb_planet(img, cx, cy, r, rim, atmo, dark, light_angle=0.8, rim_arc=(150, 330), rim_width=0.013):
    """Huge planet limb (a pixel-perfect circle, centre possibly off-screen), lit from the top rim: dark gradient
    body, bright atmosphere arc and soft glow."""
    rys = W / H
    # soft atmosphere halo around the whole limb
    img = glow(img, cx, cy, r * 1.18, r * 1.18 * rys, atmo, 0.55, 2.6)
    m = ellipse_mask(cx, cy, r, r * rys)
    img = fill_shape(img, m, rim, dark, None, light_angle, 1.0)
    # atmosphere arc on the lit rim (soft underneath, crisp on top)
    img = circ_ring(img, cx, cy, r, rim_width * 2.6, atmo, rim, 0.55, rim_arc, 0.012)
    img = circ_ring(img, cx, cy, r, rim_width * 0.9, rim, rim, 0.95, rim_arc, 0.0015)
    return img


def _comet(img, x0, y0, x1, y1, color, width=0.006, alpha=0.9):
    """A shooting star / comet: a fading tail from (x0, y0) to a bright head at (x1, y1)."""
    pts = [(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t) for t in np.linspace(0, 1, 24)]
    for i in range(len(pts) - 1):
        k = (i + 1) / (len(pts) - 1)
        img = line(img, pts[i:i + 2], width * (0.15 + 0.85 * k), color, alpha * k * 0.62)
    img = glow(img, x1, y1, 0.022, 0.022, color, alpha, 2.2)
    return sparkles(img, [(x1, y1, 0.016, 0.0)], color, alpha)


def _to_image(arr):
    return Image.fromarray(np.clip(arr * 255.0, 0, 255).astype(np.uint8), "RGB")


def space_movies():
    """Movies tab: an orbital view - icy blue / cyan nebula, dense stars, a crescent moon and a glowing planet limb
    rising from the top right (seen mostly through the frosted glass)."""
    rng = np.random.default_rng(1101)
    arr = _space_base("#01030c", "#050b20", "#020510")
    # nebula clouds: cool blues, cyan and a violet wash
    _add_nebula(arr, rng, 0.16, 0.08, 0.42, 0.24, (36, 110, 235), 0.55, angle=-0.35)
    _add_nebula(arr, rng, 0.26, 0.16, 0.30, 0.20, (40, 190, 235), 0.34, angle=0.25)
    _add_nebula(arr, rng, 0.82, 0.22, 0.40, 0.30, (70, 80, 220), 0.50, angle=0.4)
    _add_nebula(arr, rng, 0.06, 0.86, 0.36, 0.26, (30, 90, 190), 0.42, angle=0.2)
    _add_nebula(arr, rng, 0.94, 0.92, 0.36, 0.26, (40, 150, 210), 0.38, angle=-0.3)
    _add_nebula(arr, rng, 0.50, 0.48, 0.50, 0.34, (78, 56, 200), 0.34, angle=0.15)
    _add_nebula(arr, rng, 0.50, 0.52, 0.34, 0.24, (95, 150, 255), 0.26, angle=-0.2)
    # stars everywhere; a denser "milky" band across the top
    _add_stars(arr, rng, 2400, 0.85, 1.05)
    _add_stars(arr, rng, 650, 0.78, 1.05, lambda x, y: abs((y - 0.06) - 0.10 * (x - 0.5)) < 0.085)
    _add_stars(arr, rng, 150, 1.0, 2.0)
    img = _to_image(arr)
    # soft cosmic haze highlights
    img = glow(img, 0.62, 0.12, 0.16, 0.10, (120, 190, 255), 0.5, 2.6)
    img = glow(img, 0.14, 0.10, 0.12, 0.08, (90, 170, 255), 0.45, 2.8)
    # the planet limb rising from the top right corner (rim arcs across the top strip)
    img = _limb_planet(img, 1.06, 1.36, 0.72, (96, 172, 246), (50, 120, 255), (4, 10, 30), 0.55, (178, 292), 0.016)
    # thin secondary rim line for a glassy atmosphere
    img = circ_ring(img, 1.06, 1.36, 0.706, 0.003, (215, 240, 255), None, 0.55, (186, 270), 0.004)
    # crescent moon
    img = _crescent(img, 0.585, 0.062, 0.046, (236, 244, 255), (255, 255, 255), (7, 12, 34), (0.52, -0.30))
    img = glow(img, 0.57, 0.085, 0.07, 0.07, (150, 200, 255), 0.35, 2.6)
    # shooting star in the open top strip
    img = _comet(img, 0.36, 0.020, 0.455, 0.098, (225, 240, 255), 0.0055, 0.9)
    # bright hero stars with 4-point flares
    img = sparkles(img, [(0.75, 0.048, 0.011, 0.2), (0.47, 0.032, 0.008, 0.5), (0.69, 0.128, 0.007, 0.1),
                         (0.935, 0.075, 0.009, 0.35), (0.335, 0.118, 0.007, 0.4), (0.985, 0.30, 0.008, 0.2),
                         (0.018, 0.44, 0.008, 0.3), (0.035, 0.80, 0.009, 0.1), (0.96, 0.82, 0.008, 0.5)], (236, 245, 255), 0.9)
    return finish(img, 0.5, rgb("#01030a"))


def space_shows():
    """Shows tab: a violet / magenta / teal nebula, dense stars, a bright star cluster, a ringed planet in the top
    strip and a violet planet limb at the bottom left."""
    rng = np.random.default_rng(2202)
    arr = _space_base("#050310", "#110a2b", "#050312")
    _add_nebula(arr, rng, 0.28, 0.10, 0.42, 0.26, (190, 70, 230), 0.50, angle=0.35)
    _add_nebula(arr, rng, 0.66, 0.12, 0.36, 0.24, (40, 190, 210), 0.38, angle=-0.3)
    _add_nebula(arr, rng, 0.88, 0.34, 0.36, 0.28, (230, 70, 160), 0.42, angle=0.2)
    _add_nebula(arr, rng, 0.10, 0.70, 0.36, 0.30, (80, 90, 230), 0.44, angle=-0.25)
    _add_nebula(arr, rng, 0.86, 0.86, 0.38, 0.28, (150, 70, 220), 0.42, angle=0.35)
    _add_nebula(arr, rng, 0.50, 0.50, 0.52, 0.36, (110, 60, 210), 0.34, angle=0.1)
    _add_nebula(arr, rng, 0.55, 0.46, 0.34, 0.24, (210, 80, 180), 0.24, angle=-0.15)
    _add_stars(arr, rng, 2400, 0.85, 1.05)
    _add_stars(arr, rng, 650, 0.78, 1.05, lambda x, y: abs((y - 0.07) - 0.12 * (0.5 - x)) < 0.09)
    _add_stars(arr, rng, 150, 1.0, 2.0)
    img = _to_image(arr)
    img = glow(img, 0.34, 0.11, 0.16, 0.10, (255, 150, 240), 0.55, 2.6)
    img = glow(img, 0.72, 0.14, 0.15, 0.09, (120, 230, 255), 0.45, 2.7)
    # ringed planet in the top strip, centre-left of the open space
    pcx, pcy, pr = 0.585, 0.050, 0.050
    # planet's glow and body
    img = glow(img, pcx, pcy, 0.085, 0.085, (190, 120, 255), 0.55, 2.5)
    # back half of the rings: a tilted ellipse ring drawn with a thin ribbon-like polygon via polygon masks
    for rr, ww, a1 in ((pr * 1.62, pr * 0.100, 0.55), (pr * 1.42, pr * 0.070, 0.42)):
        m_out = ellipse_mask(pcx, pcy, rr + ww / 2, (rr + ww / 2) * 0.30, rot=-0.38)
        m_in = ellipse_mask(pcx, pcy, rr - ww / 2, (rr - ww / 2) * 0.30, rot=-0.38)
        ringm = ImageChops.subtract(m_out, m_in)
        # the far (upper) half first; the near half is redrawn over the planet afterwards
        half = Image.new("L", (SW, SH), 0)
        ImageDraw.Draw(half).rectangle([0, 0, SW, int(pcy * SH)], fill=255)
        far = ImageChops.multiply(ringm, half)
        img = fill_shape(img, far, (236, 214, 255), (170, 130, 255), None, 0.0, a1)
    # body: pale lavender to deep violet, lit from the upper left
    body = ellipse_mask(pcx, pcy, pr, pr * W / H)
    img = fill_shape(img, body, (244, 228, 255), (86, 46, 170), (20, 10, 52), 1.15, 1.0)
    # faint bands
    for k, yy in enumerate((-0.30, -0.05, 0.22)):
        band = ImageChops.multiply(body, Image.new("L", (SW, SH), 0))
        bm = ellipse_mask(pcx, pcy + pr * W / H * yy, pr * 1.02, pr * W / H * 0.11, rot=-0.10)
        band = ImageChops.multiply(body, bm)
        img = fill_shape(img, band, (255, 240, 255), (210, 180, 255), None, 0.0, 0.22)
    # near half of the rings over the planet
    for rr, ww, a1 in ((pr * 1.62, pr * 0.100, 0.78), (pr * 1.42, pr * 0.070, 0.58)):
        m_out = ellipse_mask(pcx, pcy, rr + ww / 2, (rr + ww / 2) * 0.30, rot=-0.38)
        m_in = ellipse_mask(pcx, pcy, rr - ww / 2, (rr - ww / 2) * 0.30, rot=-0.38)
        ringm = ImageChops.subtract(m_out, m_in)
        half = Image.new("L", (SW, SH), 0)
        ImageDraw.Draw(half).rectangle([0, int(pcy * SH), SW, SH], fill=255)
        near = ImageChops.multiply(ringm, half)
        img = fill_shape(img, near, (255, 236, 255), (200, 160, 255), None, 0.0, a1)
    # planet limb bottom left
    img = _limb_planet(img, -0.06, 1.38, 0.70, (150, 96, 236), (140, 70, 255), (10, 5, 32), -0.6, (246, 356), 0.016)
    img = circ_ring(img, -0.06, 1.38, 0.686, 0.003, (240, 210, 255), None, 0.55, (250, 344), 0.004)
    # bright star cluster sparkles
    img = glow(img, 0.46, 0.045, 0.08, 0.06, (255, 210, 255), 0.55, 2.4)
    img = sparkles(img, [(0.46, 0.045, 0.013, 0.2), (0.43, 0.078, 0.008, 0.5), (0.50, 0.082, 0.009, 0.1),
                         (0.39, 0.040, 0.007, 0.3), (0.76, 0.050, 0.011, 0.4), (0.885, 0.092, 0.008, 0.15),
                         (0.30, 0.130, 0.007, 0.5), (0.985, 0.24, 0.008, 0.25), (0.016, 0.48, 0.008, 0.1),
                         (0.965, 0.78, 0.009, 0.4), (0.03, 0.88, 0.008, 0.2)], (255, 240, 255), 0.9)
    img = _comet(img, 0.27, 0.022, 0.345, 0.088, (255, 235, 255), 0.005, 0.85)
    return finish(img, 0.5, rgb("#04020c"))


def space_search():
    """Search tab: a cosmic magnifying glass in the open top strip - a gold-rimmed glass lens full of magnified stars
    and a tiny constellation it has just found, its handle sliding behind the frosted slab, over a teal / indigo
    nebula with warm amber light and a teal planet limb rising from the bottom right."""
    rng = np.random.default_rng(3303)
    rys = W / H
    lcx, lcy, lr = 0.60, 0.108, 0.056
    arr = _space_base("#02090f", "#06131f", "#020910")
    # teal / deep-sea nebulae with a warm amber wash on the right that frames the golden lens
    _add_nebula(arr, rng, 0.14, 0.10, 0.40, 0.26, (30, 170, 190), 0.52, angle=-0.3)
    _add_nebula(arr, rng, 0.86, 0.16, 0.36, 0.26, (230, 150, 55), 0.36, angle=0.25)
    _add_nebula(arr, rng, 0.18, 0.62, 0.40, 0.30, (28, 110, 205), 0.44, angle=0.2)
    _add_nebula(arr, rng, 0.84, 0.64, 0.38, 0.30, (24, 160, 150), 0.44, angle=-0.25)
    _add_nebula(arr, rng, 0.50, 0.46, 0.54, 0.36, (40, 66, 170), 0.34, angle=0.1)
    _add_nebula(arr, rng, 0.58, 0.20, 0.30, 0.20, (240, 175, 80), 0.24, angle=-0.15)
    _add_nebula(arr, rng, 0.32, 0.30, 0.30, 0.20, (40, 190, 200), 0.28, angle=0.35)
    # stars everywhere, plus a brighter, denser cluster inside the lens (what the magnifying glass is looking at)
    _add_stars(arr, rng, 2200, 0.80, 1.0)
    _add_stars(arr, rng, 120, 0.95, 1.9, lambda x, y: ((x - lcx) / lr) ** 2 + ((y - lcy) / (lr * rys)) ** 2 < 0.92)
    _add_stars(arr, rng, 150, 1.0, 2.0)
    img = _to_image(arr)
    img = glow(img, 0.60, 0.12, 0.15, 0.10, (255, 200, 120), 0.46, 2.6)
    img = glow(img, 0.13, 0.12, 0.12, 0.08, (110, 225, 235), 0.42, 2.8)
    img = glow(img, lcx, lcy, lr * 1.05, lr * 1.05 * rys, (255, 214, 130), 0.50, 2.2)
    img = glow(img, lcx, lcy, lr * 0.66, lr * 0.66 * rys, (140, 230, 240), 0.34, 2.4)
    # a tiny constellation inside the lens, found by the search: thin gold lines between bright aqua / white stars
    cpts = [(lcx - 0.020, lcy - 0.010), (lcx + 0.004, lcy - 0.024), (lcx + 0.022, lcy + 0.002),
            (lcx - 0.004, lcy + 0.025)]
    cxy = [(x, y) for x, y in cpts]
    for i in range(len(cxy) - 1):
        img = line(img, [cxy[i], cxy[i + 1]], 0.0030, (255, 230, 170), 0.55)
    img = sparkles(img, [(x, y, 0.012 if i == 1 else 0.009, 0.18 * i) for i, (x, y) in enumerate(cxy)],
                   (255, 246, 220), 0.95)
    # magnified stars scattered inside the glass
    srng = np.random.default_rng(3313)
    mpts = []
    for i in range(13):
        ang = srng.uniform(0, math.tau)
        rad = lr * 0.80 * math.sqrt(srng.uniform(0.02, 1.0))
        x = lcx + rad * math.cos(ang)
        y = lcy + rad * math.sin(ang) * rys
        if any(abs(x - cx) < 0.010 and abs(y - cy) < 0.018 for cx, cy in cxy):
            continue
        mpts.append((x, y, srng.uniform(0.0035, 0.0080), srng.uniform(0, 0.6)))
    img = sparkles(img, mpts, (200, 240, 255), 0.75)
    # golden magnifying-glass rim (soft halo, warm outer ring, bright core, cool inner bevel)
    img = circ_ring(img, lcx, lcy, lr, 0.018, (255, 190, 90), None, 0.30, None, 0.012)
    img = circ_ring(img, lcx, lcy, lr, 0.0085, (255, 214, 130), (255, 176, 70), 0.96)
    img = circ_ring(img, lcx, lcy, lr, 0.0030, (255, 248, 220), None, 0.80, (200, 340))
    img = circ_ring(img, lcx, lcy, lr - 0.010, 0.0026, (120, 230, 235), None, 0.55, (20, 190))
    # the handle: from the lens edge down-right at 45 degrees, sliding behind the frosted slab
    dx, dy = 0.7071, 0.7071
    off = lr * 0.94
    p0 = (lcx + off * dx, lcy + off * dy * rys)
    p1 = (lcx + (lr * 2.05) * dx, lcy + (lr * 2.05) * dy * rys)
    img = ribbon(img, [p0, p1], 0.034, (255, 200, 110), (190, 116, 42), 0.20, 0.014)
    img = ribbon(img, [p0, p1], 0.026, (255, 214, 130), (214, 138, 52), 0.96)
    img = ribbon(img, [(p0[0] + 0.004, p0[1] + 0.003), (p1[0] - 0.006, p1[1] - 0.005)], 0.009,
                 (255, 248, 218), (255, 226, 160), 0.80)
    # a thin scanning arc around the lens, like a radar sweep: two faint concentric arcs
    img = circ_ring(img, lcx, lcy, lr * 1.34, 0.0032, (130, 225, 235), None, 0.34, (150, 250), 0.003)
    img = circ_ring(img, lcx, lcy, lr * 1.46, 0.0022, (255, 222, 150), None, 0.26, (20, 95), 0.002)
    # teal planet limb rising from the bottom right, with a bright aqua atmosphere
    img = _limb_planet(img, 1.05, 1.39, 0.70, (110, 225, 220), (46, 180, 190), (3, 14, 24), 0.55, (178, 292), 0.016)
    img = circ_ring(img, 1.05, 1.39, 0.686, 0.003, (220, 255, 250), None, 0.55, (186, 270), 0.004)
    # hero stars and a shooting star in the open strip
    img = sparkles(img, [(0.35, 0.050, 0.008, 0.2), (0.44, 0.130, 0.007, 0.5), (0.75, 0.040, 0.009, 0.1),
                         (0.86, 0.085, 0.007, 0.35), (0.815, 0.150, 0.008, 0.4), (0.95, 0.24, 0.007, 0.2),
                         (0.018, 0.44, 0.008, 0.3), (0.965, 0.82, 0.008, 0.5), (0.035, 0.80, 0.009, 0.1)],
                    (230, 245, 255), 0.9)
    img = _comet(img, 0.28, 0.020, 0.355, 0.090, (255, 238, 200), 0.005, 0.85)
    return finish(img, 0.5, rgb("#020910"))


def with_veils(img, strength=1.0):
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
    alpha = np.maximum(top, bot)[:, None, None] * strength
    col = np.array([0.0, 5.0, 6.0], np.float32)[None, None, :]
    arr[:, :, :3] = arr[:, :, :3] * (1 - alpha) + col * alpha
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGB")


def main():
    os.makedirs(OUT, exist_ok=True)
    only = set(sys.argv[1:])
    arts = (("twitch", twitch, 1.0), ("play", play, 1.0), ("ytmusic", ytmusic, 1.0), ("youtube", youtube, 1.0),
            ("lampa", lampa, 1.0), ("space_movies", space_movies, 0.42), ("space_shows", space_shows, 0.42),
            ("space_search", space_search, 0.42))
    for key, fn, veil in arts:
        if only and key not in only:
            continue
        img = with_veils(fn(), veil)
        path = os.path.join(OUT, key + ".jpg")
        img.save(path, "JPEG", quality=95, subsampling=0, optimize=True)
        # Frosted glass copy for the panels in front of the wallpaper: a real Gaussian blur of the full 1920×1080
        # artwork (radius 32 px), kept at 960×540 for the frosted glass fill to sample. No pixelation: it is blur.
        glass = img.filter(ImageFilter.GaussianBlur(radius=32)).resize((960, 540), Image.LANCZOS)
        gpath = os.path.join(OUT, key + "_glass.jpg")
        glass.save(gpath, "JPEG", quality=92, subsampling=0, optimize=True)
        print("%-12s %4d KB  (glass blur %3d KB)" % (key, os.path.getsize(path) // 1024, os.path.getsize(gpath) // 1024))


if __name__ == "__main__":
    main()
