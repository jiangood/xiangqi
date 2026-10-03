import cv2
import numpy as np
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "开局.jpg")
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets", "templates")
OUT = os.path.join(HERE, "out")

img = cv2.imdecode(np.fromfile(SRC, dtype=np.uint8), cv2.IMREAD_COLOR)
H, W = img.shape[:2]

REF_W, REF_H = 1080.0, 2362.0
FRAC = dict(x0=70.5 / REF_W, xp=117.29 / REF_W, y0=657.87 / REF_H, yp=113.525 / REF_H)
NAMES = ["b_ju", "b_ma", "b_xiang", "b_shi", "b_jiang", "b_pao", "b_zu",
         "r_ju", "r_ma", "r_xiang", "r_shi", "r_jiang", "r_pao", "r_bing"]
PIECE_PX = 96          # template size in *source* pixels
SEARCH = 1.34          # local search window = cell * SEARCH


def load(n):
    return cv2.imdecode(np.fromfile(os.path.join(ASSETS, n + ".png"), dtype=np.uint8),
                        cv2.IMREAD_COLOR)


TPL = {n: load(n) for n in NAMES}
EMPTY = load("empty")


def predict_grid(im):
    h, w = im.shape[:2]
    return (FRAC["x0"] * w, FRAC["xp"] * w, FRAC["y0"] * h, FRAC["yp"] * h)


def cell_search(grid, f, r):
    cx = grid[0] + grid[1] * f
    cy = grid[2] + grid[3] * r
    sw = int(round(PIECE_PX * SEARCH))
    sh = int(round(PIECE_PX * SEARCH * (grid[3] / grid[1])))
    x0 = int(round(cx - sw / 2)); y0 = int(round(cy - sh / 2))
    return (x0, y0, x0 + sw, y0 + sh), (cx, cy)


def scan(grid):
    """One pass: for every cell, locally match all templates and record the best hit."""
    res = [[None] * 9 for _ in range(10)]
    for r in range(10):
        for f in range(9):
            (x0, y0, x1, y1), (cx, cy) = cell_search(grid, f, r)
            x0c, y0c = max(0, x0), max(0, y0)
            x1c, y1c = min(W, x1), min(H, y1)
            win = img[y0c:y1c, x0c:x1c]
            best, bname, bx, by = -1.0, None, 0, 0
            for n in NAMES:
                s = cv2.matchTemplate(win, TPL[n], cv2.TM_CCOEFF_NORMED)
                _, mx, _, mloc = cv2.minMaxLoc(s)
                if mx > best:
                    best, bname, bx, by = mx, n, mloc[0], mloc[1]
            es = cv2.matchTemplate(win, EMPTY, cv2.TM_CCOEFF_NORMED)
            _, emx, _, emloc = cv2.minMaxLoc(es)
            px = x0c + bx + PIECE_PX / 2.0
            py = y0c + by + PIECE_PX / 2.0
            ex = x0c + emloc[0] + PIECE_PX / 2.0
            ey = y0c + emloc[1] + PIECE_PX / 2.0
            occupied = best > emx
            res[r][f] = dict(name=bname if occupied else None, score=float(best),
                             empty=float(emx), px=px, py=py, ex=ex, ey=ey,
                             offx=px - cx, offy=py - cy)
    return res


def refit(res, grid):
    pts = []
    for r in range(10):
        for f in range(9):
            c = res[r][f]
            if c["name"] and c["score"] > 0.75:
                pts.append((f, r, c["px"], c["py"]))
    if len(pts) < 10:
        return grid, 0
    A = np.array([[1.0, p[1]] for p in pts]); yv = np.array([p[3] for p in pts])
    sy, *_ = np.linalg.lstsq(A, yv, rcond=None)
    A2 = np.array([[1.0, p[0]] for p in pts]); xv = np.array([p[2] for p in pts])
    sx, *_ = np.linalg.lstsq(A2, xv, rcond=None)
    return (float(sx[0]), float(sx[1]), float(sy[0]), float(sy[1])), len(pts)


grid = predict_grid(img)
print("predicted grid:", tuple(round(v, 2) for v in grid))
res = scan(grid)
g2, n = refit(res, grid)
print("refit from %d anchors:" % n, tuple(round(v, 2) for v in g2))
if n:
    offs = [res[r][f] for r in range(10) for f in range(9) if res[r][f]["name"]]
    print("  local offsets dx: min %.1f max %.1f | dy: min %.1f max %.1f"
          % (min(o["offx"] for o in offs), max(o["offx"] for o in offs),
             min(o["offy"] for o in offs), max(o["offy"] for o in offs)))
    res = scan(g2)
    g3, n2 = refit(res, g2)
    print("refit round2 from %d anchors:" % n2, tuple(round(v, 2) for v in g3))

# ---- ground truth
BLACK_BACK = "b_ju b_ma b_xiang b_shi b_jiang b_shi b_xiang b_ma b_ju".split()
RED_BACK = "r_ju r_ma r_xiang r_shi r_jiang r_shi r_xiang r_ma r_ju".split()
truth = [[None] * 9 for _ in range(10)]
for f, n in enumerate(BLACK_BACK): truth[0][f] = n
for f in (1, 7): truth[2][f] = "b_pao"
for f in (0, 2, 4, 6, 8): truth[3][f] = "b_zu"
for f in (0, 2, 4, 6, 8): truth[6][f] = "r_bing"
for f in (1, 7): truth[7][f] = "r_pao"
for f, n in enumerate(RED_BACK): truth[9][f] = n

ok = wrong = fp = fn = 0
print()
for r in range(10):
    cells = []
    for f in range(9):
        c = res[r][f]; t = truth[r][f]
        if t is None and c["name"] is None: cells.append("    .     ")
        elif t is not None and c["name"] == t: cells.append(" %-7s(%4.2f)" % (c["name"], c["score"])); ok += 1
        elif t is None: cells.append("!FP %-6s" % (c["name"] or "?")); fp += 1
        elif c["name"] is None: cells.append("!FN piece s=%.2f e=%.2f" % (c["score"], c["empty"])); fn += 1
        else: cells.append("!%s>%s" % (c["name"][:6], t[:6])); wrong += 1
    print("rank %d  %s" % (r, "|".join(cells)))
print("\ncorrect=%d wrong=%d falsePos=%d falseNeg=%d" % (ok, wrong, fp, fn))

sc = [res[r][f]["score"] for r in range(10) for f in range(9) if truth[r][f]]
es = [res[r][f]["empty"] for r in range(10) for f in range(9) if truth[r][f]]
xs = [res[r][f]["score"] for r in range(10) for f in range(9) if not truth[r][f]]
xe = [res[r][f]["empty"] for r in range(10) for f in range(9) if not truth[r][f]]
print("piece cells: best-piece score min %.3f mean %.3f | empty score max %.3f mean %.3f"
      % (min(sc), np.mean(sc), max(es), np.mean(es)))
print("empty cells: best-piece score max %.3f mean %.3f | empty score min %.3f mean %.3f"
      % (max(xs), np.mean(xs), min(xe), np.mean(xe)))
