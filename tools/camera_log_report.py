#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Phân tích nhật ký chẩn đoán của màn hình camera (thẻ CAMERA và CLOUD) để HIỆU CHỈNH ngưỡng chất lượng khung hình.

Vì sao có công cụ này: các ngưỡng độ tối / độ sáng / độ mờ (`vision/FrameQuality.kt`) và nhịp lấy khung (`vision/CameraMode.kt`) là giá trị ban đầu,
CHƯA hiệu chỉnh trên máy thật. Mỗi khung được xử lý ghi một dòng:

    MM-dd HH:mm:ss.SSS CAMERA frame mode=TEXT ms=412 chars=57 hint=NONE luma=118 sharp=96 lux=230

Công cụ đọc các dòng đó (và các dòng lỗi, dòng gọi AI đám mây) rồi in: phân vị thời gian xử lý, độ sáng, độ nét theo từng chế độ; tỉ lệ từng gợi ý
("quá tối", "quá sáng"...); số lỗi theo loại; và GỢI Ý ngưỡng mới bằng cách tìm điểm cắt tách tốt nhất giữa khung đọc được (chars > 0) và khung không đọc được
(chars = 0). Việc THỬ TRÊN MÁY THẬT và gửi nhật ký là của người dùng: công cụ chỉ phân tích, không đo gì thay cho máy thật.

Giới hạn cần biết (công cụ cũng tự in lại ở cuối báo cáo):
  - "chars = 0" cũng xảy ra khi trước ống kính thật sự KHÔNG có chữ/mã. Chỉ tin gợi ý khi nhật ký lấy lúc bạn CHỦ ĐÍCH chĩa vào chữ hoặc mã.
  - Gợi ý ngưỡng là thống kê trên mẫu của bạn, không phải chân lý; cần ít nhất vài chục khung mỗi lớp, và nên thử lại sau khi đổi.

Cách dùng (chỉ cần Python 3.9+, không thư viện ngoài, không mạng):
    python3 -I tools/camera_log_report.py nhat_ky.txt [nhat_ky_2.txt ...] [--project THƯ_MỤC_GỐC_REPO] [--json] [--min-class 20]
    python3 -I tools/camera_log_report.py - < nhat_ky.txt          # đọc từ đầu vào chuẩn

`--project` đọc ngưỡng và nhịp hiện hành thẳng từ mã nguồn (để báo cáo không lệch khi mã đổi); không có thì dùng giá trị mặc định của bản 2.35.0.
Đầu vào là dữ liệu KHÔNG TIN CẬY: dòng lạ bị bỏ qua và đếm, dòng quá dài hoặc quá nhiều dòng bị cắt, không có `eval`, không mở tệp nào ngoài các tệp được chỉ định.
"""

from __future__ import annotations

import argparse
import bisect
import json
import math
import re
import sys
from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Sequence, Tuple

MAX_LINES = 2_000_000          # chặn tệp khổng lồ làm tràn bộ nhớ
MAX_LINE_CHARS = 2_000         # DiagFormat cắt ở 400 ký tự; dài hơn nhiều là không phải nhật ký của ứng dụng
MIN_PER_CLASS = 20             # số khung tối thiểu mỗi lớp (đọc được / không đọc được) để dám gợi ý ngưỡng
MIN_YOUDEN = 0.25              # độ tách tối thiểu (J = tỉ lệ bắt đúng - tỉ lệ báo nhầm) để coi là có ích
SIGNIFICANCE = 0.01            # J cũng phải vượt mức nhiễu của hai mẫu ngẫu nhiên cùng phân bố (kiểm định Kolmogorov-Smirnov một phía)
CHANGE_RATIO = 0.25            # lệch dưới 25% so với ngưỡng hiện hành thì coi là "giữ nguyên"
BURST_GAP_S = 10.0             # hai dòng khung cách nhau quá số giây này thì không tính là liên tiếp khi đo nhịp thực

# Mặc định trùng mã nguồn bản 2.35.0 (vision/FrameQuality.kt, vision/CameraMode.kt). `--project` đọc lại từ mã.
DEFAULT_THRESHOLDS: Dict[str, float] = {"DARK_MEAN": 40.0, "BRIGHT_MEAN": 215.0, "BLUR_VARIANCE": 40.0}
DEFAULT_MODES: Dict[str, Tuple[int, bool]] = {"TEXT": (700, True), "OBJECT": (1500, False), "COLOR": (600, False), "CODE": (600, True)}
HINTS_OF_INTEREST = ("TOO_DARK", "TOO_BRIGHT", "BLURRY")

LINE_RE = re.compile(r"^(\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) (CAMERA|CLOUD) (.*)$")
KV_RE = re.compile(r"\b([A-Za-z_]+)=(\S+)")
DIGITS_RE = re.compile(r"\d+")


@dataclass(frozen=True)
class Frame:
    mode: str
    ms: int
    chars: int
    hint: str
    luma: Optional[int]
    sharp: Optional[int]
    lux: Optional[int]
    at: Optional[int]  # mili giây từ 01-01 của năm giả định (số nguyên để không dính sai số dấu phẩy động); chỉ để đo khoảng cách giữa các dòng


@dataclass(frozen=True)
class Cut:
    """Điểm cắt tìm được: đánh dấu 'xấu' nếu giá trị < t (flag_low) hoặc > t."""
    t: float
    youden: float
    caught: float      # tỉ lệ khung KHÔNG đọc được bị đánh dấu (bắt đúng)
    false_alarm: float  # tỉ lệ khung đọc được bị đánh dấu nhầm


# ---------------------------------------------------------------- phân tích cú pháp

def _int(text: Optional[str]) -> Optional[int]:
    if text is None or text == "null":
        return None
    try:
        return int(text)
    except ValueError:
        return None


def _millis(stamp: str) -> Optional[int]:
    """`MM-dd HH:mm:ss.SSS` -> mili giây (SỐ NGUYÊN) tính từ 01-01 (năm 2000 nhuận nên có 02-29). Không có năm trong nhật ký, nên chỉ dùng để lấy HIỆU hai mốc."""
    try:
        moment = datetime.strptime("2000-" + stamp, "%Y-%m-%d %H:%M:%S.%f")
    except ValueError:
        return None
    delta = moment - datetime(2000, 1, 1)
    return (delta.days * 86_400 + delta.seconds) * 1_000 + delta.microseconds // 1_000


def percentile(sorted_values: Sequence[float], p: float) -> Optional[float]:
    """Phân vị p (0..100) theo nội suy tuyến tính trên dãy ĐÃ SẮP XẾP; None nếu rỗng."""
    n = len(sorted_values)
    if n == 0:
        return None
    if n == 1:
        return float(sorted_values[0])
    rank = (n - 1) * max(0.0, min(100.0, p)) / 100.0
    low, high = math.floor(rank), math.ceil(rank)
    if low == high:
        return float(sorted_values[low])
    return float(sorted_values[low] + (sorted_values[high] - sorted_values[low]) * (rank - low))


def pearson(xs: Sequence[float], ys: Sequence[float]) -> Optional[float]:
    n = len(xs)
    if n < 3 or n != len(ys):
        return None
    mx, my = sum(xs) / n, sum(ys) / n
    sxx = sum((x - mx) ** 2 for x in xs)
    syy = sum((y - my) ** 2 for y in ys)
    if sxx <= 0 or syy <= 0:
        return None
    return sum((x - mx) * (y - my) for x, y in zip(xs, ys)) / math.sqrt(sxx * syy)


def best_cut(success: Sequence[float], fail: Sequence[float], flag_low: bool) -> Optional[Cut]:
    """Tìm ngưỡng tách tốt nhất (tối đa hóa J của Youden = tỉ lệ bắt đúng - tỉ lệ báo nhầm).

    `success`: giá trị đo ở khung đọc được; `fail`: ở khung không đọc được. Nếu `flag_low`, khung bị coi là xấu khi giá trị < t (độ tối, độ mờ);
    ngược lại khi giá trị > t (độ sáng gắt). Độ phức tạp O(n log n). None nếu một lớp rỗng hoặc mọi giá trị trùng nhau.
    """
    if not success or not fail:
        return None
    s_sorted, f_sorted = sorted(success), sorted(fail)
    distinct = sorted(set(s_sorted) | set(f_sorted))
    if len(distinct) < 2:
        return None
    best: Optional[Cut] = None
    for a, b in zip(distinct, distinct[1:]):
        t = (a + b) / 2.0
        if flag_low:
            caught = bisect.bisect_left(f_sorted, t) / len(f_sorted)
            false_alarm = bisect.bisect_left(s_sorted, t) / len(s_sorted)
        else:
            caught = (len(f_sorted) - bisect.bisect_right(f_sorted, t)) / len(f_sorted)
            false_alarm = (len(s_sorted) - bisect.bisect_right(s_sorted, t)) / len(s_sorted)
        j = caught - false_alarm
        if best is None or j > best.youden:
            best = Cut(t, j, caught, false_alarm)
    return best


def required_youden(n_read: int, n_unread: int) -> float:
    """J tối thiểu để điểm cắt đáng tin: lớn hơn [MIN_YOUDEN] VÀ lớn hơn mức nhiễu của hai mẫu cùng phân bố.

    J lớn nhất của một điểm cắt chính là thống kê Kolmogorov-Smirnov một phía D+; với hai mẫu cùng phân bố, P(D+ > d) ~ exp(-2 * n_eff * d^2),
    n_eff = n1 * n2 / (n1 + n2). Giải theo mức ý nghĩa [SIGNIFICANCE]: d = sqrt(ln(1/alpha) / (2 * n_eff)). Mẫu càng nhỏ thì đòi hỏi càng cao,
    nên 60 + 40 khung ngẫu nhiên không thể tình cờ cho ra "gợi ý".
    """
    if n_read <= 0 or n_unread <= 0:
        return 1.0
    n_eff = n_read * n_unread / float(n_read + n_unread)
    return max(MIN_YOUDEN, math.sqrt(math.log(1.0 / SIGNIFICANCE) / (2.0 * n_eff)))


def read_project_settings(project: Path) -> Tuple[Dict[str, float], Dict[str, Tuple[int, bool]], List[str]]:
    """Đọc ngưỡng (FrameQuality.kt) và nhịp/độ chi tiết từng chế độ (CameraMode.kt) từ mã nguồn; thiếu thì giữ mặc định và ghi chú lại."""
    notes: List[str] = []
    thresholds = dict(DEFAULT_THRESHOLDS)
    modes = dict(DEFAULT_MODES)
    root = project / "app" / "src" / "main" / "java" / "com" / "example" / "vnscreenreader" / "vision"
    try:
        quality = (root / "FrameQuality.kt").read_text(encoding="utf-8", errors="replace")
        for name in thresholds:
            m = re.search(r"const val " + name + r"\s*=\s*([0-9]+(?:\.[0-9]+)?)f?", quality)
            if m:
                thresholds[name] = float(m.group(1))
            else:
                notes.append("không đọc được %s từ FrameQuality.kt, dùng mặc định" % name)
    except OSError:
        notes.append("không mở được FrameQuality.kt, dùng ngưỡng mặc định")
    try:
        text = (root / "CameraMode.kt").read_text(encoding="utf-8", errors="replace")
        found = re.findall(r"^\s*([A-Z_]+)\(S\.[A-Z_]+,\s*([0-9_]+),\s*(true|false)\)", text, flags=re.M)
        parsed = {name: (int(interval.replace("_", "")), detail == "true") for name, interval, detail in found}
        if parsed:
            modes = parsed
        else:
            notes.append("không đọc được danh sách chế độ từ CameraMode.kt, dùng mặc định")
    except OSError:
        notes.append("không mở được CameraMode.kt, dùng nhịp mặc định")
    return thresholds, modes, notes


# ---------------------------------------------------------------- thu thập

def collect(lines: Iterable[str]) -> dict:
    """Đọc từng dòng, phân loại. Dòng không đúng khuôn (thẻ khác, rác) chỉ được đếm. Không bao giờ ném lỗi vì dữ liệu xấu."""
    frames: List[Frame] = []
    mode_switches: Counter = Counter()
    bound: Counter = Counter()
    failures: Counter = Counter()
    cloud_rows: List[dict] = []
    first_at: Optional[int] = None
    last_at: Optional[int] = None
    counts = Counter()
    for count, raw in enumerate(lines):
        if count >= MAX_LINES:
            counts["truncated"] = 1
            break
        line = raw.rstrip("\r\n")
        if len(line) > MAX_LINE_CHARS:
            counts["skipped"] += 1
            continue
        m = LINE_RE.match(line)
        if not m:
            counts["skipped"] += 1
            continue
        stamp, tag, rest = m.group(1), m.group(2), m.group(3).strip()
        at = _millis(stamp)
        if at is not None:
            first_at = at if first_at is None else min(first_at, at)
            last_at = at if last_at is None else max(last_at, at)
        counts[tag] += 1
        if tag == "CAMERA":
            _camera_line(rest, at, frames, mode_switches, bound, failures)
        else:
            _cloud_line(rest, cloud_rows, failures)
    span = (last_at - first_at) / 1000.0 if first_at is not None and last_at is not None and last_at >= first_at else None
    return {"frames": frames, "mode_switches": mode_switches, "bound": bound, "failures": failures,
            "cloud": cloud_rows, "counts": counts, "span_s": span}


def _camera_line(rest: str, at: Optional[int], frames: List[Frame], mode_switches: Counter, bound: Counter, failures: Counter) -> None:
    if rest.startswith("frame mode="):
        kv = dict(KV_RE.findall(rest))
        mode, ms, chars = kv.get("mode"), _int(kv.get("ms")), _int(kv.get("chars"))
        if mode and ms is not None and chars is not None:
            frames.append(Frame(mode, ms, chars, kv.get("hint", "NONE"), _int(kv.get("luma")), _int(kv.get("sharp")), _int(kv.get("lux")), at))
            return
    if rest.startswith("frame failed mode="):
        parts = rest.split()
        failures["khung lỗi %s: %s" % (parts[2].split("=", 1)[1], parts[3] if len(parts) > 3 else "?")] += 1
    elif rest.startswith("frame out of memory"):
        failures["khung hết bộ nhớ (%s)" % rest.split("mode=")[-1]] += 1
    elif re.fullmatch(r"mode=\w+", rest):
        mode_switches[rest.split("=", 1)[1]] += 1
    elif rest.startswith("bound mode="):
        bound[rest.split()[1].split("=", 1)[1]] += 1
    elif any(word in rest for word in ("failed", "error", "unavailable")):
        failures[DIGITS_RE.sub("N", rest)] += 1


def _cloud_line(rest: str, rows: List[dict], failures: Counter) -> None:
    if rest.startswith("op="):
        kv = dict(KV_RE.findall(rest))
        rows.append({"op": kv.get("op", "?"), "provider": kv.get("provider", "?"), "api": kv.get("api", "-"),
                     "result": kv.get("result", "?"), "ms": _int(kv.get("ms")), "bytes": _int(kv.get("imageBytes")),
                     "pages": _int(kv.get("pages")), "fallback": kv.get("fallback") == "yes"})
    elif any(word in rest for word in ("failed", "error", "failure")):
        failures["đám mây: " + DIGITS_RE.sub("N", rest)] += 1


# ---------------------------------------------------------------- phân tích

def _summary(values: Sequence[float]) -> Optional[dict]:
    if not values:
        return None
    s = sorted(values)
    return {"n": len(s), "p5": percentile(s, 5), "p25": percentile(s, 25), "p50": percentile(s, 50), "p75": percentile(s, 75),
            "p90": percentile(s, 90), "p95": percentile(s, 95), "max": float(s[-1]), "min": float(s[0])}


def _suggest(name: str, current: float, success: Sequence[float], fail: Sequence[float], flag_low: bool, min_class: int) -> dict:
    base = {"name": name, "current": current, "n_read": len(success), "n_unread": len(fail)}
    if len(success) < min_class or len(fail) < min_class:
        return {**base, "status": "thieu", "text": "%s: chưa đủ dữ liệu để gợi ý (cần ≥ %d khung đọc được và ≥ %d khung không đọc được trong cùng chế độ; hiện có %d và %d)."
                % (name, min_class, min_class, len(success), len(fail))}
    cut = best_cut(success, fail, flag_low)
    need = required_youden(len(success), len(fail))
    if cut is None or cut.youden < need:
        j = 0.0 if cut is None else cut.youden
        return {**base, "status": "khong_tach", "youden": j,
                "text": "%s: số đo không tách được khung đọc được khỏi khung không đọc được (J=%.3f, cần ≥ %.3f để vượt nhiễu); giữ ngưỡng hiện hành %g." % (name, j, need, current)}
    change = abs(cut.t - current) / current if current else 1.0
    status = "doi" if change > CHANGE_RATIO else "giu"
    detail = "bắt đúng %.0f%% khung không đọc được, báo nhầm %.0f%% khung đọc được" % (cut.caught * 100, cut.false_alarm * 100)
    if status == "doi":
        text = "%s: gợi ý đổi từ %g thành khoảng %.0f (%s; mẫu %d đọc được / %d không đọc được)." % (name, current, cut.t, detail, len(success), len(fail))
    else:
        text = "%s: giữ %g (điểm cắt tốt nhất ~%.0f, lệch %.0f%% so với hiện hành; %s)." % (name, current, cut.t, change * 100, detail)
    return {**base, "status": status, "suggested": round(cut.t, 1), "youden": cut.youden, "text": text}


def analyze(data: dict, thresholds: Dict[str, float], modes: Dict[str, Tuple[int, bool]], min_class: int = MIN_PER_CLASS) -> dict:
    frames: List[Frame] = data["frames"]
    by_mode: Dict[str, List[Frame]] = defaultdict(list)
    for f in frames:
        by_mode[f.mode].append(f)
    report_modes: Dict[str, dict] = {}
    suggestions: List[dict] = []
    warnings: List[str] = []
    dark, bright, blur = thresholds["DARK_MEAN"], thresholds["BRIGHT_MEAN"], thresholds["BLUR_VARIANCE"]

    for mode in sorted(by_mode, key=lambda m: (list(modes).index(m) if m in modes else len(modes), m)):
        items = by_mode[mode]
        interval, detail = modes.get(mode, (0, False))
        ms_values = [f.ms for f in items]
        read = [f for f in items if f.chars > 0]
        hints = Counter(f.hint for f in items)
        gaps: List[float] = []
        previous: Optional[Frame] = None
        for f in items:
            if previous is not None and previous.at is not None and f.at is not None and 0 <= f.at - previous.at <= BURST_GAP_S * 1000:
                gaps.append(float(f.at - previous.at))
            previous = f
        hint_detail = {}
        for hint in HINTS_OF_INTEREST:
            flagged = [f for f in items if f.hint == hint]
            if flagged:
                still_read = sum(1 for f in flagged if f.chars > 0)
                hint_detail[hint] = {"n": len(flagged), "share": len(flagged) / len(items), "still_read_share": still_read / len(flagged)}
        report_modes[mode] = {
            "n": len(items), "interval_ms": interval, "expects_detail": detail,
            "ms": _summary(ms_values), "chars": _summary([f.chars for f in items]),
            "luma": _summary([f.luma for f in items if f.luma is not None]), "sharp": _summary([f.sharp for f in items if f.sharp is not None]),
            "gap_ms": _summary(gaps), "read_share": len(read) / len(items), "hints": dict(hints), "hint_detail": hint_detail,
            "no_quality_stats": sum(1 for f in items if f.luma is None or f.sharp is None),
        }
        ms_summary = report_modes[mode]["ms"]
        if interval and ms_summary and ms_summary["p90"] > interval:
            warnings.append("%s: p90 thời gian xử lý %.0f ms lớn hơn nhịp đặt %d ms, nên khung tới lúc đang bận bị bỏ; nhịp thực sẽ chậm hơn nhịp đặt." % (mode, ms_summary["p90"], interval))
        for hint, d in hint_detail.items():
            if hint in ("TOO_DARK", "TOO_BRIGHT") and d["n"] >= 10 and d["still_read_share"] > 0.4:
                warnings.append("%s: %.0f%% khung bị báo %s vẫn đọc được chữ/mã, ngưỡng có vẻ quá khắt." % (mode, d["still_read_share"] * 100, hint))
            if hint in ("TOO_DARK", "TOO_BRIGHT") and d["share"] > 0.3 and d["n"] >= 10:
                warnings.append("%s: %.0f%% khung bị báo %s, quá nhiều; kiểm tra ngưỡng hoặc điều kiện ánh sáng khi thử." % (mode, d["share"] * 100, hint))

        measured = [f for f in items if f.luma is not None and f.sharp is not None]
        if measured:
            ok_light = [f for f in measured if dark <= f.luma <= bright]
            suggestions.append({"mode": mode, **_suggest("DARK_MEAN", dark, [f.luma for f in measured if f.chars > 0], [f.luma for f in measured if f.chars == 0], True, min_class)})
            suggestions.append({"mode": mode, **_suggest("BRIGHT_MEAN", bright, [f.luma for f in measured if f.chars > 0], [f.luma for f in measured if f.chars == 0], False, min_class)})
            if detail:
                suggestions.append({"mode": mode, **_suggest("BLUR_VARIANCE", blur, [f.sharp for f in ok_light if f.chars > 0], [f.sharp for f in ok_light if f.chars == 0], True, min_class)})

    pairs = [(f.lux, f.luma) for f in frames if f.lux is not None and f.luma is not None]
    lux = {"n_with_lux": sum(1 for f in frames if f.lux is not None), "n_frames": len(frames),
           "r_with_luma": pearson([p[0] for p in pairs], [p[1] for p in pairs]) if len(pairs) >= 20 else None,
           "summary": _summary([f.lux for f in frames if f.lux is not None])}

    cloud: Dict[str, dict] = {}
    for row in data["cloud"]:
        key = "%s/%s/%s" % (row["op"], row["provider"], row["api"])
        c = cloud.setdefault(key, {"n": 0, "results": Counter(), "fallback_results": Counter(), "ms": [], "bytes": []})
        if row["fallback"]:
            c["fallback_results"][row["result"]] += 1  # dòng ghi lần thử đầu thất bại rồi lùi sang API khác (không có ms)
            continue
        c["n"] += 1
        c["results"][row["result"]] += 1
        if row["ms"] is not None:
            c["ms"].append(row["ms"])
        if row["bytes"] is not None:
            c["bytes"].append(row["bytes"])
    cloud_report = {key: {"n": c["n"], "results": dict(c["results"]), "fallback_lines": sum(c["fallback_results"].values()),
                          "fallback_results": dict(c["fallback_results"]), "ms": _summary(c["ms"]), "bytes": _summary(c["bytes"])}
                    for key, c in sorted(cloud.items())}
    interactions_fallbacks = sum(1 for r in data["cloud"] if r["fallback"])
    interactions_total = sum(1 for r in data["cloud"] if r["api"] == "interactions" and not r["fallback"]) + interactions_fallbacks
    if interactions_total >= 5 and interactions_fallbacks / interactions_total > 0.5:
        warnings.append("Gemini: %d/%d lượt Interactions phải lùi sang generateContent; kiểm tra hợp đồng Interactions (tên trường, tiêu đề phiên bản API; chưa gọi thật khi viết mã)." % (interactions_fallbacks, interactions_total))

    return {"counts": dict(data["counts"]), "span_s": data["span_s"], "frames": len(frames), "modes": report_modes, "mode_switches": dict(data["mode_switches"]),
            "bound": dict(data["bound"]), "failures": dict(data["failures"].most_common()), "lux": lux, "cloud": cloud_report,
            "suggestions": suggestions, "warnings": warnings, "thresholds": thresholds}


# ---------------------------------------------------------------- hiển thị

def _fmt(summary: Optional[dict], keys: Sequence[str], unit: str = "") -> str:
    if not summary:
        return "không có dữ liệu"
    names = {"p5": "p5", "p25": "p25", "p50": "p50", "p75": "p75", "p90": "p90", "p95": "p95", "max": "tối đa", "min": "tối thiểu"}
    return " ".join("%s=%.0f%s" % (names[k], summary[k], unit) for k in keys)


def render(report: dict, notes: Sequence[str] = ()) -> List[str]:
    """Báo cáo văn bản thuần, mỗi ý một dòng (dễ nghe bằng trình đọc màn hình, KHÔNG dùng bảng)."""
    out: List[str] = []
    c = report["counts"]
    out.append("TỔNG QUAN")
    out.append("- Dòng CAMERA: %d, dòng CLOUD: %d, dòng bỏ qua (không đúng khuôn): %d%s" % (c.get("CAMERA", 0), c.get("CLOUD", 0), c.get("skipped", 0), "; TỆP QUÁ DÀI NÊN ĐÃ CẮT" if c.get("truncated") else ""))
    out.append("- Số khung phân tích: %d" % report["frames"])
    if report["span_s"] is not None:
        out.append("- Khoảng thời gian trong nhật ký: %.0f giây" % report["span_s"])
    for note in notes:
        out.append("- Ghi chú: %s" % note)
    if report["frames"] < 50:
        out.append("- CẢNH BÁO: dưới 50 khung, số liệu còn rất thô; thử thêm rồi gửi lại nhật ký.")
    t = report["thresholds"]
    out.append("- Ngưỡng hiện hành: tối < %g, sáng gắt > %g, mờ (độ nét) < %g" % (t["DARK_MEAN"], t["BRIGHT_MEAN"], t["BLUR_VARIANCE"]))
    if report["bound"]:
        out.append("- Số lần mở camera theo chế độ: " + ", ".join("%s %d" % kv for kv in sorted(report["bound"].items())))
    if report["mode_switches"]:
        out.append("- Số lần đổi sang chế độ: " + ", ".join("%s %d" % kv for kv in sorted(report["mode_switches"].items())))

    for mode, m in report["modes"].items():
        out.append("")
        out.append("CHẾ ĐỘ %s (%d khung, nhịp đặt %d ms%s)" % (mode, m["n"], m["interval_ms"], ", cần ảnh nét" if m["expects_detail"] else ""))
        out.append("- Thời gian xử lý (ms): " + _fmt(m["ms"], ("p50", "p90", "p95", "max")))
        if m["gap_ms"]:
            out.append("- Khoảng cách thực giữa hai khung liên tiếp (ms): " + _fmt(m["gap_ms"], ("p50", "p90")))
        out.append("- Số ký tự đọc được: " + _fmt(m["chars"], ("p50", "p90", "max")) + "; khung có kết quả: %.0f%%" % (m["read_share"] * 100))
        out.append("- Độ sáng khung (0-255): " + _fmt(m["luma"], ("p5", "p25", "p50", "p75", "p95")))
        out.append("- Độ nét (phương sai Laplace): " + _fmt(m["sharp"], ("p5", "p25", "p50", "p75", "p95")))
        if m["no_quality_stats"]:
            out.append("- %d khung không đo được độ sáng/độ nét" % m["no_quality_stats"])
        hints = ", ".join("%s %d" % kv for kv in sorted(m["hints"].items(), key=lambda kv: -kv[1]))
        out.append("- Gợi ý đã nói theo số khung: " + hints)
        for hint, d in m["hint_detail"].items():
            out.append("- %s: %d khung (%.0f%%), trong đó %.0f%% vẫn đọc được" % (hint, d["n"], d["share"] * 100, d["still_read_share"] * 100))

    lux = report["lux"]
    out.append("")
    out.append("CẢM BIẾN ÁNH SÁNG")
    if lux["n_with_lux"] == 0:
        out.append("- Không có dòng nào ghi lux (nhật ký cũ trước bản 2.35.0 hoặc máy không có cảm biến).")
    else:
        out.append("- %d/%d khung có lux; %s" % (lux["n_with_lux"], lux["n_frames"], _fmt(lux["summary"], ("p5", "p50", "p95", "max"))))
        if lux["r_with_luma"] is not None:
            r = lux["r_with_luma"]
            level = "mạnh" if abs(r) >= 0.7 else "vừa" if abs(r) >= 0.4 else "yếu"
            out.append("- Tương quan lux với độ sáng khung: r=%.2f (%s)%s" % (r, level, ". Cảm biến có thể dùng để báo thiếu sáng sớm hơn." if level == "mạnh" else ""))

    if report["cloud"]:
        out.append("")
        out.append("GỌI AI ĐÁM MÂY (thao tác/nhà cung cấp/API)")
        for key, d in report["cloud"].items():
            if d["n"]:
                results = ", ".join("%s %d" % kv for kv in sorted(d["results"].items()))
                extra = ""
                if d["ms"]:
                    extra += "; ms " + _fmt(d["ms"], ("p50", "p90", "max"))
                if d["bytes"]:
                    extra += "; ảnh gửi (byte) " + _fmt(d["bytes"], ("p50", "max"))
                out.append("- %s: %d lượt (%s)%s" % (key, d["n"], results, extra))
            if d["fallback_lines"]:
                why = ", ".join("%s %d" % kv for kv in sorted(d["fallback_results"].items()))
                out.append("- %s: %d lần thử đầu thất bại rồi lùi sang API khác (loại lỗi: %s)" % (key, d["fallback_lines"], why))

    if report["failures"]:
        out.append("")
        out.append("LỖI THEO LOẠI")
        for name, n in report["failures"].items():
            out.append("- %s: %d lần" % (name, n))

    out.append("")
    out.append("GỢI Ý HIỆU CHỈNH")
    if not report["suggestions"]:
        out.append("- Chưa có khung nào đo được độ sáng/độ nét nên chưa gợi ý được.")
    for s in report["suggestions"]:
        out.append("- [%s] %s" % (s["mode"], s["text"]))
    for w in report["warnings"]:
        out.append("- LƯU Ý: " + w)
    out.append("")
    out.append("GIỚI HẠN: khung 'không đọc được' cũng gồm lúc trước ống kính không có chữ/mã; chỉ tin gợi ý khi nhật ký lấy lúc chủ đích chĩa vào chữ hoặc mã, "
               "và luôn thử lại trên máy thật sau khi đổi ngưỡng.")
    return out


# ---------------------------------------------------------------- dòng lệnh

def _read_lines(paths: Sequence[str]) -> Iterable[str]:
    for path in paths:
        if path == "-":
            yield from sys.stdin
            continue
        with open(path, "r", encoding="utf-8", errors="replace") as handle:
            yield from handle


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Phân tích nhật ký camera (thẻ CAMERA, CLOUD) và gợi ý hiệu chỉnh ngưỡng.")
    parser.add_argument("logs", nargs="+", help="tệp nhật ký (hoặc - để đọc đầu vào chuẩn)")
    parser.add_argument("--project", help="thư mục gốc repo để đọc ngưỡng/nhịp hiện hành từ mã nguồn")
    parser.add_argument("--json", action="store_true", help="in kết quả dạng JSON thay vì văn bản")
    parser.add_argument("--min-class", type=int, default=MIN_PER_CLASS, help="số khung tối thiểu mỗi lớp để gợi ý ngưỡng (mặc định %d)" % MIN_PER_CLASS)
    args = parser.parse_args(argv)
    if args.min_class < 1:
        parser.error("--min-class phải >= 1")
    thresholds, modes, notes = dict(DEFAULT_THRESHOLDS), dict(DEFAULT_MODES), []
    if args.project:
        thresholds, modes, notes = read_project_settings(Path(args.project))
    try:
        data = collect(_read_lines(args.logs))
    except OSError as error:
        print("Không đọc được tệp nhật ký: %s" % error.__class__.__name__, file=sys.stderr)
        return 2
    report = analyze(data, thresholds, modes, args.min_class)
    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2, default=str))
    else:
        print("\n".join(render(report, notes)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
