# 服务端引擎（可选）

手机端识别仍然是本地做的（约 100 ms），这个服务只接收 **FEN**（约 60 字节），用桌面版
Pikafish 搜索后把着法、评分和 PV 返回给 App。它解决的是「手机算力有限、想要更深/更强的搜索」，
不承担截图识别，所以带宽和隐私代价都很小。

App 里在「设置 → 服务端引擎优先」打开并填上地址即可；请求失败、超时或返回非法着法时，App 会
直接报错并停止这次分析，**不会**回退本机引擎——想用本机就把这个开关关掉。这样远程的深度和
强度设置不会被一次失败悄悄替换成本机结果。

## 用容器跑（推荐）

镜像发布在 GHCR：`ghcr.io/jiangood/xiangqi-server:latest`（linux/amd64）。推送 `v*` tag 时，
`.github/workflows/server-image.yml` 会发布 `latest`、`vX.Y.Z` 和 `sha-<短 sha>`。

> tag 要用用户身份 push；`publish-release.yml` 用 `GITHUB_TOKEN` 创建的 tag 不会触发新的
> workflow，所以那种情况需要手动 `git push` 同名 tag，或在发布流程里另外调用这个 workflow。

```bash
# 1) 拉取并启动
docker compose -f server/docker-compose.yml pull
docker compose -f server/docker-compose.yml up -d

# 2) 看日志 / 自测
docker compose -f server/docker-compose.yml logs -f
curl -s http://127.0.0.1:8765/health
curl -s http://127.0.0.1:8765/        # 浏览器打开也行，就一行「已部署」文字
```

如果 GHCR package 是私有的，先登录（PAT 需要 `read:packages`），或者到 package 设置里改成
public：

```bash
echo "$GHCR_PAT" | docker login ghcr.io -u jiangood --password-stdin
```

容器不需要额外环境变量；引擎线程数按容器可见 CPU 自动取（最多 8）。改端口就改
`server/docker-compose.yml` 的映射，改完执行 `docker compose -f server/docker-compose.yml up -d`。
如果只想在服务器本机访问，把端口映射改成 `"127.0.0.1:8765:8765"`。

### 本地构建镜像

改动 `server/` 后不经过 GHCR、直接在本机构建时：

```bash
docker build -f server/Dockerfile -t ghcr.io/jiangood/xiangqi-server:latest .
docker compose -f server/docker-compose.yml up -d
```

Dockerfile 固定 `Pikafish-2026-09-06`，与 App 自带的
`app/src/main/assets/engine/pikafish.nnue` 配套；换成别的引擎版本时 NNUE 也要一起换，否则引擎
会拒绝启动。

## 手机端设置

1. 主界面「设置」勾选「服务端引擎优先」；
2. 「服务端地址」填 `http://<服务器 IP>:8765`（填到端口即可，`/analyse` 会自动补上；不要填 `/health`）；
3. 点悬浮窗「支招」或选图分析。结果里的「引擎」一行会显示 `服务端 Pikafish ...`；如果显示本机
   Pikafish 的版本号，说明服务端请求没成功，已经回退。

> 手机和服务器要在同一网络，且服务器防火墙放行 8765。服务没有鉴权，只建议在可信局域网使用；
> App 也允许明文 HTTP（地址是运行时填的，无法按域名白名单）。跨公网请用 HTTPS 反向代理并加访问控制。

## 不用容器：直接在宿主机跑

需要 Python 3.8+、一个 **Linux 版** Pikafish 和配套的 `pikafish.nnue`。仓库里只有 Android 的
`libpikafish.so`，不能直接在服务器上运行；NNUE 网络可以直接复用：

```bash
# 从官方仓库编译桌面引擎（版本要和网络配对；镜像用的就是这个 tag）
git clone --depth 1 --branch Pikafish-2026-09-06 \
  https://github.com/official-pikafish/Pikafish.git
cd Pikafish/src
make -j build ARCH=x86-64-sse41-popcnt
cp pikafish /path/to/xiangqi/server/pikafish

# 网络必须与引擎同一发布版本；App 自带的这份就是当前引擎配套的
cp app/src/main/assets/engine/pikafish.nnue /path/to/xiangqi/server/pikafish.nnue

python3 server/app.py --host 0.0.0.0
```

也可以全部用环境变量：`PIKAFISH_BIN`、`PIKAFISH_NNUE`、`XIANGQI_HOST`、`XIANGQI_PORT`、
`XIANGQI_IDLE_TIMEOUT`（秒，默认 60；`0` 表示常驻不释放）。

## 接口

`GET /`

返回一行纯文本，浏览器打开服务地址就能确认部署成功（手机端不使用）：

```
相棋服务器已部署 · Xiangqi server is up
```

`POST /analyse`

```json
{"fen": "rnbakabnr/9/... w - - 0 1", "depth": 18, "multipv": 1, "threads": 8}
```

`depth` 会被限制在 `1..--max-depth`（默认 30），`multipv` 限制在 `1..4`。`threads` 可选，由手机端
指定服务端用多少线程：`0` 或省略表示服务器按自身核心数自动（最多 8），上限由 `--max-threads`
控制（默认 64）。每次线程数变化会先 `setoption name Threads` 并等 `readyok`，再开始搜索。成功时返回：

```json
{
  "engine": "服务端 Pikafish 2026-...",
  "depth": 18,
  "nodes": 1234567,
  "timeMs": 420,
  "bestmove": "h2e2",
  "ponder": "b9c7",
  "noLegalMoves": false,
  "lines": [
    {"multipv": 1, "depth": 18, "scoreCp": 27, "mateIn": null,
     "move": "h2e2", "pv": ["h2e2", "b9c7"]}
  ]
}
```

- `scoreCp` / `mateIn` 是**行棋方视角**的分数，和本机引擎一致；
- `noLegalMoves` 为 true 表示 `bestmove (none)`（将死/困毙），App 显示「没有走法」；
- 出错返回非 2xx 和 `{"error": "..."}`。选了服务端的 App 会直接报错并停止这次分析，不回退本机；
- 服务端逐条校验 FEN 的 10 行、9 列、行棋方和允许字符，也在把 FEN 写进引擎 stdin 前拒绝了
  换行等控制字符（否则可以注入额外 UCI 命令）。

`POST /warmup`

请求体可以为空，也可以带 `{"threads": 8}`（0/省略 = 由服务器决定）。只启动引擎、按请求设置线程数
并加载 NNUE，不做搜索，用于提前预热：

```json
{"ok": true, "engine": "Pikafish 2026-...", "state": "ready", "running": true,
 "threads": 8, "idleSeconds": 0, "idleReleaseSeconds": 60.0, "timeMs": 312}
```

App 在进程启动时（`AdvisorApp.onCreate`）后台调用一次，这样第一次「支招」不用再等引擎冷启动；
预热失败不会弹出任何提示（真正的搜索会再报一次错），没启用服务端时也不会发请求。

`GET /health` 无需鉴权，可以用作存活探针。服务本身一直在线，但引擎只在需要时启动：

```json
{"ok": true, "engine": "Pikafish 2026-...", "state": "idle",
 "running": false, "threads": 8, "idleSeconds": null, "idleReleaseSeconds": 60.0}
```

- `state` 为 `idle`（引擎已释放，下一次 `/analyse` 会自动拉起）、`ready`（引擎常驻待命）
  或 `busy`（正在搜索）；
- `threads` 是引擎当前使用的线程数（未运行时保留上一次的值）；
- 正常运行时始终返回 HTTP 200——空闲也是健康状态，探针不应因此重启容器；
- `idleSeconds` 是引擎已闲置的秒数（未运行时为 `null`），`idleReleaseSeconds` 是配置的
  释放阈值（关闭释放时为 `null`）。

## 安全与并发

- 默认绑定 `127.0.0.1`；容器里绑定 `0.0.0.0`，只有 `docker compose` 发布端口后外部才可达。
  **服务没有鉴权**，所以只建议在可信局域网使用；跨公网时请放在 HTTPS 反向代理后面并加访问控制。
- 一个引擎进程串行处理搜索（Pikafish 的 UCI 流不是并发安全的）。单人使用足够；多人共用时
  每个请求会排队，可以起多个服务进程 + 前置负载均衡。
- 引擎崩溃或搜索超时会重启一次再重试，仍失败则返回 503。单次搜索默认上限 10 秒
  （`--timeout`），短于 App 的 12 秒读取超时，这样超时以 503 返回而不是把客户端拖死。
- **空闲释放**：引擎进程是按需启动的；连续 `--idle-timeout` 秒（默认 60）没有分析请求后
  会被回收，NNUE 网络、搜索哈希和线程一并释放，只剩下几 MB 的 Python 进程。空闲后第一次
  `/analyse` 需要重新加载引擎（通常几百毫秒，仍远小于 App 的 12 秒超时）。服务器长期没人用时
  内存占用接近 0；不想承担冷启动延迟可以设 `--idle-timeout 0` 让引擎常驻。
- 请求体上限 8 KB；容器以非 root 用户运行，`docker stop` 会收到 SIGTERM 并关闭引擎。

## 测试

```bash
python3 -m unittest discover -s server -v
```

覆盖 FEN 校验（含换行注入）和 UCI `info` 行解析。Android 侧的 JSON 解析与回退由
`app/src/test/java/com/happy/xiangqi/engine/ServerEngineTest.java` 在 `:app:testDebugUnitTest`
里跑，它用本地 `ServerSocket` 桩返回固定响应，不需要真的引擎。
