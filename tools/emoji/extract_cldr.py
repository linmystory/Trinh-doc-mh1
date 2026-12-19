#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Trích dữ liệu emoji NGUYÊN VĂN từ nguồn chính thức của Unicode vào tools/emoji/ (chạy khi muốn nâng phiên bản).

    python3 tools/emoji/extract_cldr.py <thư mục cldr-json/cldr-json> <thư mục unicodetools/unicodetools/data>

Nguồn:
  - CLDR JSON:  https://github.com/unicode-org/cldr-json      (gói cldr-annotations-full và cldr-annotations-derived-full)
  - emoji-test: https://github.com/unicode-org/unicodetools   (unicodetools/data/emoji/<phiên bản>/emoji-test.txt)
  - emoji-data: https://github.com/unicode-org/unicodetools   (unicodetools/data/ucd/<phiên bản>.0/emoji/emoji-data.txt)

Ghi đè (không sửa tay):
  cldr/names_<ngôn ngữ>.tsv   tên emoji (trường "tts") của CLDR, chép ĐÚNG TỪNG KÝ TỰ, không dịch lại, không rút gọn
  cldr/VERSION.txt            phiên bản CLDR / Emoji / Unicode và commit nguồn
  emoji-test.txt, emoji-data.txt   bản sao nguyên vẹn (so SHA-256 sau khi chép)
  NGUON_DU_LIEU.txt           nguồn, ngày commit, SHA-256 từng tệp đọc vào / ghi ra

Quy tắc lọc DUY NHẤT: bỏ mục có màu da (U+1F3FB..1F3FF) đi kèm ký tự khác, vì EmojiText luôn bỏ màu da trước khi tra bảng.
Ký tự màu da đứng một mình vẫn được giữ. Mọi mục còn lại (kể cả cờ, khung phím, ký hiệu) được giữ nguyên.
"""
import hashlib
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
LANGS = ("vi", "en")  # ngôn ngữ của gói emoji hiện có (Dictionaries: "vi" và mặc định "en")
FE0F = 0xFE0F


def sha256(path):
    h = hashlib.sha256()
    h.update(Path(path).read_bytes())
    return h.hexdigest()


def git(repo, *args):
    try:
        out = subprocess.run(["git", "-C", str(repo), *args], capture_output=True, text=True, check=True)
        return out.stdout.strip()
    except (OSError, subprocess.CalledProcessError):
        return "không rõ"


def is_skin(cp):
    return 0x1F3FB <= cp <= 0x1F3FF


def hexseq(s):
    return "-".join("%04X" % ord(c) for c in s)


def read_entries(cldr, lang):
    """annotations rồi annotationsDerived (giữ thứ tự trong tệp JSON); trả về (dict emoji -> tts, danh sách tệp nguồn)."""
    out, sources = {}, []
    for pkg, top in (("cldr-annotations-full/annotations", "annotations"),
                     ("cldr-annotations-derived-full/annotationsDerived", "annotationsDerived")):
        path = cldr / pkg / lang / "annotations.json"
        sources.append(path)
        data = json.loads(path.read_text(encoding="utf-8"))[top]["annotations"]
        for emoji, value in data.items():
            tts = value.get("tts")
            if tts is None:
                continue
            if len(tts) != 1:
                raise SystemExit(f"{path}: {hexseq(emoji)} có {len(tts)} tên tts (mong đợi đúng 1)")
            if emoji in out and out[emoji] != tts[0]:
                raise SystemExit(f"{lang}: {hexseq(emoji)} có hai tên khác nhau giữa annotations và annotationsDerived")
            out.setdefault(emoji, tts[0])
    return out, sources


def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    cldr, ut = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
    # Gốc kho git (để ghi commit và đường dẫn tương đối chính xác).
    repo_cldr = Path(git(cldr, "rev-parse", "--show-toplevel"))
    repo_ut = Path(git(ut, "rev-parse", "--show-toplevel"))
    pkg = json.loads((cldr / "cldr-annotations-full/package.json").read_text(encoding="utf-8"))
    pkg_d = json.loads((cldr / "cldr-annotations-derived-full/package.json").read_text(encoding="utf-8"))
    if pkg["version"] != pkg_d["version"]:
        raise SystemExit("hai gói annotations khác phiên bản CLDR")
    cldr_version = pkg["version"]

    # --- emoji-test và emoji-data: tự tìm phiên bản mới nhất có trong kho (thư mục số lớn nhất, không phải "dev").
    emoji_dirs = sorted((p for p in (ut / "emoji").iterdir() if re.fullmatch(r"\d+\.\d+", p.name)),
                        key=lambda p: tuple(int(x) for x in p.name.split(".")))
    emoji_dir = emoji_dirs[-1]
    ucd_dir = ut / "ucd" / (emoji_dir.name + ".0") / "emoji"
    emoji_test, emoji_data = emoji_dir / "emoji-test.txt", ucd_dir / "emoji-data.txt"
    head = emoji_test.read_text(encoding="utf-8").splitlines()[:12]
    ver = next(re.match(r"# Version: (\S+)", l).group(1) for l in head if l.startswith("# Version:"))
    date = next(l[len("# Date: "):] for l in head if l.startswith("# Date:"))
    if ver != emoji_dir.name:
        raise SystemExit(f"emoji-test.txt ghi Version {ver} nhưng nằm trong thư mục {emoji_dir.name}")

    lines = [
        "Nguồn dữ liệu của gói emoji (do tools/emoji/extract_cldr.py ghi; không sửa tay)",
        "",
        f"CLDR: {cldr_version}",
        "  Kho:      https://github.com/unicode-org/cldr-json",
        f"  Commit đã đọc:   {git(repo_cldr, 'rev-parse', 'HEAD')}",
        f"  Ngày của commit: {git(repo_cldr, 'log', '-1', '--format=%cI')}",
        f"  Tiêu đề commit:  {git(repo_cldr, 'log', '-1', '--format=%s')}",
        "  Trang phát hành: https://cldr.unicode.org/downloads/cldr-49 (CLDR 49.0.0 phát hành 2026-10-22, cập nhật cho Unicode 18, có tên emoji mới)",
        "",
        f"emoji-test.txt và emoji-data.txt: Emoji {ver}",
        "  Kho:      https://github.com/unicode-org/unicodetools",
        f"  Commit đã đọc:   {git(repo_ut, 'rev-parse', 'HEAD')}",
        f"  Ngày của commit: {git(repo_ut, 'log', '-1', '--format=%cI')} (ngày của kho, không phải ngày của emoji-test)",
        f"  Đường dẫn: unicodetools/data/emoji/{emoji_dir.name}/emoji-test.txt (tệp ghi Date: {date})",
        f"             unicodetools/data/ucd/{emoji_dir.name}.0/emoji/emoji-data.txt",
        "  (unicode.org không truy cập được từ máy dựng; đây là bản cùng đường dẫn nguồn của Unicode trên GitHub.)",
        "",
        "Tệp trong tools/emoji (SHA-256 của tệp NGUỒN đọc vào, rồi của tệp đã ghi):",
    ]

    (HERE / "cldr").mkdir(exist_ok=True)
    for lang in LANGS:
        entries, sources = read_entries(cldr, lang)
        kept, skipped = [], 0
        for emoji, tts in entries.items():
            core = [c for c in emoji if ord(c) != FE0F]
            if len(core) > 1 and any(is_skin(ord(c)) for c in core):
                skipped += 1
                continue
            if "\t" in tts or "\n" in tts or tts != tts.strip() or not tts:
                raise SystemExit(f"{lang}: tên của {hexseq(emoji)} có ký tự điều khiển hoặc khoảng trắng thừa")
            kept.append(f"{hexseq(emoji)}\t{tts}")
        out = HERE / "cldr" / f"names_{lang}.tsv"
        header = [
            f"# CLDR {cldr_version}, ngôn ngữ {lang}: tên emoji (trường \"tts\") CHÉP NGUYÊN VĂN từ cldr-json, không sửa/dịch lại/rút gọn.",
            "# Nguồn: cldr-annotations-full/annotations/%s/annotations.json (sha256 %s)" % (lang, sha256(sources[0])),
            "#        cldr-annotations-derived-full/annotationsDerived/%s/annotations.json (sha256 %s)" % (lang, sha256(sources[1])),
            f"# Thứ tự: như trong tệp JSON (annotations trước, annotationsDerived sau). Mục: {len(kept)}; bỏ {skipped} mục có màu da đi kèm ký tự khác.",
            "# MÃ (hex, nối bằng '-', giữ nguyên U+FE0F)<TAB>tên",
        ]
        out.write_text("\n".join(header + kept) + "\n", encoding="utf-8", newline="\n")
        lines.append(f"  cldr/names_{lang}.tsv: {len(kept)} mục (bỏ {skipped} mục có màu da)")
        lines.append(f"    nguồn {sources[0].relative_to(repo_cldr)} {sha256(sources[0])}")
        lines.append(f"    nguồn {sources[1].relative_to(repo_cldr)} {sha256(sources[1])}")
        lines.append(f"    đã ghi {sha256(out)}")

    for src in (emoji_test, emoji_data):
        dst = HERE / src.name
        shutil.copyfile(src, dst)
        if sha256(src) != sha256(dst):
            raise SystemExit(f"chép {src.name} không nguyên vẹn")
        lines.append(f"  {src.name}: {sha256(dst)} (bản sao nguyên vẹn của {src.relative_to(repo_ut)})")

    (HERE / "cldr" / "VERSION.txt").write_text(
        f"CLDR={cldr_version}\nCLDR_COMMIT={git(repo_cldr, 'rev-parse', 'HEAD')}\nEMOJI={ver}\nUNICODE={ver}.0\n",
        encoding="utf-8", newline="\n")
    (HERE / "NGUON_DU_LIEU.txt").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
