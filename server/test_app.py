import unittest

from app import parse_info, validate_fen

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


if __name__ == "__main__":
    unittest.main()
