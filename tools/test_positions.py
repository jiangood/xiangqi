import cv2
import numpy as np
import json
import os
import random

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "开局.jpg")
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets", "templates")
OUT = os.path.join(HERE, "out")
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
CANON = 64
MASK96 = np.zeros((P, P), np.uint8)
cv2.circle(MASK96, (P // 2, P // 2), int(P * 0.34), 255, -1)
MASK64 = cv2.resize(MASK96, (CANON, CANON), interpolation=cv2.INTER_AREA)
M64 = np.repeat(MASK64.astype(np.float32)[:, :, None], 3, 2)
W64 = float(M64.sum())
# central-disc templates at canonical size
CT = {n: cv2.resize(TPL[n], (CANON, CANON), interpolation=cv2.INTER_AREA) for n in NAMES}


def c64(patch):
    return cv2.resize(patch, (CANON, CANON), interpolation=cv2.INTER_AREA)


def score64(a, b):
    a = a.astype(np.float32); b = b.astype(np.float32)
    ma = (a * M64).sum() / W64; mb = (b * M64).sum() / W64
    return float((M64 * (a - ma) * (b - mb)).sum() /
                 (np.sqrt((M64 * (a - ma) ** 2).sum() * (M64 * (b - mb) ** 2).sum()) + 1e-6))


def classify(patch):
    a = c64(patch)
    best, bn, second = -2.0, None, -2.0
    for n in NAMES:
        s = score64(a, CT[n])
        if s > best:
            second = best; best, bn = s, n
        elif s > second:
            second = s
    return bn, best, second


def centre(f, r):
    return int(round(XP * f + XF)), int(round(YP * r + YR))


def cell_img(f, r):
    cx, cy = centre(f, r); h = P // 2
    return img[max(0, cy - h):cy + h, max(0, cx - h):cx + h].copy()


BLACK_BACK = "b_ju b_ma b_xiang b_shi b_jiang b_shi b_xiang b_ma b_ju".split()
RED_BACK = "r_ju r_ma r_xiang r_shi r_jiang r_shi r_xiang r_ma r_ju".split()
truth = [[None] * 9 for _ in range(10)]
for f, n in enumerate(BLACK_BACK): truth[0][f] = n
for f in (1, 7): truth[2][f] = "b_pao"
for f in (0, 2, 4, 6, 8): truth[3][f] = "b_zu"
for f in (0, 2, 4, 6, 8): truth[6][f] = "r_bing"
for f in (1, 7): truth[7][f] = "r_pao"
for f, n in enumerate(RED_BACK): truth[9][f] = n

# ---------------------------------------------- presence score separation
print("=== central-disc best score, true start position ===")
occ = [classify(cell_img(f, r))[1] for r in range(10) for f in range(9) if truth[r][f]]
emp = [classify(cell_img(f, r))[1] for r in range(10) for f in range(9) if not truth[r][f]]
print("occupied: min %.3f  p5 %.3f  mean %.3f" % (min(occ), np.percentile(occ, 5), np.mean(occ)))
print("empty   : max %.3f  p95 %.3f mean %.3f" % (max(emp), np.percentile(emp, 95), np.mean(emp)))
print("=> clean threshold, e.g. 0.55 (margin %.3f / %.3f)"
      % (min(occ) - 0.55, 0.55 - max(emp)))

# ---------------------------------------------- random position round-trip
random.seed(11)


def rand_position(npieces):
    squares = [(f, r) for r in range(10) for f in range(9)]
    random.shuffle(squares)
    pos = {}
    pieces = (["b_ju"] * 2 + ["b_ma"] * 2 + ["b_xiang"] * 2 + ["b_shi"] * 2 + ["b_jiang"] +
              ["b_pao"] * 2 + ["b_zu"] * 5 + ["r_ju"] * 2 + ["r_ma"] * 2 + ["r_xiang"] * 2 +
              ["r_shi"] * 2 + ["r_jiang"] + ["r_pao"] * 2 + ["r_bing"] * 5)
    random.shuffle(pieces)
    for (f, r), p in zip(squares[:npieces], pieces[:npieces]):
        pos[(f, r)] = p
    return pos


def composite(pos):
    """Paste pieces onto a clean board: every cell without a piece gets the empty
    template, so leftover pieces from the source screenshot cannot leak in."""
    canvas = img.copy()
    for r in range(10):
        for f in range(9):
            p = pos.get((f, r))
            t = TPL[p] if p else EMPTY
            cx, cy = centre(f, r)
            h = P // 2
            x0, y0 = max(0, cx - h), max(0, cy - h)
            x1, y1 = min(W, cx + h), min(H, cy + h)
            region = canvas[y0:y1, x0:x1]
            patch = t[:region.shape[0], :region.shape[1]]
            ph, pw = patch.shape[:2]
            mask = np.ones((ph, pw, 1), np.float32)
            cv2.circle(mask, (pw // 2, ph // 2), int(pw * 0.46), 1.0, -1)
            region[:] = (region * (1 - mask) + patch * mask).astype(np.uint8)
    return canvas


def read_position(canvas, thresh=0.55):
    got = {}
    for r in range(10):
        for f in range(9):
            cx, cy = centre(f, r); h = P // 2
            patch = canvas[max(0, cy - h):cy + h, max(0, cx - h):cx + h]
            if patch.shape[0] != P or patch.shape[1] != P:
                patch = cv2.copyMakeBorder(patch, 0, P - patch.shape[0], 0, P - patch.shape[1],
                                          cv2.BORDER_REPLICATE)
            n, s, sec = classify(patch)
            if s > thresh:
                got[(f, r)] = (n, s)
    return got


print("\n=== random-position round trip (composited boards) ===")
tot_ok = tot_pieces = trials = 0
worst = []
for trial in range(40):
    npieces = random.choice([4, 8, 16, 24, 32])
    pos = rand_position(npieces)
    cv = composite(pos)
    if trial % 7 == 0:   # simulate a selected piece glowing
        f, r = random.choice(list(pos))
        cx, cy = centre(f, r)
        cv2.circle(cv, (cx, cy), int(P * 0.44), (60, 200, 90), 7)
    got = read_position(cv)
    exp = {k: v for k, v in pos.items()}
    okp = sum(1 for k, v in exp.items() if got.get(k, (None,))[0] == v)
    extra = [k for k in got if k not in exp]
    tot_ok += okp; tot_pieces += len(exp); trials += 1
    if okp != len(exp) or extra:
        worst.append((trial, okp, len(exp), extra[:4],
                      [(k, got[k][0], v) for k, v in exp.items() if got.get(k, (None,))[0] != v][:3]))
print("positions=%d  pieces=%d  correct=%d (%.2f%%)"
      % (trials, tot_pieces, tot_ok, 100.0 * tot_ok / tot_pieces))
print("failures:", len(worst))
for w in worst[:8]:
    print("   trial %d: %d/%d correct, falsePos=%s, wrong=%s" % w)
