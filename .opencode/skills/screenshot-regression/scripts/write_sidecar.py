#!/usr/bin/env python3
"""Write a FEN sidecar for a real-device capture.

The format is the one ``verify.ReferenceSidecarTest`` reads:

* line 1 -- the FEN, the form ``BoardReading.toFen()`` emits;
* line 2 -- blank;
* lines 3-12 -- rank 0 (black's back rank) first, a rank number right-aligned in
  two columns, then nine space-separated glyphs.  A piece is its Chinese
  character and an empty point is the full-width FULL STOP U+FF0E, so every
  point is two display columns and the columns line up in a monospace CJK font.

Deriving both line 1 and the text board from one FEN keeps them consistent, which
is exactly what the test checks.
"""

import argparse
import sys
from pathlib import Path

EMPTY = "\uFF0E"

# FEN letter -> the glyph BoardRenderer.glyph draws. Uppercase is red, lowercase
# is black. Kept tiny and explicit so it stays reviewable next to the renderer.
GLYPH = {
    "k": "\u5c06",  # 将
    "a": "\u58eb",  # 士
    "b": "\u8c61",  # 象
    "n": "\u99ac",  # 馬
    "r": "\u8eca",  # 車
    "c": "\u7832",  # 砲
    "p": "\u5352",  # 卒
    "K": "\u5e05",  # 帅
    "A": "\u4ed5",  # 仕
    "B": "\u76f8",  # 相
    "N": "\u508c",  # 傌
    "R": "\u4fe5",  # 俥
    "C": "\u70ae",  # 炮
    "P": "\u5175",  # 兵
}


def expand(rank):
    """One FEN rank as exactly nine glyphs (``EMPTY`` for an empty point)."""
    out = []
    for ch in rank:
        if ch.isdigit():
            out.extend([EMPTY] * int(ch))
        elif ch in GLYPH:
            out.append(GLYPH[ch])
        else:
            raise SystemExit("unsupported FEN character %r in rank %r" % (ch, rank))
    if len(out) != 9:
        raise SystemExit("rank %r describes %d points, expected 9" % (rank, len(out)))
    return out


def render(board, side):
    ranks = board.split("/")
    if len(ranks) != 10:
        raise SystemExit("board has %d ranks, expected 10" % len(ranks))
    lines = ["%s %s - - 0 1" % (board, side), ""]
    for r, rank in enumerate(ranks):
        lines.append("%2d %s" % (r, " ".join(expand(rank))))
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description="Write a capture FEN sidecar.")
    parser.add_argument(
        "--board",
        required=True,
        help="FEN board part only, ten ranks, rank 0 (black's back rank) first",
    )
    parser.add_argument("--out", required=True, help="sidecar path to write")
    parser.add_argument(
        "--side", default="w", choices=("w", "b"),
        help="side to move in line 1 (default: w)",
    )
    parser.add_argument("--force", action="store_true", help="overwrite an existing sidecar")
    args = parser.parse_args(argv)

    text = render(args.board, args.side)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    if out.exists() and not args.force:
        raise SystemExit("%s exists; pass --force to overwrite" % out)
    with open(out, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(text)
    sys.stdout.write("wrote %s\n%s" % (out, text))
    return 0


if __name__ == "__main__":
    sys.exit(main())
