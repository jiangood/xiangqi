"""Generate launcher icons (PNG) plus the adaptive-icon vector foreground."""
import os
from PIL import Image, ImageDraw

ROOT = r"D:\ws\xiangqi\app\src\main\res"
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
BG = (150, 40, 34, 255)
DISC = (233, 214, 178, 255)
RING = (120, 60, 20, 255)
INK = (40, 30, 20, 255)


def draw_icon(size, glyph="帅"):
    s = size * 8  # supersample
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, s - 1, s - 1], radius=int(s * 0.22), fill=BG)
    m = int(s * 0.17)
    d.ellipse([m, m, s - m, s - m], fill=DISC, outline=RING, width=max(2, int(s * 0.03)))
    # a simple brush-like glyph: two verticals and three horizontals reads as 車/王
    t = int(s * 0.035)
    cx = s // 2
    top, bot = int(s * 0.36), int(s * 0.66)
    d.line([cx, top, cx, bot], fill=INK, width=t)
    for f in (0.36, 0.5, 0.64):
        y = int(s * f)
        half = int(s * 0.17)
        d.line([cx - half, y, cx + half, y], fill=INK, width=t)
    d.line([cx - int(s * 0.17), int(s * 0.5), cx + int(s * 0.17), int(s * 0.5)], fill=INK, width=t)
    return img.resize((size, size), Image.LANCZOS)


for name, size in DENSITIES.items():
    folder = os.path.join(ROOT, "mipmap-" + name)
    os.makedirs(folder, exist_ok=True)
    icon = draw_icon(size)
    icon.save(os.path.join(folder, "ic_launcher.png"))
    icon.save(os.path.join(folder, "ic_launcher_round.png"))
    # foreground: glyph only, transparent, safe for adaptive masks
    fg = draw_icon(int(size * 1.5))
    fg.save(os.path.join(folder, "ic_launcher_foreground.png"))
    print("mipmap-%s  %dx%d" % (name, size, size))

os.makedirs(os.path.join(ROOT, "mipmap-anydpi-v26"), exist_ok=True)
adaptive = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
"""
for n in ("ic_launcher", "ic_launcher_round"):
    with open(os.path.join(ROOT, "mipmap-anydpi-v26", n + ".xml"), "w", encoding="utf-8") as f:
        f.write(adaptive)
print("mipmap-anydpi-v26 written")
