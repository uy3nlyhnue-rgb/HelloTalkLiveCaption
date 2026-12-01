# HelloTalk Live Caption & Translation (Root & Offline)

Ứng dụng Android Native (Kotlin + XML Views) chuyên dụng cho **Xiaomi Redmi Note 5 Plus** (Snapdragon 625, 3GB/4GB RAM, Android 8.1/9 MIUI / Custom ROM Rooted), hiển thị phụ đề nổi trực tiếp và dịch song ngữ Anh - Việt khi tham gia các phòng trò chuyện **HelloTalk Voice Rooms**.

---

## 🌟 Tính Năng Nổi Bật

1. **Bắt âm thanh tai nghe Bluetooth trực tiếp (Root Remote Submix):**
   - Hỗ trợ bắt âm thanh từ luồng phát tai nghe Bluetooth hoặc loa trong của HelloTalk thông qua `MediaRecorder.AudioSource.REMOTE_SUBMIX` kết hợp quyền hệ thống `CAPTURE_AUDIO_OUTPUT`.
   - Có nút tạo Module Magisk Priv-App tự động 1-chạm ngay trong ứng dụng.
   - Chế độ dự phòng linh hoạt (Microphone Fallback) khi mở loa ngoài.

2. **Nhận dạng giọng nói Offline siêu nhẹ (Vosk STT):**
   - Sử dụng Vosk Android với mô hình tiếng Anh nhỏ gọn `vosk-model-small-en-us-0.15` (~40MB).
   - Xử lý trực tiếp luồng PCM 16kHz không cần kết nối mạng, tiêu thụ dưới 50MB RAM, tối ưu tối đa cho chip Snapdragon 625.

3. **Dịch On-Device Tiếng Việt Miễn Phí (Google ML Kit):**
   - Dịch offline từ tiếng Anh sang tiếng Việt với mô hình Google ML Kit On-Device Translation.
   - Cơ chế Debounce 350ms đối với kết quả nhận dạng tạm thời (partial results) để tránh nghẽn CPU trên Snapdragon 625.

4. **Giao diện Phụ đề Nổi Đa Năng (Floating Overlay):**
   - Nền tối bán trong suốt `#CC121212`, bo tròn góc, không che các phím điều khiển của HelloTalk.
   - Hàng 1 (Tiếng Anh - Gốc): Chữ đậm sáng 15sp.
   - Hàng 2 (Tiếng Việt - Dịch): Chữ màu cyan 14sp bên dưới.
   - 4 nút thao tác nhanh: Tạm dừng / Tiếp tục (`⏸`/`▶`), Xóa bộ đệm (`🗑`), Đổi cỡ chữ (`Aa`), Thu nhỏ thành bong bóng nổi (`—`).
   - Chạm vào phụ đề để lưu nhanh câu nói vào danh sách từ vựng cá nhân (SQLite Room).

5. **Trang Quản lý & Danh sách Từ vựng:**
   - Kiểm tra trạng thái Root (`su`), quyền hiển thị overlay, quyền Microphone.
   - Nút tải mô hình dịch ML Kit 1-chạm có thanh tiến trình.
   - Quản lý từ vựng đã lưu: sao chép nhanh vào clipboard, xóa từng câu hoặc xóa toàn bộ.

---

## 🛠 Hướng Dẫn Cài Đặt & Biên Dịch

### 1. Chuẩn bị mô hình nhận dạng giọng nói Vosk
Mở Terminal tại thư mục dự án và chạy lệnh sau để tự động tải mô hình Vosk vào thư mục assets:
```bash
python download_model.py
```
*(Hoặc tải thủ công từ `https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip` và giải nén vào `app/src/main/assets/vosk-model-small-en-us-0.15`)*.

### 2. Mở & Biên dịch trong Android Studio
1. Mở Android Studio -> **Open Project** -> Chọn thư mục `E:\Projects\HelloTalkLiveCaption`.
2. Chờ Gradle sync hoàn tất.
3. Cắm cáp kết nối Redmi Note 5 Plus và bấm **Run (Shift + F10)** hoặc tạo file APK release:
```bash
./gradlew assembleDebug
```

### 3. Kích hoạt tính năng bắt âm thanh Bluetooth (Root Magisk)
1. Mở ứng dụng **HT Live Caption**.
2. Cấp quyền **Hiển thị trên ứng dụng khác** và quyền **Microphone**.
3. Cấp quyền **Root (su)** khi ứng dụng yêu cầu.
4. Nhấn nút **"Cài Magisk"** để hệ thống tạo module Priv-App -> Khởi động lại điện thoại 1 lần.
5. Khi vào HelloTalk Voice Room và đeo tai nghe Bluetooth:
   - Chọn nguồn âm thanh: **Bluetooth / Âm thanh hệ thống (Root Remote Submix)**.
   - Nhấn **"Bắt Đầu Live Caption"**.
   - Mở HelloTalk và trải nghiệm phụ đề tiếng Anh kèm dịch tiếng Việt nổi trên màn hình!
