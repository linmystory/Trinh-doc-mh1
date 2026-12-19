#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Ghép unzip.yml từ mẫu (unzip.yml.tmpl) và zipsync.py: nhúng nguyên văn mã Python vào heredoc của bước `run`.

Dùng:  python3 build_workflow.py <đường dẫn unzip.yml đầu ra>
Chặn sớm mọi thứ làm hỏng việc nhúng (dòng kết thúc heredoc trùng, ${{ }} bị Actions hiểu nhầm, tab).
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PLACEHOLDER = "@@ZIPSYNC@@"
INDENT = " " * 10  # thụt lề nội dung khối `run: |` (steps -> '- name' -> 'run:' -> nội dung)


def build() -> str:
    with open(os.path.join(HERE, "unzip.yml.tmpl"), encoding="utf-8") as fh:
        tmpl = fh.read()
    with open(os.path.join(HERE, "zipsync.py"), encoding="utf-8") as fh:
        py = fh.read()

    lines = py.splitlines()
    if "PY" in lines:
        raise SystemExit("zipsync.py có một dòng đúng bằng 'PY': trùng dòng kết thúc heredoc")
    if "${{" in py:
        raise SystemExit("zipsync.py chứa '${{': Actions sẽ hiểu là biểu thức")
    if "\t" in py:
        raise SystemExit("zipsync.py chứa ký tự tab")

    marker_line = INDENT + PLACEHOLDER
    if tmpl.count(marker_line) != 1:
        raise SystemExit("mẫu phải có đúng một dòng '%s'" % marker_line)
    body = "\n".join((INDENT + line) if line else "" for line in lines)
    return tmpl.replace(marker_line, body)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("cách dùng: build_workflow.py <unzip.yml đầu ra>")
    out = build()
    os.makedirs(os.path.dirname(os.path.abspath(sys.argv[1])), exist_ok=True)
    with open(sys.argv[1], "w", encoding="utf-8", newline="\n") as fh:
        fh.write(out)
    print("đã ghi", sys.argv[1], len(out.splitlines()), "dòng")
