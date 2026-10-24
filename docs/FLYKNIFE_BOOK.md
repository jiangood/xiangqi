# Flyknife book data

The app reads `app/src/main/assets/flyknife_book.json` and shows matching records next to the
engine recommendation: in the floating capture caption and on the screenshot analysis page. The
book is intentionally empty until position records exist that have been reviewed for correctness
and redistribution rights — an empty book changes nothing the user sees.

## Entry schema

```json
{
  "formatVersion": 1,
  "entries": [
    {
      "fen": "<Xiangqi FEN of the position before the move>",
      "move": "b2e2",
      "notation": "炮二平五",
      "name": "optional variation label",
      "source": "https://...",
      "license": "CC BY 4.0"
    }
  ]
}
```

- `formatVersion` must be `1`; any other value makes the app ignore the whole book rather than
  read it with the wrong schema.
- `fen` is the position **before** the hinted move. Matching uses only the first two fields
  (piece placement and side to move), so move counters do not matter.
- `move` is Pikafish/UCI coordinate notation: file `a`–`i`, rank `0`–`9`, rank 0 being red's back
  rank — the same form `Uci.toMove` accepts.
- `notation` and `name` are optional display text.
- `source`, `license` are mandatory and non-blank. Keep the source URL and the exact licence
  identifier: they are the audit trail for a record that ends up on someone's screen.
- A record whose move is not playable in the recognised position is dropped by the legality gate
  (`Uci.toMove` against `Position.legalMoves()`), so a typo can never produce an impossible hint.
  Records are also capped at three per position, because the floating caption is small.

Malformed JSON, a missing asset, a bad record or an unknown version never affects engine advice:
the failure is logged under the `FlyknifeBook` tag and the book reads as empty.

## What a hint is not

A book match is a repertoire hint, not proof that the move is best. Pikafish analysis remains the
independent engine recommendation, and the two can disagree; that is expected and both are shown.

## Candidate data sources researched

- [Chinese Chess Practical Dataset (CCPD)](https://github.com/Yvonne761/Chinese-Chess-Practical-Dataset)
  — the project README describes 961 opening variations in a 58k+ record collection and states
  CC BY 4.0. Attribution required by that licence: Yu-Han Tseng and Bo-Nian Chen, *Chinese Chess
  Practical Dataset (CCPD)*. It is a match-record dataset, not a curated flyknife book: its
  sequences still have to be converted to position keys, checked for legality and reviewed.
- [MoonRiver Xiangqi OpeningBook](https://github.com/nguyenpham/MRXqOpeningBook) — its README
  states that its code and data are MIT licensed and it includes record-parsing and book-building
  tools. Inspect the exact files and keep attribution if any are reused.
- Shark Chess "Blue Flyknife" — a commercial book, **not** assumed redistributable. Do not
  package it without explicit permission.

Publicly viewable games on record websites are not automatically licensed for redistribution. Do
not copy those records into the app unless the relevant permission or licence is confirmed, and
do not use placeholder values in `source`/`license` to make a record load.
