"""Extract *sharp* piece templates from 开局.jpg.

The board has a lighting gradient, so averaging crops taken from different squares
smears the character strokes.  Instead we keep every distinct sample as its own
template and let the classifier take the best match across the set.
"""
import cv2
import numpy as np
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "开局.jpg")
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets", "templates")
OUT = os.path.join(HERE, "out")
os.makedirs(ASSETS, exist_ok=True)
os.makedirs(OUT, exist_ok=True)

# clear old templates
for f in os.listdir(ASSETS):
    os.remove(os.path.join(ASSETS, f))

geom = json.load(open(os.path.join(OUT, "geometry.json"), encoding="utf-8"))
XP, XF, YP, YR = geom["xPerFile"], geom["xAtFile0"], geom["yPerRank"], geom["yAtRank0"]
img = cv2.imdecode(np.fromfile(SRC, dtype=np.uint8), cv2.IMREAD_COLOR)
CROP = 96


def crop_at(f, r, size=CROP):
    cx = int(round(XP * f + XF)); cy = int(round(YP * r + YR))
    h = size // 2
    o = img[max(0, cy - h):cy + h, max(0, cx - h):cx + h].copy()
    if o.shape[0] != size or o.shape[1] != size:
        o = cv2.copyMakeBorder(o, 0, size - o.shape[0], 0, size - o.shape[1],
                               cv2.BORDER_REPLICATE)
    return o


BLACK_BACK = "b_ju b_ma b_xiang b_shi b_jiang b_shi b_xiang b_ma b_ju".split()
RED_BACK = "r_ju r_ma r_xiang r_shi r_jiang r_shi r_xiang r_ma r_ju".split()

samples = []            # (code, file, rank)
for f, code in enumerate(BLACK_BACK):
    samples.append((code, f, 0))
for f in (1, 7):
    samples.append(("b_pao", f, 2))
for f in (0, 2, 4, 6, 8):
    samples.append(("b_zu", f, 3))
for f in (0, 2, 4, 6, 8):
    samples.append(("r_bing", f, 6))
for f in (1, 7):
    samples.append(("r_pao", f, 7))
for f, code in enumerate(RED_BACK):
    samples.append((code, f, 9))

per_code = {}
for code, f, r in samples:
    per_code.setdefault(code, []).append((f, r))

manifest = {"cropSize": CROP, "codes": {}, "total": 0}
files = []
for code in sorted(per_code):
    entries = []
    for i, (f, r) in enumerate(per_code[code]):
        name = "%s_%d" % (code, i)
        c = crop_at(f, r)
        cv2.imencode(".png", c)[1].tofile(os.path.join(ASSETS, name + ".png"))
        entries.append(name)
        files.append((name, c, code))
    manifest["codes"][code] = entries
    manifest["total"] += len(entries)
    print("%-10s %d sample(s): %s" % (code, len(entries), ", ".join(entries)))

# empty-intersection samples (board texture, for presence diagnostics)
empties = [crop_at(f, r) for (f, r) in
           [(0, 1), (2, 1), (4, 1), (6, 1), (8, 1), (0, 4), (2, 4), (4, 4),
            (6, 4), (8, 4), (0, 5), (2, 5), (4, 5), (6, 5), (8, 5), (0, 8),
            (2, 8), (4, 8), (6, 8), (8, 8), (3, 1), (5, 1), (3, 8), (5, 8)]]
for i, e in enumerate(empties[:8]):
    cv2.imencode(".png", e)[1].tofile(os.path.join(ASSETS, "empty_%d.png" % i))

with open(os.path.join(ASSETS, "templates.json"), "w", encoding="utf-8") as f:
    json.dump(manifest, f, indent=2, ensure_ascii=False)

# contact sheet: 2 rows of 16, sharp samples
COLS = 8
TH = 112
rows = [files[i:i + COLS] for i in range(0, len(files), COLS)]
while len(rows) < 4:
    rows.append([])
sheet = np.full((len(rows) * (TH + 26), COLS * TH, 3), 255, np.uint8)
for ri, row in enumerate(rows):
    for ci, (name, im, code) in enumerate(row):
        sheet[ri * (TH + 26):ri * (TH + 26) + TH, ci * TH:(ci + 1) * TH] = \
            cv2.resize(im, (TH, TH), interpolation=cv2.INTER_AREA)
        cv2.putText(sheet, name, (ci * TH + 3, ri * (TH + 26) + TH + 18),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.5, (0, 0, 0), 1, cv2.LINE_AA)
cv2.imwrite(os.path.join(OUT, "contact_sheet.png"), sheet)
print("\ntotal templates:", manifest["total"])
print("contact sheet ->", os.path.join(OUT, "contact_sheet.png"))
