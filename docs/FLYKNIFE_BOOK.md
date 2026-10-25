# Opening book data

The app reads `app/src/main/assets/opening_book.db` (SQLite) and shows matching records next to
the engine recommendation: in the floating capture caption and on the screenshot analysis page.
A lookup that misses changes nothing the user sees.

The shipped book is built from the **Chinese Chess Practical Dataset (CCPD)**, CC BY 4.0. See
[Attribution](#attribution) below; the same credit is stored inside the file, in its `meta` and
`books` tables, so it cannot get separated from the data.

## Why SQLite and not JSON

A position-keyed book is a map from a position to a handful of moves. Keying that map by FEN text
costs ~61 bytes per row more than an 8-byte key, and a JSON parser adds several times that again
in heap. SQLite stores the 64-bit key as an integer and ranks candidates with one indexed query,
so the whole opening book costs a few megabytes instead of tens.

The key is `Position.hash()` — Zobrist over the board **and the side to move**, with the move
counters left out. The same position always produces the same key however it was reached, and the
generator and the app call the same code, so the tables cannot drift apart silently:
`bookgen.OpeningBookAssetTest` replays the shipped file and fails if they do.

## Schema

```sql
create table meta (key text primary key, value text not null);
create table books (id integer primary key, name text not null, kind text not null,
                    source text not null, license text not null, attribution text not null);
create table entries (hash integer not null, move text not null, weight integer not null,
                      total integer not null, ply integer not null,
                      primary key (hash, move)) without rowid;
create index entries_by_move on entries (move);
```

- `entries.hash` — `Position.hash()` of the position **before** `move`.
- `entries.move` — Pikafish/UCI coordinate notation (`a`–`i`, rank `0`–`9`, rank 0 being red's
  back rank), the same form `Uci.toMove` accepts.
- `entries.weight` — how many de-duplicated records played this move here. Higher is more common.
- `entries.total` — how many records reached this position at all, including the moves the
  three-move cap cut. `weight / total` is the share shown on screen, which is only honest because
  the denominator counts everything, not just the rows that were kept.
- `entries.ply` — the distance from the record's own starting position (`0` is its first move).
  For a game from the initial position that is the opening move number; for a midgame or endgame
  diagram it is how far into the record the position first appears.
- `meta` — `formatVersion` (`1`), `generator`, `generated`, `source`, `license`, `attribution`,
  the directories it read (`subsets`), and the parameters the file was built with (`maxPly`,
  `topMoves`, `games`, `duplicateGames`, `positions`, `rows`).

`formatVersion` must be `1`; any other value makes the app ignore the whole book rather than read
it with the wrong schema.

## How a lookup works

1. `FlyknifeBook.find(context, fen)` parses the recognised position and takes `Position.hash()`.
2. One query returns up to three moves for that hash, most played first, with the two counts.
3. `FlyknifeBook.rank` drops every move that is not in `Position.legalMoves()` (through
   `Uci.toMove`) and renders the notation with `Notation.toChinese` — the Chinese text is **not**
   stored, so there is one copy of the notation rules and no duplicated text in the asset.
4. The caption shows the move and its share of the stored games:

   ```
   推荐：炮二平五 +0.3
   飞刀库：炮二平五 50%
   飞刀库：兵七进一 18%
   飞刀库：相三进五 12%
   ```

   A share is omitted below five games, where it would be noise rather than information.
5. The book line is shown **before** the search finishes: recognition takes ~100 ms and the
   engine 0.3–1.3 s at depth 16, so on a hit the caption says `飞刀库：炮二平五 50%` / `引擎思考中…`
   straight away and replaces it with the recommendation when the search lands. The engine is
   never skipped — the book is a repertoire hint, not a substitute for the analysis.
6. A record whose move is not playable in the recognised position is dropped, so a typo can never
   produce an impossible hint. Records are capped at three per position, because the floating
   caption is small.

Malformed or missing data never affects engine advice: the failure is logged under the
`FlyknifeBook` tag and the book reads as empty. The asset is copied out of the APK into
`filesDir` on first use (SQLite needs a real file) and copied again after an upgrade; the APK
stores it uncompressed so the installed copy can be compared against the asset without reading
it.

## Regenerating the book

The generator lives in `app/src/test/java/bookgen/BookGenerator.java` and runs on the JVM against
the shipping `engine` classes, so a book row can only be written after `Position.legalMoves()`
produced that move.

```powershell
# once: get the dataset (CCPD is CC BY 4.0, see attribution below)
gh repo clone Yvonne761/Chinese-Chess-Practical-Dataset ccpd

.\gradlew.bat :app:buildOpeningBook -Pccpd="ccpd/Dataset"

# optional knobs
.\gradlew.bat :app:buildOpeningBook -Pccpd="ccpd/Dataset" -PmaxPly=20 -PtopMoves=4
```

It reads every record it can parse under `開局`, `對局`, `中局`, `全盤戰術` and `殘局`. Records that
open with a `FEN` header (the midgame and endgame subsets) start from that diagram instead of the
initial position — that is what lets the book answer a position in the middle of a game, which is
where a player actually needs it. Then it:

- decodes the Big5 bodies and drops records whose `FEN` header will not parse or that are shorter
  than six plies;
- de-duplicates on the starting position plus the first `maxPly` moves, so the ~65 % of the corpus
  that repeats a record does not inflate the weights, while two games that merely share an opening
  still count separately;
- keeps the top `topMoves` moves per position by weight, and records the total that reached the
  position for the share;
- writes `app/src/main/assets/opening_book.db` and vacuums it.

The CCPD bodies are Big5, not UTF-8, and `tar.exe` mangles the CJK directory names — unzip with
Python's `tarfile` if you download an archive instead of cloning.

### Size at the default settings

| | |
|---|---|
| records read / kept | 58,338 files / 25,877 after de-duplication |
| positions | 242,012 |
| rows (position + move) | 265,677 |
| every distinct move in the book | 1,985 |
| file | **10.8 MB**, uncompressed in the APK |

`-PmaxPly=16` shrinks it to about 4.5 MB; the extra plies are the early middle game, which is
where a position starts to be unique, so they buy coverage that rarely turns into a hit. Going
past 24 costs megabytes per ply for rows that almost never match.

## Validation

`.\gradlew.bat :app:testDebugUnitTest` covers the shipped file:

- `bookgen.OpeningBookAssetTest` — schema and `formatVersion`, the attribution fields, the file
  size, every stored move being a coordinate pair, and a replay from the initial position: every
  row it walks must be legal in the position it is stored against. It also pins that the start
  position offers 炮二平五, which is what proves the generator and the app agree on the Zobrist
  tables.
- `com.happy.xiangqi.core.FlyknifeBookTest` — the pure half: the legality gate, the cap, the
  notation, and the caption formatting.

Only part of the book is replayable from the start, because each position keeps its three
most-played moves: a position that is only reachable through a move the cap cut has no parent
edge to walk in from. Those rows are still useful — the app looks a position up by hash from the
recognised board, whatever path led there — and they are gated again at runtime before anything
is displayed.

### How often it actually answers

A position-keyed book is only as good as the repetition in the data. In the opening, positions
repeat across thousands of games, so the hit rate is high; a position in the middle of a game is
close to unique, so the midgame and endgame subsets mostly cover positions that will never come
up again. Measured against the 16 real-device captures in `app/src/test/resources/val/`, the book
answers **3 of 16** — the initial position (twice) and one midgame capture. That is the honest
number, and it is why the midgame rows are capped at 24 plies rather than expanded further: they
cost megabytes and almost never match.

### What the same data says about the book's quality

A trap table was prototyped and rejected. The idea was to mark the positions where the move human
records play is a mistake, by searching each common position twice with a desktop Pikafish — once
for the engine's own choice, once restricted to the popular move (`go depth 14 searchmoves …`).

The measurement killed it. Across the first 244 common positions (≥ 10 games, top move ≥ 20 % of
them, within 12 plies), the popular move was within **49 centipawns of the engine's best in 107
cases**, 50–99 cp in **one**, and above 100 cp in **none**. Extrapolated over the ~2,850 eligible
positions that is a dozen rows — not worth a table, a second query and a 40-minute generator.

The same numbers are the best quality argument the book has: the move most players chose is the
engine's move, or within half a pawn of it, essentially always. There is no trap material to mine
here because the corpus is not full of traps.

---

## What a hint is not

A book match is a repertoire hint, not proof that the move is best. Pikafish analysis remains the
independent engine recommendation, and the two can disagree; that is expected and both are shown.

## Attribution

The book is derived from the **Chinese Chess Practical Dataset (CCPD)** by Yu-Han Tseng and
Bo-Nian Chen, licensed under
[Creative Commons Attribution 4.0 International (CC BY 4.0)](https://creativecommons.org/licenses/by/4.0/).

- Source: <https://github.com/Yvonne761/Chinese-Chess-Practical-Dataset>
- Changes made: game records were decoded, de-duplicated, replayed through this app's engine
  model, capped at the first 16 plies and the three most-played moves per position, and indexed
  by Zobrist key instead of move text. No records were added from anywhere else.
- The credit and licence are written into the `meta` and `books` tables of `opening_book.db` and
  are readable at runtime through `FlyknifeBook.attribution(Context)`.
- They are also shown to the user: the last line of the main screen's settings block credits CCPD
  and links the repository. CC BY asks for the credit to reach the user, not only the data file.

## Other sources researched

- [MoonRiver Xiangqi OpeningBook](https://github.com/nguyenpham/MRXqOpeningBook) — its README
  states that its code and data are MIT licensed and it includes record-parsing and book-building
  tools. Inspect the exact files and keep attribution if any are reused.
- Shark Chess "Blue Flyknife" — a commercial book, **not** assumed redistributable. Do not
  package it without explicit permission.
- Publicly viewable games on record websites are not automatically licensed for redistribution.
  Do not copy those records into the app unless the relevant permission or licence is confirmed,
  and do not use placeholder values in `source`/`license` to make a record load.
