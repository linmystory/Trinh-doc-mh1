#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Kiểm thử đột biến cho zipsync.py và unzip.yml.tmpl: sửa một chỗ nhỏ, chạy lại bài kiểm thử, mỗi đột biến phải làm FAIL.

Dùng: python3 mutate.py [lọc-tên]   (ghi từng dòng kết quả ra stdout; tổng kết ở cuối)
"""
import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
FILES = ["zipsync.py", "unzip.yml.tmpl", "build_workflow.py", "test_zipsync.py", "test_workflow_sim.py"]

# (tên, tệp, chuỗi gốc (phải xuất hiện đúng 1 lần), chuỗi thay, mô-đun kiểm thử)
U, S = "test_zipsync.py", "test_workflow_sim.py"
MUTANTS = [
    # ---- zipsync.py: lập kế hoạch
    ("limit_floor_not_ceil", "zipsync.py", "-(-len(candidates) * max_percent // 100)", "len(candidates) * max_percent // 100", U),
    ("block_uses_ge", "zipsync.py", "len(stale) > limit and not allow_many", "len(stale) >= limit and not allow_many", U),
    ("block_ignores_allow_many", "zipsync.py", "len(stale) > limit and not allow_many", "len(stale) > limit", U),
    ("marker_check_off", "zipsync.py", "    if missing:\n        return Plan(ACTION_SKIP", "    if False:\n        return Plan(ACTION_SKIP", U),
    ("marker_any_instead_of_all", "zipsync.py", "missing = tuple(m for m in markers if m not in zip_set)", "missing = tuple(m for m in markers if m not in zip_set)\n    missing = missing if len(missing) == len(markers) else ()", U),
    ("protected_always_false", "zipsync.py", 'return path == PROTECTED_TOP or path.startswith(PROTECTED_TOP + "/")', "return False", U),
    ("protected_no_prefix", "zipsync.py", 'return path == PROTECTED_TOP or path.startswith(PROTECTED_TOP + "/")', "return path == PROTECTED_TOP", U),
    ("protected_nested_too", "zipsync.py", 'return path == PROTECTED_TOP or path.startswith(PROTECTED_TOP + "/")', 'return path == PROTECTED_TOP or path.startswith(PROTECTED_TOP + "/") or "/.github/" in path', U),
    ("zip_name_not_excluded", "zipsync.py", "if not is_protected(p) and p != zip_name]", "if not is_protected(p)]", U),
    ("min_allowed_zero", "zipsync.py", "MIN_ALLOWED = 10", "MIN_ALLOWED = 0", U),
    ("stale_not_sorted", "zipsync.py", "stale = tuple(sorted(p for p in candidates if p not in zip_set))", "stale = tuple(p for p in reversed(candidates) if p not in zip_set)", U),
    ("normalizes_unicode", "zipsync.py", "zip_set = set(zip_paths)", "import unicodedata as _u\n    zip_set = set(_u.normalize('NFC', p) for p in zip_paths)\n    tracked = [_u.normalize('NFC', p) for p in tracked]", U),
    # ---- zipsync.py: đọc cây tệp
    ("follows_symlinks", "zipsync.py", "entry.is_dir(follow_symlinks=False)", "entry.is_dir(follow_symlinks=True)", U),
    ("skips_nested_git", "zipsync.py", "if not rel_dir and entry.name in SKIPPED_TOP:", "if entry.name in SKIPPED_TOP:", U),
    ("does_not_skip_github", "zipsync.py", 'SKIPPED_TOP = (".git", ".github")', 'SKIPPED_TOP = (".git",)', U),
    ("git_ls_files_without_z", "zipsync.py", '["git", "-C", repo, "ls-files", "-z"]', '["git", "-C", repo, "ls-files"]', U),
    ("split_on_newline", "zipsync.py", 'raw.split("\\0")', 'raw.split("\\n")', U),
    # ---- zipsync.py: áp dụng
    ("validate_dotdot_removed", "zipsync.py", 'if any(p in ("", ".", "..") for p in parts):', 'if any(p in ("", ".") for p in parts):', U),
    ("validate_empty_component_removed", "zipsync.py", 'if any(p in ("", ".", "..") for p in parts):', 'if any(p in (".", "..") for p in parts):', U),
    ("validate_nul_removed", "zipsync.py", 'if not rel or "\\0" in rel:', "if not rel:", U),
    ("no_utf8_reconfigure", "zipsync.py", "    _force_utf8_output()\n    args = parse_args(argv)", "    args = parse_args(argv)", U),
    ("decode_replaces_bad_bytes", "zipsync.py", 'raw = res.stdout.decode("utf-8", "surrogateescape")', 'raw = res.stdout.decode("utf-8", "replace")', U),
    ("validate_git_dir_removed", "zipsync.py", "if parts[0] in SKIPPED_TOP:", "if False:", U),
    ("parent_check_removed", "zipsync.py", "if parent_real != repo_real and not parent_real.startswith(repo_real + os.sep):", "if False:", U),
    ("dir_check_removed", "zipsync.py", "if os.path.isdir(full) and not os.path.islink(full):", "if False:", U),
    ("validate_in_deletion_loop_only", "zipsync.py", "    for rel in paths:\n        _validate_rel(rel)\n        full", "    for rel in []:\n        _validate_rel(rel)\n        full", U),
    ("missing_file_raises", "zipsync.py", "except FileNotFoundError:\n            continue", "except FileNotFoundError:\n            raise", U),
    ("counts_missing_file", "zipsync.py", "        try:\n            os.unlink(os.path.join(repo, rel))\n        except FileNotFoundError:\n            continue  # đã biến mất, mục tiêu \"không còn tệp này\" đã đạt\n        removed += 1", "        removed += 1\n        try:\n            os.unlink(os.path.join(repo, rel))\n        except FileNotFoundError:\n            continue  # đã biến mất, mục tiêu \"không còn tệp này\" đã đạt", U),
    ("no_dir_pruning", "zipsync.py", "            try:\n                os.rmdir(os.path.join(repo, cur))\n            except OSError:\n                break", "            break", U),
    ("rmdir_ignores_oserror_continues", "zipsync.py", "            except OSError:\n                break\n            cur = os.path.dirname(cur)", "            except OSError:\n                pass\n            cur = os.path.dirname(cur)", U),
    # ---- zipsync.py: báo cáo
    ("display_name_no_escape", "zipsync.py", 'if unicodedata.category(ch)[0] == "C":', "if False:", U),
    ("display_name_escapes_everything_nonascii", "zipsync.py", 'if unicodedata.category(ch)[0] == "C":', "if ord(ch) > 127:", U),
    ("items_without_indent_prefix", "zipsync.py", 'shown = ["  - " + display_name(p) for p in paths[:MAX_LISTED]]', "shown = [display_name(p) for p in paths[:MAX_LISTED]]", U),
    ("no_truncation", "zipsync.py", "rest = len(paths) - MAX_LISTED", "rest = 0", U),
    ("none_goes_into_commit", "zipsync.py", 'return Report("", "Không có tệp dư: mọi tệp trong kho đều có trong zip.", (), False)', 'return Report("", "Không có tệp dư: mọi tệp trong kho đều có trong zip.", (), True)', U),
    ("delete_suffix_changed", "zipsync.py", '" (xoa %d tep du)" % n', '" (da xoa %d tep du)" % n', U),
    ("suffix_non_ascii", "zipsync.py", '" (khong xoa tep du: zip khong day du)"', '" (không xóa tệp dư: zip không đầy đủ)"', U),
    ("block_suffix_without_limit", "zipsync.py", '" (KHONG xoa %d tep du: vuot gioi han an toan %d)" % (n, plan.limit)', '" (KHONG xoa %d tep du: vuot gioi han an toan)" % n', U),
    ("summary_not_written", "zipsync.py", "if summary:", "if False:", U),
    # ---- zipsync.py: dòng lệnh
    ("dry_run_deletes", "zipsync.py", "if plan.action == ACTION_DELETE and not args.dry_run:", "if plan.action == ACTION_DELETE:", U),
    ("block_also_deletes", "zipsync.py", "if plan.action == ACTION_DELETE and not args.dry_run:", "if plan.action in (ACTION_DELETE, ACTION_BLOCK) and not args.dry_run:", U),
    ("skip_also_deletes", "zipsync.py", "if plan.action == ACTION_DELETE and not args.dry_run:", "if plan.action in (ACTION_DELETE, ACTION_SKIP) and not args.dry_run:", U),
    ("percent_upper_bound", "zipsync.py", "if not 0 <= number <= 100:", "if not 0 <= number <= 101:", U),
    ("error_returns_zero", "zipsync.py", '        print("::error::Lỗi khi đồng bộ xóa tệp dư: %s" % display_name(str(exc)))\n        return 1', '        print("::error::Lỗi khi đồng bộ xóa tệp dư: %s" % display_name(str(exc)))\n        return 0', U),
    ("zip_relpath_wrong", "zipsync.py", "zip_rel = os.path.relpath(args.zip, args.repo).replace(os.sep, \"/\")", "zip_rel = os.path.basename(args.zip) + '.x'", U),
    # ---- unzip.yml.tmpl
    ("tmpl_keeps_dotgithub_from_zip", "unzip.yml.tmpl", 'rm -rf "$src/.github" "$src/.git"', 'rm -rf "$src/.git"', S),
    ("tmpl_keeps_dotgit_from_zip", "unzip.yml.tmpl", 'rm -rf "$src/.github" "$src/.git"', 'rm -rf "$src/.github"', S),
    ("tmpl_python_after_copy", "unzip.yml.tmpl", 'python3 -I "$tools/zipsync.py" "${args[@]}"', "true", S),
    ("tmpl_zip_not_removed", "unzip.yml.tmpl", 'rm -- "$zipfile"', "true", S),
    ("tmpl_gradlew_chmod_removed", "unzip.yml.tmpl", "if [ -f gradlew ]; then chmod +x gradlew; fi", "true", S),
    ("tmpl_max_percent_100", "unzip.yml.tmpl", "max_percent=40", "max_percent=100", S),
    ("tmpl_no_markers", "unzip.yml.tmpl", "markers=(settings.gradle.kts app/build.gradle.kts)", "markers=()", S),
    ("tmpl_one_marker_only", "unzip.yml.tmpl", "markers=(settings.gradle.kts app/build.gradle.kts)", "markers=(settings.gradle.kts)", S),
    ("tmpl_default_off", "unzip.yml.tmpl", '${XOA_TEP_DU:-true}', '${XOA_TEP_DU:-false}', S),
    ("tmpl_off_values_without_false", "unzip.yml.tmpl", "false|0|no|off)", "0|no|off)", S),
    ("tmpl_allow_flag_never_passed", "unzip.yml.tmpl", "true|1|yes|on) args+=(--allow-many) ;;", "true|1|yes|on) ;;", S),
    ("tmpl_commit_with_fixed_message", "unzip.yml.tmpl", 'git commit -q -F "$msg_file"', 'git commit -q -m "Giai nen du an"', S),
    ("tmpl_unzip_without_dot_slash", "unzip.yml.tmpl", 'unzip -o -q "./$zipfile"', 'unzip -o -q "$zipfile"', S),
    ("tmpl_argparse_space_style", "unzip.yml.tmpl", '--zip="$zipfile"', '--zip "$zipfile"', S),
    ("tmpl_macosx_not_removed", "unzip.yml.tmpl", 'rm -rf "$tmp/__MACOSX"', "true", S),
    ("tmpl_wrapper_not_stripped", "unzip.yml.tmpl", 'if [ "${#entries[@]}" -eq 1 ] && [ -d "${entries[0]}" ]; then', "if false; then", S),
    ("tmpl_two_zips_allowed", "unzip.yml.tmpl", 'if [ "${#zips[@]}" -ne 1 ]; then', 'if [ "${#zips[@]}" -lt 1 ]; then', S),
    ("tmpl_no_set_e", "unzip.yml.tmpl", "set -euo pipefail", "set -uo pipefail", S),
    ("tmpl_python_not_isolated", "unzip.yml.tmpl", 'python3 -I "$tools/zipsync.py"', 'python3 "$tools/zipsync.py"', S),
    ("tmpl_inputs_inline", "unzip.yml.tmpl", 'XOA_TEP_DU: ${{ inputs.xoa_tep_du }}', 'XOA_TEP_DU: ${{ github.event.inputs.xoa_tep_du }}', S),
    ("tmpl_permissions_read", "unzip.yml.tmpl", "  contents: write", "  contents: read", S),
    ("tmpl_no_concurrency", "unzip.yml.tmpl", "  group: giai-nen-zip\n  cancel-in-progress: false", "  group: giai-nen-zip\n  cancel-in-progress: true", S),
    ("tmpl_dotglob_missing_wrapper", "unzip.yml.tmpl", "shopt -s dotglob\n", "", S),
    # ---- unzip.yml.tmpl: tự chạy khi đẩy zip lên (push)
    ("tmpl_push_trigger_removed", "unzip.yml.tmpl", "  push:\n    branches: [main, master]\n    paths:\n      - '*.zip'\n", "", S),
    ("tmpl_push_paths_removed", "unzip.yml.tmpl", "    paths:\n      - '*.zip'\n", "", S),
    ("tmpl_push_paths_nested_too", "unzip.yml.tmpl", "      - '*.zip'", "      - '**.zip'", S),
    ("tmpl_push_only_main", "unzip.yml.tmpl", "    branches: [main, master]", "    branches: [main]", S),
    ("tmpl_checkout_ref_removed", "unzip.yml.tmpl", "          ref: ${{ github.ref }}\n", "", S),
    ("tmpl_event_name_env_removed", "unzip.yml.tmpl", "          EVENT_NAME: ${{ github.event_name }}\n", "", S),
    ("tmpl_event_name_wrong_source", "unzip.yml.tmpl", "EVENT_NAME: ${{ github.event_name }}", "EVENT_NAME: ${{ github.event.action }}", S),
    ("tmpl_noop_removed", "unzip.yml.tmpl", 'if [ "${#zips[@]}" -eq 0 ] && [ "${EVENT_NAME:-}" = "push" ]; then', "if false; then", S),
    ("tmpl_noop_for_any_event", "unzip.yml.tmpl", 'if [ "${#zips[@]}" -eq 0 ] && [ "${EVENT_NAME:-}" = "push" ]; then', 'if [ "${#zips[@]}" -eq 0 ]; then', S),
    ("tmpl_noop_for_any_nonempty_event", "unzip.yml.tmpl", '[ "${EVENT_NAME:-}" = "push" ]', '[ -n "${EVENT_NAME:-}" ]', S),
    ("tmpl_noop_also_for_one_zip", "unzip.yml.tmpl", '[ "${#zips[@]}" -eq 0 ] && [ "${EVENT_NAME:-}" = "push" ]', '[ "${#zips[@]}" -le 1 ] && [ "${EVENT_NAME:-}" = "push" ]', S),
    ("tmpl_noop_also_for_two_zips", "unzip.yml.tmpl", '[ "${#zips[@]}" -eq 0 ] && [ "${EVENT_NAME:-}" = "push" ]', '[ "${#zips[@]}" -ne 1 ] && [ "${EVENT_NAME:-}" = "push" ]', S),
    ("tmpl_noop_exits_with_error", "unzip.yml.tmpl", "không có gì để giải nén.\"\n            exit 0", "không có gì để giải nén.\"\n            exit 1", S),
    # ---- unzip.yml.tmpl: nối chuỗi, tự khởi chạy "Build APK" sau khi giải nén
    ("tmpl_chain_output_missing", "unzip.yml.tmpl", '          echo "da_day=true" >> "${GITHUB_OUTPUT:-/dev/null}"\n', "", S),
    ("tmpl_chain_output_wrong_value", "unzip.yml.tmpl", 'echo "da_day=true"', 'echo "da_day=1"', S),
    ("tmpl_chain_output_before_push", "unzip.yml.tmpl",
     '          git push origin HEAD\n          # Báo cho bước sau biết đã có commit mới trên kho. Nhờ set -e, dòng này chỉ chạy tới được khi lệnh push ở trên thành công.\n'
     '          echo "da_day=true" >> "${GITHUB_OUTPUT:-/dev/null}"\n',
     '          echo "da_day=true" >> "${GITHUB_OUTPUT:-/dev/null}"\n          git push origin HEAD\n', S),
    ("tmpl_chain_if_removed", "unzip.yml.tmpl", "        if: steps.giainen.outputs.da_day == 'true'\n", "", S),
    ("tmpl_chain_if_always", "unzip.yml.tmpl", "        if: steps.giainen.outputs.da_day == 'true'\n", "        if: always()\n", S),
    ("tmpl_chain_id_removed", "unzip.yml.tmpl", "        id: giainen\n", "", S),
    ("tmpl_chain_actions_permission_removed", "unzip.yml.tmpl", "  actions: write\n", "", S),
    ("tmpl_chain_token_missing", "unzip.yml.tmpl", "          GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}\n", "", S),
    ("tmpl_chain_branch_inline", "unzip.yml.tmpl", "          NHANH: ${{ github.ref_name }}", "          NHANH: main", S),
    ("tmpl_chain_ref_hardcoded", "unzip.yml.tmpl", 'gh workflow run build.yml --ref "$NHANH"', 'gh workflow run build.yml --ref main', S),
    ("tmpl_chain_ref_unquoted", "unzip.yml.tmpl", 'gh workflow run build.yml --ref "$NHANH"', "gh workflow run build.yml --ref $NHANH", S),
    ("tmpl_chain_other_workflow", "unzip.yml.tmpl", 'gh workflow run build.yml --ref "$NHANH"', 'gh workflow run release.yml --ref "$NHANH"', S),
    ("tmpl_chain_hard_fail", "unzip.yml.tmpl", 'if gh workflow run build.yml --ref "$NHANH"; then', 'gh workflow run build.yml --ref "$NHANH"\n          if true; then', S),
    ("tmpl_chain_no_warning", "unzip.yml.tmpl",
     r'            echo "::warning::Giải nén đã xong nhưng không khởi chạy được \"Build APK\" tự động. Hãy vào Actions > Build APK > Run workflow."' + "\n",
     "            true\n", S),
    ("tmpl_chain_continue_on_error", "unzip.yml.tmpl", "        if: steps.giainen.outputs.da_day == 'true'\n", "        if: steps.giainen.outputs.da_day == 'true'\n        continue-on-error: true\n", S),
]


def run_one(name, fname, old, new, test):
    with tempfile.TemporaryDirectory() as tmp:
        for f in FILES:
            shutil.copy(os.path.join(HERE, f), os.path.join(tmp, f))
        path = os.path.join(tmp, fname)
        with open(path, encoding="utf-8") as fh:
            src = fh.read()
        if src.count(old) != 1:
            return "BAD-PATTERN(%d)" % src.count(old)
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(src.replace(old, new))
        tests = [test] if fname == "zipsync.py" and test == "test_zipsync.py" else [test]
        for t in tests:
            res = subprocess.run([sys.executable, t], cwd=tmp, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=300)
            if res.returncode != 0:
                return "killed by " + t
        # đột biến ở zipsync.py cũng phải bị bắt khi chạy lại bộ mô phỏng (nếu bộ đơn vị bỏ sót)
        if fname == "zipsync.py":
            res = subprocess.run([sys.executable, "test_workflow_sim.py"], cwd=tmp, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=300)
            if res.returncode != 0:
                return "killed by test_workflow_sim.py (unit tests missed it)"
        return "SURVIVED"


def main():
    flt = sys.argv[1] if len(sys.argv) > 1 else ""
    killed = survived = bad = 0
    for name, fname, old, new, test in MUTANTS:
        if flt and flt not in name:
            continue
        result = run_one(name, fname, old, new, test)
        print("%-42s %s" % (name, result), flush=True)
        if result.startswith("killed"):
            killed += 1
        elif result == "SURVIVED":
            survived += 1
        else:
            bad += 1
    print("TỔNG: %d bị bắt, %d sống sót, %d mẫu sai" % (killed, survived, bad), flush=True)


if __name__ == "__main__":
    main()
