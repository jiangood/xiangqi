"""Validate the exact recognition pipeline that will be ported to Kotlin."""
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

man = json.load(open(os.path.join(ASSETS, "templates.json"), encoding="utf-8"))
CODES = sorted(man["codes"].keys())
# flatten to (code, name, canonical 64x64 central-disc-normalised template)
TPLS = []
for code in CODES:
    for n in man["codes"][code]:
        t = cv2.imdecode(np.fromfile(os.path.join(ASSETS, n + ".png"), dtype=np.uint8),
                         cv2.IMREAD_COLOR)
        TPLS.append((code, n, cv2.resize(t, (64, 64), interpolation=cv2.INTER_AREA)))
print("codes: %d  templates: %d" % (len(CODES), len(TPLS)))

MASK = np.zeros((64, 64), np.float32)
cv2.circle(MASK, (32, 32), int(64 * 0.34), 1.0, -1)
MASK = np.repeat(cv2.GaussianBlur(MASK, (0, 0), 2.0)[:, :, None], 3, 2)
W = float(MASK.sum())

P = 96


def classify(patch):
    """patch: 96x96 BGR.  Returns (code, bestScore, runnerUpCodeScore)."""
    a = cv2.resize(patch, (64, 64), interpolation=cv2.INTER_AREA).astype(np.float32)
    ma = (a * MASK).sum() / W
    ac = a - ma
    norm_a = np.sqrt((MASK * ac * ac).sum()) + 1e-6
    best, bcode, per = -2.0, None, {}
    for code, _n, t in TPLS:
        b = t.astype(np.float32)
        mb = (b * MASK).sum() / W
        bc = b - mb
        s = float((MASK * ac * bc).sum() / (norm_a * (np.sqrt((MASK * bc * bc).sum()) + 1e-6)))
        per[code] = s if code not in per else max(per[code], s)
        if s > best:
            best, bcode = s, code
    second = max(v for k, v in per.items() if k != bcode)
    return bcode, best, second


def centre(f, r):
    return int(round(XP * f + XF)), int(round(YP * r + YR))


def cell_img(canvas, f, r):
    cx, cy = centre(f, r); h = P // 2
    p = canvas[max(0, cy - h):cy + h, max(0, cx - h):cx + h]
    if p.shape[0] != P or p.shape[1] != P:
        p = cv2.copyMakeBorder(p, 0, P - p.shape[0], 0, P - p.shape[1], cv2.BORDER_REPLICATE)
    return p


BLACK_BACK = "b_ju b_ma b_xiang b_shi b_jiang b_shi b_xiang b_ma b_ju".split()
RED_BACK = "r_ju r_ma r_xiang r_shi r_jiang r_shi r_xiang r_ma r_ju".split()
START = [[None] * 9 for _ in range(10)]
for f, c in enumerate(BLACK_BACK): START[0][f] = c
for f in (1, 7): START[2][f] = "b_pao"
for f in (0, 2, 4, 6, 8): START[3][f] = "b_zu"
for f in (0, 2, 4, 6, 8): START[6][f] = "r_bing"
for f in (1, 7): START[7][f] = "r_pao"
for f, c in enumerate(RED_BACK): START[9][f] = c

print("\n=== presence separation (start position) ===")
occ_s, occ_m, emp_s, emp_m = [], [], [], []
for r in range(10):
    for f in range(9):
        code, s, sec = classify(cell_img(img, f, r))
        (occ_s if START[r][f] else emp_s).append(s)
        (occ_m if START[r][f] else emp_m).append(s - sec)
print("occupied n=%d  score min %.3f mean %.3f | margin min %.3f"
      % (len(occ_s), min(occ_s), np.mean(occ_s), min(occ_m)))
print("empty    n=%d  score max %.3f mean %.3f" % (len(emp_s), max(emp_s), np.mean(emp_s)))
THRESH = 0.62
print("threshold %.2f -> margin occupied %.3f / empty %.3f"
      % (THRESH, min(occ_s) - THRESH, THRESH - max(emp_s)))


# ------------------------------------------------------------- augmentations
def aug_ring(c, col, th=7):
    o = c.copy(); cv2.circle(o, (P // 2, P // 2), int(P * 0.44), col, th); return o


def aug_gain(c, g, b=0.0):
    return np.clip(c.astype(np.float32) * g + b, 0, 255).astype(np.uint8)


def aug_noise(c, s):
    return np.clip(c.astype(np.float32) + np.random.normal(0, s, c.shape), 0, 255).astype(np.uint8)


def aug_jpeg(c, q):
    ok, buf = cv2.imencode(".jpg", c, [cv2.IMWRITE_JPEG_QUALITY, q])
    return cv2.imdecode(buf, cv2.IMREAD_COLOR)


np.random.seed(3)
CASES = {
    "clean": lambda c: c,
    "sel-ring": lambda c: aug_ring(c, (60, 200, 90), 7),
    "sel-ring-thick": lambda c: aug_ring(c, (200, 130, 40), 11),
    "gain+30%": lambda c: aug_gain(c, 1.30),
    "gain-30%": lambda c: aug_gain(c, 0.70),
    "noise s8": lambda c: aug_noise(c, 8),
    "jpeg q45": lambda c: aug_jpeg(c, 45),
    "ring+gain-15%+noise+jpeg55": lambda c: aug_jpeg(
        aug_noise(aug_gain(aug_ring(c, (60, 200, 90), 7), 0.85), 6), 55),
}
print("\n=== robustness (32 pieces, presence threshold %.2f) ===" % THRESH)
print("%-38s %-8s %-9s %-8s %s" % ("case", "acc", "minScore", "minMargin", "errors"))
for cname, fn in CASES.items():
    ok = 0; mins = []; mars = []; errs = []
    for r in range(10):
        for f in range(9):
            if not START[r][f]: continue
            c = fn(cell_img(img, f, r))
            code, s, sec = classify(c)
            mins.append(s); mars.append(s - sec)
            if s > THRESH and code == START[r][f]: ok += 1
            else: errs.append("r%df%d %s!=%.2f" % (r, f, code, s))
    print("%-38s %2d/32    %-9.3f %-8.3f %s"
          % (cname, ok, min(mins), min(mars), ",".join(errs[:3])))


# ---------------------------------------------- random-position round trip
TPLFULL = {}
for _n in [x for c in CODES for x in man["codes"][c]] + ["empty_%d" % i for i in range(8)]:
    TPLFULL[_n] = cv2.imdecode(np.fromfile(os.path.join(ASSETS, _n + ".png"), dtype=np.uint8),
                               cv2.IMREAD_COLOR)
EMPTY_POOL = [TPLFULL["empty_%d" % i] for i in range(8)]
random.seed(23)
POOL = (["b_ju"] * 2 + ["b_ma"] * 2 + ["b_xiang"] * 2 + ["b_shi"] * 2 + ["b_jiang"] +
        ["b_pao"] * 2 + ["b_zu"] * 5 + ["r_ju"] * 2 + ["r_ma"] * 2 + ["r_xiang"] * 2 +
        ["r_shi"] * 2 + ["r_jiang"] + ["r_pao"] * 2 + ["r_bing"] * 5)
print("\n=== random-position round trip (composited clean boards) ===")
tot_ok = tot_p = 0; fails = []
for trial in range(50):
    n = random.choice([2, 6, 12, 20, 28, 32])
    squares = [(f, r) for r in range(10) for f in range(9)]
    random.shuffle(squares)
    pieces = POOL[:]; random.shuffle(pieces)
    pos = {sq: p for sq, p in zip(squares[:n], pieces[:n])}
    canvas = img.copy()
    for r in range(10):
        for f in range(9):
            t = TPLFULL[random.choice(man["codes"][pos[(f, r)]])] if (f, r) in pos \
                else random.choice(EMPTY_POOL)
            cx, cy = centre(f, r); hh = P // 2
            x0, y0 = max(0, cx - hh), max(0, cy - hh)
            x1, y1 = min(W, cx + hh), min(H, cy + hh)
            reg = canvas[y0:y1, x0:x1]
            patch = t[:reg.shape[0], :reg.shape[1]]
            ph, pw = patch.shape[:2]
            m = np.zeros((ph, pw, 1), np.float32)
            cv2.circle(m, (pw // 2, ph // 2), int(pw * 0.46), 1.0, -1)
            reg[:] = (reg * (1 - m) + patch * m).astype(np.uint8)
    if trial % 5 == 0:
        f, r = random.choice(list(pos)); cx, cy = centre(f, r)
        cv2.circle(canvas, (cx, cy), int(P * 0.44), (60, 200, 90), 7)
    got = {}
    for r in range(10):
        for f in range(9):
            code, s, sec = classify(cell_img(canvas, f, r))
            if s > THRESH: got[(f, r)] = code
    okp = sum(1 for k, v in pos.items() if got.get(k) == v)
    extra = [k for k in got if k not in pos]
    tot_ok += okp; tot_p += len(pos)
    if okp != len(pos) or extra:
        fails.append((trial, okp, len(pos), extra[:3],
                      [(k, got.get(k), v) for k, v in pos.items() if got.get(k) != v][:3]))
print("trials=50  pieces=%d  correct=%d (%.2f%%)  failing trials=%d"
      % (tot_p, tot_ok, 100.0 * tot_ok / tot_p, len(fails)))
for f_ in fails[:6]: print("   trial %d: %d/%d falsePos=%s wrong=%s" % f_)
