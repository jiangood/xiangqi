import cv2
import numpy as np
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "开局.jpg")
OUT = os.path.join(HERE, "out")
os.makedirs(OUT, exist_ok=True)

img = cv2.imdecode(np.fromfile(SRC, dtype=np.uint8), cv2.IMREAD_COLOR)
H, W = img.shape[:2]


def cluster_1d(vals, tol):
    vals = np.sort(np.asarray(vals, dtype=float))
    groups, cur = [], [vals[0]]
    for v in vals[1:]:
        if v - cur[-1] <= tol:
            cur.append(v)
        else:
            groups.append(cur)
            cur = [v]
    groups.append(cur)
    return groups


gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
gray = cv2.medianBlur(gray, 5)
circles = cv2.HoughCircles(gray, cv2.HOUGH_GRADIENT, dp=1.4, minDist=40,
                           param1=120, param2=60, minRadius=36, maxRadius=52)
cs = np.round(circles[0]).astype(float)
m = ((cs[:, 0] > 30) & (cs[:, 0] < W - 30) &
     (cs[:, 1] > 500) & (cs[:, 1] < 1800) &
     (cs[:, 2] > 36) & (cs[:, 2] < 52))
cs = cs[m]
print("kept circles:", len(cs))

row_groups = cluster_1d(cs[:, 1], 20)
row_groups.sort(key=lambda g: float(np.mean(g)))
print("\nrow bands:")
for g in row_groups:
    print("   y=%.1f  n=%d" % (np.mean(g), len(g)))

ys = np.array([np.mean(g) for g in row_groups], dtype=float)
# Standard start position: back rank r0, cannons r2, pawns r3 | pawns r6, cannons r7, back r9
ranks = np.array([0.0, 2.0, 3.0, 6.0, 7.0, 9.0])
A = np.column_stack([np.ones(len(ranks)), ranks])
coef, *_ = np.linalg.lstsq(A, ys, rcond=None)
intercept, slope = float(coef[0]), float(coef[1])
resid = ys - (slope * ranks + intercept)
print("\ny = %.4f * rank + %.4f   (residuals %s)" % (slope, intercept, np.round(resid, 2)))

col_groups = cluster_1d(cs[:, 0], 20)
col_groups.sort(key=lambda g: float(np.mean(g)))
print("\ncol bands (%d):" % len(col_groups), np.round([np.mean(g) for g in col_groups], 1))
xs = np.array([np.mean(g) for g in col_groups], dtype=float)
files = np.arange(len(xs), dtype=float)
A2 = np.column_stack([np.ones(len(xs)), files])
coef2, *_ = np.linalg.lstsq(A2, xs, rcond=None)
xs_int, xs_slope = float(coef2[0]), float(coef2[1])
print("x = %.4f * file + %.4f   (residuals %s)" % (
    xs_slope, xs_int, np.round(xs - (xs_slope * files + xs_int), 2)))

geom = {
    "imageWidth": int(W), "imageHeight": int(H),
    "yPerRank": slope, "yAtRank0": intercept,
    "xPerFile": xs_slope, "xAtFile0": xs_int,
}
with open(os.path.join(OUT, "geometry.json"), "w", encoding="utf-8") as f:
    json.dump(geom, f, indent=2)

# ---- sanity check: sample the fitted grid ----
print("\nfitted intersection centres:")
for r in range(10):
    y = slope * r + intercept
    row = []
    for f in range(9):
        x = xs_slope * f + xs_int
        row.append("(%4.0f,%4.0f)" % (x, y))
    print("  rank %d: %s" % (r, " ".join(row)))

print("\npiece radius mean: %.1f" % cs[:, 2].mean())
