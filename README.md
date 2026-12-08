# Thủy Vân Ảnh (Android)

Nhúng thủy vân vô hình vào ảnh bằng **TrustMark** (Adobe, biến thể Q) và kiểm tra lại thủy vân ngay trong app.
Kotlin + ONNX Runtime + Material 3. Model tải ở lần dùng đầu từ Hugging Face, sau đó chạy offline.

## Model

Bản ONNX nguyên gốc do Adobe phát hành, sao lưu tại [jean-is/trustmark-onnx](https://huggingface.co/jean-is/trustmark-onnx) (không chỉnh sửa).
Mỗi file được kiểm SHA-256 sau khi tải.

| File | Dung lượng | Dùng khi | SHA-256 |
|---|---|---|---|
| `encoder_Q.onnx` | 17,3 MB | Nhúng lần đầu | `19b3d1b2…f892d` |
| `decoder_Q.onnx` | 47,4 MB | Kiểm tra lần đầu | `ee3268f0…a88df` |

Điều khoản sử dụng của model: xem trang Hugging Face ở trên trước khi phát hành app.

## Sử dụng

1. **Ảnh** → chọn ảnh (cạnh dài tối đa 4096 px; ảnh lớn hơn được thu nhỏ để vừa RAM).
2. Tab **Nhúng thủy vân**: nhập nội dung, chỉnh độ mạnh (mặc định 0,95 như Adobe khuyến nghị), bấm **Nhúng**, rồi **Lưu PNG**.
3. Tab **Kiểm tra**: bấm **Kiểm tra** để đọc thủy vân của ảnh đang hiển thị (ảnh vừa nhúng hoặc ảnh bất kỳ bạn chọn).

Kết quả kiểm tra gồm chuỗi bit, hex, văn bản (nếu giải được) và số bit lỗi đã tự sửa. Nếu số bit sửa chạm ngưỡng tối đa
thì độ tin cậy thấp (BCH có xác suất rất nhỏ nhận nhầm nhiễu thành thủy vân hợp lệ).

### Nội dung thủy vân

- **Chuỗi bit**: tối đa 61 bit (lược đồ BCH_5, sửa tới 5 bit lỗi). Đây là định dạng chuẩn, đọc được bằng thư viện TrustMark
  của Adobe (Python/Rust/JS, chế độ BCH_5, biến thể Q).
- **Văn bản**: quy ước riêng của app, mỗi ký tự ASCII = 7 bit, tối đa 8 ký tự, đệm 0 cho đủ 61 bit.
  Chế độ text của thư viện Python dùng quy ước khác nên có thể hiển thị bit khác; hãy so bằng chuỗi bit.

### Lưu ý

- Lưu **PNG** để giữ nguyên thủy vân. Chat/mạng xã hội nén lại ảnh có thể làm yếu hoặc mất thủy vân.
- Ảnh có tỉ lệ khung > 2:1 được nhúng ở vùng vuông giữa ảnh (giống bản Adobe), phần còn lại gần như không đổi.
- Chỉ đọc biến thể **Q**; ảnh nhúng bằng biến thể B/C/P sẽ báo không tìm thấy.

## Kiểm chứng đã làm

- Phần BCH (mã hoá + giải mã) đã đối chiếu từng bit với 4 test vector của bản Rust chính thức, và thử sửa lỗi 1200 ca ngẫu nhiên (≤ t bit lật).
  Test tương ứng: `app/src/test/java/com/hiep/trustmarkwm/BchTest.kt` (CI chạy `testDebugUnitTest`).
- Thuật toán resize và cộng residual đã đối chiếu với PIL.
- **Chưa chạy thử trên thiết bị / chưa chạy thử model thật** với bản build này. Hãy thử nhúng rồi kiểm tra lại một ảnh sau khi cài.

## Chữ ký cố định

`app/keystore/trustmarkwm.p12` (PKCS12, alias `trustmarkwm`) được dùng để ký cả debug lẫn release, nên APK từ mọi lần build
cài đè lên nhau được. **Giữ file này và mật khẩu trong `app/build.gradle.kts`; mất là không cập nhật đè được nữa.**
Nếu để repo public, ai cũng ký được app giả danh bạn: hãy để repo private, hoặc tạo keystore riêng, lưu vào
GitHub Secrets rồi dùng biến môi trường `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`
(build.gradle ưu tiên các biến này).
Package là `com.hiep.trustmarkwm` và chữ ký là key mới, nên không đè lên bản app cũ trên máy.

## Build

Push toàn bộ (kể cả `.github`) lên GitHub → tab Actions → tải artifact `TrustMarkWM-release`.
