#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""zipsync: xóa các tệp "dư" trong kho sau khi giải nén zip mới (chạy trong GitHub Actions).

Tệp dư = tệp đang được git theo dõi nhưng KHÔNG có trong bản zip mới (ví dụ tệp cổ mà bản mới đã bỏ đi).

Nguyên tắc an toàn (fail-safe: nghi ngờ thì KHÔNG xóa, chỉ ghi đè như workflow cũ):
  1. Zip phải chứa đủ các tệp đặc trưng của dự án (--marker), nếu không coi là zip một phần và không xóa gì.
  2. Không bao giờ chạm tới `.github/` (GITHUB_TOKEN không được sửa workflow) và tệp zip đang giải nén.
  3. Xóa nhiều hơn giới hạn (--max-percent, tối thiểu MIN_ALLOWED tệp) thì dừng, trừ khi có --allow-many.
  4. Không đi theo symlink; từ chối đường dẫn tuyệt đối, rỗng, có "." hoặc ".."; thư mục cha phải nằm trong kho.
  5. Mọi dòng in ra đều bắt đầu bằng chữ hoặc khoảng trắng, không bao giờ bằng tên tệp trần
     (tên tệp bắt đầu bằng "::" sẽ bị Actions hiểu là lệnh workflow); ký tự điều khiển trong tên được thoát.

Việc xóa chạy TRƯỚC bước chép đè, nên xung đột "tệp thành thư mục" hoặc "thư mục thành tệp" cũng được giải quyết.
Không dùng `git rm`/pathspec: xóa bằng os.unlink rồi `git add -A` ở bước sau ghi nhận, nên tên tệp có [ ] * ? không bị hiểu thành mẫu.

Độ phức tạp: thời gian O(n log n) (sắp xếp), bộ nhớ O(n), n = số tệp. Tương thích Python 3.8+.
"""
from __future__ import annotations

import argparse
import os
import subprocess
import sys
import unicodedata
from dataclasses import dataclass
from typing import Iterable, List, Optional, Sequence, Tuple

# Thư mục cấp cao nhất không bao giờ lấy từ zip và không bao giờ xóa trong kho.
PROTECTED_TOP = ".github"
# Thư mục cấp cao nhất bị bỏ qua khi liệt kê nội dung zip (.git mà bị chép đè sẽ phá kho).
SKIPPED_TOP = (".git", ".github")

# Luôn cho phép xóa tới ngần này tệp, kể cả khi kho nhỏ (tỉ lệ phần trăm sẽ quá chặt với kho vài chục tệp).
MIN_ALLOWED = 10
DEFAULT_MAX_PERCENT = 40
# Số tệp tối đa liệt kê trong commit message và nhật ký; phần còn lại gộp thành "và N tệp khác".
MAX_LISTED = 40
DEFAULT_TITLE = "Giai nen du an"

ACTION_DELETE = "delete"  # có tệp dư và được phép xóa
ACTION_NONE = "none"  # không có tệp dư
ACTION_SKIP = "skip"  # zip không đầy đủ: không xóa
ACTION_BLOCK = "block"  # quá giới hạn an toàn: không xóa


class UnsafePath(ValueError):
    """Đường dẫn không an toàn để xóa (tuyệt đối, rỗng, có '..', nằm ngoài kho, là thư mục...)."""


@dataclass(frozen=True)
class Plan:
    action: str
    stale: Tuple[str, ...]  # tệp dư, đã sắp xếp; rỗng khi action là skip
    candidates: int  # số tệp được theo dõi và không được bảo vệ (mẫu số của tỉ lệ)
    limit: int  # số tệp tối đa được xóa mà không cần --allow-many
    missing_markers: Tuple[str, ...] = ()


@dataclass(frozen=True)
class Report:
    suffix: str  # hậu tố tiêu đề commit, chỉ ASCII ("" khi không có gì đáng báo)
    headline: str  # một dòng kết quả
    items: Tuple[str, ...]  # các dòng chi tiết (mỗi dòng bắt đầu bằng "  - ")
    in_commit: bool  # có đưa phần mô tả vào thân commit không


# --------------------------------------------------------------------------------------------------
# Đọc cây tệp
# --------------------------------------------------------------------------------------------------
def list_leaf_paths(root: str) -> List[str]:
    """Mọi tệp và symlink dưới `root`, đường dẫn kiểu POSIX tương đối, đã sắp xếp.

    - Symlink (kể cả trỏ tới thư mục) là một mục lá, KHÔNG đi theo (không lọt ra ngoài `root`, không lặp vô hạn).
    - Bỏ qua thư mục cấp cao nhất `.git` và `.github`. Thư mục rỗng không có mục nào (git cũng không theo dõi chúng).
    """
    out: List[str] = []
    stack = [""]
    while stack:
        rel_dir = stack.pop()
        abs_dir = os.path.join(root, rel_dir) if rel_dir else root
        with os.scandir(abs_dir) as it:
            for entry in it:
                rel = rel_dir + "/" + entry.name if rel_dir else entry.name
                if not rel_dir and entry.name in SKIPPED_TOP:
                    continue
                if entry.is_dir(follow_symlinks=False):
                    stack.append(rel)
                else:
                    out.append(rel)
    out.sort()
    return out


def git_tracked(repo: str) -> List[str]:
    """Các đường dẫn git đang theo dõi (`git ls-files -z`: phân tách bằng NUL nên tên lạ không bị hỏng)."""
    res = subprocess.run(["git", "-C", repo, "ls-files", "-z"], check=True, stdout=subprocess.PIPE)
    raw = res.stdout.decode("utf-8", "surrogateescape")
    return sorted(p for p in raw.split("\0") if p)


# --------------------------------------------------------------------------------------------------
# Lập kế hoạch (thuần hàm, không đụng đĩa)
# --------------------------------------------------------------------------------------------------
def is_protected(path: str) -> bool:
    """Chỉ `.github` ở cấp cao nhất được bảo vệ (một thư mục `.github` lồng sâu hơn là tệp bình thường)."""
    return path == PROTECTED_TOP or path.startswith(PROTECTED_TOP + "/")


def make_plan(
    tracked: Iterable[str],
    zip_paths: Iterable[str],
    zip_name: str,
    markers: Sequence[str],
    max_percent: int,
    allow_many: bool,
) -> Plan:
    """Quyết định xóa gì. So khớp chuỗi tuyệt đối (không chuẩn hóa Unicode): zip là nguồn sự thật."""
    zip_set = set(zip_paths)

    # Rào 1: zip phải trông như bản chụp đầy đủ của dự án.
    missing = tuple(m for m in markers if m not in zip_set)
    if missing:
        return Plan(ACTION_SKIP, (), 0, 0, missing)

    # Ứng viên bị xóa = tệp đang theo dõi, trừ vùng được bảo vệ và chính tệp zip (workflow tự xóa zip ở bước khác).
    candidates = [p for p in tracked if not is_protected(p) and p != zip_name]
    stale = tuple(sorted(p for p in candidates if p not in zip_set))

    # Rào 2: giới hạn số lượng. Làm tròn lên để tỉ lệ không bao giờ chặt hơn mong đợi.
    limit = max(MIN_ALLOWED, -(-len(candidates) * max_percent // 100))
    if not stale:
        return Plan(ACTION_NONE, (), len(candidates), limit)
    if len(stale) > limit and not allow_many:
        return Plan(ACTION_BLOCK, stale, len(candidates), limit)
    return Plan(ACTION_DELETE, stale, len(candidates), limit)


# --------------------------------------------------------------------------------------------------
# Áp dụng kế hoạch (đụng đĩa)
# --------------------------------------------------------------------------------------------------
def _validate_rel(rel: str) -> None:
    """Từ chối đường dẫn tương đối không an toàn trước khi xóa."""
    if not rel or "\0" in rel:
        raise UnsafePath("đường dẫn rỗng hoặc chứa NUL: " + display_name(rel))
    parts = rel.split("/")
    # Đường dẫn tuyệt đối ("/etc/x") cũng dính ở đây vì thành phần đầu tiên rỗng.
    if any(p in ("", ".", "..") for p in parts):
        raise UnsafePath("đường dẫn tuyệt đối hoặc có thành phần rỗng, '.' hoặc '..': " + display_name(rel))
    if parts[0] in SKIPPED_TOP:
        raise UnsafePath("không được xóa trong " + parts[0] + ": " + display_name(rel))


def apply_plan(repo: str, stale: Iterable[str]) -> int:
    """Xóa các tệp dư và các thư mục cha đã rỗng. Trả về số tệp thực sự bị xóa.

    Kiểm tra TOÀN BỘ danh sách trước, rồi mới xóa: một đường dẫn xấu làm ném UnsafePath khi chưa xóa gì cả
    (workflow chạy `set -e` nên lượt chạy hỏng trước bước commit, không để lại kho nửa vời).
    Symlink bị xóa chính nó, không động tới đích.
    """
    paths = list(stale)
    repo_real = os.path.realpath(repo)
    for rel in paths:
        _validate_rel(rel)
        full = os.path.join(repo, rel)
        # Phòng thủ chiều sâu: thư mục cha (sau khi gỡ symlink) phải nằm trong kho.
        parent_real = os.path.realpath(os.path.dirname(full))
        if parent_real != repo_real and not parent_real.startswith(repo_real + os.sep):
            raise UnsafePath("thư mục cha nằm ngoài kho: " + display_name(rel))
        if os.path.isdir(full) and not os.path.islink(full):
            raise UnsafePath("là thư mục, không phải tệp: " + display_name(rel))

    removed = 0
    parents = set()
    for rel in paths:
        try:
            os.unlink(os.path.join(repo, rel))
        except FileNotFoundError:
            continue  # đã biến mất, mục tiêu "không còn tệp này" đã đạt
        removed += 1
        parents.add(os.path.dirname(rel))

    # Dọn thư mục rỗng từ sâu lên nông; rmdir tự thất bại khi thư mục còn nội dung nên không thể xóa nhầm.
    for d in sorted(parents, key=lambda x: x.count("/"), reverse=True):
        cur = d
        while cur:
            try:
                os.rmdir(os.path.join(repo, cur))
            except OSError:
                break
            cur = os.path.dirname(cur)
    return removed


# --------------------------------------------------------------------------------------------------
# Báo cáo
# --------------------------------------------------------------------------------------------------
def display_name(path: str) -> str:
    """Tên tệp an toàn để in: ký tự điều khiển/định dạng/thay thế (xuống dòng, RLO, byte UTF-8 hỏng...) thành \\uXXXX."""
    out = []
    for ch in path:
        if unicodedata.category(ch)[0] == "C":
            code = ord(ch)
            out.append("\\u%04x" % code if code <= 0xFFFF else "\\U%08x" % code)
        else:
            out.append(ch)
    return "".join(out)


def _item_lines(paths: Sequence[str]) -> Tuple[str, ...]:
    shown = ["  - " + display_name(p) for p in paths[:MAX_LISTED]]
    rest = len(paths) - MAX_LISTED
    if rest > 0:
        shown.append("  ... và %d tệp khác" % rest)
    return tuple(shown)


def build_report(plan: Plan, max_percent: int, dry_run: bool) -> Report:
    n = len(plan.stale)
    if plan.action == ACTION_NONE:
        return Report("", "Không có tệp dư: mọi tệp trong kho đều có trong zip.", (), False)
    if plan.action == ACTION_SKIP:
        names = ", ".join(display_name(m) for m in plan.missing_markers)
        return Report(
            " (khong xoa tep du: zip khong day du)",
            "Không xóa tệp dư: zip thiếu tệp đặc trưng của dự án (%s), coi là zip một phần và chỉ ghi đè." % names,
            (),
            True,
        )
    if plan.action == ACTION_BLOCK:
        return Report(
            " (KHONG xoa %d tep du: vuot gioi han an toan %d)" % (n, plan.limit),
            'KHÔNG xóa %d tệp dư vì vượt giới hạn an toàn (%d tệp, %d%% số tệp trong kho). Nếu zip đúng là bản đầy đủ, '
            'tải lại zip và chạy lại với ô "Cho phép xóa nhiều tệp" được chọn. Các tệp dư:' % (n, plan.limit, max_percent),
            _item_lines(plan.stale),
            True,
        )
    verb = "[chạy thử] Sẽ xóa" if dry_run else "Đã xóa"
    return Report(
        " (xoa %d tep du)" % n,
        "%s %d tệp có trong kho nhưng không có trong zip:" % (verb, n),
        _item_lines(plan.stale),
        True,
    )


def commit_message(title: str, report: Report) -> str:
    """Tiêu đề (ASCII, giữ nguyên "Giai nen du an" khi không có gì đáng báo) + thân chỉ khi cần."""
    msg = title + report.suffix + "\n"
    if report.in_commit:
        msg += "\n" + "\n".join((report.headline,) + report.items) + "\n"
    return msg


# --------------------------------------------------------------------------------------------------
# Dòng lệnh
# --------------------------------------------------------------------------------------------------
def _percent(value: str) -> int:
    try:
        number = int(value)
    except ValueError:
        raise argparse.ArgumentTypeError("phải là số nguyên từ 0 đến 100")
    if not 0 <= number <= 100:
        raise argparse.ArgumentTypeError("phải nằm trong khoảng 0 đến 100")
    return number


def parse_args(argv: Optional[Sequence[str]]) -> argparse.Namespace:
    p = argparse.ArgumentParser(description="Xóa tệp dư trong kho sau khi giải nén zip.")
    p.add_argument("--src", required=True, help="thư mục chứa nội dung zip đã giải nén (đã bỏ thư mục bọc ngoài)")
    p.add_argument("--zip", required=True, help="tệp zip đang giải nén (tính từ gốc kho); không bao giờ bị coi là tệp dư")
    p.add_argument("--message-file", required=True, help="nơi ghi commit message")
    p.add_argument("--repo", default=".", help="thư mục gốc của kho git (mặc định: thư mục hiện tại)")
    p.add_argument("--marker", action="append", default=[], help="tệp bắt buộc có trong zip; có thể lặp lại")
    p.add_argument("--max-percent", type=_percent, default=DEFAULT_MAX_PERCENT)
    p.add_argument("--allow-many", action="store_true", help="bỏ qua giới hạn số lượng xóa")
    p.add_argument("--dry-run", action="store_true", help="chỉ lập kế hoạch và báo cáo, không xóa gì")
    p.add_argument("--title", default=DEFAULT_TITLE, help="tiêu đề commit")
    return p.parse_args(argv)


def _emit(report: Report) -> None:
    """In ra nhật ký và, nếu chạy trong Actions, thêm vào trang tóm tắt của lượt chạy."""
    lines = (report.headline,) + report.items
    for line in lines:
        print(line)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8", errors="backslashreplace") as fh:
            fh.write("### Đồng bộ xóa tệp dư\n\n" + "\n".join(lines) + "\n")


def _force_utf8_output() -> None:
    """Nhật ký chứa tiếng Việt: ép UTF-8 (và thoát ký tự lạ) để locale lạ của máy chạy không làm ném UnicodeEncodeError."""
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="backslashreplace")
        except (AttributeError, ValueError):
            pass  # luồng không hỗ trợ (ví dụ StringIO khi kiểm thử): giữ nguyên


def main(argv: Optional[Sequence[str]] = None) -> int:
    _force_utf8_output()
    args = parse_args(argv)
    try:
        zip_rel = os.path.relpath(args.zip, args.repo).replace(os.sep, "/")
        plan = make_plan(
            git_tracked(args.repo),
            list_leaf_paths(args.src),
            zip_rel,
            args.marker,
            args.max_percent,
            args.allow_many,
        )
        if plan.action == ACTION_DELETE and not args.dry_run:
            apply_plan(args.repo, plan.stale)
    except (OSError, subprocess.CalledProcessError, UnsafePath) as exc:
        print("::error::Lỗi khi đồng bộ xóa tệp dư: %s" % display_name(str(exc)))
        return 1

    report = build_report(plan, args.max_percent, args.dry_run)
    with open(args.message_file, "w", encoding="utf-8", errors="backslashreplace") as fh:
        fh.write(commit_message(args.title, report))
    _emit(report)
    return 0


if __name__ == "__main__":
    sys.exit(main())
