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

API:

    GET  /health                      -> {"ok": true, "engine": "..."}
    POST /analyse                     -> {"fen": "...", "depth": 18, "multipv": 1}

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
    """One long-lived UCI child process, serialised by a lock.

    A dedicated reader thread moves stdout into a queue so a hung or crashed engine can never
    block the HTTP handler forever; the lock is only held for one search at a time.
    """

    def __init__(self, binary, nnue, search_timeout=5.0):
        self.binary = binary
        self.nnue = nnue
        # No tuning knob: use the CPUs the container can see, capped so a big host does not
        # oversubscribe one personal engine.
        self.threads = max(1, min(8, os.cpu_count() or 1))
        self.search_timeout = search_timeout
        self.name = "Pikafish"
        self._lock = threading.Lock()
        self._process = None
        self._queue = None
        self._reader = None
        self._start()

    def _start(self):
        cwd = os.path.dirname(os.path.abspath(self.nnue))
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

        def pump():
            try:
                for line in self._process.stdout:
                    self._queue.put(line.rstrip("\n"))
            except Exception:
                pass
            finally:
                self._queue.put(None)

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

    def analyse(self, fen, depth, multipv):
        with self._lock:
            if self._process is None or self._process.poll() is not None:
                self._start()
            try:
                return self._search(fen, depth, multipv)
            except EngineTimeout:
                # A search over budget is not worth retrying: the HTTP client has already given
                # up by then. Kill the child so the next request starts clean and can answer.
                self._reset()
                raise
            except EngineError:
                # One retry on a fresh process: a crash must not take the endpoint down until
                # the next restart.
                self._reset()
                self._start()
                return self._search(fen, depth, multipv)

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
        self._reset()

    def healthy(self):
        process = self._process
        return process is not None and process.poll() is None


def make_handler(engine, max_depth):
    class Handler(BaseHTTPRequestHandler):
        server_version = "XiangqiServer/1.0"

        def do_GET(self):
            if self.path.rstrip("/") == "/health":
                alive = engine.healthy()
                self._answer(200 if alive else 503,
                             {"ok": alive, "engine": engine.name})
            else:
                self._answer(404, {"error": "not found"})

        def do_POST(self):
            if self.path.rstrip("/") != "/analyse":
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
            except (ValueError, TypeError, json.JSONDecodeError) as error:
                self._answer(400, {"error": str(error)})
                return
            try:
                self._answer(200, engine.analyse(fen, depth, multipv))
            except EngineError as error:
                self._answer(503, {"error": str(error)})
            except Exception as error:  # noqa: BLE001 - keep the endpoint up
                self._answer(500, {"error": repr(error)})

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
    parser.add_argument("--max-depth", type=int, default=20)
    parser.add_argument("--timeout", type=float, default=5.0)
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
        engine = Pikafish(binary, nnue, args.timeout)
    except (EngineError, OSError) as error:
        sys.exit("cannot start Pikafish: %s" % error)
    handler = make_handler(engine, max(1, args.max_depth))
    server = ThreadingHTTPServer((args.host, args.port), handler)

    def stop(_signum, _frame):
        # Stand in for Ctrl-C so `docker stop` closes the engine instead of orphaning it.
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, stop)

    sys.stderr.write(
        "Xiangqi server engine ready on http://%s:%d/analyse (%s, threads=%d, depth<=%d)\n"
        % (args.host, args.port, engine.name, engine.threads, args.max_depth)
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
