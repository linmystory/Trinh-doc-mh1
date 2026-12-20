# Giải nén zip có xóa tệp dư, tự chạy khi tải zip lên (`unzip.yml` bản 3)

`.github/workflows/unzip.yml` KHÔNG viết tay: nó được dựng từ mẫu `unzip.yml.tmpl` cộng `zipsync.py` (Python nhúng nguyên văn vào bước `run`).
Sửa ở đây rồi dựng lại, đừng sửa tệp YAML.

## Tệp
- `zipsync.py`: tính và xóa tệp dư (tệp git đang theo dõi nhưng zip không có), có rào chắn an toàn.
- `unzip.yml.tmpl`: khung workflow (kích hoạt push + chạy tay, ô nhập, quyền, giải nén, commit). Dòng `@@ZIPSYNC@@` là chỗ nhúng mã Python.
- `build_workflow.py`: ghép hai tệp trên thành `unzip.yml` (chặn sớm các lỗi nhúng: dòng `PY`, chuỗi `${{`, ký tự tab).
- `test_zipsync.py`: kiểm thử đơn vị (hàm thuần, ghi đĩa, báo cáo, dòng lệnh).
- `test_workflow_sim.py`: chạy ĐÚNG đoạn `run:` của `unzip.yml` sinh ra trên kho git cục bộ (giả lập Actions).
- `mutate.py`: kiểm thử đột biến (cố ý làm hỏng mã, bài kiểm thử phải đỏ).

## Dựng lại, kiểm thử
```bash
cd tools/zipsync
python3 build_workflow.py ../../.github/workflows/unzip.yml   # cần Python 3.8+, không cần thư viện ngoài
pip install pyyaml                                            # chỉ test_workflow_sim.py cần
python3 test_zipsync.py && python3 test_workflow_sim.py
python3 mutate.py                                             # tùy chọn, mất vài phút
```

## Cài `unzip.yml` lên kho
`GITHUB_TOKEN` không sửa được `.github/`, và workflow luôn bỏ `.github` trong zip. Vì vậy `unzip.yml` mới phải được TẢI TAY vào
`.github/workflows/` của kho (cùng cách với `build.yml`, `release.yml`), không đi qua zip.
Thứ tự đúng: (1) tải `unzip.yml` (chỉ cần khi chính tệp này đổi); (2) tải zip đầy đủ lên gốc kho (nhánh `main` hoặc `master`);
(3) bản 3 tự chạy ngay sau bước (2), không cần bấm gì. Muốn chạy tay thì Actions > "Giải nén zip" > Run workflow.
Hộp thoại Run workflow có hai ô chọn nghĩa là đã là bản mới.

## Tự chạy khi tải zip lên (bản 3)
- Kích hoạt: `on.push` với `branches: [main, master]` và `paths: ['*.zip']`. Theo tài liệu GitHub (workflow-syntax, "Filter pattern cheat sheet"),
  `*` không khớp dấu `/` nên `'*.zip'` chỉ khớp zip ở THƯ MỤC GỐC; mẫu bắt đầu bằng `*` bắt buộc đặt trong dấu nháy. `branches` và `paths` phải thỏa cả hai.
- Chạy tay (`workflow_dispatch`) vẫn còn nguyên với hai ô nhập. Lượt tự chạy có hai ô nhập rỗng nên mã lệnh dùng mặc định
  (xóa tệp dư BẬT, xóa nhiều TẮT), tức là cho đúng kết quả của lượt chạy tay với các ô mặc định (có bài kiểm thử so sánh hai bên).
- Lượt tự chạy mà không còn zip nào ở thư mục gốc (lần đẩy chỉ xóa zip, hoặc zip đã giải nén ở lượt trước) thì ghi một dòng `::notice::` và kết thúc thành công,
  không commit. Chạy tay mà không có zip vẫn báo lỗi `Cần đúng 1 tệp .zip ... hiện có 0`. Phân biệt bằng biến `EVENT_NAME` (chỉ đúng `push` mới thoát êm).
- Tài liệu GitHub không nói lần đẩy chỉ XÓA tệp có tính là "tệp đã đổi" cho bộ lọc `paths` hay không (chưa xác minh); mã lệnh xử lý đúng cả hai khả năng.
- Bước checkout dùng `ref: ${{ github.ref }}` để lấy đầu nhánh tại lúc chạy chứ không phải commit gây ra lượt chạy: lượt xếp hàng chờ có thể muộn hơn
  và nhánh đã đi tiếp, khi đó `git push` cuối sẽ bị từ chối. Với `concurrency` hiện có, mỗi lúc chỉ một lượt giải nén chạy, lượt sau xếp hàng.
- Không tự lặp: theo tài liệu GitHub, sự kiện do `GITHUB_TOKEN` tạo ra không sinh lượt chạy mới (trừ `workflow_dispatch` và `repository_dispatch`),
  nên commit của bot không kích hoạt lại chính nó. Dù có kích hoạt (ví dụ sau này đổi sang token cá nhân), lượt đó thấy không còn zip và thoát êm
  (có bài kiểm thử `test_second_push_run_after_extraction_is_a_harmless_noop`).
- Hai zip tải lên sát nhau: lượt đầu có thể bị từ chối lúc đẩy (nhánh đã đi tiếp) và lượt sau thấy hai zip, báo `Cần đúng 1 tệp .zip ... hiện có 2` mà không đẩy gì.
  Xóa bớt zip cũ rồi chạy tay một lần.
- Workflow "Build APK" (`build.yml`) có `on.push` cho mọi lần đẩy lên `main`/`master`: lần tải zip lên sẽ chạy nó trên MÃ CŨ (chưa giải nén);
  commit giải nén của bot (dùng `GITHUB_TOKEN`) KHÔNG kích hoạt nó. Muốn dựng APK từ mã vừa giải nén, chạy tay "Build APK" sau khi lượt giải nén xong.

## Hành vi
- Hai ô khi chạy tay: "Xóa tệp dư" (mặc định chọn; bỏ chọn = chỉ ghi đè như bản cũ) và "Cho phép xóa nhiều tệp" (mặc định không).
- Nghi ngờ thì KHÔNG xóa, vẫn ghi đè: zip phải có `settings.gradle.kts` và `app/build.gradle.kts` (chỉnh ở mảng `markers` đầu đoạn lệnh);
  định xóa nhiều hơn max(10, 40% số tệp theo dõi) thì dừng (chỉnh `max_percent`).
- `.github/` không bao giờ bị xóa hay thay; `.git` trong zip bị bỏ. Mọi lỗi trước commit làm lượt chạy đỏ và không đẩy gì.
- Kết quả đọc ở tiêu đề commit: `Giai nen du an (xoa N tep du)`, `... (khong xoa tep du: zip khong day du)`,
  `... (KHONG xoa N tep du: vuot gioi han an toan M)`. Không có hậu tố nghĩa là không có tệp dư. Thân commit liệt kê tên (tối đa 40).
- Tệp đã xóa vẫn nằm trong lịch sử git, khôi phục được.
