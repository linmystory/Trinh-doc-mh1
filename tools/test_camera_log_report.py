# -*- coding: utf-8 -*-
"""Kiểm thử đơn vị cho camera_log_report.py (chạy: python3 -I tools/test_camera_log_report.py)."""
import contextlib
import importlib.util
import io
import json
import os
import random
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("camera_log_report", HERE / "camera_log_report.py")
tool = importlib.util.module_from_spec(_spec)
sys.modules["camera_log_report"] = tool  # dataclass cần module có trong sys.modules khi nạp
_spec.loader.exec_module(tool)

STAMP = "12-11 09:%02d:%02d.%03d"


def frame_line(i, mode, ms, chars, hint, luma, sharp, lux="null", step_ms=700):
    total = i * step_ms
    return "%s CAMERA frame mode=%s ms=%d chars=%d hint=%s luma=%s sharp=%s lux=%s" % (
        STAMP % ((total // 60000) % 60, (total // 1000) % 60, total % 1000), mode, ms, chars, hint, luma, sharp, lux)


def make_text_log(read_sharp, unread_sharp, read_luma=(80, 200), unread_luma=(80, 200), n_read=60, n_unread=40, seed=7):
    rng = random.Random(seed)
    lines, i = [], 0
    for _ in range(n_read):
        lines.append(frame_line(i, "TEXT", rng.randint(200, 600), rng.randint(5, 90), "NONE", rng.randint(*read_luma), rng.randint(*read_sharp), lux=rng.randint(50, 500)))
        i += 1
    for _ in range(n_unread):
        lines.append(frame_line(i, "TEXT", rng.randint(150, 500), 0, "NONE", rng.randint(*unread_luma), rng.randint(*unread_sharp), lux=rng.randint(50, 500)))
        i += 1
    return lines


def run(lines, min_class=20, thresholds=None, modes=None):
    data = tool.collect(lines)
    return tool.analyze(data, thresholds or tool.DEFAULT_THRESHOLDS, modes or tool.DEFAULT_MODES, min_class)


class MathTest(unittest.TestCase):
    def test_percentile(self):
        self.assertIsNone(tool.percentile([], 50))
        self.assertEqual(7.0, tool.percentile([7], 90))
        self.assertEqual(2.5, tool.percentile([1, 2, 3, 4], 50))
        self.assertEqual(1.0, tool.percentile([1, 2, 3, 4], 0))
        self.assertEqual(4.0, tool.percentile([1, 2, 3, 4], 100))
        self.assertEqual(4.0, tool.percentile([1, 2, 3, 4], 250))  # kẹp về 100
        self.assertEqual(1.0, tool.percentile([1, 2, 3, 4], -5))

    def test_best_cut_separates_low_values(self):
        cut = tool.best_cut([100, 110, 120, 130], [10, 20, 30], flag_low=True)
        self.assertEqual(1.0, cut.youden)
        self.assertEqual(1.0, cut.caught)
        self.assertEqual(0.0, cut.false_alarm)
        self.assertTrue(30 < cut.t < 100)

    def test_best_cut_separates_high_values(self):
        cut = tool.best_cut([100, 120, 140], [230, 240, 250], flag_low=False)
        self.assertEqual(1.0, cut.youden)
        self.assertTrue(140 < cut.t < 230)

    def test_best_cut_has_no_answer_when_it_cannot_decide(self):
        self.assertIsNone(tool.best_cut([], [1, 2], True))
        self.assertIsNone(tool.best_cut([1, 2], [], True))
        self.assertIsNone(tool.best_cut([5, 5], [5], True))

    def test_required_youden_grows_as_samples_shrink_and_never_drops_below_the_floor(self):
        self.assertGreaterEqual(tool.required_youden(10000, 10000), tool.MIN_YOUDEN)
        self.assertLess(tool.required_youden(100, 100), tool.required_youden(20, 20))
        self.assertAlmostEqual(0.3096, tool.required_youden(60, 40), places=3)  # sqrt(ln(100) / (2 * 24))
        self.assertEqual(1.0, tool.required_youden(0, 10))

    def test_random_classes_from_the_same_distribution_rarely_give_a_suggestion(self):
        rng = random.Random(2026)
        spurious = 0
        for _ in range(300):
            read = [rng.gauss(100, 30) for _ in range(60)]
            unread = [rng.gauss(100, 30) for _ in range(40)]
            cut = tool.best_cut(read, unread, True)
            if cut.youden >= tool.required_youden(60, 40):
                spurious += 1
        self.assertLessEqual(spurious, 9)  # ~1% kỳ vọng (3 trong 300); dư địa rộng để test không chập chờn

    def test_best_cut_overlapping_classes_score_low(self):
        rng = random.Random(1)
        same = [rng.randint(0, 100) for _ in range(200)]
        other = [rng.randint(0, 100) for _ in range(200)]
        self.assertLess(tool.best_cut(same, other, True).youden, 0.25)

    def test_pearson(self):
        self.assertAlmostEqual(1.0, tool.pearson([1, 2, 3, 4], [2, 4, 6, 8]))
        self.assertAlmostEqual(-1.0, tool.pearson([1, 2, 3, 4], [8, 6, 4, 2]))
        self.assertIsNone(tool.pearson([1, 1, 1], [1, 2, 3]))
        self.assertIsNone(tool.pearson([1, 2], [1, 2]))


class ParseTest(unittest.TestCase):
    def test_reads_frames_failures_and_modes(self):
        lines = [
            "12-11 09:00:00.000 CAMERA mode=OBJECT",
            "12-11 09:00:00.100 CAMERA bound mode=OBJECT torch=true",
            "12-11 09:00:01.000 CAMERA frame mode=OBJECT ms=900 chars=12 hint=TOO_DARK luma=30 sharp=null lux=4",
            "12-11 09:00:02.000 CAMERA frame mode=CODE ms=80 chars=0 hint=NONE luma=null sharp=null",  # nhật ký cũ không có lux
            "12-11 09:00:03.000 CAMERA frame failed mode=TEXT IllegalStateException",
            "12-11 09:00:03.500 CAMERA frame out of memory mode=OBJECT",
            "12-11 09:00:04.000 CAMERA detector unavailable: NoClassDefFoundError",
            "12-11 09:00:05.000 CAMERA capture error code=3",
            "12-11 09:00:06.000 CAMERA capture error code=4",
        ]
        data = tool.collect(lines)
        self.assertEqual(2, len(data["frames"]))
        first, second = data["frames"]
        self.assertEqual(("OBJECT", 900, 12, "TOO_DARK", 30, None, 4), (first.mode, first.ms, first.chars, first.hint, first.luma, first.sharp, first.lux))
        self.assertEqual(("CODE", None, None), (second.mode, second.sharp, second.lux))
        self.assertEqual({"OBJECT": 1}, dict(data["mode_switches"]))
        self.assertEqual({"OBJECT": 1}, dict(data["bound"]))
        failures = dict(data["failures"])
        self.assertEqual(1, failures["khung lỗi TEXT: IllegalStateException"])
        self.assertEqual(1, failures["khung hết bộ nhớ (OBJECT)"])
        self.assertEqual(1, failures["detector unavailable: NoClassDefFoundError"])
        self.assertEqual(2, failures["capture error code=N"])  # số được gộp để cùng một loại
        self.assertEqual(6.0, data["span_s"])

    def test_cloud_lines_including_fallback_and_model_list(self):
        lines = [
            "12-11 09:00:00.000 CLOUD op=describe provider=gemini api=interactions result=model fallback=yes",
            "12-11 09:00:03.000 CLOUD op=describe provider=gemini imageBytes=88000 ms=2500 api=generate-content result=ok",
            "12-11 09:00:09.000 CLOUD op=ask provider=anthropic imageBytes=91000 ms=1800 api=- result=ok",
            "12-11 09:00:12.000 CLOUD op=models provider=openai pages=1 ms=300 result=auth",
            "12-11 09:00:13.000 CLOUD io failure: SocketTimeoutException",
        ]
        report = run(lines)
        cloud = report["cloud"]
        self.assertEqual(1, cloud["describe/gemini/interactions"]["fallback_lines"])
        self.assertEqual(1, cloud["describe/gemini/generate-content"]["n"])
        self.assertEqual(2500.0, cloud["describe/gemini/generate-content"]["ms"]["p50"])
        self.assertEqual({"auth": 1}, cloud["models/openai/-"]["results"])
        self.assertEqual(1, report["failures"]["đám mây: io failure: SocketTimeoutException"])

    def test_garbage_never_crashes_and_is_counted(self):
        lines = [
            "",
            "hoàn toàn không phải nhật ký",
            "13-45 99:99:99.999 CAMERA frame mode=TEXT ms=1 chars=1 hint=NONE luma=1 sharp=1",  # thời gian sai dạng nhưng đúng khuôn: vẫn đọc khung
            "12-11 09:00:00.000 CAMERA frame mode=TEXT ms=abc chars=1 hint=NONE luma=1 sharp=1",
            "12-11 09:00:00.000 CAMERA frame mode=TEXT",
            "12-11 09:00:00.000 TTS something else",
            "12-11 09:00:00.000 CAMERA " + "x" * 5000,
            "\x00\x01\x02 CAMERA frame",
        ]
        report = run(lines)
        self.assertEqual(1, report["frames"])
        self.assertEqual(5, report["counts"]["skipped"])  # rỗng, chữ thường, thẻ TTS, dòng dài 5000 ký tự, dòng rác điều khiển
        self.assertEqual(0.0, report["span_s"])  # chỉ các dòng có thời gian hợp lệ mới tính; dòng "13-45 99:99" bị bỏ qua khi tính khoảng thời gian

    def test_gap_between_frames_ignores_pauses_between_camera_sessions(self):
        lines = [frame_line(i, "TEXT", 100, 5, "NONE", 120, 90) for i in (0, 1, 86, 87)]  # 0 s, 0.7 s, 60.2 s, 60.9 s
        gaps = run(lines)["modes"]["TEXT"]["gap_ms"]
        self.assertEqual(2, gaps["n"])
        self.assertEqual(700.0, gaps["max"])  # quãng nghỉ 59,5 giây giữa hai phiên không được tính là nhịp lấy khung

    def test_time_math_crosses_midnight_and_month_ends(self):
        lines = [
            "12-11 23:59:59.500 CAMERA frame mode=TEXT ms=10 chars=1 hint=NONE luma=100 sharp=90",
            "12-12 00:00:00.200 CAMERA frame mode=TEXT ms=10 chars=1 hint=NONE luma=100 sharp=90",
            "02-28 23:59:59.900 CAMERA frame mode=CODE ms=10 chars=1 hint=NONE luma=100 sharp=90",
            "02-29 00:00:00.100 CAMERA frame mode=CODE ms=10 chars=1 hint=NONE luma=100 sharp=90",  # năm giả định nhuận nên có 02-29
        ]
        report = run(lines)
        self.assertEqual(700.0, report["modes"]["TEXT"]["gap_ms"]["p50"])
        self.assertEqual(200.0, report["modes"]["CODE"]["gap_ms"]["p50"])
        self.assertIsNotNone(report["span_s"])

    def test_out_of_order_lines_never_produce_a_negative_gap(self):
        lines = [
            "12-11 09:00:10.000 CAMERA frame mode=TEXT ms=10 chars=1 hint=NONE luma=100 sharp=90",
            "12-11 09:00:05.000 CAMERA frame mode=TEXT ms=10 chars=1 hint=NONE luma=100 sharp=90",  # tệp thứ hai ghép vào cũ hơn
        ]
        report = run(lines)
        self.assertIsNone(report["modes"]["TEXT"]["gap_ms"])
        self.assertEqual(5.0, report["span_s"])

    def test_lux_correlation_needs_enough_pairs(self):
        lines = [frame_line(i, "COLOR", 40, 4, "NONE", 20 + i, 50, lux=10 + 4 * i) for i in range(19)]
        self.assertIsNone(run(lines)["lux"]["r_with_luma"])
        self.assertEqual(19, run(lines)["lux"]["n_with_lux"])

    def test_too_many_lines_are_truncated(self):
        original = tool.MAX_LINES
        tool.MAX_LINES = 5
        try:
            data = tool.collect(["12-11 09:00:00.000 CAMERA frame mode=TEXT ms=1 chars=1 hint=NONE luma=1 sharp=1"] * 50)
        finally:
            tool.MAX_LINES = original
        self.assertEqual(5, len(data["frames"]))
        self.assertEqual(1, data["counts"]["truncated"])


class CalibrationTest(unittest.TestCase):
    def suggestion(self, report, mode, name):
        return next(s for s in report["suggestions"] if s["mode"] == mode and s["name"] == name)

    def test_blur_threshold_is_raised_when_unreadable_frames_are_sharper_than_it(self):
        # khung không đọc được có độ nét tới 90 nhưng ngưỡng hiện hành chỉ 40; khung đọc được từ 100 trở lên
        report = run(make_text_log(read_sharp=(100, 180), unread_sharp=(10, 90)))
        s = self.suggestion(report, "TEXT", "BLUR_VARIANCE")
        self.assertEqual("doi", s["status"])
        self.assertTrue(90 < s["suggested"] < 100, s)
        self.assertIn("gợi ý đổi từ 40", s["text"])

    def test_blur_threshold_is_kept_when_it_already_fits(self):
        report = run(make_text_log(read_sharp=(60, 180), unread_sharp=(5, 30)))
        s = self.suggestion(report, "TEXT", "BLUR_VARIANCE")
        self.assertEqual("giu", s["status"])
        self.assertTrue(30 < s["suggested"] < 60)

    def test_dark_threshold_uses_luma_and_ignores_frames_for_blur_when_too_dark(self):
        lines = make_text_log(read_sharp=(60, 180), unread_sharp=(60, 180), read_luma=(90, 200), unread_luma=(5, 30))
        report = run(lines)
        dark = self.suggestion(report, "TEXT", "DARK_MEAN")
        self.assertIn(dark["status"], ("giu", "doi"))
        self.assertTrue(30 < dark["suggested"] < 90)
        # mọi khung không đọc được đều quá tối nên bị loại khi tính độ mờ: lớp "không đọc được" rỗng -> thiếu dữ liệu, không bịa gợi ý
        self.assertEqual("thieu", self.suggestion(report, "TEXT", "BLUR_VARIANCE")["status"])

    def test_bright_threshold_flags_the_high_side(self):
        lines = make_text_log(read_sharp=(60, 180), unread_sharp=(60, 180), read_luma=(60, 180), unread_luma=(235, 255))
        s = self.suggestion(run(lines), "TEXT", "BRIGHT_MEAN")
        self.assertTrue(180 < s["suggested"] < 235, s)

    def test_not_enough_data_gives_no_number(self):
        report = run(make_text_log(read_sharp=(100, 180), unread_sharp=(10, 90), n_read=10, n_unread=5))
        s = self.suggestion(report, "TEXT", "BLUR_VARIANCE")
        self.assertEqual("thieu", s["status"])
        self.assertNotIn("suggested", s)
        self.assertIn("chưa đủ dữ liệu", s["text"])

    def test_min_class_is_adjustable(self):
        report = run(make_text_log(read_sharp=(100, 180), unread_sharp=(10, 90), n_read=10, n_unread=8), min_class=5)
        self.assertEqual("doi", self.suggestion(report, "TEXT", "BLUR_VARIANCE")["status"])

    def test_no_signal_when_the_measures_do_not_separate_the_classes(self):
        report = run(make_text_log(read_sharp=(10, 180), unread_sharp=(10, 180), n_read=200, n_unread=200))
        self.assertEqual("khong_tach", self.suggestion(report, "TEXT", "BLUR_VARIANCE")["status"])

    def test_blur_is_only_judged_for_modes_that_expect_detail(self):
        lines = [frame_line(i, "COLOR", 50, 5 if i % 2 else 0, "NONE", 120, 20 + i) for i in range(80)]
        names = {s["name"] for s in run(lines)["suggestions"] if s["mode"] == "COLOR"}
        self.assertEqual({"DARK_MEAN", "BRIGHT_MEAN"}, names)

    def test_warns_when_processing_is_slower_than_the_interval(self):
        lines = [frame_line(i, "TEXT", 1500, 3, "NONE", 120, 80) for i in range(30)]
        warnings = " ".join(run(lines)["warnings"])
        self.assertIn("TEXT", warnings)
        self.assertIn("nhịp đặt 700", warnings)

    def test_warns_when_dark_hint_fires_on_frames_that_were_read_fine(self):
        lines = [frame_line(i, "TEXT", 300, 20, "TOO_DARK", 35, 90) for i in range(15)] + [frame_line(15 + i, "TEXT", 300, 20, "NONE", 120, 90) for i in range(15)]
        warnings = " ".join(run(lines)["warnings"])
        self.assertIn("vẫn đọc được", warnings)
        self.assertIn("quá nhiều", warnings)  # 50% khung bị báo tối

    def test_lux_correlation_is_reported_when_the_sensor_tracks_the_frame_brightness(self):
        lines = [frame_line(i, "COLOR", 40, 4, "NONE", 20 + i, 50, lux=10 + 4 * i) for i in range(60)]
        report = run(lines)
        self.assertGreater(report["lux"]["r_with_luma"], 0.99)
        self.assertIn("r=1.00", "\n".join(tool.render(report)))

    def test_interactions_fallback_rate_is_flagged(self):
        lines = []
        for i in range(8):
            lines.append("12-11 09:00:%02d.000 CLOUD op=describe provider=gemini api=interactions result=model fallback=yes" % i)
            lines.append("12-11 09:00:%02d.500 CLOUD op=describe provider=gemini imageBytes=1000 ms=900 api=generate-content result=ok" % i)
        warnings = " ".join(run(lines)["warnings"])
        self.assertIn("8/8", warnings)


class ProjectSettingsTest(unittest.TestCase):
    def test_defaults_match_the_real_source_so_the_report_never_drifts(self):
        thresholds, modes, notes = tool.read_project_settings(HERE.parent)
        self.assertEqual([], notes)
        self.assertEqual(tool.DEFAULT_THRESHOLDS, thresholds)
        self.assertEqual(tool.DEFAULT_MODES, modes)

    def test_missing_project_falls_back_to_defaults_and_says_so(self):
        with tempfile.TemporaryDirectory() as empty:
            thresholds, modes, notes = tool.read_project_settings(Path(empty))
        self.assertEqual(tool.DEFAULT_THRESHOLDS, thresholds)
        self.assertEqual(tool.DEFAULT_MODES, modes)
        self.assertEqual(2, len(notes))


class CliTest(unittest.TestCase):
    def write_log(self, directory, lines):
        path = os.path.join(directory, "log.txt")
        with open(path, "w", encoding="utf-8") as handle:
            handle.write("\n".join(lines) + "\n")
        return path

    def call(self, argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = tool.main(argv)
        return code, out.getvalue(), err.getvalue()

    def test_text_report_has_the_sections_and_no_table_characters(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = self.write_log(tmp, make_text_log(read_sharp=(100, 180), unread_sharp=(10, 90)))
            code, out, _ = self.call([path, "--project", str(HERE.parent)])
        self.assertEqual(0, code)
        for heading in ("TỔNG QUAN", "CHẾ ĐỘ TEXT", "GỢI Ý HIỆU CHỈNH", "GIỚI HẠN"):
            self.assertIn(heading, out)
        self.assertIn("gợi ý đổi từ 40", out)
        self.assertNotIn("|", out)  # người dùng nghe bằng trình đọc màn hình: không bảng

    def test_json_report_is_valid_and_contains_the_numbers(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = self.write_log(tmp, make_text_log(read_sharp=(100, 180), unread_sharp=(10, 90)))
            code, out, _ = self.call([path, "--json"])
        self.assertEqual(0, code)
        parsed = json.loads(out)
        self.assertEqual(100, parsed["frames"])
        self.assertEqual(100, parsed["modes"]["TEXT"]["n"])

    def test_multiple_files_are_merged(self):
        with tempfile.TemporaryDirectory() as tmp:
            first = self.write_log(tmp, make_text_log((100, 180), (10, 90), n_read=30, n_unread=0))
            second = os.path.join(tmp, "b.txt")
            with open(second, "w", encoding="utf-8") as handle:
                handle.write("\n".join(make_text_log((100, 180), (10, 90), n_read=0, n_unread=25)) + "\n")
            code, out, _ = self.call([first, second, "--json"])
        self.assertEqual(0, code)
        self.assertEqual(55, json.loads(out)["frames"])

    def test_missing_file_is_a_clean_error_without_a_traceback(self):
        code, out, err = self.call(["/khong/co/tep/nay.txt"])
        self.assertEqual(2, code)
        self.assertEqual("", out)
        self.assertNotIn("Traceback", err)

    def test_bad_min_class_is_rejected(self):
        with self.assertRaises(SystemExit):
            with contextlib.redirect_stderr(io.StringIO()):
                tool.main(["x.txt", "--min-class", "0"])

    def test_empty_log_still_produces_a_report(self):
        with tempfile.TemporaryDirectory() as tmp:
            code, out, _ = self.call([self.write_log(tmp, [])])
        self.assertEqual(0, code)
        self.assertIn("Chưa có khung nào", out)
        self.assertIn("dưới 50 khung", out)


if __name__ == "__main__":
    unittest.main(verbosity=2)
