import cv2
import numpy as np
import json
import os
import random

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "开局.jpg")
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets", "templates")
img = cv2.imdecode(np.fromfile(SRC, dtype=np.uint8), cv2.IMREAD_COLOR)
H, W = img.shape[:2]
geom = json.load(open(os.path.join(HERE, "out", "geometry.json"), encoding="utf-8"))
XP, XF, YP, YR = geom["xPerFile"], geom["xAtFile0"], geom["yPerRank"], geom["yAtRank0"]
NAMES = ["b_ju", "b_ma", "b_xiang", "b_shi", "b_jiang", "b_pao", "b_zu",
         "r_ju", "r_ma", "r_xiang", "r_shi", "r_jiang", "r_pao", "r_bing"]
TPL = {n: cv2.imdecode(np.fromfile(os.path.join(ASSETS, n + ".png"), dtype=np.uint8),
                       cv2.IMREAD_COLOR) for n in NAMES}
EMPTY = cv2.imdecode(np.fromfile(os.path.join(ASSETS, "empty.png"), dtype=np.uint8),
                     cv2.IMREAD_COLOR)
P = 96

BLACK_BACK = "b_ju b_ma b_xiang b_shi b_jiang b_shi b_xiang b_ma b_ju".split()
RED_BACK = "r_ju r_ma r_xiang r_shi r_shi r_xiang r_ma r_ju".split()
RED_BACK = "r_ju r_ma r_xiang r_shi r_jiang r_shi r_xiang r_ma r_ju".split()
truth = [[None] * 9 for _ in range(10)]
for f, n in enumerate(BLACK_BACK): truth[0][f] = n
for f in (1, 7): truth[2][f] = "b_pao"
for f in (0, 2, 4, 6, 8): truth[3][f] = "b_zu"
for f in (0, 2, 4, 6, 8): truth[6][f] = "r_bing"
for f in (1, 7): truth[7][f] = "r_pao"
for f, n in enumerate(RED_BACK): truth[9][f] = n


def cell(f, r):
    cx = int(round(XP * f + XF)); cy = int(round(YP * r + YR)); h = P // 2
    return img[max(0, cy - h):cy + h, max(0, cx - h):cx + h].copy()


# ---------- central-disc mask (ignores the rim, so selection glows do not matter)
CENTER_MASK = np.zeros((P, P), np.uint8)
cv2.circle(CENTER_MASK, (P // 2, P // 2), int(P * 0.34), 255, -1)
RIM_MASK = np.zeros((P, P), np.uint8)
cv2.circle(RIM_MASK, (P // 2, P // 2), int(P * 0.47), 255, -1)
cv2.circle(RIM_MASK, (P // 2, P // 2), int(P * 0.34), 0, -1)


def ncc_masked(a, b, m):
    a = a.astype(np.float32); b = b.astype(np.float32)
    m = np.repeat(m.astype(np.float32)[:, :, None], 3, 2) if m.ndim == 2 else m.astype(np.float32)
    s = m.sum()
    ma = (a * m).sum() / s; mb = (b * m).sum() / s
    return float((m * (a - ma) * (b - mb)).sum() /
                 (np.sqrt((m * (a - ma) ** 2).sum() * (m * (b - mb) ** 2).sum()) + 1e-6))


def classify_full(c, use_mask=None):
    best, bn = -2.0, None
    for n in NAMES:
        s = (ncc_masked(c, TPL[n], use_mask) if use_mask is not None
             else float(cv2.matchTemplate(c, TPL[n], cv2.TM_CCOEFF_NORMED)[0, 0]))
        if s > best: best, bn = s, n
    return bn, best


# ---------------------------------------------------------- augmentations
def aug_ring(c, color, thick=7):
    o = c.copy()
    cv2.circle(o, (P // 2, P // 2), int(P * 0.44), color, thick)
    return o


def aug_bright(c, g, b):
    return np.clip(c.astype(np.float32) * g + b, 0, 255).astype(np.uint8)


def aug_noise(c, s):
    n = np.random.normal(0, s, c.shape)
    return np.clip(c.astype(np.float32) + n, 0, 255).astype(np.uint8)


def aug_jpeg(c, q):
    ok, buf = cv2.imencode(".jpg", c, [cv2.IMWRITE_JPEG_QUALITY, q])
    return cv2.imdecode(buf, cv2.IMREAD_COLOR)


random.seed(7); np.random.seed(7)

CASES = {
    "clean": lambda c: c,
    "sel-ring-blue": lambda c: aug_ring(c, (200, 120, 40), 7),
    "sel-ring-green": lambda c: aug_ring(c, (60, 200, 90), 7),
    "sel-ring-gold": lambda c: aug_ring(c, (40, 190, 235), 7),
    "bright+25%": lambda c: aug_bright(c, 1.25, 0),
    "bright-25%": lambda c: aug_bright(c, 0.75, 0),
    "noise sigma6": lambda c: aug_noise(c, 6),
    "jpeg q60": lambda c: aug_jpeg(c, 60),
    "jpeg q40": lambda c: aug_jpeg(c, 40),
    "ring+jpeg50": lambda c: aug_jpeg(aug_ring(c, (60, 200, 90), 7), 50),
    "ring+dark+noise": lambda c: aug_noise(aug_bright(aug_ring(c, (200, 120, 40), 7), 0.85, -8), 5),
}

for mask_name, msk in (("full 96x96 NCC", None), ("central-disc mask", CENTER_MASK)):
    print("\n===== %s =====" % mask_name)
    print("%-18s %-9s %-9s %-9s %s" % ("case", "acc", "minPiece", "minMargin", "detail"))
    for cname, fn in CASES.items():
        ok = tot = 0
        mins = []
        margins = []
        wrong = []
        for r in range(10):
            for f in range(9):
                if truth[r][f] is None: continue
                c = fn(cell(f, r))
                n, s = classify_full(c, msk)
                tot += 1; mins.append(s)
                # margin vs the runner-up of the correct class
                second = -2.0
                for m in NAMES:
                    if m == n: continue
                    v = (ncc_masked(c, TPL[m], msk) if msk is not None
                         else float(cv2.matchTemplate(c, TPL[m], cv2.TM_CCOEFF_NORMED)[0, 0]))
                    if v > second: second = v
                margins.append(s - second)
                if n == truth[r][f]: ok += 1
                else: wrong.append("r%df%d %s!=%s(%.2f)" % (r, f, n, truth[r][f], s))
        print("%-18s %2d/%-6d %-9.3f %-9.3f %s"
              % (cname, ok, tot, min(mins), min(margins), ",".join(wrong[:3])))
