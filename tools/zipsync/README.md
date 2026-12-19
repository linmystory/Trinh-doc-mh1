# Giải nén zip có xóa tệp dư (`unzip.yml` bản 2)

`.github/workflows/unzip.yml` KHÔNG viết tay: nó được dựng từ mẫu `unzip.yml.tmpl` cộng `zipsync.py` (Python nhúng nguyên văn vào bước `run`).
Sửa ở đây rồi dựng lại, đừng sửa tệp YAML.

## Tệp
- `zipsync.py`: tính và xóa tệp dư (tệp git đang theo dõi nhưng zip không có), có rào chắn an toàn.
- `unzip.yml.tmpl`: khung workflow (ô nhập, quyền, giải nén, commit). Dòng `@@ZIPSYNC@@` là chỗ nhúng mã Python.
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
Thứ tự đúng: (1) tải `unzip.yml`; (2) tải zip đầy đủ lên gốc kho; (3) Actions > "Giải nén zip" > Run workflow.
Hộp thoại Run workflow có hai ô chọn nghĩa là đã là bản mới.

## Hành vi
- Hai ô khi chạy tay: "Xóa tệp dư" (mặc định chọn; bỏ chọn = chỉ ghi đè như bản cũ) và "Cho phép xóa nhiều tệp" (mặc định không).
- Nghi ngờ thì KHÔNG xóa, vẫn ghi đè: zip phải có `settings.gradle.kts` và `app/build.gradle.kts` (chỉnh ở mảng `markers` đầu đoạn lệnh);
  định xóa nhiều hơn max(10, 40% số tệp theo dõi) thì dừng (chỉnh `max_percent`).
- `.github/` không bao giờ bị xóa hay thay; `.git` trong zip bị bỏ. Mọi lỗi trước commit làm lượt chạy đỏ và không đẩy gì.
- Kết quả đọc ở tiêu đề commit: `Giai nen du an (xoa N tep du)`, `... (khong xoa tep du: zip khong day du)`,
  `... (KHONG xoa N tep du: vuot gioi han an toan M)`. Không có hậu tố nghĩa là không có tệp dư. Thân commit liệt kê tên (tối đa 40).
- Tệp đã xóa vẫn nằm trong lịch sử git, khôi phục được.
