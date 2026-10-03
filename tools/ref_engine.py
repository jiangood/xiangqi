"""Independent reference xiangqi move generator, used to validate the Kotlin engine.

Board convention (same as the Kotlin Position class):
  rank 0  = Black's back rank  (top of the screen)
  rank 9  = Red's back rank    (bottom of the screen)
  FEN's first row is rank 0, matching Pikafish.
"""

K, A, B, N, R, C, P = 1, 2, 3, 4, 5, 6, 7           # red (uppercase in FEN)
OFF = 7
RED, BLACK = 0, 1

# piece letters, uppercase = red
LET = {1: "K", 2: "A", 3: "B", 4: "N", 5: "R", 6: "C", 7: "P"}
BACK = {1: "K", 2: "A", 3: "B", 4: "N", 5: "R", 6: "C", 7: "P"}

ORTHO = [(0, 1), (0, -1), (1, 0), (-1, 0)]
DIAG = [(1, 1), (1, -1), (-1, 1), (-1, -1)]
HORSE = [  # (leg_df, leg_dr, tgt_df, tgt_dr)
    (0, 1, 1, 2), (0, 1, -1, 2), (0, -1, 1, -2), (0, -1, -1, -2),
    (1, 0, 2, 1), (1, 0, 2, -1), (-1, 0, -2, 1), (-1, 0, -2, -1),
]


def sq(f, r):
    return r * 9 + f


def parse(fen):
    rows = fen.split()[0].split("/")
    bd = [0] * 90
    for ri, row in enumerate(rows):
        f = 0
        for ch in row:
            if ch.isdigit():
                f += int(ch)
            else:
                up = ch.isupper()
                t = None
                for k, v in LET.items():
                    if v == ch.upper():
                        t = k
                bd[sq(f, ri)] = t if up else t + OFF
                f += 1
    stm = BLACK if fen.split()[1] == "b" else RED
    return bd, stm


def own(p, c):
    return p != 0 and (p <= 7 if c == RED else p > 7)


def opp(p, c):
    return p != 0 and not own(p, c)


def can_land(p, c):
    return p == 0 or opp(p, c)


def is_king(p):
    return p == 1 or p == 1 + OFF


def can_capture(p, c):
    """Enemy pieces only, and never a general: generals cannot be captured in xiangqi."""
    return p != 0 and not own(p, c) and not is_king(p)


def gen(bd, c):
    """All pseudo-legal moves for side c as (from, to) pairs."""
    out = []
    for t in range(1, 8):
        p = t if c == RED else t + OFF
        for s in range(90):
            if bd[s] != p:
                continue
            f0, r0 = s % 9, s // 9
            if t == 1:      # king
                for df, dr in ORTHO:
                    f, r = f0 + df, r0 + dr
                    if 3 <= f <= 5 and ((7 <= r <= 9) if c == RED else r <= 2) and can_land(bd[sq(f, r)], c):
                        out.append((s, sq(f, r)))
            elif t == 2:    # advisor
                for df, dr in DIAG:
                    f, r = f0 + df, r0 + dr
                    if 3 <= f <= 5 and ((7 <= r <= 9) if c == RED else r <= 2) and can_land(bd[sq(f, r)], c):
                        out.append((s, sq(f, r)))
            elif t == 3:    # elephant
                for df, dr in DIAG:
                    f, r = f0 + df * 2, r0 + dr * 2
                    if not (0 <= f <= 8 and 0 <= r <= 9):
                        continue
                    if (r >= 5) if c == RED else (r <= 4):
                        if (r0 >= 5) if c == RED else (r0 <= 4):
                            pass          # same side of the river
                        else:
                            continue       # would cross the river
                    if bd[sq(f0 + df, r0 + dr)] != 0:
                        continue
                    if can_land(bd[sq(f, r)], c):
                        out.append((s, sq(f, r)))
            elif t == 4:    # horse
                for ldf, ldr, tf, tr in HORSE:
                    lf, lr = f0 + ldf, r0 + ldr
                    if not (0 <= lf <= 8 and 0 <= lr <= 9) or bd[sq(lf, lr)] != 0:
                        continue
                    f, r = f0 + tf, r0 + tr
                    if not (0 <= f <= 8 and 0 <= r <= 9):
                        continue
                    if can_land(bd[sq(f, r)], c):
                        out.append((s, sq(f, r)))
            elif t == 5:    # rook
                for df, dr in ORTHO:
                    f, r = f0 + df, r0 + dr
                    while 0 <= f <= 8 and 0 <= r <= 9:
                        q = bd[sq(f, r)]
                        if q == 0:
                            out.append((s, sq(f, r)))
                        else:
                            if opp(q, c):
                                out.append((s, sq(f, r)))
                            break
                        f += df; r += dr
            elif t == 6:    # cannon
                for df, dr in ORTHO:
                    f, r = f0 + df, r0 + dr
                    # phase 1: quiet moves, stopping at the first piece (the screen)
                    while 0 <= f <= 8 and 0 <= r <= 9 and bd[sq(f, r)] == 0:
                        out.append((s, sq(f, r)))
                        f += df; r += dr
                    # if we ran off the board there is no screen to jump
                    if not (0 <= f <= 8 and 0 <= r <= 9):
                        continue
                    # phase 2: jump the screen, capture the first piece behind it
                    f += df; r += dr
                    while 0 <= f <= 8 and 0 <= r <= 9:
                        q = bd[sq(f, r)]
                        if q != 0:
                            if can_capture(q, c):
                                out.append((s, sq(f, r)))
                            break
                        f += df; r += dr
            elif t == 7:    # pawn
                fwd = -1 if c == RED else 1
                r = r0 + fwd
                if 0 <= r <= 9 and can_land(bd[sq(f0, r)], c):
                    out.append((s, sq(f0, r)))
                crossed = (r0 <= 4) if c == RED else (r0 >= 5)
                if crossed:
                    for df in (-1, 1):
                        f = f0 + df
                        if 0 <= f <= 8 and can_land(bd[sq(f, r0)], c):
                            out.append((s, sq(f, r0)))
    return out


def facing(bd):
    kr = kb = None
    for s in range(90):
        if bd[s] == 1: kr = s
        if bd[s] == 1 + OFF: kb = s
    if kr is None or kb is None:
        return False
    if kr % 9 != kb % 9:
        return False
    a, z = min(kr, kb), max(kr, kb)
    return all(bd[s] == 0 for s in range(a + 1, z))


def legal(bd, c):
    return [(f, t) for (f, t) in gen(bd, c) if not _faces_after(bd, c, f, t)]


def _faces_after(bd, c, f, t):
    p = bd[f]
    bd[t] = p; bd[f] = 0
    r = facing(bd)
    bd[f] = p; bd[t] = 0
    return r


def apply(bd, c, mv):
    f, t = mv
    bd[t] = bd[f]; bd[f] = 0
    return 1 - c


def perft(bd, c, depth):
    if depth == 0:
        return 1
    n = 0
    for mv in legal(bd, c):
        bd2 = bd[:]
        c2 = apply(bd2, c, mv)
        n += perft(bd2, c2, depth - 1)
    return n


START = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1"

if __name__ == "__main__":
    bd, stm = parse(START)
    lv = legal(bd, stm)
    print("perft(1) =", len(lv))
    from collections import Counter
    cnt = Counter()
    for (f, t) in lv:
        cnt[(bd[f], "R" if t // 9 < f // 9 else ("F" if t // 9 > f // 9 else "P"))] += 1
    names = {1: "King", 2: "Advisor", 3: "Elephant", 4: "Horse", 5: "Rook", 6: "Cannon", 7: "Pawn"}
    for (p, d), n in sorted(cnt.items()):
        print("   %-9s %s : %d" % (names.get(p if p <= 7 else p - OFF, p), d, n))
    print("   TOTAL:", sum(cnt.values()))
    for d in range(1, 5):
        print("perft(%d) =" % d, perft(bd, stm, d))
