# Công cụ sinh chuỗi đa ngôn ngữ

Nguồn chuỗi nằm ở `tools/i18n/table_*.py` (mỗi dòng: khóa, en, vi, fr, es, ru, ar, zh) và `table_plurals.py`
(chuỗi có số đếm, đủ dạng số nhiều theo từng ngôn ngữ). KHÔNG sửa tay các tệp sinh ra:

- `app/src/main/res/values*/strings.xml` (gồm `values-en-rGB` và `values-b+zh+Hant`)
- `core/S.kt`, `core/FallbackTexts.kt` (tiếng Việt dự phòng cho unit test), `i18n/ResourceTexts.kt`

## Chạy

```bash
# tại thư mục gốc của repo (cần Python 3.9+, không cần thư viện ngoài)
python3 tools/i18n/gen.py .
```

Bộ sinh tự kiểm: đủ 7 ngôn ngữ, cùng placeholder (`%1$s`, `%2$d`...) ở mọi ngôn ngữ, không có khoảng trắng đầu/cuối
(aapt cắt bỏ), đủ dạng số nhiều từng ngôn ngữ. Bản tiếng Trung phồn thể (`zh_hant.py`) và Anh-Anh được sinh bằng bảng
chuyển đổi riêng; bản dịch là dịch máy, cần người bản ngữ rà soát.

## Thêm / sửa chuỗi

1. Thêm dòng vào `table_d.py` (hoặc sửa dòng sẵn có). Chuỗi cần số nhiều: thêm vào `table_plurals.py`.
2. Chạy lệnh trên, rồi `./gradlew :app:testDebugUnitTest`.
3. Các test `TextsTest`, `FallbackSyncTest` sẽ đỏ nếu quên chạy bộ sinh hoặc thiếu khóa/dạng số nhiều.

## Từ điển emoji (`tools/emoji/`)
`python3 tools/emoji/build_emoji.py` sinh `core/EmojiData.kt` (thuộc tính Unicode) và `core/EmojiNames.kt` (tên Việt/Anh).
Sửa tên ở `names_curated.tsv` (ưu tiên) hoặc `names_vi_extra.txt` (`MÃ_HEX tên`), rồi chạy lại. Thêm `--check` để chỉ kiểm tra
độ phủ và trùng tên. Không sửa tay hai tệp Kotlin được sinh. Cập nhật Unicode: thay `emoji-data.txt` và bổ sung tên cho
emoji mới (trình sinh sẽ liệt kê những mã còn thiếu).


## Giải nén zip có xóa tệp dư (`tools/zipsync/`)
Mã nguồn và kiểm thử của `.github/workflows/unzip.yml` (workflow giải nén zip tải lên kho và xóa tệp dư). Tệp YAML được dựng từ đó,
đừng sửa tay. Xem `tools/zipsync/README.md`.

## Phân tích nhật ký camera (`tools/camera_log_report.py`)
Hiệu chỉnh ngưỡng `FrameQuality` (tối, sáng gắt, mờ) và nhịp lấy khung từ nhật ký thật. Cách lấy nhật ký: dùng camera đúng tình huống cần chỉnh, rồi Cài đặt → Công cụ → Nhật ký và hỗ trợ → **Sao chép nhật ký**, dán vào một tệp văn bản.

```bash
python3 -I tools/camera_log_report.py nhat_ky.txt --project .     # báo cáo chữ, mỗi ý một dòng (không bảng, để nghe bằng trình đọc màn hình)
python3 -I tools/camera_log_report.py nhat_ky.txt --json          # cùng số liệu dạng JSON
python3 -I tools/camera_log_report.py - < nhat_ky.txt             # đọc đầu vào chuẩn
python3 -I tools/test_camera_log_report.py                        # kiểm thử của chính công cụ (36 bài)
```

- Chỉ cần Python 3.9+, không thư viện ngoài, không dùng mạng. Dòng không đúng khuôn bị bỏ qua và đếm; tệp quá lớn bị cắt (2 triệu dòng).
- `--project .` đọc ngưỡng và nhịp hiện hành từ `vision/FrameQuality.kt` và `vision/CameraMode.kt`; bài kiểm thử buộc giá trị mặc định của công cụ khớp mã nguồn.
- Báo cáo gồm: phân vị thời gian xử lý, độ sáng, độ nét theo chế độ; khoảng cách thực giữa các khung so với nhịp đặt; tỉ lệ từng gợi ý "quá tối/quá sáng" và bao nhiêu khung bị báo vẫn đọc được; tương quan cảm biến lux với độ sáng khung; số lỗi theo loại; thống kê gọi AI đám mây (Interactions và lần lùi về generateContent).
- **Gợi ý ngưỡng:** tìm điểm cắt tách tốt nhất giữa khung đọc được (`chars > 0`) và không đọc được (`chars = 0`), chỉ đưa số khi đủ mẫu (mặc định 20 khung mỗi lớp) VÀ độ tách vượt mức nhiễu thống kê (kiểm định Kolmogorov-Smirnov một phía, mức 1%). Khung "không đọc được" cũng gồm lúc không có chữ trước ống kính nên chỉ tin khi nhật ký lấy lúc chủ đích chĩa vào chữ/mã; luôn thử lại trên máy thật sau khi đổi ngưỡng.
