# -*- coding: utf-8 -*-
"""Kiểm thử đơn vị cho zipsync.py (chạy: python3 -m unittest -v test_zipsync)."""
import contextlib
import io
import os
import subprocess
import sys
import tempfile
import unicodedata
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import zipsync as z  # noqa: E402

MARKERS = ("settings.gradle.kts", "app/build.gradle.kts")


def write(root, rel, data=b"x"):
    full = os.path.join(root, rel)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    with open(full, "wb") as fh:
        fh.write(data)


def git(repo, *args):
    subprocess.run(["git", "-C", repo, *args], check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def make_repo(tmp, files):
    repo = os.path.join(tmp, "repo")
    os.makedirs(repo)
    git(repo, "init", "-q")
    git(repo, "config", "user.email", "t@example.com")
    git(repo, "config", "user.name", "t")
    for rel in files:
        write(repo, rel)
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "init")
    return repo


class ListLeafPathsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = os.path.join(self._tmp.name, "src")
        os.makedirs(self.root)
        self.addCleanup(self._tmp.cleanup)

    def test_nested_files_sorted_and_posix(self):
        for rel in ("b.txt", "a/z.txt", "a/b/c.txt", ".hidden"):
            write(self.root, rel)
        self.assertEqual(z.list_leaf_paths(self.root), [".hidden", "a/b/c.txt", "a/z.txt", "b.txt"])

    def test_skips_only_top_level_git_and_github(self):
        for rel in (".git/config", ".github/workflows/x.yml", "app/.github/y.txt", "sub/.git/z", "k.txt"):
            write(self.root, rel)
        self.assertEqual(z.list_leaf_paths(self.root), ["app/.github/y.txt", "k.txt", "sub/.git/z"])

    def test_symlinks_are_leaves_and_never_followed(self):
        outside = os.path.join(self._tmp.name, "outside")
        write(outside, "secret.txt")
        write(self.root, "real.txt")
        os.symlink(outside, os.path.join(self.root, "link_dir"))
        os.symlink("real.txt", os.path.join(self.root, "link_file"))
        os.symlink("/nonexistent/target", os.path.join(self.root, "broken"))
        self.assertEqual(z.list_leaf_paths(self.root), ["broken", "link_dir", "link_file", "real.txt"])

    def test_symlink_loop_terminates(self):
        os.symlink(".", os.path.join(self.root, "loop"))
        self.assertEqual(z.list_leaf_paths(self.root), ["loop"])

    def test_odd_names(self):
        names = ["tệp có dấu.kt", "a b/c d.txt", "[x]*?.txt", "-rf", "::error::boom", "line\nbreak.txt"]
        for rel in names:
            write(self.root, rel)
        self.assertEqual(z.list_leaf_paths(self.root), sorted(names))

    def test_empty_dirs_are_ignored(self):
        os.makedirs(os.path.join(self.root, "empty", "deeper"))
        write(self.root, "f.txt")
        self.assertEqual(z.list_leaf_paths(self.root), ["f.txt"])

    def test_empty_root(self):
        self.assertEqual(z.list_leaf_paths(self.root), [])


class MakePlanTest(unittest.TestCase):
    def plan(self, tracked, zip_paths, zip_name="p.zip", markers=MARKERS, pct=40, allow=False):
        return z.make_plan(tracked, zip_paths, zip_name, markers, pct, allow)

    @staticmethod
    def files(n):
        return ["f%03d.txt" % i for i in range(n)]

    def test_deletes_exactly_tracked_minus_zip(self):
        tracked = list(MARKERS) + ["old.kt", "keep.kt"]
        p = self.plan(tracked, list(MARKERS) + ["keep.kt", "new.kt"])
        self.assertEqual(p.action, z.ACTION_DELETE)
        self.assertEqual(p.stale, ("old.kt",))

    def test_nothing_stale(self):
        p = self.plan(list(MARKERS) + ["a"], list(MARKERS) + ["a", "b"])
        self.assertEqual((p.action, p.stale), (z.ACTION_NONE, ()))

    def test_skip_when_any_marker_missing(self):
        tracked = list(MARKERS) + ["old.kt"]
        for missing in MARKERS:
            zp = [m for m in MARKERS if m != missing] + ["x"]
            p = self.plan(tracked, zp)
            self.assertEqual(p.action, z.ACTION_SKIP)
            self.assertEqual(p.missing_markers, (missing,))
            self.assertEqual(p.stale, ())

    def test_empty_zip_is_skip(self):
        self.assertEqual(self.plan(list(MARKERS) + ["a"], []).action, z.ACTION_SKIP)

    def test_marker_must_match_whole_path(self):
        # "other/settings.gradle.kts" không thay được "settings.gradle.kts" ở gốc.
        zp = ["other/settings.gradle.kts", "app/build.gradle.kts"]
        self.assertEqual(self.plan(list(MARKERS), zp).action, z.ACTION_SKIP)

    def test_no_markers_means_vacuous_pass(self):
        self.assertEqual(self.plan(["a", "b"], ["a"], markers=()).action, z.ACTION_DELETE)

    def test_github_dir_is_never_stale(self):
        tracked = list(MARKERS) + [".github/workflows/unzip.yml", ".github/x", "old.kt"]
        p = self.plan(tracked, list(MARKERS))
        self.assertEqual(p.stale, ("old.kt",))

    def test_nested_github_dir_is_normal_file(self):
        tracked = list(MARKERS) + ["app/.github/y.txt", ".githubx/z"]
        p = self.plan(tracked, list(MARKERS))
        self.assertEqual(p.stale, (".githubx/z", "app/.github/y.txt"))

    def test_zip_itself_is_excluded(self):
        p = self.plan(list(MARKERS) + ["p.zip"], list(MARKERS))
        self.assertEqual(p.action, z.ACTION_NONE)

    def test_zip_in_subdirectory_name_only_matches_exact_path(self):
        p = self.plan(list(MARKERS) + ["sub/p.zip"], list(MARKERS))
        self.assertEqual(p.stale, ("sub/p.zip",))

    def test_stale_is_sorted(self):
        tracked = list(MARKERS) + ["z.kt", "a.kt", "m/b.kt"]
        self.assertEqual(self.plan(tracked, list(MARKERS)).stale, ("a.kt", "m/b.kt", "z.kt"))

    def test_exact_string_compare_no_unicode_normalization(self):
        nfc = unicodedata.normalize("NFC", "é.txt")
        nfd = unicodedata.normalize("NFD", "é.txt")
        self.assertNotEqual(nfc, nfd)
        p = self.plan(list(MARKERS) + [nfc], list(MARKERS) + [nfd])
        self.assertEqual(p.stale, (nfc,))

    def test_limit_boundary_at_40_percent(self):
        # 50 ứng viên, 40% => giới hạn 20: xóa 20 được, 21 bị chặn.
        tracked = list(MARKERS) + self.files(48)
        keep = list(MARKERS) + self.files(48)[20:]
        p = self.plan(tracked, keep)
        self.assertEqual((p.action, len(p.stale), p.limit, p.candidates), (z.ACTION_DELETE, 20, 20, 50))
        keep21 = list(MARKERS) + self.files(48)[21:]
        p21 = self.plan(tracked, keep21)
        self.assertEqual((p21.action, len(p21.stale)), (z.ACTION_BLOCK, 21))

    def test_limit_rounds_up(self):
        # 51 ứng viên * 40% = 20,4 => làm tròn lên 21.
        tracked = list(MARKERS) + self.files(49)
        p = self.plan(tracked, list(MARKERS) + self.files(49)[21:])
        self.assertEqual((p.limit, p.action), (21, z.ACTION_DELETE))

    def test_allow_many_overrides_limit(self):
        tracked = list(MARKERS) + self.files(48)
        p = self.plan(tracked, list(MARKERS), allow=True)
        self.assertEqual((p.action, len(p.stale)), (z.ACTION_DELETE, 48))

    def test_floor_for_small_repos(self):
        tracked = list(MARKERS) + self.files(12)  # 14 ứng viên; 40% = 6, nhưng sàn là 10
        p10 = self.plan(tracked, list(MARKERS) + self.files(12)[10:])
        self.assertEqual((p10.action, len(p10.stale), p10.limit), (z.ACTION_DELETE, 10, 10))
        p12 = self.plan(tracked, list(MARKERS))
        self.assertEqual((p12.action, len(p12.stale)), (z.ACTION_BLOCK, 12))

    def test_percent_extremes(self):
        tracked = list(MARKERS) + self.files(48)
        self.assertEqual(self.plan(tracked, list(MARKERS), pct=0).limit, z.MIN_ALLOWED)
        self.assertEqual(self.plan(tracked, list(MARKERS), pct=0).action, z.ACTION_BLOCK)
        p100 = self.plan(tracked, list(MARKERS), pct=100)
        self.assertEqual((p100.limit, p100.action), (50, z.ACTION_DELETE))

    def test_block_keeps_stale_list_for_reporting(self):
        tracked = list(MARKERS) + self.files(48)
        p = self.plan(tracked, list(MARKERS))
        self.assertEqual((p.action, len(p.stale)), (z.ACTION_BLOCK, 48))

    def test_file_directory_conflicts_are_stale(self):
        # Kho có tệp "x", zip có thư mục "x/y": tệp "x" dư. Kho có "d/f", zip có tệp "d": "d/f" dư.
        p = self.plan(list(MARKERS) + ["x", "d/f"], list(MARKERS) + ["x/y", "d"])
        self.assertEqual(p.stale, ("d/f", "x"))


class ApplyPlanTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.repo = os.path.join(self._tmp.name, "repo")
        os.makedirs(self.repo)
        self.addCleanup(self._tmp.cleanup)

    def exists(self, rel):
        return os.path.lexists(os.path.join(self.repo, rel))

    def test_removes_files_and_empty_parent_dirs(self):
        for rel in ("a/b/c.txt", "a/d.txt", "e.txt"):
            write(self.repo, rel)
        self.assertEqual(z.apply_plan(self.repo, ["a/b/c.txt"]), 1)
        self.assertFalse(self.exists("a/b"))
        self.assertTrue(self.exists("a/d.txt"))
        self.assertEqual(z.apply_plan(self.repo, ["a/d.txt", "e.txt"]), 2)
        self.assertFalse(self.exists("a"))
        self.assertTrue(os.path.isdir(self.repo))

    def test_keeps_directories_that_still_have_content(self):
        write(self.repo, "a/b/keep.txt")
        write(self.repo, "a/b/gone.txt")
        z.apply_plan(self.repo, ["a/b/gone.txt"])
        self.assertTrue(self.exists("a/b/keep.txt"))

    def test_missing_file_is_not_an_error_and_not_counted(self):
        write(self.repo, "a/real.txt")
        self.assertEqual(z.apply_plan(self.repo, ["a/ghost.txt", "a/real.txt"]), 1)

    def test_symlink_removed_but_target_untouched(self):
        target = os.path.join(self._tmp.name, "target.txt")
        with open(target, "w") as fh:
            fh.write("keep")
        os.symlink(target, os.path.join(self.repo, "link"))
        self.assertEqual(z.apply_plan(self.repo, ["link"]), 1)
        self.assertFalse(self.exists("link"))
        self.assertTrue(os.path.exists(target))

    def test_directory_is_refused_before_anything_is_deleted(self):
        write(self.repo, "f.txt")
        os.makedirs(os.path.join(self.repo, "dir"))
        with self.assertRaises(z.UnsafePath):
            z.apply_plan(self.repo, ["f.txt", "dir"])
        self.assertTrue(self.exists("f.txt"), "kiểm tra phải xong trước khi xóa bất cứ gì")

    def test_unsafe_paths_refused_and_nothing_deleted(self):
        write(self.repo, "f.txt")
        bad = ["../x", "/etc/passwd", "", "a//b", "a/./b", ".git/config", ".github/workflows/x.yml", "a\0b", "a/../b"]
        for path in bad:
            with self.subTest(path=path):
                with self.assertRaises(z.UnsafePath):
                    z.apply_plan(self.repo, ["f.txt", path])
                self.assertTrue(self.exists("f.txt"))

    def test_parent_symlink_escaping_repo_is_refused(self):
        outside = os.path.join(self._tmp.name, "outside")
        write(outside, "secret.txt")
        os.symlink(outside, os.path.join(self.repo, "a"))
        with self.assertRaises(z.UnsafePath):
            z.apply_plan(self.repo, ["a/secret.txt"])
        self.assertTrue(os.path.exists(os.path.join(outside, "secret.txt")))

    def test_symlinked_parent_inside_repo_is_allowed(self):
        write(self.repo, "real/f.txt")
        os.symlink("real", os.path.join(self.repo, "alias"))
        self.assertEqual(z.apply_plan(self.repo, ["alias/f.txt"]), 1)
        self.assertFalse(self.exists("real/f.txt"))

    def test_odd_names_are_literal(self):
        names = ["[x]*?.txt", "-rf", "tệp có dấu.kt", "line\nbreak.txt"]
        for rel in names:
            write(self.repo, rel)
        write(self.repo, "other.txt")
        self.assertEqual(z.apply_plan(self.repo, names), 4)
        self.assertTrue(self.exists("other.txt"))
        self.assertEqual(sorted(os.listdir(self.repo)), ["other.txt"])


class RenderTest(unittest.TestCase):
    def test_display_name_escapes_only_dangerous_characters(self):
        self.assertEqual(z.display_name("ok.txt"), "ok.txt")
        self.assertEqual(z.display_name("tệp có dấu.kt"), "tệp có dấu.kt")
        self.assertEqual(z.display_name("a\nb"), "a\\u000ab")
        self.assertEqual(z.display_name("a\rb"), "a\\u000db")
        self.assertEqual(z.display_name("x‮y"), "x\\u202ey")
        self.assertEqual(z.display_name("bad\udcffbyte"), "bad\\udcffbyte")
        self.assertEqual(z.display_name("t\U000e0001"), "t\\U000e0001")

    def delete_plan(self, paths):
        return z.Plan(z.ACTION_DELETE, tuple(paths), 100, 40)

    def test_delete_report(self):
        r = z.build_report(self.delete_plan(["a.kt", "b.kt"]), 40, False)
        self.assertEqual(r.suffix, " (xoa 2 tep du)")
        self.assertTrue(r.in_commit)
        self.assertEqual(r.items, ("  - a.kt", "  - b.kt"))
        self.assertIn("Đã xóa 2 tệp", r.headline)

    def test_dry_run_wording(self):
        r = z.build_report(self.delete_plan(["a.kt"]), 40, True)
        self.assertIn("[chạy thử] Sẽ xóa 1 tệp", r.headline)

    def test_none_report_has_no_suffix_and_stays_out_of_commit(self):
        r = z.build_report(z.Plan(z.ACTION_NONE, (), 10, 10), 40, False)
        self.assertEqual((r.suffix, r.in_commit, r.items), ("", False, ()))
        self.assertEqual(z.commit_message("Giai nen du an", r), "Giai nen du an\n")

    def test_skip_report(self):
        r = z.build_report(z.Plan(z.ACTION_SKIP, (), 0, 0, ("settings.gradle.kts",)), 40, False)
        self.assertEqual(r.suffix, " (khong xoa tep du: zip khong day du)")
        self.assertIn("settings.gradle.kts", r.headline)

    def test_block_report_lists_files_and_explains_override(self):
        r = z.build_report(z.Plan(z.ACTION_BLOCK, ("a", "b", "c"), 5, 2), 40, False)
        self.assertEqual(r.suffix, " (KHONG xoa 3 tep du: vuot gioi han an toan 2)")
        self.assertIn("Cho phép xóa nhiều tệp", r.headline)
        self.assertEqual(r.items, ("  - a", "  - b", "  - c"))

    def test_suffix_is_ascii_for_every_action(self):
        plans = [
            self.delete_plan(["é.kt"]),
            z.Plan(z.ACTION_SKIP, (), 0, 0, ("é",)),
            z.Plan(z.ACTION_BLOCK, ("é",), 1, 1),
            z.Plan(z.ACTION_NONE, (), 1, 1),
        ]
        for plan in plans:
            suffix = z.build_report(plan, 40, False).suffix
            self.assertTrue(all(ord(c) < 128 for c in suffix), suffix)

    def test_no_output_line_can_be_a_workflow_command(self):
        paths = ["::error::boom", "::add-mask::x", "\n::warning::injected", "::stop-commands::tok", "ok.kt"]
        r = z.build_report(self.delete_plan(paths), 40, False)
        self.assertEqual(len(r.items), len(paths), "mỗi tệp đúng một dòng, tên có xuống dòng phải được thoát")
        message = z.commit_message("Giai nen du an", r)
        for line in (r.headline,) + r.items + tuple(message.splitlines()):
            self.assertFalse(line.startswith("::"), line)

    def test_listing_is_truncated(self):
        paths = ["f%02d" % i for i in range(z.MAX_LISTED + 5)]
        r = z.build_report(self.delete_plan(paths), 40, False)
        self.assertEqual(len(r.items), z.MAX_LISTED + 1)
        self.assertEqual(r.items[-1], "  ... và 5 tệp khác")
        self.assertIn("Đã xóa %d tệp" % len(paths), r.headline)

    def test_commit_message_shape(self):
        r = z.build_report(self.delete_plan(["a.kt"]), 40, False)
        self.assertEqual(
            z.commit_message("Giai nen du an", r),
            "Giai nen du an (xoa 1 tep du)\n\nĐã xóa 1 tệp có trong kho nhưng không có trong zip:\n  - a.kt\n",
        )


class MainTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.src = os.path.join(self._tmp.name, "src")
        os.makedirs(self.src)
        self.msg = os.path.join(self._tmp.name, "msg.txt")

    def run_main(self, repo, extra=(), env=None):
        argv = ["--src", self.src, "--zip", os.path.join(repo, "p.zip"), "--message-file", self.msg, "--repo", repo]
        for m in MARKERS:
            argv += ["--marker", m]
        argv += list(extra)
        out = io.StringIO()
        with contextlib.redirect_stdout(out), mock.patch.dict(os.environ, env or {}, clear=False):
            rc = z.main(argv)
        return rc, out.getvalue()

    def message(self):
        with open(self.msg, encoding="utf-8") as fh:
            return fh.read()

    def populate_src(self, rels):
        for rel in rels:
            write(self.src, rel)

    def exists(self, repo, rel):
        return os.path.lexists(os.path.join(repo, rel))

    def test_delete_flow(self):
        repo = make_repo(self._tmp.name, list(MARKERS) + ["app/old.kt", "keep.txt", ".github/workflows/unzip.yml", "p.zip"])
        self.populate_src(list(MARKERS) + ["keep.txt", "new.txt"])
        rc, out = self.run_main(repo)
        self.assertEqual(rc, 0)
        self.assertFalse(self.exists(repo, "app/old.kt"))
        self.assertTrue(self.exists(repo, "keep.txt"))
        self.assertTrue(self.exists(repo, ".github/workflows/unzip.yml"))
        self.assertTrue(self.exists(repo, "p.zip"), "zip do bước khác của workflow xóa")
        self.assertTrue(self.message().startswith("Giai nen du an (xoa 1 tep du)\n"))
        self.assertIn("  - app/old.kt", self.message())
        self.assertIn("  - app/old.kt", out)
        self.assertFalse(any(line.startswith("::") for line in out.splitlines()))

    def test_dry_run_deletes_nothing(self):
        repo = make_repo(self._tmp.name, list(MARKERS) + ["old.kt"])
        self.populate_src(list(MARKERS))
        rc, out = self.run_main(repo, ["--dry-run"])
        self.assertEqual(rc, 0)
        self.assertTrue(self.exists(repo, "old.kt"))
        self.assertIn("[chạy thử] Sẽ xóa 1 tệp", out)

    def test_nothing_stale_keeps_plain_title(self):
        repo = make_repo(self._tmp.name, list(MARKERS) + ["a.txt"])
        self.populate_src(list(MARKERS) + ["a.txt", "b.txt"])
        rc, out = self.run_main(repo)
        self.assertEqual((rc, self.message()), (0, "Giai nen du an\n"))
        self.assertIn("Không có tệp dư", out)

    def test_partial_zip_is_skipped(self):
        repo = make_repo(self._tmp.name, list(MARKERS) + ["old.kt", "other.kt"])
        self.populate_src(["settings.gradle.kts", "only.kt"])
        rc, _ = self.run_main(repo)
        self.assertEqual(rc, 0)
        self.assertTrue(self.exists(repo, "old.kt") and self.exists(repo, "other.kt"))
        self.assertTrue(self.message().startswith("Giai nen du an (khong xoa tep du: zip khong day du)\n"))
        self.assertIn("app/build.gradle.kts", self.message())

    def test_block_then_allow_many(self):
        stale = ["f%02d.txt" % i for i in range(30)]
        repo = make_repo(self._tmp.name, list(MARKERS) + stale)  # 32 ứng viên: giới hạn 13
        self.populate_src(list(MARKERS))
        rc, _ = self.run_main(repo)
        self.assertEqual(rc, 0)
        self.assertTrue(all(self.exists(repo, s) for s in stale))
        self.assertTrue(self.message().startswith("Giai nen du an (KHONG xoa 30 tep du: vuot gioi han an toan 13)\n"))
        rc, _ = self.run_main(repo, ["--allow-many"])
        self.assertEqual(rc, 0)
        self.assertFalse(any(self.exists(repo, s) for s in stale))
        self.assertTrue(self.message().startswith("Giai nen du an (xoa 30 tep du)\n"))

    def test_step_summary_is_appended(self):
        repo = make_repo(self._tmp.name, list(MARKERS) + ["old.kt"])
        self.populate_src(list(MARKERS))
        summary = os.path.join(self._tmp.name, "summary.md")
        self.run_main(repo, env={"GITHUB_STEP_SUMMARY": summary})
        with open(summary, encoding="utf-8") as fh:
            text = fh.read()
        self.assertIn("### Đồng bộ xóa tệp dư", text)
        self.assertIn("  - old.kt", text)

    def test_not_a_git_repo_fails_closed(self):
        plain = os.path.join(self._tmp.name, "plain")
        os.makedirs(plain)
        write(plain, "old.kt")
        self.populate_src(list(MARKERS))
        env = {"GIT_CEILING_DIRECTORIES": self._tmp.name}
        rc, out = self.run_main(plain, env=env)
        self.assertEqual(rc, 1)
        self.assertTrue(out.startswith("::error::"))
        self.assertTrue(os.path.exists(os.path.join(plain, "old.kt")))

    def test_non_utf8_file_names_roundtrip(self):
        repo = make_repo(self._tmp.name, list(MARKERS) + ["keep.txt"])
        raw = os.path.join(os.fsencode(repo), b"bad\xffname.txt")
        with open(raw, "wb") as fh:
            fh.write(b"x")
        git(repo, "add", "-A")
        git(repo, "commit", "-q", "-m", "bad name")
        self.populate_src(list(MARKERS) + ["keep.txt"])
        rc, out = self.run_main(repo)
        self.assertEqual(rc, 0, out)
        self.assertFalse(os.path.lexists(raw), "tên không phải UTF-8 vẫn phải xóa được")
        self.assertIn("bad\\udcffname.txt", self.message())
        self.assertFalse(any(line.startswith("::") for line in out.splitlines()))

    def test_ascii_stdout_does_not_crash_on_vietnamese_output(self):
        repo = make_repo(self._tmp.name, list(MARKERS) + ["old.kt"])
        self.populate_src(list(MARKERS))
        res = subprocess.run(
            [sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "zipsync.py"),
             "--src", self.src, "--zip", os.path.join(repo, "p.zip"), "--message-file", self.msg, "--repo", repo,
             "--marker", MARKERS[0], "--marker", MARKERS[1]],
            env=dict(os.environ, PYTHONIOENCODING="ascii", LC_ALL="C"),
            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertEqual(res.returncode, 0, res.stderr.decode("utf-8", "replace"))
        self.assertIn("Đã xóa 1 tệp".encode("utf-8"), res.stdout)

    def test_invalid_percent_is_rejected(self):
        repo = make_repo(self._tmp.name, list(MARKERS))
        for bad in ("-1", "101", "abc", ""):
            with self.subTest(bad=bad), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as ctx:
                    self.run_main(repo, ["--max-percent", bad])
                self.assertEqual(ctx.exception.code, 2)

    def test_tracked_names_with_odd_characters(self):
        odd = ["[x]*?.txt", "tệp có dấu.kt", "a b/c d.txt"]
        repo = make_repo(self._tmp.name, list(MARKERS) + odd + ["keep.txt"])
        self.populate_src(list(MARKERS) + ["keep.txt"])
        rc, _ = self.run_main(repo)
        self.assertEqual(rc, 0)
        self.assertFalse(any(self.exists(repo, o) for o in odd))
        self.assertTrue(self.exists(repo, "keep.txt"))
        self.assertFalse(self.exists(repo, "a b"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
