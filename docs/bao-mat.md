# Tài liệu bảo mật – Hệ thống điểm danh Kstudy

> Môn An toàn bảo mật. Tài liệu mô tả các mối đe dọa với hệ thống điểm danh Kstudy và 11 cơ chế bảo mật đã triển khai.
> Với mỗi cơ chế có: mối đe dọa, cách thiết kế, vị trí trong mã nguồn, cách kiểm chứng và giới hạn còn lại.
> Bảng chi tiết để tra cứu kỹ thuật (đầy đủ tên test) nằm ở [security-matrix.md](security-matrix.md); hợp đồng API ở [api-contract.md](api-contract.md).

Quy ước đường dẫn: mã backend tính từ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`, test backend từ
`backend/src/test/kotlin/vn/edu/actvn/kstudy/api/`, mã app từ `app/src/main/java/vn/edu/actvn/kstudy/`.

---

## 1. Tổng quan hệ thống

Kstudy là hệ thống điểm danh cho trường học gồm ba vai trò: **Quản trị viên**, **Giảng viên**, **Sinh viên**.

```
 ┌────────────────────┐   HTTPS (TLS 1.2/1.3)    ┌──────────────────────────┐        ┌──────────────┐
 │  App Android       │  + SSL Pinning           │  Backend Spring Boot     │  JDBC  │  PostgreSQL  │
 │  (Kotlin)          │ ───────────────────────▶ │  (Kotlin, cổng 8443)     │ ─────▶ │  (dữ liệu    │
 │  - Keystore        │  JWT access token        │  - RBAC + AccessGuard    │        │  nhạy cảm đã │
 │  - Ký yêu cầu      │  chữ ký thiết bị ECDSA   │  - Rate limit, audit     │        │  mã hóa)     │
 │  - FLAG_SECURE, R8 │                          │  - AES-256-GCM           │        └──────────────┘
 └────────────────────┘                          │  - Proxy Gemini (AI)     │ ─────▶  Gemini API
                                                 └──────────────────────────┘
```

**Ranh giới tin cậy:**

- **App là vùng không tin cậy.** Người dùng có thể sửa app, chạy trên máy root hoặc giả lập, giả GPS. Vì vậy **mọi quyết định bảo mật nằm ở backend**. Kiểm tra trên app chỉ để báo sớm cho người dùng.
- **Mạng là vùng không tin cậy.** Wi-Fi trường có thể bị nghe lén hoặc chen giữa (MITM).
- **Backend và database là vùng tin cậy.** Dù vậy vẫn phòng trường hợp lộ bản sao database: mật khẩu được băm, dữ liệu cá nhân được mã hóa, audit log có chuỗi băm.

### 1.1. Tài sản cần bảo vệ

| Tài sản | Vì sao quan trọng |
|---|---|
| Kết quả điểm danh | Ảnh hưởng điểm chuyên cần và quyền dự thi; là mục tiêu gian lận chính |
| Tài khoản và mật khẩu | Chiếm tài khoản giảng viên là sửa được điểm danh cả lớp |
| Dữ liệu cá nhân: email, số điện thoại, ngày sinh, địa chỉ, vị trí GPS | Dữ liệu cá nhân theo quy định bảo vệ dữ liệu |
| Đơn xin nghỉ và tệp minh chứng (giấy khám bệnh…) | Có thể chứa thông tin sức khỏe |
| Bí mật hệ thống: khóa JWT, khóa AES, bí mật QR, khóa Gemini | Lộ thì vô hiệu hóa các cơ chế còn lại |
| Nhật ký hoạt động | Bằng chứng khi có tranh chấp về điểm danh |

### 1.2. Tác nhân đe dọa

| Tác nhân | Khả năng | Mục tiêu |
|---|---|---|
| Sinh viên gian lận | Có tài khoản hợp lệ, biết dùng app giả GPS, có thể nhờ bạn | Điểm danh khi vắng mặt, điểm danh hộ |
| Người trong cùng mạng Wi-Fi | Nghe lén, giả mạo điểm truy cập, chen giữa kết nối | Đánh cắp mật khẩu/token, sửa gói tin |
| Kẻ tấn công từ xa | Gửi yêu cầu tùy ý tới API, dò mật khẩu | Chiếm tài khoản, truy cập dữ liệu lớp khác, làm sập dịch vụ |
| Người dịch ngược APK | Giải nén, dịch ngược, hook bằng Frida | Tìm bí mật trong app, bỏ qua kiểm tra phía client |
| Người dùng có quyền nhưng lạm quyền | Giảng viên/quản trị viên | Sửa điểm danh không để lại dấu vết |
| Người lấy được bản sao database | Đọc trực tiếp các bảng | Lấy mật khẩu, dữ liệu cá nhân |

---

## 2. Bảng tóm tắt 11 cơ chế

| # | Cơ chế | Chống lại | Nơi thực hiện |
|---|---|---|---|
| 1 | Băm mật khẩu bcrypt kèm salt | Lộ database thì lộ mật khẩu; rainbow table | Backend |
| 2 | HTTPS/TLS + SSL Pinning | Nghe lén, MITM, chứng chỉ giả | Backend + App |
| 3 | RBAC và cô lập dữ liệu theo lớp | Leo thang quyền, IDOR | Backend |
| 4 | QR có chữ ký, hạn ngắn, dùng một lần | Replay, tự chế mã, gửi mã cho người vắng | Backend + App |
| 5 | Device Binding + GPS/geofence + phát hiện giả lập vị trí | Điểm danh hộ, giả vị trí | Backend + App |
| 6 | Phát hiện root, Developer Options, emulator | Môi trường bị can thiệp | App gửi tín hiệu, Backend quyết định |
| 7 | Rate limiting + khóa tạm tài khoản | Brute-force, dò PIN, làm nghẽn server | Backend |
| 8 | Kiểm tra đầu vào + truy vấn tham số hóa | SQL Injection, dữ liệu độc hại | Backend |
| 9 | Mã hóa dữ liệu nhạy cảm AES-256-GCM | Lộ bản sao database/backup | Backend |
| 10 | Audit log có chuỗi băm | Lạm quyền không để dấu vết, sửa log | Backend |
| 11 | ProGuard/R8 + FLAG_SECURE | Dịch ngược APK, chụp màn hình QR/hồ sơ | App |

---

## 3. Chi tiết từng cơ chế

### 3.1. Băm mật khẩu bằng bcrypt kèm salt

**Mối đe dọa.** Nếu database bị lộ mà mật khẩu lưu dạng văn bản thuần hoặc băm nhanh (MD5, SHA-1), kẻ tấn công lấy được mật khẩu ngay hoặc dò ra bằng bảng tra sẵn (rainbow table). Người dùng hay dùng lại mật khẩu, nên thiệt hại lan sang dịch vụ khác.

**Thiết kế.**

- Dùng `BCryptPasswordEncoder` với **cost 12** (khoảng 2^12 vòng lặp). Mỗi mật khẩu có **salt ngẫu nhiên riêng**, lưu ngay trong chuỗi băm (`$2a$12$<salt><hash>`). Hai người cùng mật khẩu vẫn có hai chuỗi băm khác nhau, nên rainbow table vô dụng.
- Chính sách mật khẩu (`PasswordPolicy`): tối thiểu 8 ký tự, có cả chữ và số, không chứa tên đăng nhập, tối đa 72 byte (bcrypt bỏ qua phần sau 72 byte).
- **Chống dò tài khoản qua thời gian phản hồi:** tên đăng nhập không tồn tại vẫn chạy bcrypt với một chuỗi băm giả. Thời gian phản hồi như nhau, kẻ tấn công không phân biệt được "sai tên" với "sai mật khẩu".
- Mật khẩu tạm (khi admin tạo tài khoản, đặt lại mật khẩu, import danh sách) **do server sinh ngẫu nhiên**, bắt đổi ở lần đăng nhập đầu và **hết hạn sau 72 giờ**.
- App không băm và không lưu mật khẩu; mật khẩu chỉ đi qua kênh HTTPS đã ghim khóa (mục 3.2).

**Mã nguồn.** `config/SecurityConfig.kt`, `auth/AuthService.kt`, `auth/PasswordPolicy.kt`.

**Kiểm chứng.** `auth/AuthSecurityTest.kt`, `auth/LoginUnknownUserAuditTest.kt`, `auth/TempPasswordExpiryTest.kt`. Có thể mở bảng `users` để thấy cột `password_hash` chỉ chứa chuỗi `$2a$12$…`.

---

### 3.2. Mã hóa đường truyền bằng HTTPS/TLS kết hợp SSL Pinning

**Mối đe dọa.** Trên Wi-Fi trường, kẻ tấn công có thể dựng điểm truy cập giả hoặc ARP spoofing để đọc, sửa gói tin. Nếu chỉ dùng HTTPS thông thường, kẻ tấn công cài được một CA giả lên máy nạn nhân, hoặc một CA bị xâm phạm cấp chứng chỉ giả, vẫn giải mã được lưu lượng.

**Thiết kế phía server.**

- Spring Boot tự chạy HTTPS trên cổng 8443, **không mở cổng HTTP** nào.
- Chỉ cho **TLS 1.3 và TLS 1.2**; bộ mã chỉ gồm ECDHE (forward secrecy) và AEAD (AES-GCM, ChaCha20-Poly1305). Có header HSTS.
- Chứng chỉ server do **CA riêng** của dự án ký (`backend/scripts/gen-certs.sh`).
- Thiếu chứng chỉ hoặc khóa thì server **dừng ngay** (`TlsFailFastListener`), không bao giờ lặng lẽ chạy HTTP.

**Thiết kế phía app.**

- OkHttp chỉ tin **CA riêng** của dự án, không tin CA hệ thống hay CA người dùng tự cài.
- **Certificate Pinning:** `CertificatePinner` ghim mã băm SHA-256 của khóa công khai (SPKI) của server, cùng một pin dự phòng là khóa của CA. Chứng chỉ không khớp pin thì kết nối bị hủy **trước khi gửi bất kỳ dữ liệu nào**.
- `network_security_config.xml` cấm cleartext (HTTP) cho mọi kết nối; `ApiConfig` từ chối mọi địa chỉ `http://`.
- Thiếu CA hoặc pin thì app **từ chối kết nối**, không bao giờ quay về chế độ tin mọi chứng chỉ.
- Không tự gửi lại yêu cầu khi đứt kết nối (`retryOnConnectionFailure(false)`), để tránh điểm danh hoặc đổi mật khẩu bị gửi trùng. Chỉ yêu cầu GET được thử lại đúng một lần khi gặp kết nối cũ đã bị server đóng.

**Mã nguồn.** Backend: `config/TlsFailFastListener.kt`, `resources/application-tls.yml`. App: `data/remote/SecureHttp.kt`, `data/remote/ApiConfig.kt`, `res/xml/network_security_config.xml`.

**Kiểm chứng.**

- Backend: `tls/TlsServerTest.kt` (chỉ nhận TLS 1.2/1.3, từ chối bộ mã yếu), `tls/TlsFailFastListenerTest.kt`.
- App: `data/remote/SecureHttpTest.kt` dựng máy chủ HTTPS giả và kiểm các ca: đúng pin, pin CA dự phòng, **sai pin thì không có request nào tới server**, chứng chỉ do CA của kẻ tấn công ký bị từ chối, chặn `http://`.
- Chạy thật trên emulator: đăng nhập qua TLS + pin thành công.

---

### 3.3. Phân quyền truy cập API theo vai trò (RBAC) và cô lập dữ liệu theo lớp

**Mối đe dọa.**

- **Leo thang quyền:** sinh viên gọi API của giảng viên/quản trị viên.
- **IDOR** (Insecure Direct Object Reference): đổi `classId`, `sessionId` trong URL để xem hoặc sửa dữ liệu lớp khác.
- Gửi `userId` của người khác trong body để thao tác thay họ.

**Thiết kế.** Ba lớp kiểm tra chồng lên nhau:

1. **Xác thực:** JWT access token sống 15 phút, refresh token 14 ngày (server chỉ lưu bản băm SHA-256 của refresh token).
2. **Phân quyền theo vai trò:** **mọi endpoint** có `@PreAuthorize` (ví dụ `hasRole('TEACHER')`). Chỉ 4 endpoint đăng nhập/làm mới token là công khai. Một test tự động quét toàn bộ controller và báo lỗi nếu có endpoint thiếu `@PreAuthorize`.
3. **Cô lập dữ liệu (`AccessGuard`):** mọi `classId`/`sessionId` từ client đều được kiểm "người này có thuộc lớp này không". Nếu không thuộc, server trả **404 Not Found chứ không phải 403**, để kẻ tấn công không biết id đó có tồn tại hay không.

Các nguyên tắc đi kèm:

- **Id người dùng hiện tại luôn lấy từ token** (`AuthUser`), không bao giờ nhận từ body.
- **Thu hồi quyền tức thì:** mỗi người dùng có `token_version`. Đổi mật khẩu, đổi vai trò hoặc khóa tài khoản làm tăng số này, nên access token cũ bị từ chối ngay, không phải chờ hết 15 phút.
- Sinh viên chỉ xem được bản ghi điểm danh của chính mình; thông báo chỉ đọc/xóa được của mình.
- **Quy tắc nghiệp vụ kiểm ở server:** chỉ mở được phiên điểm danh **trong giờ học của lớp**, tính theo đồng hồ server và múi giờ Việt Nam. Ngoài giờ trả `409 OUTSIDE_SCHEDULE`, áp dụng cả với quản trị viên. App cũng tắt nút mở phiên ngoài giờ, nhưng đó chỉ là giao diện: app bị sửa vẫn bị server chặn.

**Mã nguồn.** `security/AccessGuard.kt`, `security/AuthUser.kt`, `security/TokenRevocationFilter.kt`, `attendance/ClassSchedule.kt`.

**Kiểm chứng.** `security/PreAuthorizeCoverageTest.kt` (quét mọi endpoint), `attendance/AttendanceSecurityTest.kt` (sinh viên gọi API giảng viên, giảng viên truy cập lớp người khác → 404), `leave/LeaveDataExposureTest.kt`, `auth/TokenRevocationTest.kt`, `attendance/SessionScheduleEnforcementTest.kt`.

---

### 3.4. QR Code điểm danh có chữ ký, thời hạn ngắn, dùng một lần

**Mối đe dọa.**

- Sinh viên có mặt chụp mã QR gửi qua Zalo cho bạn ở nhà.
- **Replay attack:** dùng lại mã cũ, hoặc bắt gói tin điểm danh hợp lệ rồi gửi lại.
- Tự tạo mã QR giả cho một phiên.

**Thiết kế.**

- **Chữ ký:** nội dung mã QR là
  ```
  KS1.<sessionId>.<window>.<HMAC-SHA256(APP_QR_SECRET, sessionId|window)>
  ```
  `APP_QR_SECRET` chỉ nằm trên server. Không có bí mật này thì không tạo được mã hợp lệ.
- **Hạn ngắn:** `window = floor(thời_gian / 15 giây)`. Mã tự đổi mỗi 15 giây; server chỉ chấp nhận window hiện tại và **1 window liền trước** để bù độ trễ quét. Một mã sống tối đa khoảng 30 giây.
- **Mã PIN 6 số** cho trường hợp không quét được. PIN được tính từ cùng HMAC nên cũng đổi mỗi 15 giây.
- **Dùng một lần:** database có ràng buộc `UNIQUE(session_id, student_id)`. Lần điểm danh thứ hai bị từ chối `409 ALREADY_CHECKED_IN`, kể cả khi hai yêu cầu đến cùng lúc.
- **Chống phát lại gói tin:** yêu cầu điểm danh mang `timestamp` và **được ký bằng khóa thiết bị** (mục 3.5). Lệch quá 60 giây so với đồng hồ server thì bị từ chối `STALE_REQUEST`.
- **Bí mật không nằm trong app:** app chỉ hiển thị mã do server cấp (`GET /api/sessions/{id}/code`) và tự lấy mã mới khi hết hạn.

Mã vẫn có thể được chuyển cho người đứng gần trong khoảng 30 giây. Lỗ hổng này được bịt bằng **geofence và device binding**: người ở nhà nhận được mã cũng không qua được kiểm tra vị trí và thiết bị.

**Mã nguồn.** Backend: `attendance/QrCodeService.kt`, `attendance/CheckInService.kt`. App: `ui/teacher/TeacherQrCodeFragment.kt`, `util/CheckInPayload.kt`.

**Kiểm chứng.** `attendance/AttendanceSecurityTest.kt`: QR giả, QR hết hạn, phát lại mã, PIN sai, điểm danh trùng. Chạy thật: lệch đồng hồ điện thoại khoảng 1 giờ thì bị từ chối `STALE_REQUEST` và có dòng audit.

---

### 3.5. Chống gian lận điểm danh hộ: Device Binding, GPS/geofence, phát hiện giả lập vị trí

**Mối đe dọa.**

- Đưa tên đăng nhập và mật khẩu cho bạn để bạn điểm danh hộ trên máy của bạn ấy.
- Một người cầm nhiều tài khoản trên cùng một máy.
- Dùng app "Fake GPS" để báo đang ở lớp.

**Thiết kế – Device Binding (ràng buộc thiết bị).**

1. Lần đầu dùng, app sinh cặp khóa **EC P-256 trong Android Keystore**, dùng StrongBox nếu máy có. **Khóa riêng không bao giờ rời khỏi phần cứng.**
2. App gửi khóa công khai lên `POST /api/devices`. Máy đầu tiên của tài khoản được kích hoạt ngay; **máy thay thế ở trạng thái chờ** đến khi quản trị viên duyệt.
3. Mỗi lần điểm danh, app ký chuỗi
   ```
   KSTUDY-CHECKIN-V1\n<qr>\n<pin>\n<lat>\n<lng>\n<timestamp>
   ```
   bằng `SHA256withECDSA`. Server xác minh bằng khóa công khai đã lưu.
4. **Một khóa chỉ gắn với một tài khoản:** khóa đang thuộc tài khoản khác thì bị từ chối `409 DEVICE_KEY_IN_USE` và ghi audit. Đăng nhập tài khoản của bạn trên máy mình để điểm danh hộ vì thế không được.

Kết quả là có mật khẩu của bạn cũng không đủ: còn cần chính chiếc điện thoại đã đăng ký.

**Thiết kế – Geofence.**

- Khi mở phiên, giảng viên có thể bật kiểm tra vị trí; vị trí của giảng viên và bán kính cho phép được lưu (đã mã hóa).
- Server tính khoảng cách bằng công thức Haversine. Bị từ chối khi: ngoài bán kính, sai số GPS trên 150 m, hoặc thiếu vị trí.
- Lỗi `OUT_OF_RANGE` **không nêu khoảng cách**. Nếu có số mét, kẻ gian có thể thử từ nhiều chỗ rồi tam giác hóa ra vị trí lớp học.

**Thiết kế – Phát hiện giả lập vị trí.** App đọc cờ `Location.isMock` của Android và gửi kèm yêu cầu; server từ chối `MOCK_LOCATION`. App cũng tự chặn trước khi gửi.

**Thứ tự kiểm tra một lượt điểm danh ở server.** Sai bước nào thì từ chối ngay và ghi audit `CHECKIN_REJECTED`:

1. Thiết bị đã đăng ký và đang hoạt động; chữ ký hợp lệ.
2. `timestamp` không lệch quá 60 giây (chống phát lại).
3. Thiết bị không bị đánh dấu root/emulator (mục 3.6).
4. Mã QR/PIN đúng chữ ký, còn hạn; phiên còn mở.
5. Sinh viên thuộc lớp của phiên.
6. Vị trí: không phải vị trí giả, đủ chính xác, trong bán kính.
7. Chưa điểm danh phiên này.

**Mã nguồn.** Backend: `device/DeviceService.kt`, `device/DeviceKeys.kt`, `attendance/CheckInService.kt`. App: `security/DeviceKeyManager.kt`, `data/repository/CheckInRepository.kt`, `data/location/DeviceLocation.kt`.

**Kiểm chứng.** `attendance/AttendanceSecurityTest.kt`: chữ ký sai, thiết bị chưa duyệt, ngoài phạm vi, vị trí giả, khóa của tài khoản khác. `device/AdminDeviceTest.kt`: duyệt/thu hồi thiết bị. App: `util/CheckInPayloadTest.kt` kiểm chuỗi được ký khớp từng ký tự với server.

---

### 3.6. Phát hiện root, Developer Options và emulator

**Mối đe dọa.** Trên máy đã root hoặc máy ảo, kẻ gian dễ dàng dùng Frida/Xposed để sửa hành vi app, giả GPS ở mức hệ thống, hoặc chạy nhiều bản app với nhiều tài khoản.

**Thiết kế.**

- App kiểm tra:
  - **Root:** tệp `su`, `Build.TAGS` chứa `test-keys`, gói Magisk/SuperSU đã cài.
  - **Emulator:** dấu hiệu máy ảo trong `Build.FINGERPRINT`, `HARDWARE`, `PRODUCT`.
  - **Developer Options / ADB:** `Settings.Global.DEVELOPMENT_SETTINGS_ENABLED`, `ADB_ENABLED`.
- Kết quả được **gửi kèm yêu cầu điểm danh** và **server quyết định** (`IntegrityPolicy`): máy root/emulator bị từ chối `COMPROMISED_DEVICE` và ghi audit.
- Developer Options chỉ bị chặn khi bật cấu hình `APP_REJECT_DEVELOPER_OPTIONS=true`. Mặc định không chặn, vì nhiều sinh viên bật sẵn tùy chọn này mà không có ý gian lận.
- App hiện cảnh báo trên màn quét trước khi gửi.

**Giới hạn.** Kiểm tra phía client chỉ là **tín hiệu**: người thành thạo Frida/Magisk có thể ẩn root hoặc sửa kết quả gửi lên. Hướng chắc chắn hơn là dùng **Play Integrity API** (đã chừa sẵn trường `integrityToken` trong yêu cầu).

**Mã nguồn.** Backend: `attendance/IntegrityPolicy.kt`. App: `security/IntegrityRules.kt`, `security/DeviceIntegrity.kt`.

**Kiểm chứng.** `attendance/IntegrityPolicyTest.kt`, `attendance/DeveloperOptionsPolicyTest.kt`; app: `security/IntegrityRulesTest.kt`.

---

### 3.7. Rate limiting và khóa tạm thời khi sai mật khẩu nhiều lần

**Mối đe dọa.** Brute-force mật khẩu, dò mã PIN 6 số, gửi ồ ạt yêu cầu làm nghẽn server (DoS).

**Thiết kế.** Hai tầng giới hạn, vượt ngưỡng trả `429 Too Many Requests` kèm header `Retry-After`:

| Giới hạn | Ngưỡng |
|---|---|
| Đăng nhập theo địa chỉ IP | 10 lần/phút |
| Đăng nhập theo tên đăng nhập | 10 lần/phút |
| Điểm danh theo người dùng | 20 lần/phút |
| Trợ lý AI theo người dùng | 10 lần/phút, 100 lần/ngày |
| Import danh sách theo quản trị viên | 3 lần/phút |

- **Khóa tài khoản:** sai mật khẩu **5 lần** thì khóa **15 phút** và ghi audit `ACCOUNT_LOCKED`. Nhập sai mật khẩu cũ khi đổi mật khẩu cũng tính vào bộ đếm.
- IP được lấy từ kết nối TCP thật; header `X-Forwarded-For` bị bỏ qua, nên không giả IP được để lách giới hạn.
- Chống DoS bổ sung: giới hạn kích thước thân yêu cầu (64 KB), thời gian đọc thân, số kết nối đồng thời mỗi IP, và bộ đếm lỗi 401 theo IP.

**Mã nguồn.** `common/RateLimitFilter.kt`, `common/UserRateLimitFilter.kt`, `auth/LoginRateLimiter.kt`, `common/ConcurrencyLimits.kt`.

**Kiểm chứng.** `auth/LoginLockLifecycleTest.kt`, `auth/LoginLockConcurrencyTest.kt` (nhiều lượt sai đồng thời vẫn khóa đúng), `common/RateLimitSpoofingTest.kt` (giả `X-Forwarded-For` không lách được), `common/RateLimitPathEvasionTest.kt` (mã hóa phần trăm, gạch chéo đôi, dấu chấm, `../` trong đường dẫn không lách được).

---

### 3.8. Kiểm tra và làm sạch dữ liệu đầu vào, truy vấn tham số hóa (chống SQL Injection)

**Mối đe dọa.** SQL Injection qua ô tìm kiếm, tên đăng nhập, lý do xin nghỉ…; ký tự điều khiển hoặc ký tự đảo chiều văn bản (Unicode bidi) dùng để giả mạo nội dung hiển thị; dữ liệu quá lớn.

**Thiết kế.**

- **Chỉ dùng Spring Data JPA, JPQL và native query có tham số** (`:name`). Cấm nối chuỗi tạo câu SQL.
- Mọi DTO đầu vào có `@Valid` kèm `@Size`, `@Pattern`, `@NotBlank`… `TextPatterns` chặn ký tự điều khiển, ký tự vô hình và ký tự đảo chiều.
- Tìm kiếm `LIKE` escape các ký tự đặc biệt `%`, `_`, `\`.
- **Không trả entity ra ngoài**, chỉ trả DTO, tránh lộ trường nhạy cảm như `password_hash`.
- **Nguyên tắc đặc quyền tối thiểu ở database:** ứng dụng kết nối bằng role riêng chỉ có quyền đọc/ghi dữ liệu, không có quyền sửa cấu trúc bảng. Migration chạy bằng role khác. Kể cả có lỗi injection, kẻ tấn công cũng không `DROP TABLE` được.
- Tệp đính kèm đơn nghỉ được kiểm loại theo **nội dung thật** (magic bytes), không tin phần đuôi tên tệp; tối đa 3 tệp, mỗi tệp tối đa 5 MB.

**Mã nguồn.** `common/TextPatterns.kt`, các thư mục `dto/`, `user/UserRepository.kt`, `db/migration/V3__app_role_grants.sql`.

**Kiểm chứng.** `common/SqlInjectionEndToEndTest.kt` (gửi payload injection vào các endpoint), `common/TextPatternsTest.kt`, `user/UserSearchEscapeTest.kt`, `db/AppRolePrivilegesTest.kt` (role ứng dụng không có quyền DDL).

---

### 3.9. Mã hóa dữ liệu nhạy cảm bằng AES-256-GCM

**Mối đe dọa.** Bản sao database hoặc file backup bị lộ thì lộ email, số điện thoại, ngày sinh, địa chỉ, tọa độ GPS, lý do nghỉ và tệp minh chứng.

**Thiết kế.**

- Mã hóa ở tầng ứng dụng bằng JPA `AttributeConverter`: tự mã hóa khi ghi, giải mã khi đọc. Code nghiệp vụ không phải nhớ gọi hàm mã hóa.
- **AES-256-GCM**:
  - Khóa 256 bit.
  - **IV 12 byte ngẫu nhiên** cho mỗi lần mã hóa, nên cùng một giá trị cho ra hai bản mã khác nhau.
  - **Tag xác thực 128 bit**: sửa dù chỉ 1 bit trong bản mã thì giải mã báo lỗi (toàn vẹn dữ liệu).
- Các trường được mã hóa: email, số điện thoại, ngày sinh, địa chỉ, tọa độ điểm danh và vị trí lớp, lý do xin nghỉ, nội dung tệp minh chứng.
- Email còn có thêm cột **HMAC** để tra cứu trùng mà không phải giải mã cả bảng.
- **Khóa nằm trong biến môi trường** (`backend/.env`, không commit), không nằm trong mã nguồn hay database.
- Log không bao giờ ghi tọa độ thô, mật khẩu hay token.

**Phía app:** refresh token và hồ sơ người dùng lưu trên máy được mã hóa AES-256-GCM bằng khóa trong **Android Keystore**, và loại khỏi sao lưu tự động. Access token chỉ nằm trong bộ nhớ.

**Mã nguồn.** Backend: `crypto/CryptoService.kt`, `crypto/Converters.kt`. App: `security/SecureTokenStore.kt`.

**Kiểm chứng.** `crypto/CryptoServiceBytesTest.kt` (giải mã đúng, sửa 1 bit thì báo lỗi), `user/UserProfileStep15Test.kt` (đọc cột thô trong database thấy bản mã, không thấy dữ liệu gốc).

---

### 3.10. Ghi audit log các hành động nhạy cảm

**Mối đe dọa.** Giảng viên hoặc quản trị viên sửa điểm danh, duyệt đơn mà không để lại dấu vết; hoặc sửa, xóa log sau đó để che giấu.

**Thiết kế.**

- `AuditService` ghi lại:
  - sửa điểm danh thủ công (bắt buộc nhập lý do), duyệt/từ chối đơn nghỉ;
  - đổi quyền, khóa tài khoản, đặt lại mật khẩu;
  - duyệt/thu hồi thiết bị;
  - đăng nhập sai, khóa tài khoản tự động;
  - **mọi lần điểm danh bị từ chối** (`CHECKIN_REJECTED` kèm mã lý do);
  - mở/đóng phiên, sửa lớp, import người dùng.
- Mỗi dòng ghi: ai, làm gì, trên đối tượng nào, lúc nào, từ IP nào. **Không ghi** mật khẩu, token hay tọa độ.
- **Chuỗi băm chống sửa:** `hash(n) = SHA-256(hash(n-1) | nội dung dòng n)`. Sửa hoặc xóa một dòng làm gãy chuỗi từ dòng đó trở đi. Endpoint `GET /api/admin/audit-logs/verify` duyệt lại toàn chuỗi và chỉ ra dòng bị can thiệp.
- **Chỉ ghi thêm ở mức database:** role ứng dụng chỉ có quyền `SELECT` và `INSERT` trên bảng `audit_logs`, không có `UPDATE`/`DELETE`/`TRUNCATE` và không tắt được trigger. Kể cả khi ứng dụng bị chiếm quyền, kẻ tấn công cũng không xóa được dấu vết qua kết nối của ứng dụng.
- Quản trị viên xem nhật ký trên app (`/api/admin/audit-logs`).

**Mã nguồn.** `audit/AuditService.kt`, `audit/AuditController.kt`.

**Kiểm chứng.** `audit/AuditIpTest.kt`, `leave/LeaveAccessAuditTest.kt`, `leave/LeaveAuditPrivacyTest.kt` (log không chứa dữ liệu cá nhân), `db/AppRolePrivilegesTest.kt` (role ứng dụng không sửa/xóa được `audit_logs`).

---

### 3.11. Làm rối mã nguồn bằng ProGuard/R8, chặn chụp màn hình bằng FLAG_SECURE

**Mối đe dọa.**

- Dịch ngược APK (jadx, apktool) để đọc logic kiểm tra, tìm bí mật hoặc sửa app.
- Chụp màn hình mã QR gửi cho người vắng.
- Lộ hồ sơ cá nhân, mật khẩu tạm qua ảnh chụp màn hình hoặc ảnh xem trước trong màn hình đa nhiệm.

**Thiết kế – R8.**

- Bản release bật `isMinifyEnabled` và `isShrinkResources`: đổi tên lớp/hàm thành tên ngắn vô nghĩa, gộp lớp vào một gói (`-repackageclasses`), xóa mã không dùng.
- Bỏ các lệnh `Log.v/d/i` khỏi bản release, giấu tên tệp nguồn.
- Quan trọng hơn: **app không chứa bí mật nào** (bí mật QR, khóa Gemini đều ở server). Làm rối mã chỉ làm việc dịch ngược tốn công hơn, không phải tuyến phòng thủ chính.

**Thiết kế – FLAG_SECURE.**

- Bật `WindowManager.LayoutParams.FLAG_SECURE` ở: màn QR của giảng viên (cả hộp thoại QR toàn màn hình), màn quét của sinh viên, hồ sơ cá nhân, quản lý sinh viên/giảng viên, import danh sách và hộp thoại mật khẩu tạm.
- Cờ bật suốt thời gian màn hình tồn tại, không gỡ ở `onPause`, vì ảnh xem trước đa nhiệm được chụp sau `onPause`.
- Hộp thoại mật khẩu tạm: không cho bôi chọn, chỉ chép qua nút, đánh dấu clipboard là nhạy cảm, tự xóa clipboard khi đóng hoặc sau 60 giây.
- Thông báo trên màn khóa chỉ hiện nội dung chung (`VISIBILITY_PRIVATE`).

**Mã nguồn.** `app/build.gradle.kts`, `app/proguard-rules.pro`, `security/SecureScreen.kt`.

**Kiểm chứng.**

- `./gradlew :app:assembleRelease` chạy R8 thành công. Tệp `app/build/outputs/mapping/release/mapping.txt` cho thấy tên đã bị đổi, ví dụ `data.remote.ApiClient -> v7`.
- Chạy thật: chụp màn hình QR trên emulator cho ra **ảnh đen**.

---

## 4. Các biện pháp bổ sung

**Proxy trợ lý AI (Gemini).**

- **Khóa API chỉ nằm trên server** (`APP_GEMINI_API_KEY`), không nằm trong APK. App gọi `POST /api/ai/chat` và server gọi Gemini thay.
- Model và địa chỉ Gemini lấy từ cấu hình server, client không chọn được (chống SSRF).
- System instruction cố định theo vai trò; dữ liệu ngữ cảnh đặt trong khối phân cách có nonce ngẫu nhiên để giảm prompt injection.
- Có hạn mức theo người dùng, trần số yêu cầu đồng thời và timeout 20 giây.
- Họ tên và mã sinh viên được thay bằng bí danh (`SV01`, `SV02`…) trước khi gửi sang Gemini.

**Quản lý phiên trên app.**

- Gặp lỗi 401 thì app làm mới token đúng một lần, kể cả khi nhiều yêu cầu cùng gặp 401.
- Đăng xuất xóa token trên máy ngay và thu hồi refresh token trên server.
- Yêu cầu bắt đầu ở phiên đăng nhập cũ không bao giờ được gửi lại bằng token của tài khoản mới (trường hợp máy dùng chung).

**Quản lý bí mật.** Mọi bí mật nằm trong `backend/.env` (không commit), sinh bằng `backend/scripts/gen-secrets.sh`:

- khóa JWT, khóa AES, khóa HMAC, bí mật QR;
- mật khẩu database: tách role chủ sở hữu và role ứng dụng;
- mật khẩu tài khoản mẫu.

Docker Compose chỉ chuyển vào container những biến được liệt kê tường minh. Không ai bật được chế độ debug hay tắt TLS chỉ bằng cách thêm một dòng vào `.env`.

---

## 5. Kịch bản trình diễn

| Cơ chế | Cách trình diễn | Kết quả mong đợi |
|---|---|---|
| bcrypt | Truy vấn `SELECT username, password_hash FROM users` | Chỉ thấy chuỗi `$2a$12$…`; hai tài khoản cùng mật khẩu có chuỗi băm khác nhau |
| TLS + Pinning | Đặt proxy Burp/mitmproxy làm MITM giữa app và server | App từ chối kết nối, không gửi được yêu cầu nào |
| RBAC/IDOR | Đăng nhập sinh viên, gọi API giảng viên; giảng viên gọi `classId` của lớp khác | `403`; `404` |
| Giờ học | Gọi API mở phiên ngoài giờ học của lớp (dù app bị sửa) | `409 OUTSIDE_SCHEDULE` |
| QR hạn ngắn | Chụp mã QR, chờ hơn 30 giây rồi dùng | `INVALID_QR` |
| Replay | Chỉnh đồng hồ điện thoại lệch 1 giờ rồi điểm danh | `STALE_REQUEST`, có dòng audit |
| Dùng một lần | Điểm danh hai lần cùng phiên | `409 ALREADY_CHECKED_IN` |
| Device Binding | Đăng nhập tài khoản sinh viên A trên máy đã đăng ký cho B | `409 DEVICE_KEY_IN_USE` |
| Geofence | Điểm danh từ xa lớp học | `OUT_OF_RANGE`, không nêu khoảng cách |
| Mock location | Bật app giả lập vị trí rồi điểm danh | `MOCK_LOCATION` |
| Root/emulator | Điểm danh trên emulator (cấu hình mặc định) | `COMPROMISED_DEVICE` |
| Brute-force | Nhập sai mật khẩu 5 lần | Tài khoản bị khóa 15 phút; vượt 10 lần/phút thì nhận `429` |
| SQL Injection | Nhập `' OR 1=1 --` vào ô tìm kiếm/đăng nhập | Bị coi là chuỗi thường, không lộ dữ liệu |
| AES-GCM | Truy vấn trực tiếp cột email, địa chỉ trong database | Chỉ thấy bản mã |
| Audit + chuỗi băm | Sửa tay một dòng `audit_logs` rồi gọi `/api/admin/audit-logs/verify` | Báo chuỗi bị gãy tại dòng đã sửa |
| FLAG_SECURE | Chụp màn hình màn QR / hồ sơ | Ảnh đen hoặc hệ thống báo không cho chụp |
| R8 | Mở APK release bằng jadx | Tên lớp/hàm bị đổi, khó đọc |

Lưu ý khi demo trên emulator: server mặc định chặn điểm danh từ máy ảo (`COMPROMISED_DEVICE`). Muốn demo luồng điểm danh thành công trên emulator, đặt `app.security.reject-compromised-device=false` hoặc dùng điện thoại thật. Mở phiên chỉ được trong khung giờ học của lớp.

---

## 6. Giới hạn đã biết và hướng phát triển

| Giới hạn | Ảnh hưởng | Hướng khắc phục |
|---|---|---|
| Phát hiện root/emulator/mock location ở phía client có thể bị vượt qua bằng Frida/Magisk | Kẻ gian thành thạo có thể giả tín hiệu "máy sạch" | Dùng Play Integrity API (đã chừa trường `integrityToken`) |
| App bị sửa có thể sinh khóa thiết bị mới cho mỗi tài khoản | Lách quy tắc "một khóa một tài khoản" | Android Key Attestation để chứng minh khóa sinh trong phần cứng của app chính chủ |
| Mã QR còn hiệu lực khoảng 15–30 giây | Có thể chuyển cho người đứng gần | Đã giảm thiểu bằng geofence + device binding; có thể rút ngắn window |
| AES-GCM chưa dùng AAD gắn bản mã với dòng/cột | Người có quyền ghi database có thể hoán đổi hai giá trị đã mã hóa | Thêm AAD = tên bảng + cột + id dòng |
| Chưa có quên mật khẩu qua OTP email | Người dùng phải nhờ quản trị viên cấp mật khẩu tạm | Thêm OTP có hạn và rate limit |
| Hệ thống mới chạy demo trên máy cá nhân | Chưa xử lý DoS ở tầng mạng | Đặt sau firewall/WAF khi triển khai thật |
| Trợ lý AI chỉ thay tên sinh viên ở mức cố gắng | Biệt danh, tên gõ sai vẫn có thể lọt sang Gemini | Không gửi câu hỏi tự do kèm dữ liệu định danh |
