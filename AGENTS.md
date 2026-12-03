# AGENTS.md

Android app that reads a Xiangqi board out of a screenshot and asks the bundled Pikafish engine
for the best move. Java only (ported off Kotlin; a few comments still say "Kotlin"). `README.md`
is the deep, mostly-Chinese reference — this file is the short version an agent needs.

## Working conventions

- **Do not use git worktrees.** Work only in the primary checkout of this repo. Do not create a
  new `git worktree` and do not let a session run inside one. Parallel worktrees produce divergent
  copies of the same branch and cause merge/conflict churn; the user wants a single working copy.
- If a session starts inside a worktree, move it to the primary checkout first.

## Commands

Run from the repo root with the Gradle wrapper.

```powershell
.\gradlew.bat :app:testDebugUnitTest                  # full test gate (CI runs this before building)
.\gradlew.bat :app:assembleDebug                    # debug APK -> app\build\outputs\apk\debug\xiangqi-<version>-debug.apk
.\gradlew.bat :app:installDebug                     # install on a connected device
```

- One verify test / one screenshot:
  `.\gradlew.bat :app:testDebugUnitTest --tests "verify.SingleShotTest" -Pshot="残局.jpg"`
- Tests read fixtures relative to the repo root; the unit-test task sets its working dir there.
- On a non-UTF-8 shell (Linux CI) set `LANG=C.UTF-8 LC_ALL=C.UTF-8`, otherwise the JVM cannot open
  the Chinese filenames under `app/src/test/resources/val/`.

## Layout

- `app/` — the Android app; all Java under `app/src/main/java/com/happy/xiangqi/`.
  - `vision/` — OpenCV template recognition (`BoardRecogniser`, `BoardGeometry`, `BoardReading`).
    Uses no Android types (except `BoardRenderer`/`AndroidTemplateSource`), so the JVM unit tests
    run the same code the app ships.
  - `engine/` — board/move model, Chinese notation, and `PikafishEngine`, which execs
    `nativeLibraryDir/libpikafish.so` as a child process.
- `app/src/test/` — the JVM unit tests. `java/verify/` is the recognition suite (shared plumbing in
  `verify/Fixtures.java`: templates off disk, decoding, legality rules, ASCII grid), and it runs the
  app's real `vision`/`engine` sources directly, so **a recognition change is exercised by
  `:app:testDebugUnitTest` with no copy step.** Those tests link the desktop OpenCV build
  (`org.openpnp:opencv`) instead of the Android AAR; `configurations` excludes `org.opencv:opencv`
  from every `test*` classpath so the desktop bindings register their own native library.
- `tools/` — standalone Python analysis/reference scripts (`extract_templates.py`, `ref_engine.py`,
  `fit_grid.py`, ...). Not part of the Gradle build.
- `server/` — optional self-hosted server engine. `app.py` (stdlib only) wraps a desktop
  Pikafish in UCI and accepts `POST /analyse {"fen","depth","multipv"}`; the app sends only the FEN
  (never a screenshot) and falls back to the bundled engine on any failure. `Dockerfile` /
  `docker-compose.yml` build Pikafish from source and run it as a non-root container; see
  `server/README.md`. Not part of the Gradle build or CI.
- `app/src/main/assets/` — 32 piece templates + `templates.json` and the ~50 MB
  `engine/pikafish.nnue` network used by Pikafish.

## `app/src/test/resources/val/`: screenshots and their FEN sidecars

- Every real-device screenshot belongs in `app/src/test/resources/val/` (the validation set).
- A capture whose position is known gets a **sidecar** text file with the same base name
  (`开局.jpg` -> `开局.txt`, `picked_up_pawn.png` -> `picked_up_pawn.txt`,
  `level6.png` -> `level6.txt`), in exactly this shape:
  1. line 1 — the FEN (the form `BoardReading.toFen()` emits),
  2. line 2 — blank,
  3. lines 3–12 — the position as text, black's back rank (rank 0) first: a rank number
     right-aligned in two columns, then nine space-separated glyphs. A piece is its Chinese
     character; an empty point is the **full-width** `．` (U+FF0E). Both are two display columns,
     so the grid stays aligned in a monospace CJK font (an ASCII `.` does not).
- `app/src/test/java/verify/ReferenceSidecarTest.java` walks **every** `val/*.txt`, checks
  that shape, checks the text board agrees with line 1, then recognises the same-named image and
  requires the reading to agree too. On a mismatch it writes `<name>.actual.txt` (git-ignored) for
  diffing. Drop in an image + sidecar and it is covered — do not hard-code the FEN in a test.
- `Fixtures.references()` batch-scans only `val/*.jpg` (opening + endgame) and auto-picks
  orientation. The held-piece `.png` captures are read individually by `HeldPieceTest`; `.txt`
  sidecars never enter the batch because they are not `.jpg`.

## Recognition gotchas

- The accept/reject call is the **margin** between the winning template and the best rival piece
  type (`BoardRecogniser.marginThreshold = 0.12`), not the raw correlation. A 0.59 match can be a
  confident piece; see README for the measurements.
- A square counts as occupied if `score >= presenceThreshold`, or if it is within `SCORE_SLACK`
  (0.05) below the bar **and** wins by `marginThreshold`. Bare board tops out near 0.54 and a real
  piece near 0.75, so the slack cannot reach background; it recovers a piece the coarse offset grid
  sampled just off its peak (`level6.png`'s black 将 scored 0.598).
- A cell the *narrow* post-refit search accepts only through that slack is re-probed on the wide
  `COARSE_OFFSETS` grid and keeps the higher-scoring alignment. A character not centred in its
  sprite can peak ~5 px off the refitted point, which the ±2 px fine grid steps over; a rival
  same-colour glyph then wins by a hair (`sandbox_endgame_110.png`'s red 俥, in its own palace,
  read as 仕 at 0.619/0.150 while the rook peaked at 0.85 a few px away). Restricted to the slack
  band, so an empty square is never promoted to a piece.
- Desktop OpenCV decodes **BGR**; Android's `Utils.bitmapToMat` on an ARGB_8888 bitmap yields
  **RGBA**. The masked inner product is not channel-invariant. `ChannelOrderTest` feeds the Android
  order and requires identical readings — don't assume the channel sum saves you.
- Templates are 96 px cuts from a 1080-wide reference; the crop window must scale with the board
  step. Recognition has to survive 720–1440 px widths (`readsTheSamePositionAtTheScalesScreensUse`).
- Orientation is decided only by the confinement rule (general/advisors stay in the palace,
  elephants can't cross the river); chariots/cannons/pawns may be anywhere. There is no manual
  orientation switch, on purpose. It is applied at one place, `Recognition.readForPlayer`
  (recognise, then `BoardValidator.forPlayer`); the UI, the capture service and the JVM tests all
  call it, so dropping the step fails `ReferenceSidecarTest` and `BlackAtTheBottomTest`.
- Glyph rendering has one table (`BoardRenderer.glyph`); the sidecar test reuses it rather than
  defining a second copy.

## Packaging and engine gotchas

- `versionCode` / `versionName` live in `app/build.gradle.kts`; the APK filename is derived from
  `versionName`.
- `packaging.jniLibs.useLegacyPackaging = true` is required. `PikafishEngine` execs
  `nativeLibraryDir/libpikafish.so`; AGP's default in-APK packaging leaves that directory empty and
  analysis reports 「引擎文件缺失」.
- Only `arm64-v8a` ships (`ndk.abiFilters`). A stale `jniLibs/x86_64/libpikafish.so` is in the tree
  but filtered out; there is no x86_64 emulator support.
- `libpikafish.so` and `pikafish.nnue` are a matched pair from one Pikafish release; swapping the
  network is rejected ("Network evaluation parameters compatible with the engine must be
  available"). The on-device cache is keyed on the network **SHA-256**, not its length.
- An engine recommendation becomes a move through `engine/Uci.toMove`, which requires the move to
  be a member of `Position.legalMoves()`. Do **not** gate on `Position.isLegal` — that only rejects
  a move that leaves the generals facing, so a rook moving diagonally or a zero-length move would
  pass. `UciTest` pins this, and `EngineRecommendationTest` runs a real desktop Pikafish when one is
  installed (it skips otherwise, since CI ships no host engine).
- `lint` is intentionally disabled; don't re-enable it to "fix" the build.
- The optional server engine must stay best-effort: `EngineRouter.tryServer` returns `null` on every
  failure instead of throwing, and `ServerEngine` puts every server move through the same
  `Uci.toMove`/`legalMoves()` gate as the local engine. The Android asset `pikafish.nnue` is a
  matched pair with the engine release; `server/Dockerfile` pins `Pikafish-2026-09-06`, so
  replacing the network means updating that tag too. `.github/workflows/server-image.yml`
  publishes `ghcr.io/jiangood/xiangqi-server` (`latest` + `vX.Y.Z` + `sha-*`, linux/amd64)
  when a `v*` tag is pushed.

## CI

`.github/workflows/ci.yml` runs on push to `main`, on PRs, and manually: tests first
(`:app:testDebugUnitTest`), then `:app:assembleDebug`, then uploads the debug APK.
