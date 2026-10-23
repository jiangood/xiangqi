# Flyknife book data

The app reads `app/src/main/assets/flyknife_book.json`. It is intentionally empty until we can add position records that have been reviewed for correctness and redistribution rights.

## Entry schema

```json
{
  "fen": "<Xiangqi FEN>",
  "move": "a0a1",
  "notation": "炮二平五",
  "name": "optional variation label",
  "source": "https://...",
  "license": "CC BY 4.0"
}
```

- `fen`: the position before the suggested move. Matching uses the piece-placement and side-to-move fields.
- `move`: Pikafish coordinate notation (four characters such as `a0a1`).
- `notation`: optional human-readable Chinese move notation.
- `source` and `license`: required non-empty provenance fields. They should identify a real source and its applicable licence; do not use placeholders.

## Research notes

- The [Chinese Chess Practical Dataset (CCPD)](https://github.com/Yvonne761/Chinese-Chess-Practical-Dataset) states that its data is licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) and contains master games and opening-classified records. Attribution required by that licence: Yu-Han Tseng and Bo-Nian Chen, *Chinese Chess Practical Dataset (CCPD)*, https://github.com/Yvonne761/Chinese-Chess-Practical-Dataset. If derived records are added, preserve attribution and identify modifications.
- CCPD is a general match-record dataset, not a curated flyknife database. Its opening sequences must be converted to position-keyed legal moves and reviewed before they can be presented as flyknife recommendations.
- Publicly viewable records on chess-record websites are not automatically licensed for redistribution. Do not copy those records into this app unless the relevant permission/licence is confirmed.
- A book match is a repertoire hint, not proof that a move is best. Pikafish analysis remains the independent engine recommendation.
