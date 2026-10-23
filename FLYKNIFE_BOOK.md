# Flyknife / opening hint book

The app reads `app/src/main/assets/flyknife_book.json`. Each entry describes a position **before** the hinted move:

```json
{
  "formatVersion": 1,
  "entries": [
    {
      "fen": "FEN for the position before the move",
      "move": "a0a1",
      "notation": "optional Chinese move notation",
      "name": "optional variation name",
      "source": "https://example.org/source-record",
      "license": "CC-BY-4.0"
    }
  ]
}
```

- `fen` is a Xiangqi FEN. Matching uses only the first two fields (piece placement and side to move), so move counters do not matter.
- `move` is coordinate notation in Pikafish/UCI style: files `a` through `i`, ranks `0` through `9`, e.g. `a0a1`. The current implementation validates the shape, not the legality of the move; verify legality with Pikafish before adding an entry.
- `source` and `license` must both be non-empty. Keep the original source URL and exact license identifier for attribution/audit.
- Do not add a website's games or a commercial opening book merely because it is viewable online. Confirm redistribution terms and preserve required attribution.
- An empty or invalid book is safe: the app continues to show the normal engine recommendation.

## Candidate data sources researched

1. **Chinese Chess Practical Dataset (CCPD)** — the project README describes 961 opening variations within a 58k+ instance collection and states CC BY 4.0. Review the current license and each file's format before converting records; this is opening material, not a curated flyknife database. <https://github.com/Yvonne761/Chinese-Chess-Practical-Dataset>
2. **MoonRiver Xiangqi OpeningBook** — its README states its code and data (including EGTB files) are MIT licensed, and it includes tools for parsing Xiangqi game records and building books. Inspect the exact source/data files and keep attribution if reused. <https://github.com/nguyenpham/MRXqOpeningBook>
3. **Shark Chess “Blue Flyknife”** — a commercial book reference, not assumed to be freely redistributable. Do not package it without explicit permission. <https://www.sharkchess.com/openbook>

The first implementation intentionally ships no third-party game records until a record's source, format, and redistribution rights have been checked.
