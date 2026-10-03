"""For each of the 44 opening moves, count Black's legal replies.
Used to diff the Kotlin engine against this reference."""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ref_engine import parse, legal, apply, sq, LET, START, RED, BLACK, K, A, B, N, R, C, P

NAMES = {1: "King", 2: "Advisor", 3: "Elephant", 4: "Horse", 5: "Rook", 6: "Cannon", 7: "Pawn"}


def uci(s):
    return "abcdefghi"[s % 9] + str(9 - s // 9)


def from_uci(u):
    return sq("abcdefghi".index(u[0]), 9 - int(u[1]))


bd, stm = parse(START)
roots = legal(bd, stm)
out = {}
tot = 0
for (f, t) in roots:
    key = uci(f) + uci(t)
    b2 = bd[:]
    c2 = apply(b2, stm, (f, t))
    n = len(legal(b2, c2))
    out[key] = n
    tot += n
print("python perft(2) =", tot, "(authoritative 1920)")
outp = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out", "ref_depth2.json")
json.dump(out, open(outp, "w"), indent=0, sort_keys=True)
for k in sorted(out):
    print("  %s : %d" % (k, out[k]))
