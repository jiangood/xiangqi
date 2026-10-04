---
name: Screenshot Regression
description: 从已连接的 Android 手机用 adb 截屏，Agent 看图识别盘面，经用户确认后把截图和 FEN 侧车加入 app/src/test/resources/val/ 并跑 :app:testDebugUnitTest。当用户说「从手机截屏」「取一张手机截图」「把这张图加入单元测试/回归」「加一张验证图」时使用。
---

# 手机截屏 → 识别 → 入回归

把一张真机截图变成一条人工确认过金标准的识别回归：**截屏 → 看图识别 → 用户确认 → 进 `val/` 并写侧车 → 跑单测**。

识别由 Agent 自己看图完成（不是跑仓库识别器）。仓库识别器在最后一步 `ReferenceSidecarTest` 里才出场，用它去读这张图、要求与侧车一致——所以这一步同时是「这条回归生效了」和「识别器认得这张图吗」的验证。

所有命令都在仓库根目录 `D:\ws\xiangqi` 下执行。

## 0. 先决条件

- 手机已连上 adb（USB 或无线调试）。`adb` 不在 PATH 时脚本会自动去 `ANDROID_HOME`、`local.properties` 的 `sdk.dir`、`%LOCALAPPDATA%\Android\Sdk` 里找。
- 手机屏幕已停在想要识别的棋局画面上（先让游戏显示该局面，再截屏）。

## 1. 连接 adb 并截图

先看设备：

```powershell
.\ .opencode\skills\screenshot-regression\scripts\capture.ps1 -List
```

确认有 `device` 状态后，先用脚本算出这张图在 `val/` 里的数字序号，再拿它当文件名截图：

```powershell
$name = python .\.opencode\skills\screenshot-regression\scripts\next_name.py
.\ .opencode\skills\screenshot-regression\scripts\capture.ps1 -Name $name
```

`$name` 是 `val/` 里下一个空闲序号：从 `1` 起（目录里旧的手写名不参与计数），补零位数随图片总数增长——几张用 `1`、`2`；几十张用 `01`、`02`；几百张用 `001`、`002`。**别手数，跑脚本。**

脚本把 PNG 写到 `D:\ws\xiangqi\screenshot\<name>.png`，并在最后一行打印绝对路径。常见变体：

- 设备没连上：`-Connect 192.168.1.23:5555`（无线调试），或 `-StartServer`。
- 多台设备：`-Serial <serial>`。

`screenshot/` 是暂存目录，已在 `.gitignore` 里；确认通过后图会被**移动**到测试目录，不会留下副本。

## 2. Agent 看图识别

用 `read` 工具打开刚写下的 PNG（它会直接把图片给模型看）。然后在整张手机截图里找到棋盘，逐点读出盘面。**不要用仓库识别器代替这一步。**

必须产出三样，且互相自洽：

1. **FEN 盘面部分**（只到第 10 段，如 `2R6/5P3/3k5/9/9/5r3/9/9/9/5K3`）
2. **文字盘面**（10 行，rank 0 在最先）
3. **棋子数**

### 硬规则

- 棋盘永远写 **10 段**，每段展开正好 9 个点，空格用数字。
- **rank 0 = 黑方底线**（有 `将`/`士`/`象` 的那一侧），rank 9 = 红方底线。**不管截图里红方在上还是在下**，FEN 都按黑方在前的固定顺序写。
- 大写 = 红方 `K A B N R C P`，小写 = 黑方 `k a b n r c p`。
- 只输出棋子和空格，不要多写段；总子数一般 ≤ 32，双方各恰好一个将/帅（除非局面本身非法）。

### FEN 字母 ↔ 棋子汉字（与 `BoardRenderer.glyph` 同一张表）

| 红（大写） | 黑（小写） | 棋子 |
|---|---|---|
| `K` 帅 | `k` 将 | 将/帅 |
| `A` 仕 | `a` 士 | 士/仕 |
| `B` 相 | `b` 象 | 象/相 |
| `N` 傌 | `n` 馬 | 马 |
| `R` 俥 | `r` 車 | 车 |
| `C` 炮 | `c` 砲 | 炮 |
| `P` 兵 | `p` 卒 | 兵/卒 |

### 自检（用来看朝向和漏读）

- **九宫/河界**：帅/将和仕/士出不了各自九宫，相/象过不了河。若你的读法让某个限制子出现在对方半场，多半是上下颠倒了——翻过来再读一遍。
- **两将照面**：若将帅同列且中间无子，这个局面不合法，重读。
- **拿起的子**：游戏会把选中的子放大、向上抬一点。仍要读出它的汉字（`picked_up_pawn.png` / `picked_up_general.png` 就是这类）。不要因为它位置略偏就当成空格。
- 拿不准的格子单独列出来，别蒙。

### 展示给用户

写出 FEN 盘面 + 用 `．`（全角，U+FF0E）表示空点的文字盘面 + 棋子数，以及任何不确定的格子。例：

```
2R6/5P3/3k5/9/9/5r3/9/9/9/5K3   （5 子）

 0 ． ． 俥 ． ． ． ． ． ．
 1 ． ． ． ． ． 兵 ． ． ．
 2 ． ． ． 将 ． ． ． ． ．
 3 ． ． ． ． ． ． ． ． ．
 4 ． ． ． ． ． ． ． ． ．
 5 ． ． ． ． ． 車 ． ． ．
 6 ． ． ． ． ． ． ． ． ．
 7 ． ． ． ． ． ． ． ． ．
 8 ． ． ． ． ． ． ． ． ．
 9 ． ． ． ． ． 帅 ． ． ．
```

### 在原图上标注（给用户看）

光给文字盘面对不上号。用 `annotate.py` 把读出的盘面**画回原图**：绿色格线、空点画青色小圆、棋子画成汉字——**红方棋子用红字，黑方棋子用黑字**（就是 `BoardRenderer.glyph` 那张表，字号是原来的一半）。读错的格子会一眼看出来——汉字和底下的棋子对不上。

```powershell
python .\.opencode\skills\screenshot-regression\scripts\annotate.py `
  --image ".\screenshot\$name.png" `
  --board "4r4/3k1P3/9/9/9/9/9/9/9/5K3" `
  --out ".\screenshot\${name}_annotated.png"
```

- 盘线默认用 App 的 `BoardGeometry.DEFAULT` 屏幕比例。真机图对不上时，用 `--origin-x/--origin-y/--step-x/--step-y` 微调（值都是屏幕比例，不是像素）。
- 截图里红方在上（rank 0 落在屏幕下方）时加 `--flipped`。
- 生成后在第 3 步用 `browser.preview` 把 `*_annotated.png` 给用户看。

## 3. 让用户确认

用 `question` 工具把上面的盘面摆出来，问识别是否正确。选项：**正确** / **有误（指出哪一格）** / **重新截屏**。同时用 `browser.preview` 把 `*_annotated.png` 展示给用户对照。

- 有误：按用户说的改，重新展示，再确认。局部错误就局部改，别整盘重读。
- 重新截屏：回第 1 步，重算序号再截（这张图还没进 `val/`，脚本会给出同一个号；先把画面稳定下来）。
- **只有用户明确说「正确」才进入下一步。**

## 4. 移入测试目录并写侧车

测试目录是 **`app/src/test/resources/val/`**（以 `app/src/test/java/verify/Fixtures.java` 的 `valDir()` 为准，别硬编码成别的名字）。

移动图片（保持 `.png`，文件名就是第 1 步算出的序号）：

```powershell
Move-Item ".\screenshot\$name.png" ".\app\src\test\resources\val\$name.png"
```

> 为什么默认 `.png`：`Fixtures.references()` 批量扫描只收 `val/*.jpg`，而 `OpeningsAndEndgamesTest` 断言**整目录恰好只有一张图读成开局**。新图若存成 `.jpg` 且是开局，会直接把这个断言打挂。`ReferenceSidecarTest` 对 `.png`/`.jpg` 都收，所以 `.png` 已经够了。只有明确想让这张图进批量断言时才用 `.jpg`。

用脚本生成侧车，`--board` 就是第 2 步的 FEN 盘面部分（脚本同时生成文字盘面，保证两者一致）：

```powershell
python .\.opencode\skills\screenshot-regression\scripts\write_sidecar.py `
  --board "4r4/3k1P3/9/9/9/9/9/9/9/5K3" `
  --out ".\app\src\test\resources\val\$name.txt"
```

- 每人一局、无法从静态图判断轮到谁，`--side` 默认 `w`；`ReferenceSidecarTest` 只用第 1 段的盘面部分，所以这不影响判定。
- 侧车格式：第 1 行 FEN `... w - - 0 1`，第 2 行空行，第 3–12 行是 rank 0–9、行号右对齐两列、9 个空格分隔字形，空点用全角 `．`。

## 5. 跑单元测试

先只跑侧车回归，快：

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "verify.ReferenceSidecarTest"
```

通过后再跑完整门禁确认没连带打挂别的：

```powershell
.\gradlew.bat :app:testDebugUnitTest
```

结果处理：

- **通过**：完成。把新加的 `val/<name>.png` 和 `val/<name>.txt` 一起提交。
- **失败**：`ReferenceSidecarTest` 会在 `val/` 下写 `<name>.actual.txt`（git 忽略），里面是仓库识别器实际读到的盘面。把它和你的侧车并排比：
  - 只有个别格不同、且是你读错 → 回第 3 步再确认后修正侧车（用 `--force` 覆盖），重跑。
  - 识别器明显读错/漏读而人眼确认你没错 → 这是识别代码的 bug，报告给用户，不要为了过测去改金标准。
  - 若同时出现 `val/` 里已有文件的问题，先确认不是你新加的图引起的。

## 失败与边界

- adb 找不到或设备 `unauthorized`：按脚本报错处理，别继续往下走。
- 截图里没有棋盘 / 局面残缺 / 严重遮挡：让用户重新截屏，不要强行凑一个 FEN。
- 用户说识别对、但 `ReferenceSidecarTest` 挂了：以「人眼确认」为准把两者差异讲清楚，由用户决定是修识别器还是重拍图。
- 图片处理用**移动**不是复制，避免 `val/` 里出现同名两份来源。

## 附：文件速查

- 截图脚本：`.opencode/skills/screenshot-regression/scripts/capture.ps1`（`-List` / `-Name` / `-Serial` / `-Connect` / `-OutDir` / `-StartServer`）
- 序号脚本：`.opencode/skills/screenshot-regression/scripts/next_name.py`（算出 `val/` 里下一个数字序号，按图片总数补零）
- 侧车脚本：`.opencode/skills/screenshot-regression/scripts/write_sidecar.py`（`--board` / `--out` / `--side` / `--force`）
- 标注脚本：`.opencode/skills/screenshot-regression/scripts/annotate.py`（`--image` / `--board` / `--out` / `--flipped` / `--origin-*` / `--step-*`）
- 测试目录：`app/src/test/resources/val/`
- 侧车测试：`app/src/test/java/verify/ReferenceSidecarTest.java`
- 单元测试命令：`.\gradlew.bat :app:testDebugUnitTest`
