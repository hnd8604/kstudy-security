# Kịch bản kiểm thử thủ công – Kstudy

> Dùng để tự kiểm tra các chức năng của app Android + backend trước khi demo/nộp bài.
> Mỗi ca có mã (TC-…), các bước, kết quả mong đợi và ô **KQ** để ghi `Đạt` / `Lỗi` (kèm ghi chú).
> Chạy theo thứ tự (ca sau dùng dữ liệu của ca trước). Chỉ gồm kiểm thử chức năng; kiểm thử bảo mật làm riêng sau.

---

## 0. Chuẩn bị

### 0.1. Backend

```bash
cd backend
./scripts/gen-secrets.sh                  # lần đầu: tạo .env, in mật khẩu mẫu
# trong .env: APP_SEED_ENABLED=true  (tạo admin, gv01, gv02, sv01–sv03, lớp AT18A)
./scripts/gen-certs.sh <IP>               # 10.0.2.2 nếu dùng emulator; IP LAN nếu dùng máy thật. Ghi lại 2 pin
docker compose up -d --build
docker compose ps                         # api: healthy
curl --cacert certs/ca.crt https://localhost:8443/api/me   # 401 là đúng
```

- Muốn test trợ lý AI: đặt `APP_GEMINI_API_KEY` trong `backend/.env` rồi `docker compose up -d`.
- **Emulator**: server mặc định chặn điểm danh từ máy ảo (`COMPROMISED_DEVICE`). Muốn test luồng điểm danh **thành công** trên emulator,
  thêm `APP_SECURITY_REJECTCOMPROMISEDDEVICE: "false"` vào `environment:` của service `api` (tạo `docker-compose.override.yml`,
  không commit), rồi `docker compose up -d`.

### 0.2. App

`local.properties` (không commit):
```
kstudy.apiBaseUrl=https://<IP>:8443/api/
kstudy.apiPins=sha256/<pin server>,sha256/<pin CA>
```
Build và cài: `./gradlew :app:installDebug` (hoặc `assembleDebug` rồi cài APK).

### 0.3. Thiết bị và tài khoản

| Vai trò | Tài khoản | Thiết bị đề xuất |
|---|---|---|
| Quản trị | `admin` | Máy 1 (hoặc dùng curl) |
| Giảng viên | `gv01` (dạy lớp AT18A), `gv02` | Máy 1 |
| Sinh viên | `sv01`, `sv02`, `sv03` (thuộc AT18A) | Máy 2 (máy thật nếu có), Máy 3 cho ca device binding |

Mật khẩu mẫu = `APP_SEED_PASSWORD` trong `backend/.env`.

### 0.4. Lưu ý giờ học (quan trọng)

Server **chỉ cho mở phiên trong giờ học của lớp** (giờ Việt Nam, đồng hồ máy chủ). Trước phần C, admin sửa lịch lớp AT18A cho
có **hôm nay** và một khung giờ **đang diễn ra** (app có 4 khung: 07:30-09:00, 09:30-11:00, 13:30-15:30, 15:30-17:00).
Ngoài 4 khung này app luôn tắt nút "Mở điểm danh" (app kiểm theo đồng hồ điện thoại). Muốn test ngoài giờ thì đặt lịch bằng API
(Phụ lục 1) rồi mở phiên bằng API; các bước còn lại (màn QR, điểm danh, chốt phiên) vẫn làm trên app.

---

## A. Kiểm thử chức năng

### A1. Đăng nhập và tài khoản (mọi vai trò)

| Mã | Bước | Mong đợi | KQ |
|---|---|---|---|
| TC-AUTH-01 | Đăng nhập `admin` đúng mật khẩu | Vào màn admin (Tổng quan / Giáo viên / Học sinh / Lớp học / Cá nhân) | |
| TC-AUTH-02 | Đăng xuất, đăng nhập `gv01` | Vào màn giảng viên (Tổng quan / Lớp học / Trợ lý AI / Cá nhân) | |
| TC-AUTH-03 | Đăng xuất, đăng nhập `sv01` | Vào màn sinh viên (Tổng quan / Lớp học / Quét QR / Trợ lý AI / Cá nhân) | |
| TC-AUTH-04 | Nhập sai mật khẩu 1 lần | Báo sai thông tin đăng nhập, không nói rõ sai tên hay sai mật khẩu | |
| TC-AUTH-05 | Tắt app (vuốt khỏi đa nhiệm), mở lại | Vẫn đăng nhập (refresh token lưu mã hóa), không phải nhập lại | |
| TC-AUTH-06 | Cá nhân → Đổi mật khẩu: nhập mật khẩu mới yếu (vd `123`) | Bị từ chối, nêu lý do | |
| TC-AUTH-07 | Đổi mật khẩu đúng quy tắc, đăng xuất, đăng nhập bằng mật khẩu mới | Đăng nhập được; mật khẩu cũ không còn dùng được | |
| TC-AUTH-08 | Cá nhân → sửa Họ tên, Email, SĐT, Giới tính, Ngày sinh, Địa chỉ → Cập nhật hồ sơ; thoát ra vào lại | Dữ liệu được giữ | |
| TC-AUTH-09 | Hồ sơ: nhập Ngày sinh trong tương lai / email sai định dạng | Bị từ chối, báo lỗi tại trường | |

### A2. Quản trị viên (`admin`)

| Mã | Bước | Mong đợi | KQ |
|---|---|---|---|
| TC-ADM-01 | Tab Tổng quan | Thấy số giáo viên, học sinh, lớp; danh sách phiên đang diễn ra; tỷ lệ đi học | |
| TC-ADM-02 | Giáo viên → Thêm: nhập `gv03`, họ tên, email | Tạo xong, hiện hộp thoại **mật khẩu tạm**, có nút chép | |
| TC-ADM-03 | Đăng nhập `gv03` bằng mật khẩu tạm | Bắt đổi mật khẩu trước khi dùng app | |
| TC-ADM-04 | Admin sửa thông tin `gv03` (họ tên, SĐT) | Lưu thành công, danh sách cập nhật | |
| TC-ADM-05 | Admin "xóa" `gv03` | Tài khoản bị khóa (vẫn hiện trong danh sách là đã khóa); `gv03` không đăng nhập được nữa | |
| TC-ADM-06 | Học sinh → Thêm `sv04` với mã `at180104` (chữ thường) | Tạo xong; mã lưu thành `AT180104` | |
| TC-ADM-07 | Thêm học sinh khác với mã `AT180104` | Báo trùng mã sinh viên | |
| TC-ADM-08 | Học sinh → Nhập từ file → Tải file mẫu, điền 3 dòng, Chọn file, chọn lớp AT18A, nhập | 3 tài khoản tạo xong; tên đăng nhập = mã SV viết thường; hiện mật khẩu tạm; có nút chia sẻ Excel tài khoản | |
| TC-ADM-09 | Nhập lại cùng file đó | Báo xung đột các dòng trùng, không tạo thêm | |
| TC-ADM-10 | Ô tìm kiếm học sinh: tìm theo tên, theo MSSV | Lọc đúng | |
| TC-ADM-11 | Lớp học → Thêm lớp: tên, năm học, phòng, giảng viên `gv02`, lịch (ngày + khung giờ), ngày bắt đầu/kết thúc | Tạo xong, hiện trong danh sách | |
| TC-ADM-12 | Tạo lớp với ngày kết thúc trước ngày bắt đầu | Bị từ chối | |
| TC-ADM-13 | Mở lớp vừa tạo → Danh sách lớp → Thêm học sinh vào lớp (`sv01`, `sv02`); xóa `sv02` khỏi lớp | Danh sách đúng | |
| TC-ADM-14 | Sửa lớp AT18A: đặt lịch có hôm nay + khung giờ hiện tại (mục 0.4) | Lưu thành công | |
| TC-ADM-15 | Đặt lại mật khẩu cho `sv03` | Hiện mật khẩu tạm mới; `sv03` đăng nhập bằng mật khẩu tạm và được yêu cầu đổi mật khẩu | |
| TC-ADM-16 | Xóa lớp vừa tạo ở TC-ADM-11 (không có phiên mở) | Lớp biến khỏi mọi danh sách (admin, giảng viên, sinh viên) | |
| TC-ADM-17 | (Sau TC-SV-18) Tổng quan → Duyệt thiết bị | Thấy máy chờ duyệt kèm tên + mã SV; duyệt → hỏi xác nhận vì đã có máy đang dùng; máy cũ bị thu hồi | |

### A3. Giảng viên (`gv01`) – phiên điểm danh

| Mã | Bước | Mong đợi | KQ |
|---|---|---|---|
| TC-GV-01 | Tab Tổng quan | Số lớp đang dạy, tổng số học sinh, lớp học sắp tới | |
| TC-GV-02 | Xem thời khóa biểu: chuyển Ngày / Tuần / Tháng, bấm Hôm nay | Lớp AT18A hiện đúng ngày, khung giờ | |
| TC-GV-03 | Lớp học → AT18A → Danh sách lớp | Thấy `sv01`–`sv03` (và các SV import ở TC-ADM-08) | |
| TC-GV-04 | Mở điểm danh (QR/mã) → chọn "Tính đi muộn nếu quét sau 1 phút" → Mở phiên → cho phép vị trí | Phiên mở; hiện QR + mã PIN 6 ký tự (chữ + số); "Đã điểm danh: 0 / N" | |
| TC-GV-05 | Quan sát QR/PIN khoảng 30 giây | Mã tự đổi theo chu kỳ ~15 giây | |
| TC-GV-06 | Phóng to mã QR | QR hiện toàn màn hình, vẫn tự đổi mã | |
| TC-GV-07 | Bấm Mở điểm danh lần nữa khi phiên đang mở | Báo đã có phiên mở (không tạo phiên thứ hai) | |
| TC-GV-08 | (Sau TC-SV-03..05) xem số đã điểm danh | Số tăng đúng, trạng thái từng SV đúng (có mặt / đi muộn) | |
| TC-GV-09 | Danh sách điểm danh thủ công: đổi `sv03` sang Có phép, nhập lý do | Lưu được; bắt buộc nhập lý do | |
| TC-GV-10 | Chốt danh sách & đóng phiên → bấm **Hủy** ở hộp thoại, rồi bấm lại → **Đóng phiên** | Hộp thoại báo số SV chưa điểm danh; Hủy thì phiên vẫn mở; Đóng phiên thì SV chưa điểm danh thành Vắng và nhận thông báo vắng | |
| TC-GV-11 | Lịch sử điểm danh → mở phiên vừa đóng → sửa trạng thái 1 SV | Sửa được, có nhập lý do; dữ liệu cập nhật | |

### A4. Sinh viên – điểm danh (`sv01`, `sv02` trên máy 2)

| Mã | Bước | Mong đợi | KQ |
|---|---|---|---|
| TC-SV-01 | Đăng nhập `sv01` lần đầu trên máy | Máy được đăng ký (khóa thiết bị), thiết bị đầu tiên tự được duyệt | |
| TC-SV-02 | Chuông thông báo sau khi GV mở phiên (TC-GV-04) | Có thông báo "mở phiên điểm danh" (có thể chờ tối đa 15 phút hoặc mở màn thông báo để tải ngay) | |
| TC-SV-03 | Quét QR → Mở camera quét → quét QR trên máy giảng viên (trong 1 phút đầu) | "Điểm danh thành công", trạng thái **Có mặt** | |
| TC-SV-04 | Đăng xuất, đăng nhập `sv02` trên **máy khác** (máy 3), nhập mã PIN 6 ký tự đang hiện → Xác nhận điểm danh, sau mốc đi muộn | Thành công, trạng thái **Đi muộn** | |
| TC-SV-05 | `sv01` điểm danh lần nữa cùng phiên | Báo đã điểm danh rồi | |
| TC-SV-06 | Nhập PIN sai (vd `000000`) | Báo mã không hợp lệ, không ghi nhận | |
| TC-SV-07 | Nhập chuỗi linh tinh vào ô mã (vd `abc`) hoặc để trống | App báo sai định dạng, không bị lỗi | |

### A5. Sinh viên – lớp học, đơn nghỉ, thống kê

| Mã | Bước | Mong đợi | KQ |
|---|---|---|---|
| TC-SV-10 | Tổng quan | Điểm chuyên cần, tỷ lệ điểm danh TB, lớp sắp tới | |
| TC-SV-11 | Lớp học → AT18A | Thông tin chuyên cần (có mặt/vắng), lịch sử điểm danh **chỉ của mình** | |
| TC-SV-12 | Xin nghỉ phép → chọn ngày (trong 60 ngày tới), lý do, đính kèm 1 ảnh PNG + 1 PDF → gửi | Đơn tạo ở trạng thái Chờ duyệt | |
| TC-SV-13 | Gửi thêm đơn cho **cùng ngày** | Báo đã có đơn chờ duyệt | |
| TC-SV-14 | Đính kèm 4 tệp / tệp > 5 MB / tệp không phải ảnh hoặc PDF | Bị chặn, báo lý do | |
| TC-SV-15 | `sv03` (vắng ở TC-GV-10) gửi đơn cho **ngày** của buổi đó | Đơn tạo, chờ duyệt | |
| TC-SV-16 | Gửi đơn ngày quá 60 ngày tới | Bị từ chối (ngày không hợp lệ) | |
| TC-SV-17 | Xem thời khóa biểu | Đúng lịch lớp | |
| TC-SV-18 | Đăng nhập `sv01` trên một máy mới (máy 3), điểm danh | Báo "Thiết bị đang chờ quản trị viên duyệt"; sau khi admin duyệt (TC-ADM-17) điểm danh được | |

### A6. Giảng viên – đơn nghỉ, thống kê, báo cáo

| Mã | Bước | Mong đợi | KQ |
|---|---|---|---|
| TC-GV-20 | Thông báo: có đơn xin nghỉ mới | Có thông báo kèm tên lớp | |
| TC-GV-21 | AT18A → Đơn xin nghỉ phép → mở đơn của TC-SV-12 → xem minh chứng | Mở được ảnh/PDF | |
| TC-GV-22 | Duyệt đơn TC-SV-15 | Đơn Đã duyệt; SV nhận thông báo. Điểm danh **không** tự đổi (app gửi đơn theo ngày): GV vào Lịch sử điểm danh đổi buổi đó sang Có phép | |
| TC-GV-23 | Từ chối đơn TC-SV-12 **không** nhập ghi chú | Bị bắt nhập ghi chú | |
| TC-GV-24 | Từ chối có ghi chú | Đơn Bị từ chối; SV nhận thông báo; SV gửi lại đơn cùng ngày được | |
| TC-GV-25 | Duyệt lại đơn đã xử lý (nếu app cho bấm) | Báo đơn đã được xử lý | |
| TC-GV-26 | Thống kê & báo cáo | Biểu đồ tỷ lệ đi học theo buổi, điểm cả lớp, "Học sinh cần lưu ý" (vắng > 20% → nguy cơ cấm thi) | |
| TC-GV-27 | Sửa mức trừ điểm (vd 1.5) | Điểm chuyên cần tính lại; nhập > 10 bị từ chối | |
| TC-GV-28 | Xuất báo cáo Excel → chia sẻ/mở file | File .xlsx mở được, đúng danh sách và trạng thái | |
| TC-GV-29 | `gv02` đăng nhập | **Không** thấy lớp AT18A (không dạy lớp đó) | |

### A7. Thông báo, trợ lý AI

| Mã | Bước | Mong đợi | KQ |
|---|---|---|---|
| TC-NT-01 | Mở màn thông báo | Danh sách mới nhất trước, có số chưa đọc trên chuông | |
| TC-NT-02 | Đánh dấu đã đọc tất cả; xóa 1 thông báo; xóa tất cả | Đúng như thao tác, số chưa đọc về 0 | |
| TC-AI-01 | (Cần `APP_GEMINI_API_KEY`) SV: Trợ lý AI → "Tôi vắng mấy buổi?" | Trả lời tiếng Việt, dựa trên dữ liệu của mình | |
| TC-AI-02 | GV: Thống kê → Phân tích bằng AI | Có nhận xét về lớp; tên SV hiển thị đúng (app đổi lại từ bí danh SV01…) | |
| TC-AI-03 | Không đặt khóa Gemini, hỏi AI | Báo trợ lý AI chưa được cấu hình, app không treo | |

---

## Phụ lục 1 – Đặt lịch lớp theo giờ hiện tại bằng API

```bash
cd backend
API=https://localhost:8443/api
ADM=$(curl -s --cacert certs/ca.crt -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<mật khẩu admin>"}' $API/auth/login | jq -r .accessToken)
# Ví dụ hôm nay Thứ 2, đang 20:15 → lịch "Thứ 2 (20:00-22:00)". teacherId của gv01 lấy từ GET $API/admin/users
curl --cacert certs/ca.crt -X PUT -H "Authorization: Bearer $ADM" -H 'Content-Type: application/json' \
  -d '{"name":"AT18A - An toàn ứng dụng di động","academicYear":"2026-2027","room":"TA1-301","teacherId":2,
       "schedule":"Thứ 2 (20:00-22:00)","startDate":"2026-09-07","endDate":"2027-01-15"}' \
  $API/admin/classes/1
```
Mở phiên bằng API (khi app đang tắt nút vì ngoài 4 khung giờ), đăng nhập bằng `gv01` thay cho `admin` ở lệnh lấy token:
```bash
curl --cacert certs/ca.crt -X POST -H "Authorization: Bearer $GV" -H 'Content-Type: application/json' \
  -d '{"durationMinutes":30,"lateAfterMinutes":5,"requireLocation":false}' $API/classes/1/sessions
```
Sau đó giảng viên vào lớp → **Vào phiên điểm danh (QR/thủ công)** → **Phiên đang mở – xem mã QR**.

Test xong trả lịch về `Thứ 2, Thứ 5 (07:30-09:00)`.

## Phụ lục 2 – Ghi lỗi

| Mã ca | Mô tả lỗi | Bước tái hiện | Ảnh/log | Mức độ |
|---|---|---|---|---|
| | | | | |

Log backend: `docker compose logs -f api`. Log app: `adb logcat | grep -i kstudy`.
