#!/usr/bin/env python3
"""Pick the next numeric name for a capture entering the validation set.

Captures go into ``app/src/test/resources/val/`` named with a plain number:
``1``, ``2``, ``3``, ...  Non-numeric names already in the directory (the older
hand-named captures) are ignored when choosing the number, so the sequence
starts at 1.  The number is zero-padded to the width of the collection: a
handful -> ``1``, tens -> ``01``, hundreds -> ``001``.

Prints the bare stem (no extension) so a caller can capture and move with it::

    $name = python .\\.opencode\\skills\\screenshot-regression\\scripts\\next_name.py
    .\\capture.ps1 -Name $name
    Move-Item .\\screenshot\\$name.png .\\app\\src\\test\\resources\\val\\$name.png
"""

import argparse
import sys
from pathlib import Path

IMAGE_SUFFIXES = (".png", ".jpg", ".jpeg")


def repo_root():
    # scripts/ -> screenshot-regression/ -> skills/ -> .opencode/ -> repo root.
    return Path(__file__).resolve().parents[4]


def main(argv=None):
    parser = argparse.ArgumentParser(description="Next numeric capture name for val/.")
    parser.add_argument(
        "--dir",
        default=None,
        help="capture directory to scan (default: app/src/test/resources/val)",
    )
    args = parser.parse_args(argv)

    directory = Path(args.dir) if args.dir else repo_root() / "app/src/test/resources/val"
    images = []
    if directory.is_dir():
        images = [
            p for p in directory.iterdir() if p.is_file() and p.suffix.lower() in IMAGE_SUFFIXES
        ]

    used = sorted(int(p.stem) for p in images if p.stem.isdigit())
    number = used[-1] + 1 if used else 1
    # Pad to the size of the collection, so a directory in the dozens reads
    # 01, 02, ... and one in the hundreds reads 001, 002, ...
    width = len(str(max(len(images), number)))
    sys.stdout.write(str(number).zfill(width) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
