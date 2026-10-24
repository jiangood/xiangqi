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
                      ply integer not null, primary key (hash, move)) without rowid;
create index entries_by_move on entries (move);
```

- `entries.hash` — `Position.hash()` of the position **before** `move`.
- `entries.move` — Pikafish/UCI coordinate notation (`a`–`i`, rank `0`–`9`, rank 0 being red's
  back rank), the same form `Uci.toMove` accepts.
- `entries.weight` — how many de-duplicated games played this move here. Higher is more common.
- `entries.ply` — the ply the move was first seen at; `0` is the opening move. The generator caps
  this at 16, so a position deeper than the opening is not in the book.
- `meta` — `formatVersion` (`1`), `generator`, `generated`, `source`, `license`, `attribution`,
  and the parameters the file was built with (`maxPly`, `topMoves`, `games`, `duplicateGames`,
  `rows`).

`formatVersion` must be `1`; any other value makes the app ignore the whole book rather than read
it with the wrong schema.

## How a lookup works

1. `FlyknifeBook.find(context, fen)` parses the recognised position and takes `Position.hash()`.
2. One query returns up to three moves for that hash, most played first.
3. `FlyknifeBook.rank` drops every move that is not in `Position.legalMoves()` (through
   `Uci.toMove`) and renders the notation with `Notation.toChinese` — the Chinese text is **not**
   stored, so there is one copy of the notation rules and no duplicated text in the asset.
4. A record whose move is not playable in the recognised position is dropped, so a typo can never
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

It reads `<ccpd>/開局` and `<ccpd>/對局`, decodes the Big5 bodies, replays every record, then:

- drops records that do not start from the initial position or are shorter than six plies;
- de-duplicates on the first `maxPly` tokens, so the ~53 % of the corpus that repeats a game does
  not inflate the weights;
- keeps the top `topMoves` moves per position by weight;
- writes `app/src/main/assets/opening_book.db` and vacuums it.

The CCPD bodies are Big5, not UTF-8, and `tar.exe` mangles the CJK directory names — unzip with
Python's `tarfile` if you download an archive instead of cloning.

### Size at the default settings

| | |
|---|---|
| games read / kept | 54,854 files / 18,156 after de-duplication |
| positions | 72,246 |
| rows (position + move) | 87,355 |
| file | **3.5 MB**, uncompressed in the APK |

Deeper caps grow it roughly linearly in plies: a 24-ply book was ~2.4× the rows in the prototype
measurement, which is past what is worth shipping.

## Validation

`.\gradlew.bat :app:testDebugUnitTest` covers the shipped file:

- `bookgen.OpeningBookAssetTest` — schema and `formatVersion`, the attribution fields, the file
  size, every stored move being a coordinate pair, and a replay from the initial position: every
  row it walks must be legal in the position it is stored against. It also pins that the start
  position offers 炮二平五, which is what proves the generator and the app agree on the Zobrist
  tables.
- `com.happy.xiangqi.core.FlyknifeBookTest` — the pure half: the legality gate, the cap, the
  notation, and the caption formatting.

Only about a third of the rows are replayable from the start, because each position keeps its
three most-played moves: a position that is only reachable through a move the cap cut has no
parent edge to walk in from. Those rows are still useful — the app looks a position up by hash
from the recognised board, whatever path led there — and they are gated again at runtime before
anything is displayed.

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
