"""Generate offline demo posters for fp-app.

Deterministic: same seed -> same bytes. Output goes to
crates/fp-app/assets/covers/cover{1..8}.jpg (900x1350, quality 88).
"""

from __future__ import annotations

import math
import random
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "crates" / "fp-app" / "assets" / "covers"

W, H = 900, 1350
BOLD = r"C:\Windows\Fonts\msyhbd.ttc"
REG = r"C:\Windows\Fonts\msyh.ttc"
LATIN_BOLD = r"C:\Windows\Fonts\segoeuib.ttf"
LATIN = r"C:\Windows\Fonts\segoeui.ttf"

# (bg_top, bg_bottom, accent, kicker, lines, motif)
POSTERS = [
    ("#140904", "#4a1c07", "#ff8a3d", "逆袭",
     ["从外卖员", "到首富"], "sun"),
    ("#04100c", "#0e3b2c", "#5eead4", "重生",
     ["都市", "医仙"], "rings"),
    ("#170610", "#4c1026", "#fb7185", "闪婚",
     ["总裁", "宠上天"], "beam"),
    ("#0f0d06", "#3d3212", "#f5c451", "寒门",
     ["状元"], "grid"),
    ("#0b0718", "#2b1550", "#a78bfa", "离婚后",
     ["惊艳", "全球"], "arcs"),
    ("#050b14", "#122c4a", "#60a5fa", "龙王",
     ["归来"], "peaks"),
    ("#04110f", "#0c3a36", "#2dd4bf", "我的",
     ["替身", "新娘"], "bands"),
    ("#120703", "#3f1f0c", "#f97316", "无双",
     ["战神"], "slash"),
]


def hex_rgb(value: str) -> tuple[int, int, int]:
    value = value.lstrip("#")
    return tuple(int(value[i : i + 2], 16) for i in (0, 2, 4))


def lerp(a: tuple[int, int, int], b: tuple[int, int, int], t: float):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


def vertical_gradient(top: str, bottom: str) -> Image.Image:
    a, b = hex_rgb(top), hex_rgb(bottom)
    img = Image.new("RGB", (1, H))
    px = img.load()
    for y in range(H):
        # ease so the upper third stays deep
        t = (y / (H - 1)) ** 0.85
        px[0, y] = lerp(a, b, t)
    return img.resize((W, H), Image.BILINEAR)


def add_glow(img: Image.Image, center, radius, color, alpha):
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    steps = 24
    r, g, b = color
    for i in range(steps, 0, -1):
        t = i / steps
        rr = int(radius * t)
        a = int(alpha * (1.0 - t) ** 1.6)
        d.ellipse(
            [center[0] - rr, center[1] - rr, center[0] + rr, center[1] + rr],
            fill=(r, g, b, a),
        )
    layer = layer.filter(ImageFilter.GaussianBlur(36))
    return Image.alpha_composite(img.convert("RGBA"), layer)


def draw_motif(d: ImageDraw.ImageDraw, kind: str, accent, rng: random.Random):
    r, g, b = accent
    a = 26
    if kind == "sun":
        cx, cy, rad = 640, 470, 300
        d.ellipse([cx - rad, cy - rad, cx + rad, cy + rad], outline=(r, g, b, 46), width=3)
        d.ellipse([cx - rad * 0.66, cy - rad * 0.66, cx + rad * 0.66, cy + rad * 0.66],
                  outline=(r, g, b, 30), width=2)
        d.ellipse([cx - 8, cy - 8, cx + 8, cy + 8], fill=(r, g, b, 120))
    elif kind == "rings":
        cx, cy = 455, 560
        for i in range(9):
            rad = 90 + i * 46
            d.ellipse([cx - rad, cy - rad, cx + rad, cy + rad],
                      outline=(r, g, b, max(10, a - i * 2)), width=2)
    elif kind == "beam":
        for i in range(5):
            x = 120 + i * 170
            d.polygon([(x, 0), (x + 46, 0), (x - 90, 1000), (x - 136, 1000)],
                      fill=(r, g, b, 10))
    elif kind == "grid":
        for y in range(0, 1000, 46):
            for x in range(0, W, 46):
                fade = 1.0 - y / 1100
                d.ellipse([x - 2, y - 2, x + 2, y + 2],
                          fill=(r, g, b, max(0, int(42 * fade))))
    elif kind == "arcs":
        for i in range(7):
            pad = 60 + i * 58
            d.arc([-pad * 2, 150 - pad, W + pad * 2, H - 500 + pad],
                  200, 340, fill=(r, g, b, max(12, 52 - i * 5)), width=3)
    elif kind == "peaks":
        rng.seed(6)
        pts = [(-50, 980)]
        x = -50
        while x < W + 80:
            x += rng.randint(70, 150)
            pts.append((x, rng.randint(700, 950)))
        pts += [(W + 80, 980), (W + 80, 1100), (-50, 1100)]
        d.polygon(pts, fill=(r, g, b, 34))
        pts2 = [(x, y + 90) for x, y in pts]
        d.polygon(pts2, fill=(r, g, b, 20))
    elif kind == "bands":
        for i in range(3):
            y = 380 + i * 150
            d.polygon([(0, y), (W, y - 120), (W, y - 80), (0, y + 40)],
                      fill=(r, g, b, 22))
    elif kind == "slash":
        d.polygon([(0, 900), (W, 360), (W, 470), (0, 1010)], fill=(r, g, b, 24))
        d.polygon([(0, 980), (W, 440), (W, 458), (0, 998)], fill=(r, g, b, 46))


def spaced(d: ImageDraw.ImageDraw, xy, text, font, fill, gap=6):
    x, y = xy
    for ch in text:
        d.text((x, y), ch, font=font, fill=fill)
        x += d.textlength(ch, font=font) + gap


def fit_font(path, size, max_width, text, draw):
    while size > 20:
        f = ImageFont.truetype(path, size)
        if draw.textlength(text, font=f) <= max_width:
            return f
        size -= 2
    return ImageFont.truetype(path, 20)


def build(index: int, spec) -> Image.Image:
    bg_top, bg_bottom, accent_hex, kicker, lines, motif = spec
    accent = hex_rgb(accent_hex)
    rng = random.Random(index * 977)
    img = vertical_gradient(bg_top, bg_bottom)
    img = add_glow(img, (690, 430), 520, accent, 60)
    img = add_glow(img, (140, 1080), 380, accent, 32)

    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    draw_motif(d, motif, accent, rng)

    # faint oversized index numeral, top right
    num_font = ImageFont.truetype(LATIN_BOLD, 250)
    d.text((W - 240, 40), f"{index:02d}", font=num_font, fill=(255, 255, 255, 16))

    # top brand
    brand = ImageFont.truetype(LATIN_BOLD, 26)
    small = ImageFont.truetype(REG, 24)
    spaced(d, (70, 78), "FREE PLAYER", brand, (255, 255, 255, 168), gap=4)
    d.text((70, 116), "短剧甄选 · 离线演示", font=small, fill=(255, 255, 255, 96))

    # bottom scrim for legibility
    scrim = Image.new("RGBA", img.size, (0, 0, 0, 0))
    sd = ImageDraw.Draw(scrim)
    for y in range(640, H):
        t = (y - 640) / (H - 640)
        sd.line([(0, y), (W, y)], fill=(0, 0, 0, int(180 * t ** 1.5)))
    layer = Image.alpha_composite(layer, scrim)
    d = ImageDraw.Draw(layer)

    # kicker (accent) + title, laid out from the bottom so meta never collides
    kicker_font = ImageFont.truetype(BOLD, 46)
    title_size = 108 if len(lines) == 1 else 96
    fonts = [fit_font(BOLD, title_size, W - 200, line, d) for line in lines]
    block = sum(font.size + 14 for font in fonts)
    title_top = H - 230 - block
    kicker_y = title_top - 76
    d.text((72, kicker_y), kicker, font=kicker_font, fill=(*accent, 255))
    y = title_top
    for line, font in zip(lines, fonts):
        d.text((68, y), line, font=font, fill=(255, 255, 255, 246),
               stroke_width=1, stroke_fill=(0, 0, 0, 60))
        y += font.size + 14

    # meta
    meta = ImageFont.truetype(REG, 30)
    d.text((74, H - 170), "全 3 集   ·   2026   ·   FreePlayer Originals",
           font=meta, fill=(255, 255, 255, 128))
    d.line([(72, H - 120), (W - 72, H - 120)], fill=(255, 255, 255, 46), width=1)
    d.text((72, H - 96), "FREE PLAYER", font=ImageFont.truetype(LATIN_BOLD, 22),
           fill=(*accent, 200))

    img = Image.alpha_composite(img.convert("RGBA"), layer)

    # grain + vignette
    noise = Image.effect_noise((W, H), 14).convert("L").point(lambda v: int(v * 0.10))
    grain = Image.merge("RGBA", (noise, noise, noise, Image.new("L", (W, H), 26)))
    img = Image.alpha_composite(img, grain)

    # gentle edge vignette (keep the middle clear)
    mask = Image.new("L", (W, H), 255)
    md = ImageDraw.Draw(mask)
    md.ellipse([-W * 0.25, -H * 0.2, W * 1.25, H * 1.2], fill=0)
    mask = mask.filter(ImageFilter.GaussianBlur(180))
    dark = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    dark.putalpha(mask.point(lambda v: int(v * 0.55)))
    img = Image.alpha_composite(img, dark)
    return img.convert("RGB")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for i, spec in enumerate(POSTERS, start=1):
        poster = build(i, spec)
        path = OUT / f"cover{i}.jpg"
        poster.save(path, quality=88, optimize=True)
        print(f"{path.name}: {poster.size[0]}x{poster.size[1]} {path.stat().st_size//1024} KB")


if __name__ == "__main__":
    main()
