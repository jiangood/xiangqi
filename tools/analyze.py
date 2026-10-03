import cv2
import numpy as np
import json
import os

SRC = os.path.join(os.path.dirname(__file__), "..", "开局.jpg")
img = cv2.imdecode(np.fromfile(SRC, dtype=np.uint8), cv2.IMREAD_COLOR)
H, W = img.shape[:2]
print("image size:", W, "x", H)

# The board region: 9 files wide, 10 ranks tall.
# Locate the piece circles. Pieces are tan/gold discs on a greenish board.
hsv = cv2.cvtColor(img, cv2.COLOR_BGR2HSV)
print("hsv sample board:", hsv[1000, 460], "piece:", hsv[1430, 460])

# Hough circles for piece discs (radius approx 50-60 in this image)
gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
gray = cv2.medianBlur(gray, 5)
circles = cv2.HoughCircles(gray, cv2.HOUGH_GRADIENT, dp=1.4, minDist=40,
                           param1=120, param2=60, minRadius=35, maxRadius=80)
print("circles:", None if circles is None else circles.shape)
if circles is not None:
    cs = np.round(circles[0]).astype(int)
    cs = sorted([tuple(c) for c in cs], key=lambda c: (c[1], c[0]))
    for c in cs:
        print(c)
    np.save(os.path.join(os.path.dirname(SRC), "circles.npy"), cs)
