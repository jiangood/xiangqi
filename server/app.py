#!/usr/bin/env python3
"""Self-hosted server engine for the Xiangqi Advisor app.

The app keeps recognition on the phone (it takes ~100 ms) and, when the user turns on
"服务端引擎优先", sends only the FEN here. This process wraps a desktop Pikafish in UCI and answers
with the same fields the Android client needs: bestmove, per-line score/PV, depth and nodes.

Only the Python standard library is used, so there is nothing to pip install.

    # build/download a desktop Pikafish first, and put the matched network next to it
    python3 server/app.py --bin ./server/pikafish --nnue ./server/pikafish.nnue

    # phone on the same LAN
    python3 server/app.py --host 0.0.0.0

The engine child is started on the first request and released again after `--idle-timeout`
seconds without one (default 60), so a server nobody is using holds neither the NNUE network
nor the search hash in memory.

API:

    GET  /                            -> one plain-text line, so a browser shows the deploy worked
    GET  /health                      -> {"ok": true, "engine": "...", "state": "idle|ready|busy"}
    POST /analyse                     -> {"fen": "...", "depth": 18, "multipv": 1}
    POST /warmup                      -> {"ok": true, "state": "ready", ...}

The response is documented in server/README.md.
"""

import argparse
import json
import os
import queue
import shutil
import signal
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
MAX_BODY = 8 * 1024
MAX_MULTIPV = 4
# Decimal digits are allowed inside a FEN rank; 0 is not, and neither is anything outside this
# set (which also makes UCI/stdin injection impossible: no spaces beyond the two separators).
FEN_CHARS = set("rnbakcpRNBAKCP123456789/")


def validate_fen(fen):
    """Cheap structural check; Pikafish itself rejects positions it cannot play."""
    if not isinstance(fen, str) or len(fen) > 120:
        return False
    parts = fen.split()
    if len(parts) < 2 or parts[1] not in ("w", "b"):
        return False
    if any(ch not in FEN_CHARS for ch in parts[0]):
        return False
    rows = parts[0].split("/")
    if len(rows) != 10:
        return False
    for row in rows:
        width = 0
        for ch in row:
            if ch.isdigit():
                n = int(ch)
                if n < 1 or n > 9:
                    return False
                width += n
            else:
                width += 1
        if width != 9:
            return False
    return True


def resolve_threads(requested, auto_threads, max_threads):
    """Thread count for one request: 0/absent means the server's own default."""
    value = int(requested or 0)
    if value <= 0:
        return max(1, auto_threads)
    return max(1, min(value, max(1, max_threads)))


def parse_info(line):
    """Extract the fields the app uses from one UCI `info` line."""
    tokens = line.split()
    info = {"depth": 0, "nodes": 0, "scoreCp": None, "mateIn": None,
            "pv": [], "multipv": 1}
    i = 0
    while i < len(tokens):
        token = tokens[i]
        try:
            if token == "depth" and i + 1 < len(tokens):
                info["depth"] = int(tokens[i + 1])
                i += 2
                continue
            if token == "nodes" and i + 1 < len(tokens):
                info["nodes"] = int(tokens[i + 1])
                i += 2
                continue
            if token == "multipv" and i + 1 < len(tokens):
                info["multipv"] = int(tokens[i + 1])
                i += 2
                continue
            if token == "score" and i + 2 < len(tokens):
                kind, value = tokens[i + 1], int(tokens[i + 2])
                if kind == "cp":
                    info["scoreCp"] = value
                elif kind == "mate":
                    info["mateIn"] = value
                i += 3
                continue
            if token == "pv":
                info["pv"] = tokens[i + 1:]
                break
        except ValueError:
            # A truncated line is not worth failing a search over; keep what was parsed.
            break
        i += 1
    return info


class EngineError(RuntimeError):
    pass


class EngineTimeout(EngineError):
    pass


class Pikafish:
    """One reusable UCI child process, serialised by a lock.

    A dedicated reader thread moves stdout into a queue so a hung or crashed engine can never
    block the HTTP handler forever; the lock is only held for one search at a time.

    The child is lazy: it is spawned by the first analyse() (or after a crash) and a background
    watcher kills it once it has been idle for ``idle_timeout`` seconds. That keeps an unused
    server at a few MB of Python instead of the engine's NNUE + hash footprint.
    """

    def __init__(self, binary, nnue, search_timeout=5.0, idle_timeout=60.0, max_threads=64):
        self.binary = binary
        self.nnue = nnue
        # Auto is only the fallback: when the phone sends `threads` we use that instead, up to
        # max_threads. Capping auto keeps an idle personal engine from grabbing a huge host.
        self.auto_threads = max(1, min(8, os.cpu_count() or 1))
        self.max_threads = max(1, max_threads)
        self.threads = self.auto_threads
        self.search_timeout = search_timeout
        self.idle_timeout = max(0.0, idle_timeout or 0.0)
        self.name = "Pikafish"
        self._lock = threading.Lock()
        self._process = None
        self._queue = None
        self._reader = None
        self._searching = False
        self._closed = False
        self._last_used = time.monotonic()
        self._idle_stop = threading.Event()
        self._idle_thread = None
        if self.idle_timeout > 0:
            self._idle_thread = threading.Thread(
                target=self._release_when_idle, name="pikafish-idle", daemon=True)
            self._idle_thread.start()

    def _start(self):
        if self._closed:
            raise EngineError("engine is shutting down")
        # A half-dead child from a crash or a failed handshake is not reusable.
        self._reset()
        cwd = os.path.dirname(os.path.abspath(self.nnue))
        try:
            self._process = subprocess.Popen(
                [self.binary],
                cwd=cwd,
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                encoding="utf-8",
                errors="replace",
                bufsize=1,
            )
            self._queue = queue.Queue()
            # Bind the child and its queue so an idle release + restart cannot make an old
            # reader thread read the *new* process's stdout.
            process = self._process
            output = self._queue

            def pump():
                try:
                    for line in process.stdout:
                        output.put(line.rstrip("\n"))
                except Exception:
                    pass
                finally:
                    output.put(None)

            self._reader = threading.Thread(target=pump, daemon=True)
            self._reader.start()

            self._send("uci")
            while True:
                line = self._next(10.0)
                if line is None:
                    raise EngineError("engine exited before uciok")
                if line.startswith("id name "):
                    self.name = line[len("id name "):].strip()
                if line == "uciok":
                    break
            self._send("setoption name Threads value %d" % self.threads)
            self._send("setoption name NumaPolicy value none")
            if os.path.isfile(self.nnue):
                self._send("setoption name EvalFile value %s" % os.path.abspath(self.nnue))
            self._send("isready")
            while True:
                line = self._next(30.0)
                if line is None:
                    raise EngineError("engine exited before readyok (network mismatch?)")
                if line == "readyok":
                    break
        except OSError as error:
            self._reset()
            raise EngineError("cannot start engine: %s" % error) from error
        except BaseException:
            # Never keep a child that did not reach readyok: the next request would keep
            # talking to a broken engine instead of trying a fresh process.
            self._reset()
            raise

    def _send(self, command):
        process = self._process
        if process is None or process.poll() is not None:
            raise EngineError("engine process is not running")
        process.stdin.write(command + "\n")
        process.stdin.flush()

    def _next(self, timeout):
        try:
            return self._queue.get(timeout=timeout)
        except queue.Empty:
            raise EngineTimeout("engine timed out after %.1fs" % timeout)

    def _reset(self):
        process = self._process
        self._process = None
        if process is not None:
            try:
                process.kill()
            except Exception:
                pass
            try:
                process.wait(timeout=2)
            except Exception:
                pass

    def _apply_threads(self, threads):
        """Switch the engine to the client's thread count (0/None keeps the auto default)."""
        target = resolve_threads(threads, self.auto_threads, self.max_threads)
        if target == self.threads:
            return
        self._send("setoption name Threads value %d" % target)
        # Pikafish rebuilds its thread pool on the option; readyok confirms it is usable again.
        self._send("isready")
        while True:
            line = self._next(30.0)
            if line is None:
                raise EngineError("engine exited while switching threads")
            if line == "readyok":
                break
        self.threads = target

    def analyse(self, fen, depth, multipv, threads=0):
        with self._lock:
            self._searching = True
            try:
                if self._closed:
                    raise EngineError("engine is shutting down")
                if self._process is None or self._process.poll() is not None:
                    self._start()
                try:
                    self._apply_threads(threads)
                    return self._search(fen, depth, multipv)
                except EngineTimeout:
                    # A search over budget is not worth retrying: the HTTP client has already
                    # given up by then. Kill the child so the next request starts clean and
                    # can answer.
                    self._reset()
                    raise
                except EngineError:
                    # One retry on a fresh process: a crash must not take the endpoint down
                    # until the next restart.
                    self._reset()
                    self._start()
                    self._apply_threads(threads)
                    return self._search(fen, depth, multipv)
            finally:
                self._searching = False
                self._last_used = time.monotonic()

    def warm(self, threads=0):
        """Start the child (which loads the NNUE) without searching.

        The app calls this at startup so the first real 支招 does not pay the cold start. Returns
        how long the warm-up took, in milliseconds.
        """
        with self._lock:
            if self._closed:
                raise EngineError("engine is shutting down")
            started = time.monotonic()
            if self._process is None or self._process.poll() is not None:
                self._start()
            self._apply_threads(threads)
            self._last_used = time.monotonic()
            return int((time.monotonic() - started) * 1000)

    def _release_when_idle(self):
        """Kill the child once it has not been asked for anything for ``idle_timeout``."""
        interval = max(0.5, min(5.0, self.idle_timeout / 2.0))
        while not self._idle_stop.wait(interval):
            if self._process is None:
                continue
            if time.monotonic() - self._last_used < self.idle_timeout:
                continue
            # A search holds the lock for its whole duration; never race one. If the lock is
            # busy, the clock simply starts over when that request finishes.
            if not self._lock.acquire(blocking=False):
                continue
            try:
                if self._process is None:
                    continue
                if time.monotonic() - self._last_used < self.idle_timeout:
                    continue
                self._reset()
                sys.stderr.write(
                    "engine released after %g s idle; the next request starts it again\n"
                    % self.idle_timeout)
            finally:
                self._lock.release()

    def _search(self, fen, depth, multipv):
        started = time.monotonic()
        # Discard everything the previous search left behind.
        while True:
            try:
                self._queue.get_nowait()
            except queue.Empty:
                break
        self._send("setoption name MultiPV value %d" % multipv)
        self._send("position fen " + fen)
        self._send("go depth %d" % depth)
        bestmove = None
        ponder = None
        by_line = {}
        deadline = time.monotonic() + self.search_timeout
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise EngineTimeout("search exceeded %.1fs" % self.search_timeout)
            line = self._next(remaining)
            if line is None:
                raise EngineError("engine exited during search")
            if line.startswith("info "):
                info = parse_info(line)
                if info["pv"]:
                    by_line[info["multipv"]] = info
            elif line.startswith("bestmove"):
                tokens = line.split()
                bestmove = tokens[1] if len(tokens) > 1 else None
                if len(tokens) > 3 and tokens[2] == "ponder":
                    ponder = tokens[3]
                break
        elapsed_ms = int((time.monotonic() - started) * 1000)

        lines = []
        for index in sorted(by_line):
            info = by_line[index]
            lines.append({
                "multipv": index,
                "depth": info["depth"],
                "scoreCp": info["scoreCp"],
                "mateIn": info["mateIn"],
                "move": info["pv"][0],
                "pv": info["pv"],
            })
        depth_seen = max([info["depth"] for info in by_line.values()] or [depth])
        nodes = max([info["nodes"] for info in by_line.values()] or [0])
        no_moves = bestmove in (None, "(none)", "0000")
        return {
            "engine": "服务端 " + self.name,
            "depth": depth_seen,
            "nodes": nodes,
            "timeMs": elapsed_ms,
            "bestmove": bestmove,
            "ponder": ponder,
            "noLegalMoves": no_moves,
            "lines": lines,
        }

    def close(self):
        self._closed = True
        self._idle_stop.set()
        thread = self._idle_thread
        if thread is not None and thread is not threading.current_thread():
            thread.join(timeout=2.0)
        self._reset()

    def status(self):
        """Snapshot for /health. The HTTP service is up even when the engine is released."""
        process = self._process
        running = process is not None and process.poll() is None
        idle_seconds = None
        if running:
            idle_seconds = max(0, int(time.monotonic() - self._last_used))
        if not running:
            state = "idle"
        elif self._searching:
            state = "busy"
        else:
            state = "ready"
        return {
            "engine": self.name,
            "state": state,
            "running": running,
            "threads": self.threads,
            "idleSeconds": idle_seconds,
            "idleReleaseSeconds": self.idle_timeout if self.idle_timeout else None,
        }


def make_handler(engine, max_depth):
    class Handler(BaseHTTPRequestHandler):
        server_version = "XiangqiServer/1.0"

        def do_GET(self):
            path = self.path.rstrip("/")
            if not path:
                # One text line so opening the server root in a browser proves the deploy worked.
                self._text(200, "相棋服务器已部署 · Xiangqi server is up")
            elif path == "/health":
                payload = engine.status()
                payload["ok"] = True
                self._answer(200, payload)
            else:
                self._answer(404, {"error": "not found"})

        def do_POST(self):
            path = self.path.rstrip("/")
            if path == "/warmup":
                self._warmup()
                return
            if path != "/analyse":
                self._answer(404, {"error": "not found"})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if length <= 0 or length > MAX_BODY:
                    raise ValueError("invalid body length")
                request = json.loads(self.rfile.read(length).decode("utf-8"))
                fen = request.get("fen")
                if not validate_fen(fen):
                    raise ValueError("invalid fen")
                depth = int(request.get("depth", 16))
                depth = max(1, min(depth, max_depth))
                multipv = int(request.get("multipv", 1))
                multipv = max(1, min(multipv, MAX_MULTIPV))
                threads = int(request.get("threads", 0))
            except (ValueError, TypeError, json.JSONDecodeError) as error:
                self._answer(400, {"error": str(error)})
                return
            try:
                self._answer(200, engine.analyse(fen, depth, multipv, threads))
            except EngineError as error:
                self._answer(503, {"error": str(error)})
            except Exception as error:  # noqa: BLE001 - keep the endpoint up
                self._answer(500, {"error": repr(error)})

        def _warmup(self):
            """Start the engine without searching; the app uses this at startup."""
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if length < 0 or length > MAX_BODY:
                    raise ValueError("invalid body length")
                threads = 0
                if length:
                    request = json.loads(self.rfile.read(length).decode("utf-8"))
                    threads = int(request.get("threads", 0))
            except (ValueError, TypeError, json.JSONDecodeError) as error:
                self._answer(400, {"error": str(error)})
                return
            try:
                elapsed_ms = engine.warm(threads)
            except EngineError as error:
                self._answer(503, {"error": str(error)})
                return
            except Exception as error:  # noqa: BLE001 - keep the endpoint up
                self._answer(500, {"error": repr(error)})
                return
            payload = engine.status()
            payload["ok"] = True
            payload["timeMs"] = elapsed_ms
            self._answer(200, payload)

        def _text(self, status, text):
            body = (text + "\n").encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _answer(self, status, payload):
            body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, fmt, *args):
            sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    return Handler


def resolve_file(explicit, name, env_name):
    """Accept an explicit path, an env path, or a file next to this script, in that order."""
    candidates = [explicit, os.environ.get(env_name, ""), os.path.join(HERE, name)]
    for candidate in candidates:
        if candidate and os.path.isfile(candidate):
            return os.path.abspath(candidate)
    if shutil.which(name):
        return shutil.which(name)
    return None


def main():
    parser = argparse.ArgumentParser(description="Self-hosted Pikafish for Xiangqi Advisor")
    parser.add_argument("--host", default=os.environ.get("XIANGQI_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("XIANGQI_PORT", "8765")))
    parser.add_argument("--bin", default=os.environ.get("PIKAFISH_BIN", ""))
    parser.add_argument("--nnue", default=os.environ.get("PIKAFISH_NNUE", ""))
    parser.add_argument("--max-depth", type=int, default=30)
    parser.add_argument("--timeout", type=float, default=10.0)
    parser.add_argument("--max-threads", type=int, default=64,
                        help="upper bound for the threads the phone may request")
    parser.add_argument(
        "--idle-timeout", type=float,
        default=float(os.environ.get("XIANGQI_IDLE_TIMEOUT", "60")),
        help="release the engine after this many idle seconds (0 keeps it warm)")
    args = parser.parse_args()

    binary = resolve_file(args.bin, "pikafish", "PIKAFISH_BIN")
    if not binary:
        parser.error(
            "Pikafish not found. Build it from source and pass --bin, or put a `pikafish`\n"
            "executable next to this script. See server/README.md."
        )
    nnue = resolve_file(args.nnue, "pikafish.nnue", "PIKAFISH_NNUE")
    if not nnue:
        parser.error(
            "pikafish.nnue not found. Copy app/src/main/assets/engine/pikafish.nnue next to\n"
            "the engine, or pass --nnue. It must match the engine release."
        )

    try:
        engine = Pikafish(binary, nnue, args.timeout, args.idle_timeout, args.max_threads)
    except (EngineError, OSError) as error:
        sys.exit("cannot start Pikafish: %s" % error)
    handler = make_handler(engine, max(1, args.max_depth))
    server = ThreadingHTTPServer((args.host, args.port), handler)

    def stop(_signum, _frame):
        # Stand in for Ctrl-C so `docker stop` closes the engine instead of orphaning it.
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, stop)

    sys.stderr.write(
        "Xiangqi server engine ready on http://%s:%d/analyse"
        " (%s, threads auto=%d max=%d, depth<=%d, %s)\n"
        % (args.host, args.port, engine.name, engine.auto_threads, engine.max_threads,
           args.max_depth,
           "released after %g s idle" % args.idle_timeout
           if args.idle_timeout > 0 else "kept warm between requests")
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        engine.close()


if __name__ == "__main__":
    main()
