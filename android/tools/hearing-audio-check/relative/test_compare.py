# SPDX-License-Identifier: MIT
import csv
import io
import json
import tempfile
import unittest
from contextlib import redirect_stdout, redirect_stderr
from pathlib import Path

import compare


OLD, NEW = "2001-02-03", "2002-01-02"


def observation(day, level):
    return dict(date=day,
                left=dict(thresholds_db_hl=[level] * 8, noise_flag_hz=[500]),
                right=dict(thresholds_db_hl=[level] * 8, noise_flag_hz=[]))


class CompareTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.ref = self.root / "ref.json"
        self.csv = self.root / "pixel.csv"
        self.doc = dict(frequencies_hz=list(reversed(compare.HZ)),
                        observations=[observation(NEW, 10), observation(OLD, 14)])
        self.entries = [[ear, hz, compare.NORMAL[hz] + (20 if ear == "L" else 24), "ok"]
                        for ear, hz in reversed(compare.KEYS)]
        self.write_inputs()

    def write_inputs(self):
        self.ref.write_text(json.dumps(self.doc), encoding="utf-8")
        with self.csv.open("w", newline="") as stream:
            csv.writer(stream).writerows([compare.HEADER] + self.entries)

    def run_analysis(self, alternate=""):
        self.write_inputs()
        return compare.compare(compare.references(self.ref), compare.pixel_rows(self.csv), alternate)

    def trace(self, side, restored="true"):
        path = self.root / (side + ".csv")
        model = {hz: peak for ear, hz, peak, status in self.entries if ear == side}
        checks = {hz: model[hz] for hz in compare.CHECKED}
        checks[4000] += 6.001 if side == "L" else 6
        rows = [("OPENING", 4000, "false", "accepted"),
                ("ADAPTIVE", 4000, "true", "masked_retry"),
                ("ADAPTIVE", 4000, "true", "accepted"),
                ("ADAPTIVE", 4046.69, "false", "accepted"),
                ("SILENCE", "", "", "control"),
                ("CONFIRMATION", 2000, "true", "room_retry")]
        rows += [("CONFIRMATION", hz, "true" if hz == 4000 else "false", "accepted") for hz in checks]
        with path.open("w", newline="") as out:
            writer = csv.writer(out)
            writer.writerow(["ear", "trial", "phase", "hz", "masked", "disposition",
                             "session", "no_restore_warning", "model_hz_dbfs_status", "check_hz_dbfs_status"])
            for i, trial in enumerate(rows, 1):
                tail = [";".join(f"{h}|{p}|ok" for h, p in data.items()) for data in (model, checks)]
                writer.writerow([side, i, *trial, "complete", restored, *(tail if i == len(rows) else ["", ""])])
        return path

    def test_trial_checks_keep_independent_noise_and_never_shift_the_fit(self):
        left, right = self.trace("L"), self.trace("R")
        out = self.root / "checks.csv"
        screen = io.StringIO()
        with redirect_stdout(screen):
            compare.main(list(map(str, [self.ref, self.csv, "--trials", left, right, "--output", out])))
        self.assertEqual(1, screen.getvalue().count("over 6 dB off"))
        with out.open(newline="") as stream:
            rows = list(csv.DictReader(stream))
        _, baseline = self.run_analysis()
        self.assertEqual([r["residual_db"] for r in baseline], [float(r["residual_db"]) for r in rows])
        for r in rows:
            if r["hz"] == "4000":
                self.assertEqual("2", r["exact_presentations"])
                self.assertEqual("1", r["repeat_noise"])
                self.assertEqual(6.001 if r["ear"] == "L" else 6, float(r["repeat_minus_fit_db"]))
            if r["hz"] == "2000":
                self.assertEqual("0", r["repeat_noise"])
            if r["hz"] == "250":
                self.assertEqual("", r["repeat_status"])

    def test_reject_mismatched_truncated_or_overwritten_trial_files(self):
        left, right = self.trace("L"), self.trace("R")
        pixel = compare.pixel_rows(self.csv)
        with self.assertRaises(ValueError):
            compare.trial_checks(right, "L", pixel)
        with self.assertRaises(ValueError):
            compare.trial_checks(left, "L", {**pixel, ("L", 4000): ("ok", -70.0)})
        original = left.read_bytes()
        with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            compare.main(list(map(str, [self.ref, self.csv, "--trials", left, right, "--output", left])))
        self.assertEqual(original, left.read_bytes())
        left.write_bytes(original[:original.rfind(b"\nL,")])
        with self.assertRaises(ValueError):
            compare.trial_checks(left, "L", pixel)

    def test_completed_attempt_cannot_override_a_restore_warning(self):
        for restored in ("false", ""):
            with self.subTest(restored=restored), self.assertRaisesRegex(ValueError, "restor"):
                compare.trial_checks(self.trace("L", restored), "L", compare.pixel_rows(self.csv))

    def test_noise_flag_applies_to_the_entire_fit_for_one_ear(self):
        self.entries[0][3] = "ok_noise"
        with self.assertRaisesRegex(ValueError, "ok_noise"):
            self.run_analysis()

    def test_noise_flag_and_missing_floor_estimate_remain_distinct(self):
        for row in self.entries:
            if row[0] == "L":
                if row[1] == 4000:
                    row[2:] = ["", "limited"]
                else:
                    row[3] = "ok_noise"
        common, rows = self.run_analysis()
        self.assertIsNotNone(common)
        self.assertEqual(14, sum(r["status"] == "ok_noise" for r in rows))
        limited = [r for r in rows if r["status"] == "limited"]
        self.assertEqual(2, len(limited))
        self.assertTrue(all(r["raw_difference_db"] is None for r in limited))
        output = io.StringIO()
        with redirect_stdout(output):
            compare.report(common, rows)
        self.assertIn("noise-flagged", output.getvalue())

    def test_one_offset_preserves_ear_difference_and_older_shift(self):
        common, rows = self.run_analysis()
        self.assertEqual(common, 12)
        self.assertEqual([r["date"] for r in rows], [OLD] * 16 + [NEW] * 16)
        self.assertEqual([r["residual_db"] for r in rows], [-6]*8 + [-2]*8 + [-2]*8 + [2]*8)
        self.assertEqual([r["noise_flag"] for r in rows], ([0, 1] + [0]*14)*2)
        self.assertEqual(compare.errors(rows[16:], "residual_db"),
                         "L 2.00 (n=8)  R 2.00 (n=8)  LR 2.00 (n=16)")

    def test_holdout_excludes_both_ears_at_frequency(self):
        for row in self.entries:
            if row[1] == 250:
                row[2] += 13
        common, rows = self.run_analysis()
        self.assertEqual(common, 14)
        self.assertEqual([r["held_out_db"] for r in rows if r["hz"] == 250], [None, None, 11, 15])

    def test_frequency_order_and_vent_selection(self):
        self.doc["observations"][0]["right"]["thresholds_db_hl"][0] = 13
        for option in ("L", "R", "LR"):
            _, rows = self.run_analysis(option)
            for ear, target in (("L", 10), ("R", 11)):
                row = next(r for r in rows if (r["date"], r["ear"], r["hz"]) == (NEW, ear, 8000))
                expected = target + (-94.75 + 96.115663 if ear in option else 0)
                self.assertAlmostEqual(row["raw_difference_db"], expected)

    def test_coverage_also_applies_inside_holdout(self):
        for i, status in enumerate(("above", "below", "inconsistent")):
            self.entries[i][2:] = ["", status]
        common, rows = self.run_analysis()
        self.assertIsNotNone(common)
        self.assertEqual(sum(r["held_out_db"] is not None for r in rows), 3)
        self.entries[3][2:] = ["", "above"]
        common, rows = self.run_analysis()
        self.assertIsNone(common)
        self.assertTrue(all(r["residual_db"] is None and r["held_out_db"] is None for r in rows))
        self.assertEqual(sum(r["raw_difference_db"] is not None for r in rows), 24)

    def test_csv_errors(self):
        for bad in (["L", 250, -84.01, "ok"], ["L", 250, -42.99, "ok"],
                    ["L", 250, "nan", "ok"], ["L", 250, "-inf", "ok"], ["L", 250, "", "ok"],
                    ["L", 250, -75, "below"], ["L", 250, " ", "above"], ["L", 250, "", "no"],
                    ["X", 250, -60, "ok"], ["L", 125, -60, "ok"], self.entries[0], ["L"]):
            with self.subTest(row=bad), self.assertRaises(ValueError):
                self.entries[-1] = bad
                self.run_analysis()
        self.entries.pop()
        with self.assertRaises(ValueError):
            self.run_analysis()
        self.csv.write_text("hz,ear,peak_dbfs,status\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "ear,hz"):
            compare.pixel_rows(self.csv)

    def test_reference_errors(self):
        for field, invalid in (("date", OLD), ("date", "2000-02-31"), ("noise_flag_hz", [200]),
                               ("noise_flag_hz", [250, 250]), ("thresholds_db_hl", [True]*8),
                               ("thresholds_db_hl", [float("inf")]*8), ("thresholds_db_hl", [3]*7)):
            self.doc["observations"][0] = obs = observation(NEW, 10)
            (obs if field == "date" else obs["left"])[field] = invalid
            with self.subTest(field=field, value=invalid), self.assertRaises(ValueError):
                self.run_analysis()
        self.doc["observations"].pop(0)
        with self.assertRaises(ValueError):
            self.run_analysis()

    def test_cli_and_blank_fields(self):
        self.entries[0][2:] = ["", "inconsistent"]
        self.entries[1][2], self.entries[2][2] = -84, -43
        self.write_inputs()
        output = self.root / "out.csv"
        screen = io.StringIO()
        with redirect_stdout(screen):
            compare.main([str(self.ref), str(self.csv), "--alternate", "L", "--output", str(output)])
        self.assertIn("L alternate, R normal", screen.getvalue())
        self.assertIn("Held-out median absolute error", screen.getvalue())
        with output.open(newline="") as stream:
            rows = list(csv.DictReader(stream))
        self.assertEqual(len(rows), 32)
        self.assertEqual(rows[-1]["status"], "inconsistent")
        self.assertEqual([rows[-1][k] for k in ("raw_difference_db", "residual_db", "held_out_db")],
                         ["", "", ""])
        self.assertEqual(rows[0]["held_out_db"], "")
        with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            compare.main([str(self.ref), str(self.csv), "--output", str(self.ref)])


if __name__ == "__main__":
    unittest.main()
