# NeuroZip (.nnc)

Ứng dụng Android (Kotlin, Jetpack Compose, Material 3) nén bằng **học máy tự huấn luyện**, so sánh trực tiếp với ZIP.

## Cách hoạt động
- **Thuật toán nén**: context-mixing + số học (arithmetic coding). Dự đoán từng bit bằng order-0/1/2/3/4/6, match model,
  trộn bằng mạng logistic 1 lớp. Cả coder lẫn decoder dùng chung `Predictor` nên đối xứng.
- **Huấn luyện (Adam)**: `Mixer` tối ưu cross-entropy bằng Adam (moment m, v, hiệu chỉnh bias theo từng tập trọng số).
  Mỗi vòng: lấy ~1MB mẫu ngẫu nhiên từ bộ nhớ → huấn luyện → nén thử tập kiểm định cố định → nếu loss giảm thì lưu
  thành **phiên bản model mới** và tăng lr, nếu không thì hoàn tác và giảm lr.
- **Chạy ngầm**: WorkManager (định kỳ ~15 phút, tuỳ chọn chỉ khi sạc) hoặc nút "Huấn luyện ngay" (foreground).
- **Định dạng .nnc**: solid, hỗ trợ thư mục (kể cả thư mục rỗng), CRC32 từng file, header nén deflate.
- Archive ghi **phiên bản model**. Giữ file `filesDir/models/model_vN.bin` để giải nén (xoá bản cũ = mất khả năng giải nén archive cũ).

## Build
Cần Android Studio (Ladybug+) hoặc: `gradle assembleDebug` (Gradle 8.9, JDK 17). Workflow GitHub Actions có sẵn tại `.github/workflows/build.yml`.

## Lưu ý
- Tốc độ nén ~ tốc độ giải nén (đối xứng), chậm hơn ZIP nhiều lần. File đã nén (jpg/mp4/zip/apk…) gần như không nén thêm được và bị bỏ qua khi huấn luyện.
- Giải nén đảm bảo trên cùng thiết bị/ART (dùng toán float xác định, tính tương thích chéo thiết bị chưa được kiểm chứng).
