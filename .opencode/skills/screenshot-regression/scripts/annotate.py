#!/usr/bin/env python3
"""Draw the board the agent read back onto the capture, so a human can eyeball it.

The skill has the agent read the position from the screenshot by eye and then
just show a FEN and a text grid.  A text grid is awkward to line up against a
9x10 screenshot: this script overlays the reading on the image itself -- a green
lattice, a cyan dot on every point the agent called empty, and the Chinese glyph
the agent read printed on every point it called a piece: a red piece's glyph in
red, a black piece's glyph in black (matching the app's own colours) at half the
old size.  A wrong reading shows up immediately as a character that does not sit
on the piece under it.

The lattice defaults to the same screen fractions the app uses
(``BoardGeometry.DEFAULT``); pass ``--origin-x``/``--step-y``/... to nudge it for
an unusual layout, and ``--flipped`` when the capture shows red's back rank at
the top.
"""

import argparse
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

from write_sidecar import EMPTY, GLYPH, expand

# BoardGeometry.DEFAULT, as screen fractions: the reference layout the app
# predicts before it refits the lattice from the image.
DEFAULT_ORIGIN_X = 70.5 / 1080.0
DEFAULT_ORIGIN_Y = 657.87 / 2362.0
DEFAULT_STEP_X = 117.29 / 1080.0
DEFAULT_STEP_Y = 113.525 / 2362.0

# A red piece's FEN letter is uppercase and a black piece's is lowercase, and
# every side has its own characters, so the side is recoverable from the glyph.
RED_GLYPHS = {GLYPH[c] for c in "KABNRCP"}
# Draw the reading in the piece's own colour: red for red, black for black.
# Each gets a contrasting outline so the character stays legible on a busy board.
GLYPH_FILL = {
    "red": (210, 30, 30, 255),
    "black": (15, 15, 15, 255),
}
GLYPH_STROKE = {
    "red": (0, 0, 0, 255),
    "black": (255, 255, 255, 255),
}

# A CJK face that can draw every piece glyph; the first one present wins.
FONT_CANDIDATES = [
    r"C:\Windows\Fonts\simhei.ttf",   # SimHei
    r"C:\Windows\Fonts\msyh.ttc",     # Microsoft YaHei
    r"C:\Windows\Fonts\msyhbd.ttc",
    r"C:\Windows\Fonts\simsun.ttc",   # SimSun
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
    "/System/Library/Fonts/PingFang.ttc",
]


def find_font(size):
    for path in FONT_CANDIDATES:
        if Path(path).is_file():
            try:
                return ImageFont.truetype(path, size)
            except OSError:
                continue
    raise SystemExit("no CJK font found; add one to FONT_CANDIDATES in %s" % __file__)


def read_board(board):
    """The FEN board part as ten rows of nine glyphs (rank 0 first)."""
    board = board.split()[0]
    ranks = board.split("/")
    if len(ranks) != 10:
        raise SystemExit("board has %d ranks, expected 10" % len(ranks))
    return board, [expand(rank) for rank in ranks]


def main(argv=None):
    parser = argparse.ArgumentParser(description="Annotate a capture with the board read from it.")
    parser.add_argument("--image", required=True, help="the screenshot to draw on")
    parser.add_argument("--board", required=True,
                        help="FEN board part (ten ranks, rank 0 first)")
    parser.add_argument("--out", required=True, help="annotated PNG to write")
    parser.add_argument("--flipped", action="store_true",
                        help="the capture shows red's back rank at the top")
    parser.add_argument("--origin-x", type=float, default=DEFAULT_ORIGIN_X)
    parser.add_argument("--origin-y", type=float, default=DEFAULT_ORIGIN_Y)
    parser.add_argument("--step-x", type=float, default=DEFAULT_STEP_X)
    parser.add_argument("--step-y", type=float, default=DEFAULT_STEP_Y)
    args = parser.parse_args(argv)

    board, rows = read_board(args.board)

    image = Image.open(args.image).convert("RGB")
    width, height = image.size
    ox = args.origin_x * width
    oy = args.origin_y * height
    sx = args.step_x * width
    sy = args.step_y * height

    overlay = Image.new("RGBA", image.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)

    line_w = max(1, round(min(width, height) / 400.0))
    grid = (0, 210, 0, 120)
    for f in range(9):
        x = ox + sx * f
        draw.line((x, oy, x, oy + sy * 9), fill=grid, width=line_w)
    for r in range(10):
        y = oy + sy * r
        draw.line((ox, y, ox + sx * 8, y), fill=grid, width=line_w)

    # Half the old glyph size: the character should sit inside the piece, not
    # cover it, so piece and reading can be compared at a glance.
    font_size = max(8, round(min(sx, sy) * 0.27))
    font = find_font(font_size)
    stroke_w = max(1, round(font_size * 0.05))
    dot = max(3, round(min(sx, sy) * 0.07))

    pieces = 0
    for rank, row in enumerate(rows):
        screen_rank = 9 - rank if args.flipped else rank
        y = oy + sy * screen_rank
        for f in range(9):
            x = ox + sx * f
            glyph = row[f]
            if glyph == EMPTY:
                draw.ellipse((x - dot, y - dot, x + dot, y + dot), fill=(0, 200, 255, 210))
            else:
                pieces += 1
                side = "red" if glyph in RED_GLYPHS else "black"
                box = draw.textbbox((0, 0), glyph, font=font)
                w = box[2] - box[0]
                h = box[3] - box[1]
                draw.text((x - w / 2 - box[0], y - h / 2 - box[1]), glyph,
                          font=font, fill=GLYPH_FILL[side],
                          stroke_width=stroke_w, stroke_fill=GLYPH_STROKE[side])

    combined = Image.alpha_composite(image.convert("RGBA"), overlay).convert("RGB")

    band_h = max(40, round(height * 0.045))
    banner = ImageDraw.Draw(combined)
    banner.rectangle((0, 0, width, band_h), fill=(0, 0, 0))
    label = "%s  (%d 子)" % (board, pieces)
    banner_font = find_font(max(14, round(band_h * 0.5)))
    banner.text((12, band_h * 0.2), label, font=banner_font, fill=(255, 255, 255))

    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    combined.save(out)
    sys.stdout.write("wrote %s\n%s\n" % (out, label))
    return 0


if __name__ == "__main__":
    sys.exit(main())
