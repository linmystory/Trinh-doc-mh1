# -*- coding: utf-8 -*-
"""Giả lập GitHub Actions: chạy ĐÚNG đoạn `run:` trích từ unzip.yml sinh ra, trên kho git thật (kho "remote" cục bộ).

Không giả lập được: actions/checkout (thay bằng git clone), quyền của GITHUB_TOKEN, runner thật.
Chạy: python3 test_workflow_sim.py
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

import yaml

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import build_workflow  # noqa: E402

# Hai đường dẫn của môi trường soạn thảo ban đầu (bản sao kho thật và zip v68). Vắng thì bài kiểm thử dùng chúng tự bỏ qua.
REAL_CLONE = "/home/claude/work/repo_clone/real"
REAL_ZIP = "/home/claude/work/dist/VnScreenReaderPro_v68.zip"

WORKFLOW_TEXT = build_workflow.build()
WORKFLOW = yaml.safe_load(WORKFLOW_TEXT)
STEP = WORKFLOW["jobs"]["unzip"]["steps"][1]
RUN_SCRIPT = STEP["run"]
CHAIN = WORKFLOW["jobs"]["unzip"]["steps"][2]  # bước cuối: khởi chạy "Build APK" sau khi đã đẩy commit giải nén
CHAIN_SCRIPT = CHAIN["run"]

# `gh` giả cho bài kiểm thử bước cuối: ghi mỗi đối số một dòng vào $GH_LOG rồi thoát với mã $GH_EXIT.
FAKE_GH = """#!/bin/sh
for a in "$@"; do printf '%s\\n' "$a" >> "$GH_LOG"; done
exit "$GH_EXIT"
"""

MARKERS = {"settings.gradle.kts": b"// settings", "app/build.gradle.kts": b"// app build"}
# Cô lập cấu hình git của máy; KHÔNG đặt danh tính ở đây vì workflow tự `git config user.*` (như trên runner thật).
GIT_ENV = {
    "GIT_CONFIG_GLOBAL": "/dev/null",
    "GIT_CONFIG_SYSTEM": "/dev/null",
    "GIT_TERMINAL_PROMPT": "0",
}
# Danh tính chỉ dùng cho commit "người dùng" (tạo kho ban đầu, tải zip lên).
SEED_IDENTITY = {
    "GIT_AUTHOR_NAME": "seed",
    "GIT_AUTHOR_EMAIL": "seed@example.com",
    "GIT_COMMITTER_NAME": "seed",
    "GIT_COMMITTER_EMAIL": "seed@example.com",
}


def sh(args, cwd=None, env=None, check=True):
    full_env = dict(os.environ)
    full_env.update(GIT_ENV)
    full_env.update(env or {})
    res = subprocess.run(args, cwd=cwd, env=full_env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if check and res.returncode != 0:
        raise AssertionError("%r failed:\n%s" % (args, res.stdout.decode("utf-8", "replace")))
    return res


def write_file(root, rel, data, mode=None):
    full = os.path.join(root, rel)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    if isinstance(data, tuple) and data[0] == "symlink":
        os.symlink(data[1], full)
        return
    with open(full, "wb") as fh:
        fh.write(data)
    if mode:
        os.chmod(full, mode)


def make_zip(path, entries, wrapper=None):
    """entries: {tên: bytes | ("exec", bytes) | ("symlink", đích)}. wrapper: thư mục bọc ngoài."""
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as zf:
        for name, value in entries.items():
            arc = (wrapper + "/" + name) if wrapper else name
            info = zipfile.ZipInfo(arc, date_time=(2026, 12, 2, 6, 0, 0))
            info.create_system = 3
            if isinstance(value, tuple) and value[0] == "symlink":
                info.external_attr = (0o120777 & 0xFFFF) << 16
                zf.writestr(info, value[1])
            elif isinstance(value, tuple) and value[0] == "exec":
                info.external_attr = 0o100755 << 16
                zf.writestr(info, value[1])
            else:
                info.external_attr = 0o100644 << 16
                zf.writestr(info, value)


class Result:
    def __init__(self, rc, out, summary, gh_output=""):
        # gh_output: nội dung tệp $GITHUB_OUTPUT (đầu ra của bước dành cho các bước sau).
        self.rc, self.out, self.summary, self.gh_output = rc, out, summary, gh_output


class Sandbox:
    """Kho remote (bare) + các thao tác: người dùng tải zip lên, chạy workflow, đọc kết quả."""

    def __init__(self, tmp, initial):
        self.tmp = tmp
        self.remote = os.path.join(tmp, "remote.git")
        self.runs = 0
        sh(["git", "init", "--bare", "-q", "-b", "main", self.remote])
        seed = os.path.join(tmp, "seed")
        sh(["git", "clone", "-q", self.remote, seed], check=False)
        sh(["git", "checkout", "-q", "-B", "main"], cwd=seed)
        for rel, data in initial.items():
            write_file(seed, rel, data)
        self._commit_push(seed, "init")
        self.seed = seed

    def _commit_push(self, repo, message, who="seed"):
        sh(["git", "add", "-A"], cwd=repo)
        sh(["git", "commit", "-q", "-m", message], cwd=repo,
           env=dict(SEED_IDENTITY, GIT_AUTHOR_NAME=who, GIT_COMMITTER_NAME=who))
        sh(["git", "push", "-q", "origin", "HEAD:main"], cwd=repo)

    def upload_zip(self, name, entries, wrapper=None, src_zip=None):
        sh(["git", "pull", "-q", "--ff-only", "origin", "main"], cwd=self.seed)
        target = os.path.join(self.seed, name)
        if src_zip:
            shutil.copy(src_zip, target)
        else:
            make_zip(target, entries, wrapper)
        self._commit_push(self.seed, "Add files via upload", who="Linmy")

    def run_workflow(self, xoa=None, many=None, extra_env=None, script=None):
        self.runs += 1
        work = os.path.join(self.tmp, "work%d" % self.runs)
        sh(["git", "clone", "-q", "-b", "main", self.remote, work])
        script_path = os.path.join(self.tmp, "run%d.sh" % self.runs)
        with open(script_path, "w", encoding="utf-8") as fh:
            fh.write(script if script is not None else RUN_SCRIPT)
        summary = os.path.join(self.tmp, "summary%d.md" % self.runs)
        gh_output = os.path.join(self.tmp, "output%d.txt" % self.runs)
        env = {"GITHUB_STEP_SUMMARY": summary, "GITHUB_OUTPUT": gh_output}
        if xoa is not None:
            env["XOA_TEP_DU"] = xoa
        if many is not None:
            env["CHO_PHEP_XOA_NHIEU"] = many
        env.update(extra_env or {})
        # EVENT_NAME cũng bị gỡ khỏi môi trường máy chủ để mỗi bài kiểm thử tự quyết định có phải lượt chạy do "push" hay không.
        base = {k: v for k, v in os.environ.items() if k not in ("XOA_TEP_DU", "CHO_PHEP_XOA_NHIEU", "EVENT_NAME")}
        base.update(GIT_ENV)
        base.update(env)
        res = subprocess.run(["bash", "-e", script_path], cwd=work, env=base,
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        text = ""
        if os.path.exists(summary):
            with open(summary, encoding="utf-8") as fh:
                text = fh.read()
        output_text = ""
        if os.path.exists(gh_output):
            with open(gh_output, encoding="utf-8") as fh:
                output_text = fh.read()
        self.work = work
        return Result(res.returncode, res.stdout.decode("utf-8", "replace"), text, output_text)

    # --- đọc kết quả trên remote ---
    def tree(self, rev="main"):
        out = sh(["git", "--git-dir", self.remote, "ls-tree", "-r", "-z", rev]).stdout.decode("utf-8", "surrogateescape")
        entries = {}
        for item in out.split("\0"):
            if not item:
                continue
            meta, path = item.split("\t", 1)
            mode, _kind, sha = meta.split()
            entries[path] = (mode, sha)
        return entries

    def files(self, rev="main"):
        return set(self.tree(rev))

    def blob(self, path, rev="main"):
        return sh(["git", "--git-dir", self.remote, "show", "%s:%s" % (rev, path)]).stdout

    def message(self, rev="main"):
        return sh(["git", "--git-dir", self.remote, "log", "-1", "--format=%B", rev]).stdout.decode("utf-8")

    def author(self, rev="main"):
        return sh(["git", "--git-dir", self.remote, "log", "-1", "--format=%an <%ae>", rev]).stdout.decode().strip()

    def head(self):
        return sh(["git", "--git-dir", self.remote, "rev-parse", "main"]).stdout.decode().strip()

    def commit_count(self):
        return int(sh(["git", "--git-dir", self.remote, "rev-list", "--count", "main"]).stdout.decode().strip())


WORKFLOW_FILES = {
    ".github/workflows/unzip.yml": b"old workflow",
    ".github/workflows/build.yml": b"build workflow",
}


class WorkflowFileTest(unittest.TestCase):
    """Kiểm tra bản thân tệp unzip.yml sinh ra."""

    def test_structure(self):
        on = WORKFLOW.get("on", WORKFLOW.get(True))
        self.assertEqual(set(on), {"push", "workflow_dispatch"})
        # Tự chạy khi đẩy lên main/master có đụng tới tệp .zip ở thư mục gốc (mẫu `*` không khớp dấu `/`, nên zip nằm trong thư mục con không kích hoạt).
        self.assertEqual(on["push"], {"branches": ["main", "master"], "paths": ["*.zip"]})
        inputs = on["workflow_dispatch"]["inputs"]
        self.assertEqual(inputs["xoa_tep_du"]["default"], True)
        self.assertEqual(inputs["xoa_tep_du"]["type"], "boolean")
        self.assertEqual(inputs["cho_phep_xoa_nhieu"]["default"], False)
        self.assertEqual(inputs["cho_phep_xoa_nhieu"]["type"], "boolean")
        # actions: write chỉ để bước cuối gọi `gh workflow run build.yml` (workflow_dispatch do GITHUB_TOKEN tạo ra thì vẫn sinh lượt chạy).
        self.assertEqual(WORKFLOW["permissions"], {"contents": "write", "actions": "write"})
        self.assertEqual(WORKFLOW["concurrency"], {"group": "giai-nen-zip", "cancel-in-progress": False})
        job = WORKFLOW["jobs"]["unzip"]
        self.assertEqual(job["runs-on"], "ubuntu-latest")
        self.assertEqual(job["timeout-minutes"], 10)
        self.assertEqual(job["steps"][0]["uses"], "actions/checkout@v7")
        # Lấy đầu nhánh tại lúc chạy (không phải commit đã gây ra lượt chạy), để lượt xếp hàng chờ không đẩy từ một nhánh đã cũ.
        self.assertEqual(job["steps"][0]["with"], {"ref": "${{ github.ref }}"})
        # Bước 2 đặt đầu ra `da_day`, bước 3 chỉ chạy khi đầu ra đó là "true" (nghĩa là commit đã thật sự được đẩy lên).
        self.assertEqual([s.get("id") for s in job["steps"]], [None, "giainen", None])
        self.assertEqual(job["steps"][2]["if"], "steps.giainen.outputs.da_day == 'true'")

    def test_inputs_reach_the_script_only_through_env(self):
        self.assertEqual(STEP["env"], {"XOA_TEP_DU": "${{ inputs.xoa_tep_du }}",
                                       "CHO_PHEP_XOA_NHIEU": "${{ inputs.cho_phep_xoa_nhieu }}",
                                       "EVENT_NAME": "${{ github.event_name }}"})
        self.assertNotIn("${{", RUN_SCRIPT, "không chèn biểu thức Actions vào mã lệnh (chống chèn lệnh)")
        self.assertNotIn("github.event", RUN_SCRIPT)

    def test_build_apk_chain_step_is_wired_safely(self):
        self.assertEqual(CHAIN["name"], 'Chạy "Build APK" trên mã vừa giải nén')
        self.assertEqual(CHAIN["env"], {"GH_TOKEN": "${{ secrets.GITHUB_TOKEN }}", "GH_REPO": "${{ github.repository }}",
                                        "NHANH": "${{ github.ref_name }}"})
        self.assertNotIn("${{", CHAIN_SCRIPT, "tên nhánh đi qua biến môi trường, không chèn thẳng vào mã lệnh")
        self.assertIn('gh workflow run build.yml --ref "$NHANH"', CHAIN_SCRIPT)
        # Lỗi được xử lý ngay trong mã lệnh (cảnh báo), không dùng continue-on-error vì nó giấu cả lỗi cấu hình khác.
        self.assertNotIn("continue-on-error", CHAIN)

    BUILD_YML = os.path.normpath(os.path.join(HERE, "..", "..", ".github", "workflows", "build.yml"))

    @unittest.skipUnless(os.path.isfile(BUILD_YML), "chỉ chạy khi nằm trong kho (tools/zipsync/)")
    def test_chain_target_build_yml_can_be_dispatched(self):
        # Bước cuối gọi `gh workflow run build.yml`: nếu build.yml mất `workflow_dispatch` thì việc nối chuỗi sẽ hỏng âm thầm.
        with open(self.BUILD_YML, encoding="utf-8") as fh:
            build = yaml.safe_load(fh)
        self.assertEqual(build["name"], "Build APK")
        self.assertIn("workflow_dispatch", build.get("on", build.get(True)))

    def test_embedded_python_is_byte_identical_to_source(self):
        m = re.search(r"<<'PY'\n(.*?)\nPY\n", RUN_SCRIPT, re.S)
        self.assertIsNotNone(m)
        with open(os.path.join(HERE, "zipsync.py"), encoding="utf-8") as fh:
            source = fh.read()
        self.assertEqual(m.group(1) + "\n", source)

    def test_script_keeps_the_old_safeguards(self):
        for needle in ('rm -rf "$src/.github" "$src/.git"', 'rm -rf "$tmp/__MACOSX"', 'rm -- "$zipfile"',
                       "chmod +x gradlew", "set -euo pipefail", 'python3 -I "$tools/zipsync.py"'):
            self.assertIn(needle, RUN_SCRIPT)

    COMMITTED = os.path.normpath(os.path.join(HERE, "..", "..", ".github", "workflows", "unzip.yml"))

    @unittest.skipUnless(os.path.isfile(COMMITTED), "chỉ chạy khi nằm trong kho (tools/zipsync/)")
    def test_committed_workflow_matches_generator(self):
        with open(self.COMMITTED, encoding="utf-8") as fh:
            self.assertEqual(fh.read(), WORKFLOW_TEXT, "unzip.yml đã commit phải đúng bằng đầu ra của build_workflow.py")

    def test_delete_happens_before_copy(self):
        self.assertLess(RUN_SCRIPT.index('python3 -I "$tools/zipsync.py"'), RUN_SCRIPT.index('cp -a "$src"/. .'))


class WorkflowSimTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.tmp = self._tmp.name

    def sandbox(self, extra_initial=None, where=None):
        """`where`: thư mục riêng cho kho giả lập, khi một bài kiểm thử cần hai kho cùng lúc."""
        initial = dict(MARKERS)
        initial.update(WORKFLOW_FILES)
        initial.update({"app/old.kt": b"old", "keep.txt": b"old keep", "gradlew": b"#!/bin/sh\n"})
        initial.update(extra_initial or {})
        return Sandbox(where or self.tmp, initial)

    @staticmethod
    def full_zip(extra=None, drop=()):
        entries = dict(MARKERS)
        entries.update({"keep.txt": b"new keep", "new.txt": b"new", "gradlew": ("exec", b"#!/bin/sh\n# v2\n"),
                        ".github/workflows/evil.yml": b"evil", ".github/workflows/unzip.yml": b"from zip"})
        entries.update(extra or {})
        for name in drop:
            entries.pop(name, None)
        return entries

    # ------------------------------------------------------------------ đường chính
    def test_full_snapshot_deletes_stale_and_commits(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip())
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertNotIn("app/old.kt", files)
        self.assertNotIn("proj.zip", files)
        self.assertIn("new.txt", files)
        self.assertEqual(sb.blob("keep.txt"), b"new keep")
        self.assertEqual(sb.tree()["gradlew"][0], "100755")
        # .github của zip không bao giờ vào kho; workflow cũ nguyên vẹn
        self.assertNotIn(".github/workflows/evil.yml", files)
        self.assertEqual(sb.blob(".github/workflows/unzip.yml"), b"old workflow")
        self.assertEqual(sb.blob(".github/workflows/build.yml"), b"build workflow")
        self.assertEqual(sb.message().splitlines()[0], "Giai nen du an (xoa 1 tep du)")
        self.assertIn("  - app/old.kt", sb.message())
        self.assertEqual(sb.author(), "github-actions[bot] <41898282+github-actions[bot]@users.noreply.github.com>")
        self.assertIn("  - app/old.kt", r.summary)
        self.assertIn("Đã xóa 1 tệp", r.out)

    def test_gradlew_is_made_executable_even_if_zip_lost_the_exec_bit(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip({"gradlew": b"#!/bin/sh\n# plain mode 644\n"}))
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        self.assertEqual(sb.tree()["gradlew"][0], "100755")

    def test_wrapper_directory(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip(), wrapper="VnScreenReaderPro_v68")
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        self.assertNotIn("app/old.kt", sb.files())
        self.assertNotIn("VnScreenReaderPro_v68/new.txt", sb.files())
        self.assertIn("new.txt", sb.files())
        self.assertIn("Zip có thư mục bọc ngoài", r.out)

    def test_single_directory_plus_hidden_file_is_not_a_wrapper(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", {"only/new.txt": b"n", ".hidden": b"h"})
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertTrue({"only/new.txt", ".hidden"} <= files, files)
        self.assertNotIn("new.txt", files)
        self.assertNotIn("Zip có thư mục bọc ngoài", r.out)

    def test_macosx_folder_ignored_and_not_counted(self):
        sb = self.sandbox()
        entries = self.full_zip({"__MACOSX/._new.txt": b"junk", "__MACOSX/app/._x": b"junk"})
        sb.upload_zip("proj.zip", entries)
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        self.assertFalse(any(p.startswith("__MACOSX") for p in sb.files()))

    def test_nothing_stale_keeps_plain_title(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip({"app/old.kt": b"still here"}))
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        self.assertEqual(sb.message().strip(), "Giai nen du an")
        self.assertEqual(sb.blob("app/old.kt"), b"still here")

    def test_second_run_with_same_content_is_idempotent(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip())
        self.assertEqual(sb.run_workflow().rc, 0)
        sb.upload_zip("again.zip", self.full_zip())
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        self.assertEqual(sb.message().strip(), "Giai nen du an")
        self.assertNotIn("app/old.kt", sb.files())

    # ------------------------------------------------------------------ rào chắn
    def test_partial_zip_only_overlays(self):
        sb = self.sandbox()
        entries = {"settings.gradle.kts": b"// s", "only.txt": b"o"}
        sb.upload_zip("proj.zip", entries)
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertTrue({"app/old.kt", "keep.txt", "app/build.gradle.kts", "only.txt"} <= files)
        self.assertNotIn("proj.zip", files)
        self.assertEqual(sb.message().splitlines()[0], "Giai nen du an (khong xoa tep du: zip khong day du)")
        self.assertIn("app/build.gradle.kts", sb.message())

    def test_over_limit_is_blocked_but_overlay_still_happens(self):
        many = {"junk/f%02d.txt" % i: b"j" for i in range(30)}
        sb = self.sandbox(many)
        sb.upload_zip("proj.zip", self.full_zip())
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertTrue(all(p in files for p in many), "bị chặn thì không xóa gì")
        self.assertIn("new.txt", files)
        first = sb.message().splitlines()[0]
        self.assertTrue(first.startswith("Giai nen du an (KHONG xoa 31 tep du: vuot gioi han an toan"), first)
        self.assertIn('"Cho phép xóa nhiều tệp"', sb.message())

    def test_over_limit_with_allow_many_deletes(self):
        many = {"junk/f%02d.txt" % i: b"j" for i in range(30)}
        sb = self.sandbox(many)
        sb.upload_zip("proj.zip", self.full_zip())
        r = sb.run_workflow(many="true")
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertFalse(any(p in files for p in many))
        self.assertFalse(any(p.startswith("junk") for p in files))
        self.assertEqual(sb.message().splitlines()[0], "Giai nen du an (xoa 31 tep du)")

    def test_delete_switch_off_behaves_like_old_script(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip())
        for flag in ("false", "FALSE", "0"):
            with self.subTest(flag=flag):
                sb2 = Sandbox(tempfile.mkdtemp(dir=self.tmp), dict(MARKERS, **WORKFLOW_FILES, **{"app/old.kt": b"old"}))
                sb2.upload_zip("proj.zip", self.full_zip())
                r = sb2.run_workflow(xoa=flag)
                self.assertEqual(r.rc, 0, r.out)
                self.assertIn("app/old.kt", sb2.files())
                self.assertEqual(sb2.message().strip(), "Giai nen du an")
                self.assertIn("Đã tắt xóa tệp dư", r.out)

    def test_empty_or_unknown_switch_values_default_to_deleting(self):
        for value in ("", "true", "TRUE", "banana"):
            with self.subTest(value=value):
                sb = Sandbox(tempfile.mkdtemp(dir=self.tmp), dict(MARKERS, **WORKFLOW_FILES, **{"app/old.kt": b"old"}))
                sb.upload_zip("proj.zip", self.full_zip())
                r = sb.run_workflow(xoa=value)
                self.assertEqual(r.rc, 0, r.out)
                self.assertNotIn("app/old.kt", sb.files())

    def test_github_directory_is_never_deleted_or_replaced(self):
        sb = self.sandbox({".github/ISSUE_TEMPLATE/x.md": b"t", ".github/workflows/extra.yml": b"e"})
        sb.upload_zip("proj.zip", self.full_zip())
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertTrue({".github/ISSUE_TEMPLATE/x.md", ".github/workflows/extra.yml",
                         ".github/workflows/unzip.yml", ".github/workflows/build.yml"} <= files)
        self.assertEqual(sb.blob(".github/workflows/unzip.yml"), b"old workflow")

    def test_dot_git_inside_zip_cannot_damage_the_repo(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip({".git/config": b"[core]\n\tbroken = yes\n", ".git/HEAD": b"garbage"}))
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        self.assertFalse(any(p.startswith(".git/") for p in sb.files()))
        self.assertNotIn("app/old.kt", sb.files())

    # ------------------------------------------------------------------ lỗi phải dừng sớm, không đẩy gì
    def test_two_zips_fail_without_pushing(self):
        sb = self.sandbox()
        sb.upload_zip("a.zip", self.full_zip())
        sb.upload_zip("b.zip", self.full_zip())
        before = sb.head()
        r = sb.run_workflow()
        self.assertNotEqual(r.rc, 0)
        self.assertIn("::error::Cần đúng 1 tệp .zip ở thư mục gốc, hiện có 2", r.out)
        self.assertEqual(sb.head(), before)

    def test_no_zip_fails_without_pushing(self):
        sb = self.sandbox()
        before = sb.head()
        r = sb.run_workflow()
        self.assertNotEqual(r.rc, 0)
        self.assertIn("hiện có 0", r.out)
        self.assertEqual(sb.head(), before)

    # ------------------------------------------------------------------ tự chạy khi đẩy zip lên (sự kiện push)
    # Trên GitHub, lượt chạy do push có hai ô nhập là chuỗi rỗng (ngữ cảnh `inputs` không có giá trị) và EVENT_NAME=push.
    def run_as_push(self, sb):
        return sb.run_workflow(xoa="", many="", extra_env={"EVENT_NAME": "push"})

    def test_push_run_with_no_zip_exits_quietly_without_pushing(self):
        sb = self.sandbox()
        before, files = sb.head(), sb.files()
        r = self.run_as_push(sb)
        self.assertEqual(r.rc, 0, r.out)
        self.assertIn("::notice::Không có tệp .zip nào ở thư mục gốc", r.out)
        self.assertNotIn("::error::", r.out)
        self.assertEqual(sb.head(), before)
        self.assertEqual(sb.files(), files)

    def test_push_run_after_the_zip_was_deleted_exits_quietly(self):
        # Người dùng tải zip lên rồi xóa nó trên giao diện web: lần đẩy chỉ xóa zip cũng có thể gây ra một lượt chạy, và lượt đó phải êm.
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip())
        sh(["git", "rm", "-q", "proj.zip"], cwd=sb.seed)
        sb._commit_push(sb.seed, "Delete proj.zip", who="Linmy")
        before = sb.head()
        r = self.run_as_push(sb)
        self.assertEqual(r.rc, 0, r.out)
        self.assertEqual(sb.head(), before)
        self.assertIn("app/old.kt", sb.files())  # không giải nén gì nên cũng không xóa gì

    def test_no_zip_still_fails_unless_the_event_is_exactly_push(self):
        # Chỉ đúng "push" mới được thoát êm; chạy tay mà không có zip là lỗi cần báo cho người vừa bấm.
        for event in ("workflow_dispatch", "", "Push", "pull_request", "schedule"):
            with self.subTest(event=event):
                sb = self.sandbox(where=tempfile.mkdtemp(dir=self.tmp))
                before = sb.head()
                r = sb.run_workflow(extra_env={"EVENT_NAME": event})
                self.assertNotEqual(r.rc, 0)
                self.assertIn("hiện có 0", r.out)
                self.assertEqual(sb.head(), before)

    def test_push_run_gives_the_same_result_as_a_default_manual_run(self):
        # Cùng kho, cùng zip: lượt chạy do push (ô nhập rỗng) phải cho đúng kết quả của lượt chạy tay với các ô mặc định.
        manual = self.sandbox(where=tempfile.mkdtemp(dir=self.tmp))
        auto = self.sandbox(where=tempfile.mkdtemp(dir=self.tmp))
        for sb in (manual, auto):
            sb.upload_zip("proj.zip", self.full_zip())
        rm = manual.run_workflow(xoa="true", many="false")
        ra = self.run_as_push(auto)
        self.assertEqual(rm.rc, 0, rm.out)
        self.assertEqual(ra.rc, 0, ra.out)
        self.assertNotIn("app/old.kt", auto.files())  # mặc định vẫn đồng bộ xóa tệp dư
        self.assertEqual(auto.tree(), manual.tree())  # cùng danh sách tệp, cùng chế độ, cùng nội dung (sha)
        self.assertEqual(auto.message(), manual.message())

    def test_push_run_keeps_the_delete_safety_limit(self):
        # Zip một phần (thiếu tệp đặc trưng) khi chạy tự động vẫn KHÔNG được xóa gì: chỉ ghi đè.
        sb = self.sandbox()
        sb.upload_zip("partial.zip", {"app/build.gradle.kts": b"// app build", "only.txt": b"x"})
        r = self.run_as_push(sb)
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertIn("app/old.kt", files)
        self.assertIn("only.txt", files)
        self.assertNotIn("partial.zip", files)
        self.assertIn("khong xoa tep du", sb.message().splitlines()[0])

    def test_push_run_with_two_zips_fails_without_pushing(self):
        sb = self.sandbox()
        sb.upload_zip("a.zip", self.full_zip())
        sb.upload_zip("b.zip", self.full_zip())
        before = sb.head()
        r = self.run_as_push(sb)
        self.assertNotEqual(r.rc, 0)
        self.assertIn("::error::Cần đúng 1 tệp .zip ở thư mục gốc, hiện có 2", r.out)
        self.assertEqual(sb.head(), before)

    def test_second_push_run_after_extraction_is_a_harmless_noop(self):
        # Lưới an toàn chống vòng lặp: kể cả khi commit của bot có kích hoạt thêm một lượt push, lượt đó thấy không còn zip và thoát êm.
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip())
        first = self.run_as_push(sb)
        self.assertEqual(first.rc, 0, first.out)
        after_first = sb.head()
        second = self.run_as_push(sb)
        self.assertEqual(second.rc, 0, second.out)
        self.assertEqual(sb.head(), after_first)

    # ------------------------------------------------------------------ nối chuỗi: báo cho bước sau và khởi chạy "Build APK"
    def test_successful_push_is_announced_to_the_chain_step(self):
        for label, runner in (("chạy tay", lambda sb: sb.run_workflow()), ("push", self.run_as_push)):
            with self.subTest(label=label):
                sb = self.sandbox(where=tempfile.mkdtemp(dir=self.tmp))
                sb.upload_zip("proj.zip", self.full_zip())
                r = runner(sb)
                self.assertEqual(r.rc, 0, r.out)
                self.assertEqual(r.gh_output, "da_day=true\n")

    def test_nothing_is_announced_when_nothing_was_pushed(self):
        # Không có commit mới trên kho thì bước nối chuỗi phải bị bỏ qua: không có zip (thoát êm), nhiều zip, zip hỏng, chạy tay không zip.
        def fresh():
            return self.sandbox(where=tempfile.mkdtemp(dir=self.tmp))

        no_zip = fresh()
        two = fresh()
        two.upload_zip("a.zip", self.full_zip())
        two.upload_zip("b.zip", self.full_zip())
        bad = fresh()
        bad.upload_zip("bad.zip", {})
        with open(os.path.join(bad.seed, "bad.zip"), "wb") as fh:
            fh.write(b"this is not a zip")
        bad._commit_push(bad.seed, "corrupt")
        manual_no_zip = fresh()
        cases = (("push không zip", self.run_as_push(no_zip)), ("hai zip", self.run_as_push(two)),
                 ("zip hỏng", self.run_as_push(bad)), ("chạy tay không zip", manual_no_zip.run_workflow()))
        for label, r in cases:
            with self.subTest(label=label):
                self.assertEqual(r.gh_output, "")

    def test_nothing_is_announced_when_the_push_is_rejected(self):
        # Lệnh push bị từ chối vì nhánh đã đi tiếp: lượt chạy đỏ và KHÔNG được báo "đã đẩy", nếu không "Build APK" sẽ chạy mà không có commit này.
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip())
        racer = os.path.join(self.tmp, "racer")
        sh(["git", "clone", "-q", "-b", "main", sb.remote, racer])
        racing = RUN_SCRIPT.replace(
            "git push origin HEAD",
            "(cd %s && echo x > race.txt && git add -A && git -c user.name=racer -c user.email=r@example.com commit -q -m race"
            " && git push -q origin HEAD:main)\n"
            "git push origin HEAD" % racer)
        r = sb.run_workflow(script=racing)
        self.assertNotEqual(r.rc, 0)
        self.assertEqual(r.gh_output, "")

    def run_chain_step(self, gh_exit=0, branch="main"):
        """Chạy đúng đoạn lệnh của bước cuối với một `gh` giả. Trả về (mã thoát, đầu ra, danh sách đối số của gh, tóm tắt, thư mục chạy)."""
        workdir = tempfile.mkdtemp(dir=self.tmp)
        fake = os.path.join(workdir, "gh")
        with open(fake, "w", encoding="utf-8") as fh:
            fh.write(FAKE_GH)
        os.chmod(fake, 0o755)
        script_path = os.path.join(workdir, "chain.sh")
        with open(script_path, "w", encoding="utf-8") as fh:
            fh.write(CHAIN_SCRIPT)
        log, summary = os.path.join(workdir, "gh.log"), os.path.join(workdir, "summary.md")
        env = dict(os.environ)
        env.update(GIT_ENV)
        env.update({"PATH": workdir + os.pathsep + os.environ.get("PATH", ""), "GH_LOG": log, "GH_EXIT": str(gh_exit),
                    "NHANH": branch, "GH_TOKEN": "token-gia", "GH_REPO": "owner/repo", "GITHUB_STEP_SUMMARY": summary})
        res = subprocess.run(["bash", "-e", script_path], cwd=workdir, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

        def read_lines(path):
            if not os.path.exists(path):
                return []
            with open(path, encoding="utf-8") as fh:
                return fh.read().splitlines()

        return res.returncode, res.stdout.decode("utf-8", "replace"), read_lines(log), "\n".join(read_lines(summary)), workdir

    def test_chain_step_dispatches_build_apk_on_the_branch(self):
        rc, out, args, summary, _ = self.run_chain_step()
        self.assertEqual(rc, 0, out)
        self.assertEqual(args, ["workflow", "run", "build.yml", "--ref", "main"])
        self.assertIn("Build APK", summary)
        self.assertNotIn("::warning::", out)

    def test_chain_step_uses_the_branch_it_was_given(self):
        for branch in ("master", "feature/x"):
            with self.subTest(branch=branch):
                rc, out, args, _, _ = self.run_chain_step(branch=branch)
                self.assertEqual(rc, 0, out)
                self.assertEqual(args, ["workflow", "run", "build.yml", "--ref", branch])

    def test_chain_step_failure_only_warns_and_does_not_fail_the_run(self):
        rc, out, args, summary, _ = self.run_chain_step(gh_exit=1)
        self.assertEqual(rc, 0, out)
        self.assertEqual(args, ["workflow", "run", "build.yml", "--ref", "main"])
        self.assertIn("::warning::Giải nén đã xong nhưng không khởi chạy được", out)
        self.assertEqual(summary, "")  # không ghi "đã khởi chạy" khi lệnh thất bại

    def test_chain_step_passes_a_hostile_branch_name_as_one_argument(self):
        evil = 'x"; touch pwned; echo "$(touch pwned2) `touch pwned3`'
        rc, out, args, _, workdir = self.run_chain_step(branch=evil)
        self.assertEqual(rc, 0, out)
        self.assertEqual(args, ["workflow", "run", "build.yml", "--ref", evil])
        for name in ("pwned", "pwned2", "pwned3"):
            self.assertFalse(os.path.exists(os.path.join(workdir, name)), name)

    def test_corrupt_zip_fails_without_pushing(self):
        sb = self.sandbox()
        sb.upload_zip("bad.zip", {})
        with open(os.path.join(sb.seed, "bad.zip"), "wb") as fh:
            fh.write(b"this is not a zip")
        sb._commit_push(sb.seed, "corrupt")
        before = sb.head()
        r = sb.run_workflow()
        self.assertNotEqual(r.rc, 0)
        self.assertEqual(sb.head(), before)
        self.assertIn("app/old.kt", sb.files())

    def test_python_crash_fails_closed_before_commit(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip())
        before = sb.head()
        broken = RUN_SCRIPT.replace("python3 -I", "python3 -I -c 'raise SystemExit(7)' #", 1)
        r = sb.run_workflow(script=broken)
        self.assertEqual(r.rc, 7)
        self.assertEqual(sb.head(), before)

    def test_push_race_fails_closed(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip())
        # Trong lúc workflow chạy, có commit khác đến trước: git push bị từ chối, kho giữ nguyên commit đó.
        racer = os.path.join(self.tmp, "racer")
        sh(["git", "clone", "-q", "-b", "main", sb.remote, racer])
        sb2_script = RUN_SCRIPT.replace(
            "git push origin HEAD",
            "(cd %s && echo x > race.txt && git add -A && git -c user.name=racer -c user.email=r@example.com commit -q -m race"
            " && git push -q origin HEAD:main)\n"
            "git push origin HEAD" % racer)
        r = sb.run_workflow(script=sb2_script)
        self.assertNotEqual(r.rc, 0)
        self.assertEqual(sb.message().strip(), "race")
        self.assertIn("app/old.kt", sb.files())

    # ------------------------------------------------------------------ tên lạ, Unicode, symlink, xung đột
    def test_odd_names_are_handled_and_never_become_workflow_commands(self):
        odd_stale = {
            "[x]*?.txt": b"1", "tệp có dấu.kt": b"2", "a b/c d.txt": b"3", "-rf": b"4",
            "::error::boom.txt": b"5", "::add-mask::secret": b"6", "line\nbreak.txt": b"7",
        }
        sb = self.sandbox(odd_stale)
        sb.upload_zip("proj.zip", self.full_zip())
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertFalse(any(p in files for p in odd_stale))
        self.assertIn("keep.txt", files)
        for line in r.out.splitlines():
            self.assertFalse(line.startswith("::"), "dòng nhật ký bị hiểu thành lệnh workflow: %r" % line)
        for line in sb.message().splitlines() + r.summary.splitlines():
            self.assertFalse(line.startswith("::"), line)
        self.assertIn("\\u000a", sb.message())

    def test_unicode_names_in_zip_and_repo(self):
        sb = self.sandbox({"tài liệu/cũ.md": "cũ".encode()})
        sb.upload_zip("proj.zip", self.full_zip({"tài liệu/mới.md": "mới".encode()}))
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        files = sb.files()
        self.assertIn("tài liệu/mới.md", files)
        self.assertNotIn("tài liệu/cũ.md", files)

    def test_zip_file_name_with_spaces_and_leading_dash(self):
        for name in ("my project (v68).zip", "-x.zip"):
            with self.subTest(name=name):
                sb = Sandbox(tempfile.mkdtemp(dir=self.tmp), dict(MARKERS, **WORKFLOW_FILES, **{"app/old.kt": b"old"}))
                sb.upload_zip(name, self.full_zip())
                r = sb.run_workflow()
                self.assertEqual(r.rc, 0, r.out)
                self.assertNotIn(name, sb.files())
                self.assertNotIn("app/old.kt", sb.files())

    def test_file_to_directory_and_directory_to_file_conflicts(self):
        sb = self.sandbox({"x": b"i am a file", "d/inner.txt": b"inner"})
        sb.upload_zip("proj.zip", self.full_zip({"x/y.txt": b"now x is a dir", "d": b"now d is a file"}))
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        tree = sb.tree()
        self.assertIn("x/y.txt", tree)
        self.assertNotIn("x", tree)
        self.assertIn("d", tree)
        self.assertNotIn("d/inner.txt", tree)

    def test_symlink_in_zip_is_kept_as_symlink_and_not_followed(self):
        sb = self.sandbox()
        sb.upload_zip("proj.zip", self.full_zip({"alias.txt": ("symlink", "keep.txt"), "dirlink": ("symlink", "app")}))
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        tree = sb.tree()
        self.assertEqual(tree["alias.txt"][0], "120000")
        self.assertEqual(tree["dirlink"][0], "120000")
        self.assertNotIn("dirlink/build.gradle.kts", tree)
        self.assertNotIn("app/old.kt", tree)

    def test_tracked_symlink_that_zip_lacks_is_removed_without_touching_target(self):
        sb = self.sandbox({"stale_link": ("symlink", "keep.txt")})
        sb.upload_zip("proj.zip", self.full_zip())
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        self.assertNotIn("stale_link", sb.files())
        self.assertEqual(sb.blob("keep.txt"), b"new keep")

    def test_empty_directories_in_zip_and_pruning(self):
        sb = self.sandbox({"deep/er/old.txt": b"x"})
        sb.upload_zip("proj.zip", self.full_zip())
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)
        self.assertFalse(any(p.startswith("deep") for p in sb.files()))
        self.assertFalse(os.path.exists(os.path.join(sb.work, "deep")), "thư mục rỗng phải được dọn")

    # ------------------------------------------------------------------ kho thật + zip v68
    @unittest.skipUnless(os.path.isdir(REAL_CLONE) and os.path.isfile(REAL_ZIP), "cần bản sao kho thật và zip v68")
    def test_real_repo_state_with_v68_zip(self):
        listing = sh(["git", "-C", REAL_CLONE, "ls-files", "-z"]).stdout.decode("utf-8", "surrogateescape")
        tracked = [p for p in listing.split("\0") if p]
        initial = {}
        for rel in tracked:
            with open(os.path.join(REAL_CLONE, rel), "rb") as fh:
                initial[rel] = fh.read()
        sb = Sandbox(self.tmp, initial)
        sb.upload_zip("VnScreenReaderPro_v68.zip", None, src_zip=REAL_ZIP)
        before_workflows = {p: v for p, v in sb.tree().items() if p.startswith(".github/")}
        r = sb.run_workflow()
        self.assertEqual(r.rc, 0, r.out)

        with zipfile.ZipFile(REAL_ZIP) as zf:
            zip_files = {n for n in zf.namelist() if not n.endswith("/")}
        zip_non_github = {n for n in zip_files if not n.startswith(".github/")}
        after = sb.files()
        after_non_github = {p for p in after if not p.startswith(".github/")}
        self.assertEqual(after_non_github, zip_non_github, "kho phải khớp zip tuyệt đối (trừ .github)")
        self.assertEqual({p: v for p, v in sb.tree().items() if p.startswith(".github/")}, before_workflows)
        expected_deleted = {
            "app/src/main/java/com/example/vnscreenreader/ui/GeneralSettingsScreen.kt",
            "app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml",
            "app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml",
        } | {p for p in tracked if p.startswith("tools/i18n/__pycache__/")}
        self.assertEqual(len(expected_deleted), 9)
        self.assertEqual(set(tracked) - after - {".github/workflows/x"}, expected_deleted)
        self.assertEqual(sb.message().splitlines()[0], "Giai nen du an (xoa 9 tep du)")
        self.assertEqual(sb.tree()["gradlew"][0], "100755")
        self.assertNotIn(".github/workflows/release.yml", after, "workflow trong zip không được vào kho")
        self.assertFalse(os.path.exists(os.path.join(sb.work, "app/src/main/res/mipmap-anydpi-v26")))


if __name__ == "__main__":
    unittest.main(verbosity=2)
