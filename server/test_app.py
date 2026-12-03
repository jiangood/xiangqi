import json
import threading
import unittest
import urllib.request

from app import EngineError, Pikafish, make_handler, parse_info, resolve_threads, validate_fen
from http.server import ThreadingHTTPServer

START = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1"


class ValidateFenTest(unittest.TestCase):
    def test_accepts_start_position(self):
        self.assertTrue(validate_fen(START))

    def test_accepts_black_to_move(self):
        self.assertTrue(validate_fen(START.replace(" w ", " b ")))

    def test_rejects_missing_side_to_move(self):
        self.assertFalse(validate_fen(START.split(" ")[0]))

    def test_rejects_wrong_rank_count(self):
        self.assertFalse(validate_fen("rnbakabnr/9/9/9/9/9/9/9/9 w"))

    def test_rejects_row_that_is_not_nine_files(self):
        self.assertFalse(validate_fen("rnbakabnrr/9/9/9/9/9/9/9/9/9 w"))

    def test_rejects_zero_digit(self):
        self.assertFalse(validate_fen("rnbakabnr/9/9/9/9/9/9/9/9/90 w"))

    def test_rejects_newline_injection(self):
        self.assertFalse(validate_fen(START.split(" ")[0] + "\nsetoption name Threads value 99 w"))


class ParseInfoTest(unittest.TestCase):
    def test_parses_depth_score_nodes_and_pv(self):
        info = parse_info(
            "info depth 18 seldepth 24 multipv 2 score cp -35 nodes 12345 "
            "nps 900000 time 14 pv h2e2 b9c7 h0g2"
        )
        self.assertEqual(info["depth"], 18)
        self.assertEqual(info["multipv"], 2)
        self.assertEqual(info["scoreCp"], -35)
        self.assertIsNone(info["mateIn"])
        self.assertEqual(info["nodes"], 12345)
        self.assertEqual(info["pv"], ["h2e2", "b9c7", "h0g2"])

    def test_parses_mate_score(self):
        info = parse_info("info depth 9 score mate 3 nodes 42 pv h2e2")
        self.assertEqual(info["mateIn"], 3)
        self.assertIsNone(info["scoreCp"])

    def test_tolerates_truncated_line(self):
        info = parse_info("info depth")
        self.assertEqual(info["depth"], 0)
        self.assertEqual(info["pv"], [])

    def test_ignores_line_without_pv(self):
        info = parse_info("info depth 12 nodes 100 currmove h2e2")
        self.assertEqual(info["pv"], [])
        self.assertEqual(info["depth"], 12)


class ResolveThreadsTest(unittest.TestCase):
    def test_zero_or_missing_means_auto(self):
        self.assertEqual(resolve_threads(0, 8, 64), 8)
        self.assertEqual(resolve_threads(None, 8, 64), 8)

    def test_client_value_is_used(self):
        self.assertEqual(resolve_threads(4, 8, 64), 4)

    def test_clamped_to_max_and_negative_falls_back_to_auto(self):
        self.assertEqual(resolve_threads(999, 8, 64), 64)
        self.assertEqual(resolve_threads(-3, 8, 64), 8)


class IdleStateTest(unittest.TestCase):
    """The engine is lazy: constructing the server must not spawn Pikafish or load the NNUE."""

    def _idle_engine(self):
        engine = Pikafish("/nonexistent/pikafish", "/nonexistent/pikafish.nnue", idle_timeout=0)
        self.addCleanup(engine.close)
        return engine

    def test_fresh_engine_reports_idle(self):
        status = self._idle_engine().status()
        self.assertEqual(status["state"], "idle")
        self.assertFalse(status["running"])
        self.assertIsNone(status["idleSeconds"])

    def test_missing_binary_fails_per_request_not_at_startup(self):
        engine = self._idle_engine()
        with self.assertRaises(EngineError):
            engine.analyse(START, 1, 1)
        self.assertFalse(engine.status()["running"])

    def test_warm_reports_a_missing_binary(self):
        engine = self._idle_engine()
        with self.assertRaises(EngineError):
            engine.warm()
        self.assertEqual(engine.status()["state"], "idle")


class HomepageTest(unittest.TestCase):
    """GET / answers one plain-text line, so a browser proves the deploy worked."""

    class _Engine:
        def status(self):
            return {"engine": "Pikafish", "state": "idle"}

    def setUp(self):
        self.server = ThreadingHTTPServer(
            ("127.0.0.1", 0), make_handler(self._Engine(), 30))
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.base = "http://127.0.0.1:%d" % self.server.server_address[1]

    def test_root_is_one_plain_text_line(self):
        with urllib.request.urlopen(self.base + "/") as response:
            self.assertEqual(response.status, 200)
            self.assertEqual(response.headers["Content-Type"], "text/plain; charset=utf-8")
            lines = response.read().decode("utf-8").splitlines()
        self.assertEqual(len(lines), 1)
        self.assertIn("已部署", lines[0])

    def test_health_is_still_json(self):
        with urllib.request.urlopen(self.base + "/health") as response:
            self.assertEqual(response.headers["Content-Type"], "application/json; charset=utf-8")
            self.assertTrue(json.loads(response.read().decode("utf-8"))["ok"])


if __name__ == "__main__":
    unittest.main()
