"""Builds the styled 16:9 shelf icon tiles for the five apps from their real icons.

Sources: artwork/app_icons/<key>.png — the apps' own launcher icons lifted from the installed APKs on the TV
(Twitch, Google Play, YouTube Music, YouTube, Lampa). They are placed on a branded, softly glossy rounded tile
(768x432; the home screen rounds the corners itself). The coloured or white square backgrounds of some icons are
keyed out from the edges, so the real icon sits straight on the tile. No icons are drawn from scratch geometry.
Output: src/app/assets/icons/<key>.png.
"""
import os
from collections import deque

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

W, H = 768, 432
ROOT = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(ROOT, "artwork", "app_icons")
OUT = os.path.join(ROOT, "src", "app", "assets", "icons")


def rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3))


def gradient(c1, c2, c3=None, angle=0.6):
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    u = (xx / (W - 1)) * np.cos(angle) + (yy / (H - 1)) * np.sin(angle)
    u = (u - u.min()) / max(1e-6, u.max() - u.min())
    c1, c2 = np.array(rgb(c1) if isinstance(c1, str) else c1, float), np.array(rgb(c2) if isinstance(c2, str) else c2, float)
    if c3 is None:
        col = c1[None, None, :] + (c2 - c1)[None, None, :] * u[:, :, None]
    else:
        c3 = np.array(rgb(c3) if isinstance(c3, str) else c3, float)
        a = np.clip(u * 2, 0, 1)[:, :, None]
        b = np.clip(u * 2 - 1, 0, 1)[:, :, None]
        col = (c1 * (1 - a) + c2 * a) * (1 - b) + c3 * b
    return Image.fromarray(col.astype(np.uint8), "RGB").convert("RGBA")


def glow(img, cx, cy, rx, ry, color, strength=0.5):
    arr = np.asarray(img).astype(np.float32) / 255.0
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    dx = (xx - cx * W) / (rx * W)
    dy = (yy - cy * H) / (ry * H)
    f = np.exp(-2.2 * (dx * dx + dy * dy)) * strength
    c = np.array(rgb(color) if isinstance(color, str) else color, np.float32) / 255.0
    arr[:, :, :3] = 1 - (1 - arr[:, :, :3]) * (1 - c[None, None, :] * f[:, :, None])
    return Image.fromarray((np.clip(arr, 0, 1) * 255).astype(np.uint8), "RGBA")


def key_out(img, kind):
    """Makes the icon's own background transparent (flood fill from the border), keeping enclosed light details."""
    if kind is None:
        return img
    im = img.convert("RGBA")
    a = np.array(im)
    h, w = a.shape[:2]
    rgbv = a[:, :, :3].astype(np.int16)

    def is_bg(x, y):
        r, g, b = rgbv[y, x]
        if kind == "white":
            return r > 232 and g > 232 and b > 232
        if kind == "purple":
            d = (int(r) - 145) ** 2 + (int(g) - 71) ** 2 + (int(b) - 255) ** 2
            return d < 62 ** 2
        return False

    seen = np.zeros((h, w), bool)
    q = deque()
    for x in range(w):
        for y in (0, h - 1):
            if not seen[y, x] and is_bg(x, y):
                seen[y, x] = True
                q.append((x, y))
    for y in range(h):
        for x in (0, w - 1):
            if not seen[y, x] and is_bg(x, y):
                seen[y, x] = True
                q.append((x, y))
    while q:
        x, y = q.popleft()
        for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if 0 <= nx < w and 0 <= ny < h and not seen[ny, nx] and is_bg(nx, ny):
                seen[ny, nx] = True
                q.append((nx, ny))
    a[seen, 3] = 0
    # Soften the fringe: pixels touching the keyed background take their alpha from how far they are from it.
    edge = np.zeros((h, w), bool)
    for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
        sh = np.roll(np.roll(seen, dy, 0), dx, 1)
        edge |= sh & ~seen
    for y, x in zip(*np.where(edge)):
        r, g, b = (int(v) for v in rgbv[y, x])
        if kind == "white":
            m = min(r, g, b)
            if m > 190:
                a[y, x, 3] = int(a[y, x, 3] * max(0, (245 - m) / 55.0))
        elif kind == "purple":
            d = ((r - 145) ** 2 + (g - 71) ** 2 + (b - 255) ** 2) ** 0.5
            if d < 120:
                a[y, x, 3] = int(a[y, x, 3] * max(0, min(1, (d - 30) / 85.0)))
    return Image.fromarray(a, "RGBA")


def trim(img):
    return img.crop(img.getchannel("A").point(lambda v: 255 if v > 12 else 0).getbbox())


def fit(img, max_w, max_h):
    w, h = img.size
    s = min(max_w / w, max_h / h)
    return img.resize((max(1, round(w * s)), max(1, round(h * s))), Image.LANCZOS)


def place(tile, icon, cx, cy, max_w, max_h, shadow=0.45):
    icon = fit(icon, max_w, max_h)
    x = round(cx - icon.width / 2)
    y = round(cy - icon.height / 2)
    if shadow > 0:
        sh = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        col = Image.new("RGBA", icon.size, (0, 0, 0, int(255 * shadow)))
        sh.paste(col, (x, y + 10), icon.getchannel("A"))
        sh = sh.filter(ImageFilter.GaussianBlur(10))
        tile = Image.alpha_composite(tile, sh)
    layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    layer.paste(icon, (x, y), icon)
    return Image.alpha_composite(tile, layer)


def finish(tile, gloss=38, rim=(255, 255, 255, 70), noise=2.0):
    arr = np.asarray(tile).astype(np.float32)
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    # soft top gloss and a darker bottom edge
    g = np.clip(1 - yy / (H * 0.52), 0, 1) ** 1.6 * (gloss / 255.0)
    arr[:, :, :3] = arr[:, :, :3] * (1 - g[:, :, None]) + 255.0 * g[:, :, None]
    b = np.clip((yy / H - 0.72) / 0.28, 0, 1) * 0.10
    arr[:, :, :3] *= (1 - b[:, :, None])
    rng = np.random.default_rng(11)
    arr[:, :, :3] += rng.normal(0, noise, (H, W, 1)).astype(np.float32)
    out = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGBA")
    # inner rim following the tile's rounded corners
    ov = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(ov)
    d.rounded_rectangle([3, 3, W - 4, H - 4], radius=72, outline=rim, width=3)
    out = Image.alpha_composite(out, ov)
    return out.convert("RGB")


def tile_twitch():
    t = gradient("#9a5bff", "#8646ff", "#5d22d6", 0.7)
    t = glow(t, 0.5, 0.45, 0.42, 0.55, "#b98cff", 0.45)
    icon = trim(key_out(Image.open(os.path.join(SRC, "twitch.png")), "purple"))
    t = place(t, icon, W / 2, H / 2 - 2, 330, 270, 0.5)
    return finish(t)


def tile_play():
    t = gradient("#ffffff", "#f2fff7", "#d9f9e6", 0.55)
    t = glow(t, 0.5, 0.5, 0.38, 0.55, "#b8f5d0", 0.35)
    icon = trim(Image.open(os.path.join(SRC, "play.png")).convert("RGBA"))
    t = place(t, icon, W / 2 - 2, H / 2, 280, 250, 0.35)
    return finish(t, gloss=24, rim=(0, 0, 0, 26))


def tile_ytmusic():
    # Pinker tile: a soft rose gradient behind the official red disc-and-play mark.
    t = gradient("#fff8fb", "#ffd8e6", "#ff9dbc", 0.55)
    t = glow(t, 0.5, 0.46, 0.40, 0.56, "#ffe3ee", 0.55)
    icon = trim(key_out(Image.open(os.path.join(SRC, "ytmusic.png")), "white"))
    t = place(t, icon, W / 2, H / 2, 300, 300, 0.3)
    return finish(t, gloss=24, rim=(120, 20, 50, 40))


def yt_white_mark():
    """The official YouTube play mark as a crisp white shape with the triangle cut out (the tile's red shows through).

    The proportions are the ones of the app's 240 px launcher icon (a 140x98 rounded body, the play triangle from
    0.403 to 0.647 of its width and 0.299 to 0.701 of its height), drawn at 4x and filtered down, so the TV shows
    clean curves instead of the stair-steps of the small raster icon.
    """
    s = 4
    w0, h0 = 140, 98
    mask = Image.new("L", (w0 * s, h0 * s), 0)
    d = ImageDraw.Draw(mask)
    d.rounded_rectangle([0, 0, w0 * s - 1, h0 * s - 1], radius=int(0.285 * h0 * s), fill=255)
    d.polygon([(0.403 * w0 * s, 0.299 * h0 * s), (0.647 * w0 * s, 0.5 * h0 * s), (0.403 * w0 * s, 0.701 * h0 * s)], fill=0)
    arr = np.zeros((h0 * s, w0 * s, 4), np.uint8)
    arr[:, :, :3] = 255
    arr[:, :, 3] = np.asarray(mask)
    return trim(Image.fromarray(arr, "RGBA"))


def tile_youtube():
    # Like Twitch: the brand colour fills the whole tile (red), with the white YouTube play mark on it.
    t = gradient("#ff3a3a", "#ee1c1f", "#c80c12", 0.65)
    t = glow(t, 0.5, 0.42, 0.40, 0.55, "#ff8f8f", 0.38)
    icon = yt_white_mark()
    t = place(t, icon, W / 2, H / 2, 440, 280, 0.35)
    return finish(t, gloss=30, rim=(255, 255, 255, 55))


def tile_lampa():
    # Grey background (black Lampa disc with white rings on a mid-grey gradient).
    t = gradient("#9c9ca6", "#7a7a85", "#4c4c56", 0.6)
    t = glow(t, 0.32, 0.22, 0.5, 0.6, "#dcdce4", 0.34)
    icon = trim(Image.open(os.path.join(SRC, "lampa.png")).convert("RGBA"))
    t = place(t, icon, W / 2, H / 2, 330, 330, 0.4)
    return finish(t, gloss=22, rim=(20, 20, 26, 50))


def main():
    os.makedirs(OUT, exist_ok=True)
    for key, fn in (("twitch", tile_twitch), ("play", tile_play), ("ytmusic", tile_ytmusic),
                    ("youtube", tile_youtube), ("lampa", tile_lampa)):
        im = fn()
        path = os.path.join(OUT, key + ".png")
        im.save(path, "PNG", optimize=True)
        print("%-8s %4d KB" % (key, os.path.getsize(path) // 1024))


if __name__ == "__main__":
    main()
