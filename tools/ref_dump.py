"""Print the exact legal move list from the start position, grouped by piece,
and export it as JSON for diffing against the Kotlin engine."""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ref_engine import parse, legal, sq, LET, START, RED, BLACK, K, A, B, N, R, C, P

bd, stm = parse(START)
mv = legal(bd, stm)
NAMES = {1: "King", 2: "Advisor", 3: "Elephant", 4: "Horse", 5: "Rook", 6: "Cannon", 7: "Pawn"}


def uci(s):
    return "abcdefghi"[s % 9] + str(9 - s // 9)


print("total:", len(mv))
by = {}
for (f, t) in mv:
    p = bd[f]
    by.setdefault(p, []).append((f, t, uci(f) + uci(t)))
for p in sorted(by):
    print("%-9s (%2d)" % (NAMES[p], len(by[p])))
    for f, t, u in sorted(by[p], key=lambda x: x[2]):
        print("      %-4s  %s%d -> %s%d" % (u, "abcdefghi"[f % 9], f // 9, "abcdefghi"[t % 9], t // 9))

out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out", "ref_moves_start.json")
json.dump(sorted(uci(f) + uci(t) for (f, t) in mv), open(out, "w"), indent=0)
print("\nwrote", out)
