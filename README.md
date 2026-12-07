# CCC – IDE C++ chạy trên Android

Ứng dụng Android soạn thảo, biên dịch bằng **clang thật** và chạy chương trình C++ ngay trên điện thoại (arm64).

## Tính năng
- Trình soạn thảo: tô màu cú pháp C++, tự thụt lề, thanh phím ký hiệu (`{ } ; # < >`…)
- Hiển thị số dòng trong gutter, cuộn đồng bộ với vùng soạn thảo
- Tìm & thay thế: tìm tiến/lùi, phân biệt hoa thường, thay thế từng kết quả hoặc toàn bộ
- Biên dịch bằng clang/lld + libc++ (C++17/20 đầy đủ), hiển thị lỗi/cảnh báo của trình biên dịch
- Chạy chương trình, nhập stdin, giới hạn thời gian, nút dừng
- Quản lý tệp, mở nhiều tệp cùng lúc trong các tab; chọn nhiều tệp từ bộ nhớ thiết bị (Storage Access Framework)
- Chuyển tab để làm việc với từng tệp; nhấn giữ tab để đóng (tệp có thay đổi sẽ được lưu trước khi đóng)

## Cách dùng
1. Vào tab **Actions** của repo, chạy workflow **Toolchain** một lần. Nó đóng gói clang cho Android
   từ các gói Termux và đưa lên Release `toolchain`.
2. Workflow **Build APK** tự chạy mỗi lần push; tải `ccc-ide.apk` ở Release `apk-latest`, cài lên máy.
3. Mở app → menu ⋮ → **Cài toolchain** (tải một lần, vài trăm MB) → bấm **▶ Chạy**.

## SDL3 (đồ họa)
Chương trình có `#include <SDL3/SDL.h>` được IDE tự nhận diện: biên dịch thành thư viện `.so` liên kết với
`libSDL3.so` rồi mở trong một cửa sổ SDL (tiến trình riêng, thoát bằng nút Back). Menu ⋮ → **Mẫu SDL3** có chương trình mẫu.
`SDL_Log` ghi vào logcat. CI chạy `scripts/fetch_sdl3.sh` để build SDL3 (zlib license) bằng Android NDK.

## Cấu trúc
- `app/` – ứng dụng Android (Kotlin, không phụ thuộc thư viện ngoài)
- `scripts/build_toolchain.py` – tạo gói clang `toolchain-aarch64.zip`
- `.github/workflows/` – build APK và toolchain

## Ghi chú kỹ thuật
- `targetSdk = 28`: từ Android 10 hệ thống chặn thực thi tệp trong thư mục dữ liệu của app nhắm API ≥ 29.
  Đặt 28 (như Termux) để chạy được clang và chương trình vừa biên dịch. Vì vậy không đưa lên Google Play được.
- Chỉ hỗ trợ thiết bị arm64.
- Cờ biên dịch, URL toolchain, giới hạn thời gian chỉnh trong menu ⋮ → **Cài đặt biên dịch**.

## Error handling and crash reports

CCC records compiler diagnostics, ordinary runtime failures, uncaught C++ exceptions, `std::terminate()`, supported fatal native signals, timeouts and manual stops. Reports are saved locally and can be reviewed, copied or deleted from **Báo cáo lỗi gần đây** in the menu. Both standard executables and SDL3 libraries link a small cached native crash recorder; SDL3 remains hosted in the isolated `:sdl` Activity process.

See [docs/ERROR_REPORTING.md](docs/ERROR_REPORTING.md) for architecture, technical limitations and the test plan. Host-side checks run as part of the APK workflows; SDL lifecycle and Android debuggerd behavior still require manual device testing.
