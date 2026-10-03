import cv2
import numpy as np
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "开局.jpg")
OUT = os.path.join(HERE, "out")
img = cv2.imdecode(np.fromfile(SRC, dtype=np.uint8), cv2.IMREAD_COLOR)
geom = json.load(open(os.path.join(OUT, "geometry.json"), encoding="utf-8"))
XP, XF, YP, YR = geom["xPerFile"], geom["xAtFile0"], geom["yPerRank"], geom["yAtRank0"]
CROP, CANON = 96, 64


def crop(f, r, size=CROP):
    cx = int(round(XP * f + XF)); cy = int(round(YP * r + YR))
    h = size // 2
    o = img[max(0, cy - h):cy + h, max(0, cx - h):cx + h].copy()
    if o.shape[0] != size or o.shape[1] != size:
        o = cv2.copyMakeBorder(o, 0, size - o.shape[0], 0, size - o.shape[1],
                               cv2.BORDER_REPLICATE)
    return o


def canon(c):
    return cv2.resize(c, (CANON, CANON), interpolation=cv2.INTER_AREA)


def hp(c, sigma=9.0):
    """High-pass: remove smooth illumination so only ink strokes + disc rim remain."""
    f = c.astype(np.float32)
    lo = cv2.GaussianBlur(f, (0, 0), sigma)
    return f - lo


mask = np.zeros((CANON, CANON), np.float32)
cv2.circle(mask, (CANON // 2, CANON // 2), int(CANON * 0.47), 1.0, -1)
MASK = np.repeat(cv2.GaussianBlur(mask, (0, 0), 2.5)[:, :, None], 3, 2)
W = float(MASK.sum())


def ncc(a, b):
    ma = (a * MASK).sum() / W; mb = (b * MASK).sum() / W
    return float((MASK * (a - ma) * (b - mb)).sum() /
                 (np.sqrt((MASK * (a - ma) ** 2).sum() * (MASK * (b - mb) ** 2).sum()) + 1e-6))


pw = {f: canon(crop(f, 3)) for f in (0, 2, 4, 6, 8)}
print("black pawns, RAW colour NCC vs file4:")
for f, c in pw.items():
    print("   file %d: %.4f" % (f, ncc(c, pw[4])))
print("black pawns, HIGH-PASS NCC vs file4:")
hppw = {f: hp(c) for f, c in pw.items()}
for f, c in hppw.items():
    print("   file %d: %.4f" % (f, ncc(c, hppw[4])))

rk = {f: canon(crop(f, 0)) for f in (0, 8)}
print("\nblack rooks RAW: %.4f   HIGH-PASS: %.4f"
      % (ncc(rk[0], rk[8]), ncc(hp(rk[0]), hp(rk[8]))))

# how much illumination variation is there across the board?
print("\nbackground luminance at empty intersections (patch mean of B,G,R):")
for r in (1, 4, 5, 8):
    vals = []
    for f in range(9):
        c = crop(f, r)[20:30, 20:30]
        vals.append(c.reshape(-1, 3).mean(0))
    v = np.array(vals)
    print("  rank %d: %s" % (r, np.round(v.mean(1), 0)))
