# Kịch bản demo chức năng – Kstudy

> Thời lượng: khoảng 15 phút. Đi theo một câu chuyện: **admin chuẩn bị lớp → giảng viên mở phiên → sinh viên điểm danh →
> xin nghỉ → giảng viên duyệt → thống kê, xuất báo cáo**.
> Cột "Nói" là gợi ý lời dẫn, không cần đọc nguyên văn. Chi tiết từng thao tác xem thêm `docs/kich-ban-test.md`.

---

## 1. Chuẩn bị tối hôm trước

### 1.1. Máy và tài khoản

| Vai trò | Tài khoản | Máy |
|---|---|---|
| Quản trị viên | `admin` | Máy A (máy giảng viên, đăng xuất rồi đăng nhập lại khi đổi vai) |
| Giảng viên | `gv01` | Máy A |
| Sinh viên | `sv01` | Máy B (nên là điện thoại thật, quét QR dễ hơn emulator) |

- Mật khẩu các tài khoản mẫu nằm trong `backend/.env` (`APP_SEED_PASSWORD`). Ghi ra giấy, **không** chiếu file `.env` lên màn hình.
- Nếu máy B là emulator: thêm `APP_SECURITY_REJECTCOMPROMISEDDEVICE: "false"` vào `environment:` của service `api`
  (file `docker-compose.override.yml`), nếu không server sẽ từ chối điểm danh từ máy ảo.

### 1.2. Danh sách việc

- [ ] `cd backend && docker compose up -d` → `docker compose ps` thấy `api` **healthy**.
- [ ] Cài bản app mới nhất lên cả hai máy: `./gradlew :app:installDebug`.
- [ ] Đăng nhập thử cả 3 tài khoản, đảm bảo không còn tài khoản nào đang bắt đổi mật khẩu.
- [ ] **Đổi lịch lớp AT18A** cho có **Thứ 4** và khung giờ chứa giờ demo (Admin → Lớp học → sửa AT18A).
      **Giờ demo phải nằm trong một trong 4 khung của app**: 07:30-09:00, 09:30-11:00, 13:30-15:30, 15:30-17:00.
      Ngoài 4 khung này, app luôn tắt nút "Mở điểm danh" (app tự kiểm theo đồng hồ điện thoại), dù lịch trên server là gì.
      **Không đổi lịch thì không mở được phiên.**
- [ ] **Đăng nhập `sv01` trên đúng máy sẽ dùng để demo, rồi admin duyệt máy đó** (Tổng quan → Duyệt thiết bị → Duyệt).
      Máy mới (hoặc app vừa cài lại/xóa dữ liệu) ở trạng thái chờ duyệt và **chưa điểm danh được** (app báo
      "Thiết bị đang chờ quản trị viên duyệt"); duyệt trước để không mất thời gian trên lớp.
- [ ] Admin điền **Môn học** và **SĐT** cho `gv01` (Giáo viên → Sửa), nếu không màn tổng quan giảng viên hiện "Môn học phụ trách:  • SĐT: " trống.
- [ ] Dữ liệu lịch sử cho biểu đồ: lớp đã có 2 buổi (07/12 và 15/12) từ lần chạy thử, đủ để biểu đồ, cảnh báo cấm thi và Excel có số liệu.
      Muốn nhiều buổi hơn thì phải mở/đóng phiên trong khung giờ học.
      Xong thì đặt lịch về giờ demo ngày mai.
- [ ] Chuẩn bị sẵn trên máy B một ảnh (giấy khám bệnh giả, ảnh bất kỳ) để đính kèm đơn xin nghỉ.
- [ ] Chuẩn bị file Excel danh sách 3 học sinh (Admin → Học sinh → Nhập từ file → **Tải file mẫu**, điền sẵn), chép vào máy A.
      Dùng mã sinh viên **chưa có** trong hệ thống.
- [ ] Nếu demo trợ lý AI: đặt `APP_GEMINI_API_KEY` trong `backend/.env` rồi `docker compose up -d`, hỏi thử một câu.
- [ ] Bật tiếng thông báo, tắt chế độ không làm phiền trên cả hai máy; sạc đầy pin.

### 1.3. Sáng hôm demo (5 phút trước)

- [ ] Backend đang chạy, hai máy cùng mạng với máy chủ, mở app thấy dữ liệu tải được.
- [ ] Không có phiên điểm danh nào đang mở sẵn ở lớp AT18A.
- [ ] Máy A đăng nhập sẵn `admin`, máy B đăng nhập sẵn `sv01`.

---

## 2. Kịch bản trên lớp

### Bước 1 – Giới thiệu (1 phút)

| Làm | Nói |
|---|---|
| Mở màn đăng nhập | "Kstudy là hệ thống điểm danh bằng QR cho trường học, gồm app Android và máy chủ Spring Boot. Có 3 vai trò: quản trị viên, giảng viên, sinh viên. Mọi dữ liệu đi qua máy chủ, kết nối HTTPS." |

### Bước 2 – Quản trị viên (3 phút) – máy A, `admin`

| Làm | Nói |
|---|---|
| Tab **Tổng quan**: số giáo viên, học sinh, lớp, tỷ lệ đi học | "Admin thấy tổng quan toàn hệ thống." |
| Tab **Học sinh** → **Thêm** một học sinh → hiện mật khẩu tạm | "Mật khẩu do máy chủ sinh ngẫu nhiên, học sinh phải đổi ở lần đăng nhập đầu." |
| **Nhập từ file** → chọn file Excel đã chuẩn bị → chọn lớp AT18A → nhập | "Nhập cả danh sách lớp từ Excel, tạo tài khoản và xếp vào lớp một lần." |
| Tab **Lớp học** → mở AT18A: lịch học, giảng viên, danh sách lớp | "Mỗi lớp có lịch học; giảng viên chỉ mở điểm danh được trong giờ học." |
| (Tùy chọn) **Tổng quan → Duyệt thiết bị** | "Mỗi sinh viên gắn với một điện thoại; đổi máy phải được admin duyệt." |

Đăng xuất, đăng nhập `gv01`.

### Bước 3 – Giảng viên mở phiên (2 phút) – máy A, `gv01`

| Làm | Nói |
|---|---|
| **Tổng quan** → **Xem thời khóa biểu** (Ngày/Tuần/Tháng) | "Giảng viên xem lịch dạy." |
| **Lớp học** → AT18A → **Mở điểm danh (QR/mã)** → chọn tính đi muộn sau 5 phút → **Mở phiên** → cho phép vị trí | "Mở phiên, chọn mốc tính đi muộn. Máy chủ ghi vị trí lớp học." |
| Màn QR: chỉ mã QR và mã PIN 6 ký tự (chữ + số) tự đổi | "Mã đổi khoảng 15 giây một lần nên chụp gửi bạn không dùng được lâu." |
| **Phóng to mã QR** để cả lớp quét | |

### Bước 4 – Sinh viên điểm danh (2 phút) – máy B, `sv01`

| Làm | Nói |
|---|---|
| Mở chuông **Thông báo**: có thông báo lớp mở điểm danh | "Sinh viên nhận thông báo khi lớp mở phiên." |
| **Quét QR** → **Mở camera quét** → quét QR trên máy A (emulator: nhập PIN đang hiện → **Xác nhận điểm danh**) | |
| Hiện điểm danh thành công | |
| Quay sang máy A: "Đã điểm danh: 1 / N", tên `sv01` là **Có mặt** | "Giảng viên thấy kết quả ngay." |
| Máy B điểm danh thêm lần nữa → báo đã điểm danh | "Mỗi sinh viên chỉ điểm danh một lần mỗi phiên." |

### Bước 5 – Điểm danh thủ công và chốt phiên (1 phút) – máy A

| Làm | Nói |
|---|---|
| **Danh sách điểm danh thủ công** → đổi một sinh viên (vd quên điện thoại) sang Có mặt, nhập lý do | "Giảng viên sửa tay được, nhưng phải ghi lý do và hệ thống lưu lại lịch sử sửa." |
| **Chốt danh sách & đóng phiên** → hộp thoại báo còn bao nhiêu sinh viên chưa điểm danh → **Đóng phiên** | "Đóng phiên thì ai chưa điểm danh tự thành vắng, và nhận thông báo vắng." |

### Bước 6 – Đơn xin nghỉ (2 phút)

| Làm | Nói |
|---|---|
| Máy B: **Lớp học** → AT18A → **Xin nghỉ phép** → chọn ngày, nhập lý do, **Đính kèm minh chứng** (ảnh) → gửi | "Sinh viên gửi đơn kèm minh chứng, tối đa 3 tệp ảnh/PDF." |
| Máy A: thông báo có đơn mới → AT18A → **Đơn xin nghỉ phép** → mở đơn, xem ảnh minh chứng | |
| **Duyệt** (có thể ghi chú) | "Giảng viên duyệt hoặc từ chối; từ chối thì bắt buộc ghi lý do." |
| Máy B: thông báo đơn đã được duyệt; mở **Đơn xin nghỉ phép** thấy trạng thái Đã duyệt | "Sinh viên biết kết quả ngay qua thông báo." |
| (Tùy chọn) Máy A: **Lịch sử điểm danh** → buổi sinh viên nghỉ → đổi sang Có phép, nhập lý do | "Buổi có đơn được duyệt thì giảng viên chuyển sang có phép, không bị trừ điểm." |

### Bước 7 – Thống kê và báo cáo (2 phút) – máy A

| Làm | Nói |
|---|---|
| AT18A → **Thống kê & báo cáo**: biểu đồ tỷ lệ đi học theo buổi, điểm chuyên cần | "Tính điểm chuyên cần thang 10 theo số buổi vắng." |
| **Học sinh cần lưu ý** | "Vắng quá 20% số buổi thì cảnh báo nguy cơ cấm thi." |
| **Sửa mức trừ điểm** (vd 1 → 1.5) → điểm thay đổi | "Giảng viên chỉnh mức trừ cho mỗi buổi vắng." |
| **Xuất báo cáo Excel** → mở file | "Xuất bảng điểm danh ra Excel để nộp hoặc gửi qua Zalo, email." |
| Máy B: **Tổng quan** của sinh viên: điểm chuyên cần, tỷ lệ đi học | "Sinh viên tự theo dõi chuyên cần của mình." |

### Bước 8 – Trợ lý AI (1 phút, nếu đã có khóa Gemini)

| Làm | Nói |
|---|---|
| Máy A: **Phân tích bằng AI** trong màn thống kê | "AI đọc số liệu và nhận xét lớp. Tên sinh viên được thay bằng bí danh trước khi gửi đi." |
| Máy B: **Trợ lý AI** → "Em đã vắng mấy buổi?" | |

### Bước 9 – Kết (1 phút)

"Tóm lại app có đủ: quản lý tài khoản, lớp học, phiên điểm danh QR/PIN, điểm danh thủ công, đơn xin nghỉ, thông báo,
thống kê, xuất Excel và trợ lý AI. Phần bảo mật (mã QR có chữ ký, gắn thiết bị, kiểm tra vị trí, mã hóa dữ liệu…)
em trình bày trong tài liệu `docs/bao-mat.md`."

---

## 3. Sự cố hay gặp và cách xử lý nhanh

| Sự cố | Xử lý |
|---|---|
| Nút "Mở điểm danh" bị mờ / báo chỉ được mở trong giờ học | Lịch lớp chưa có hôm nay và khung giờ đang diễn ra: admin sửa lịch AT18A (mục 1.2) rồi mở lại. Giờ hiện tại phải thuộc 4 khung của app |
| Bấm nút không thấy phản ứng | Màn hình còn đang tải: chờ 1–2 giây rồi bấm lại |
| Sinh viên điểm danh báo "Thiết bị đang chờ quản trị viên duyệt" | Admin vào Tổng quan → Duyệt thiết bị → Duyệt, rồi sinh viên điểm danh lại |
| Báo đã có phiên đang mở | Vào phiên đang hoạt động, chốt và đóng phiên cũ trước |
| Camera không quét được (emulator, ánh sáng) | Nhập mã PIN 6 ký tự đang hiện trên máy giảng viên |
| Điểm danh bị từ chối vì thiết bị không an toàn (emulator) | Thiếu cấu hình ở mục 1.1, hoặc dùng điện thoại thật |
| Điểm danh báo ngoài phạm vi lớp học | Hai máy phải ở gần nhau; nếu GPS trong phòng kém, ra gần cửa sổ |
| Điểm danh báo thời gian không khớp | Bật lại "giờ tự động" trên điện thoại sinh viên |
| App báo lỗi kết nối | Kiểm `docker compose ps`; điện thoại và máy chủ cùng Wi-Fi; IP máy chủ không đổi so với lúc sinh chứng chỉ |
| Thông báo chưa hiện | Mở màn thông báo để tải ngay (chạy nền 15 phút mới hỏi một lần) |
| AI báo chưa cấu hình | Bỏ qua bước 8 |
| Biểu đồ trống | Chưa có phiên cũ: nói rõ đây là lớp mới, hoặc chạy phần "tạo dữ liệu lịch sử" ở mục 1.2 |
