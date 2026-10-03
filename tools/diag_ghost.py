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
CROP = 96


def centre(f, r):
    return int(round(XP * f + XF)), int(round(YP * r + YR))


def crop(f, r, size=CROP, sub=0.0):
    cx, cy = centre(f, r)
    cx = int(round(cx + sub * XP))
    h = size // 2
    x0, y0 = max(0, cx - h), max(0, cy - h)
    x1, y1 = min(img.shape[1], cx + h), min(img.shape[0], cy + h)
    o = img[y0:y1, x0:x1].copy()
    if o.shape[0] != size or o.shape[1] != size:
        o = cv2.copyMakeBorder(o, 0, size - o.shape[0], 0, size - o.shape[1],
                               cv2.BORDER_REPLICATE)
    return o


# where are the black rooks, and how different are they?
a = crop(0, 0)
b = crop(8, 0)
d = cv2.absdiff(a, b)
print("rook f0 vs f8  meanAbsDiff=%.2f  maxDiff=%d" % (d.mean(), d.max()))
print("black vs red brightness:")
print("  b_ju (0,0) mean BGR:", a.reshape(-1, 3).mean(0).round(1))
print("  r_ju (0,9) mean BGR:", crop(0, 9).reshape(-1, 3).mean(0).round(1))

# side-by-side + difference visualisation
vis = np.hstack([a, b, cv2.resize(d, (96, 96)) * 3])
cv2.imwrite(os.path.join(OUT, "diag_rook.png"), vis)

# sub-pixel: sweep the crop offset to find best alignment between the two rooks
best, bo = -1, None
for dx in np.arange(-4, 4.01, 0.25):
    c = crop(8, 0, sub=dx)
    s = cv2.matchTemplate(a.astype(np.float32), c.astype(np.float32),
                          cv2.TM_CCOEFF_NORMED)
    v = float(s.max())
    if v > best:
        best, bo = v, dx
print("best alignment shift for rook f8: dx=%.2f  ncc=%.4f" % (bo, best))

# also check the 5 pawns
pw = [crop(f, 3) for f in (0, 2, 4, 6, 8)]
print("\nblack pawn pairwise meanAbsDiff vs f4:")
p4 = pw[2]
for i, p in enumerate(pw):
    print("   pawn file %d: %.2f" % ([0, 2, 4, 6, 8][i], cv2.absdiff(p, p4).mean()))
cv2.imwrite(os.path.join(OUT, "diag_pawns.png"),
            np.hstack([cv2.resize(p, (96, 96)) for p in pw]))

# Are the black pieces semi-transparent? compare inner-disc colour to the wood rim
cy, cx = 48, 48
print("\nblack rook inner disc mean:", a[38:58, 38:58].reshape(-1, 3).mean(0).round(1))
print("black rook outer ring mean:", a[8:16, 40:56].reshape(-1, 3).mean(0).round(1))
print("red rook   inner disc mean:", crop(0, 9)[38:58, 38:58].reshape(-1, 3).mean(0).round(1))
