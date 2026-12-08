# Kstudy – Yêu cầu chức năng và bảng cơ chế bảo mật

> Môn An toàn bảo mật. File này gồm: (1) danh sách chức năng, (2) bảng 11 cơ chế bảo mật kèm mối đe dọa,
> cách làm, vị trí code, test minh chứng và trạng thái, (3) giới hạn đã biết.
> Đường dẫn backend viết tắt từ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`, test từ
> `backend/src/test/kotlin/vn/edu/actvn/kstudy/api/`, code app từ `app/src/main/java/vn/edu/actvn/kstudy/`, test app từ
> `app/src/test/java/vn/edu/actvn/kstudy/`. Cập nhật: 06/12/2026 (bước 14: phía app Android).

Ký hiệu trạng thái: **Xong** (có code và test), **Một phần**, **Chưa làm**.

## 1. Chức năng

| # | Chức năng | Mô tả | Backend | App Android |
|---|---|---|---|---|
| F1 | Quản lý tài khoản | Đăng ký, đăng nhập, quên mật khẩu, cập nhật thông tin cá nhân; vai trò Quản trị viên / Giảng viên / Sinh viên | Một phần: đăng nhập, đăng ký, đổi mật khẩu, `GET/PUT /api/me`, JWT + refresh token. Quên mật khẩu hiện là admin cấp mật khẩu tạm (bắt đổi lần đăng nhập đầu); chưa có OTP qua email | **Qua backend** (bước 15): đăng nhập, đổi mật khẩu, đăng xuất, hồ sơ `/api/me` (ngày sinh, địa chỉ mã hóa ở server) |
| F2 | Quản lý lớp học | Tạo lớp, thêm thành viên, quản lý danh sách sinh viên | Xong: `/api/classes`, `/api/admin/classes` (tạo/sửa/xóa mềm, lịch học), thêm/xóa thành viên | **Qua backend** (bước 15) |
| F3 | Tạo phiên điểm danh | Giảng viên mở phiên có thời hạn; QR động tự làm mới, mã PIN, hoặc GPS geofence | Xong: `POST /api/classes/{id}/sessions`, `GET /api/sessions/{id}/code`, tự đóng phiên | **Qua backend**: `ui/teacher/TeacherSessionStartFragment.kt`, `TeacherQrCodeFragment.kt` |
| F4 | Điểm danh nhanh | Quét QR hoặc nhập PIN; ghi thời gian và trạng thái (có mặt / đi muộn / vắng / có phép) | Xong: `POST /api/attendance/check-in`, `GET /api/attendance/me` | Quét/nhập mã **qua backend** (`ui/student/StudentScanFragment.kt`); lịch sử qua `/api/classes/{id}/attendance` |
| F5 | Đơn xin nghỉ | Gửi đơn, duyệt / từ chối, đính kèm minh chứng | Xong: module `leave/`, tệp minh chứng mã hóa | **Qua backend** (bước 15); bước 16: đính kèm tối đa 3 tệp JPEG/PNG/PDF ≤5 MB (kiểm theo nội dung), xem minh chứng qua tệp tạm bị xóa khi rời màn / khởi động / đăng xuất |
| F6 | Điều chỉnh điểm danh thủ công | Giảng viên sửa kết quả, lưu lịch sử thay đổi | Xong: `PUT /api/sessions/{id}/records/{studentId}` + audit | Màn phiên đang mở: **qua backend**, bắt nhập lý do; màn lịch sử phiên cũ cũng qua backend |
| F7 | Lịch sử và thống kê | Tra cứu lịch sử; tỷ lệ chuyên cần theo ngày / tuần / tháng / học phần; biểu đồ | Xong: `GET /api/classes/{id}/attendance` (sinh viên chỉ thấy bản ghi của mình), `GET /api/admin/stats` | Biểu đồ và điểm chuyên cần tính trên máy từ dữ liệu backend |
| F8 | Cảnh báo và thông báo | Nhắc lịch điểm danh, cảnh báo vắng quá số buổi (push notification) | Xong: bảng `notifications` (V8), server tự tạo khi mở/đóng phiên, gửi/duyệt đơn; `/api/notifications`; xóa sau 90 ngày | WorkManager hỏi 15 phút/lần (`NotificationPollWorker`); nhắc lịch cục bộ (AlarmManager) |
| F9 | Xuất báo cáo | Xuất danh sách điểm danh ra Excel | Dữ liệu từ `/api/classes/{id}/attendance` | `XlsxWriter` trên máy |
| F10 | Quản trị hệ thống | Quản lý người dùng, lớp, phân quyền, xem nhật ký hoạt động | Xong: `/api/admin/users`, `/api/admin/devices`, `/api/admin/audit-logs` (+ `/verify` kiểm chuỗi băm) | **Qua backend** (bước 15): người dùng (xóa = khóa tài khoản, mật khẩu tạm do server sinh), lớp, import ≤200 dòng/lô; bước 16: màn duyệt / thu hồi thiết bị |

## 2. Bảng cơ chế bảo mật

### S1. Băm mật khẩu bằng bcrypt kèm salt

- **Mối đe dọa:** lộ database thì lộ mật khẩu; tấn công từ điển / rainbow table.
- **Cách làm:** `BCryptPasswordEncoder` (salt ngẫu nhiên nằm sẵn trong chuỗi băm, cost 12). Chính sách mật khẩu tối thiểu trong `auth/PasswordPolicy.kt`. Bcrypt chạy ngoài transaction để không giữ connection. Tên đăng nhập không tồn tại vẫn chạy bcrypt giả để không lộ tài khoản qua thời gian phản hồi.
- **Code:** `config/SecurityConfig.kt`, `auth/AuthService.kt`, `auth/PasswordPolicy.kt`.
- **Test:** `auth/AuthSecurityTest.kt`, `auth/LoginUnknownUserAuditTest.kt`.
- **App:** đăng nhập và đổi mật khẩu gửi mật khẩu qua HTTPS đã ghim khóa (`data/repository/ApiAuthRepository.kt`), app không băm và không lưu mật khẩu. Đã xóa đường đăng nhập Firestore (có nhánh chấp nhận mật khẩu văn bản thuần).
- **Bước 15:** tạo tài khoản, đặt lại mật khẩu và import hàng loạt đều do server sinh mật khẩu tạm (bắt đổi khi đăng nhập); app không còn `jbcrypt`. Import bcrypt chạy trên executor riêng có trần luồng, mỗi lúc một lượt import (`IMPORT_BUSY`), 3 lần/phút/admin.
- **Bước 16:** mật khẩu tạm có hạn (`users.temp_password_expires_at`, mặc định 72 giờ). Hết hạn thì đăng nhập đúng mật khẩu nhận 401 `TEMP_PASSWORD_EXPIRED` (sai mật khẩu vẫn nhận phản hồi như cũ, không lộ trạng thái), refresh bị thu hồi, đổi mật khẩu bị chặn. Test: `auth/TempPasswordExpiryTest.kt`, `auth/TempPasswordExpiryRaceTest.kt`.
- **Trạng thái:** **Xong**.

### S2. HTTPS/TLS và SSL Pinning

- **Mối đe dọa:** nghe lén, sửa gói tin (MITM) trên Wi-Fi trường.
- **Cách làm:** Spring Boot tự chạy HTTPS (profile `tls`): TLS 1.2/1.3, suite ECDHE + AEAD, HSTS, không có cổng HTTP. Chứng chỉ do CA riêng ký (`scripts/gen-certs.sh`). `TlsFailFastListener` dừng server nếu thiếu cấu hình TLS. App: OkHttp `CertificatePinner` ghim SPKI SHA-256 của khóa server + một pin dự phòng (CA), `network_security_config.xml` cấm cleartext và chỉ tin CA riêng.
- **Code:** `config/TlsFailFastListener.kt`, `src/main/resources/application-tls.yml`; app: `data/remote/SecureHttp.kt` (chỉ tin CA riêng, `CertificatePinner`, TLS 1.2/1.3, không đi theo chuyển hướng), `data/remote/ApiConfig.kt` (chặn `http://`), `res/xml/network_security_config.xml` (cấm cleartext cho mọi kết nối, chỉ tin CA hệ thống, không tin CA người dùng tự cài; CA riêng và pin của backend chỉ nằm trong `SecureHttp`), `app/build.gradle.kts` (chép `ca.crt` vào `res/raw/kstudy_ca`, đọc pin từ `local.properties`). Thiếu CA hoặc pin thì app **từ chối kết nối** (không bao giờ quay về tin mọi chứng chỉ).
- **Test:** `tls/TlsServerTest.kt`, `tls/TlsFailFastListenerTest.kt`, `tls/TlsManagementExposureTest.kt`; app: `data/remote/SecureHttpTest.kt` (máy chủ HTTPS giả: đúng pin, pin CA dự phòng, sai pin thì không gửi request nào, chứng chỉ do CA kẻ tấn công ký, thiếu cấu hình, chặn `http://`).
- **Kiểm thử E2E trên emulator (sau bước 16):** OkHttp không tự gửi lại khi đứt kết nối (`retryOnConnectionFailure(false)`, tránh điểm danh/đổi mật khẩu trùng); chỉ GET được thử lại đúng một lần khi gặp kết nối keep-alive đã bị server đóng, không thử lại khi lỗi TLS/sai pin hay hết thời gian chờ. Pool bỏ kết nối rảnh sau 8 giây (< `keep-alive-timeout` 10 giây của Tomcat). Build từ chối `kstudy.apiBaseUrl` không kết thúc bằng `/api/`. Test: `data/remote/ApiClientExtrasTest.kt`. Đã chạy thật: đăng nhập qua TLS + pin, giáo viên mở phiên (màn QR chụp ra màn hình đen do FLAG_SECURE), sinh viên điểm danh bằng PIN thành công; lệch đồng hồ máy ~1 giờ bị từ chối `STALE_REQUEST` (có audit `CHECKIN_REJECTED`).
- **Trạng thái:** **Xong**.

### S3. Phân quyền RBAC và cô lập dữ liệu theo lớp

- **Mối đe dọa:** leo thang quyền, IDOR (đổi `classId`/`sessionId` để xem lớp người khác).
- **Cách làm:** mọi endpoint có `@PreAuthorize` theo vai trò (trừ 4 endpoint đăng nhập công khai). Mọi id từ client đi qua `AccessGuard`: không thuộc lớp thì trả **404** (không phải 403) để không lộ id tồn tại. Id người dùng lấy từ token (`AuthUser`), không nhận từ body. Đổi vai trò / vô hiệu hóa tài khoản thu hồi access token ngay (claim `tv` so với `users.token_version`).
- **Code:** `security/AccessGuard.kt`, `security/AuthUser.kt`, `security/TokenRevocationFilter.kt`.
- **Test:** `security/PreAuthorizeCoverageTest.kt` (quét mọi endpoint), `attendance/AttendanceSecurityTest.kt`, `leave/LeaveDataExposureTest.kt`, `auth/TokenRevocationTest.kt`.
- **Trạng thái:** **Xong**.
- **Bước 15:** lớp xóa mềm (`archived_at`) bị AccessGuard lọc ở mọi đường (404); `GET /api/classes/{id}/attendance` chỉ trả bản ghi của chính sinh viên; thông báo chỉ đọc/sửa/xóa được của mình, không có endpoint tạo. Test: `classroom/ClassManagementTest.kt`, `notification/NotificationTest.kt`.
- **Sau bước 16 – giờ học kiểm ở backend:** trước đây chỉ app tắt nút mở phiên ngoài giờ (client-side, app bị sửa là qua mặt được). Nay `SessionService.open` tự phân tích lịch lớp (`attendance/ClassSchedule.kt`, không regex, tối đa 100 ký tự) theo giờ `Asia/Ho_Chi_Minh` của máy chủ và kiểm `startDate`/`endDate`; ngoài giờ, ngoài thời hạn lớp hoặc lịch không hợp lệ → 409 `OUTSIDE_SCHEDULE`, áp dụng cả ADMIN, không có cờ tắt. Khung giờ thử nghiệm `04:00-05:30` đã gỡ khỏi app. Test: `attendance/ClassScheduleTest.kt`, `attendance/SessionScheduleEnforcementTest.kt`.

### S4. QR Code có chữ ký, hạn ngắn, dùng một lần

- **Mối đe dọa:** chụp QR gửi cho người vắng; phát lại (replay) mã cũ; tự chế mã.
- **Cách làm:** mã QR = `KS1.<sessionId>.<window>.<HMAC-SHA256(APP_QR_SECRET, sessionId|window)>`, `window = floor(now / 15s)`, server chấp nhận window hiện tại ± `grace-steps`. PIN 6 số tính từ cùng HMAC, đổi theo window. Dùng một lần: ràng buộc UNIQUE `(session_id, student_id)` và lượt trùng trả `409 ALREADY_CHECKED_IN`. Yêu cầu điểm danh còn mang `timestamp` (lệch quá 60 giây thì `STALE_REQUEST`) và chữ ký thiết bị (S5). Chống chia sẻ cho người vắng: mã sống ~15–30 giây, kèm bắt buộc GPS + thiết bị đã đăng ký.
- **Code:** `attendance/QrCodeService.kt`, `attendance/CheckInService.kt`.
- **Test:** `attendance/AttendanceSecurityTest.kt` (QR giả, QR hết hạn, replay, PIN sai).
- **App:** mã QR/PIN lấy từ server, tự gọi lại khi hết `validForSeconds` (`ui/teacher/TeacherQrCodeFragment.kt`); app không giữ bí mật QR (bản Firestore cũ sinh mã trên máy từ `secret` đọc được). Mã quét được gửi ngay, không hiện ra ô nhập. Định dạng mã kiểm trước khi gửi (`util/CheckInPayload.kt`).
- **Test app:** `util/CheckInPayloadTest.kt`.
- **Trạng thái:** **Xong**.

### S5. Chống điểm danh hộ: Device Binding, GPS / geofence, phát hiện giả lập vị trí

- **Mối đe dọa:** đưa tài khoản cho bạn điểm danh hộ trên máy khác; giả vị trí bằng app mock location.
- **Cách làm:**
  - Device binding: lần đầu app sinh cặp khóa EC P-256 trong Android Keystore (khóa riêng không rời máy), gửi khóa công khai lên `POST /api/devices`. Mỗi lần điểm danh app ký `KSTUDY-CHECKIN-V1\n<qr>\n<pin>\n<lat>\n<lng>\n<timestamp>` bằng SHA256withECDSA; server kiểm bằng khóa đã lưu. Máy đầu tiên tự `ACTIVE`; máy thay thế là `PENDING` tới khi admin duyệt (có audit).
  - Geofence: khoảng cách Haversine tới vị trí giảng viên lúc mở phiên; từ chối khi ngoài bán kính, `accuracy > 150 m` hoặc thiếu vị trí. Lỗi `OUT_OF_RANGE` không nêu số mét (chống tam giác hóa).
  - Mock location: app gửi cờ `mockLocation` (`Location.isMock`); server từ chối `MOCK_LOCATION`.
  - Một khóa chỉ gắn với một tài khoản (bước 14): khóa đang thuộc tài khoản khác thì `409 DEVICE_KEY_IN_USE` + audit `DEVICE_KEY_REJECTED`, chỉ mục duy nhất `uq_devices_key_in_use` (V7). Chặn việc đăng nhập tài khoản bạn trên máy mình rồi điểm danh hộ.
- **Code:** `device/DeviceKeys.kt`, `device/DeviceService.kt`, `attendance/CheckInService.kt`, `db/migration/V7__device_key_unique.sql`; app: `security/DeviceKeyManager.kt` (EC P-256 trong Keystore, StrongBox nếu có), `data/repository/CheckInRepository.kt` (đăng ký khóa, ký yêu cầu, gửi `mockLocation` từ `Location.isMock`, độ chính xác GPS), `data/location/DeviceLocation.kt`. App còn từ chối gửi khi phát hiện vị trí giả lập.
- **Test:** `attendance/AttendanceSecurityTest.kt` (chữ ký sai, thiết bị chưa duyệt, ngoài phạm vi, mock, khóa của tài khoản khác, đổi chủ máy); app: `util/CheckInPayloadTest.kt` (chuỗi ký trùng từng ký tự với server, kể cả khi máy dùng locale tiếng Việt).
- **Trạng thái:** **Xong**.
- **Bước 16:** admin duyệt / thu hồi thiết bị trên app (`ui/admin/AdminDevicesFragment.kt`), thấy tên và mã sinh viên của máy chờ duyệt (`AdminDeviceResponse`, không trả khóa công khai); duyệt máy mới tự thu hồi máy cũ (app hỏi xác nhận). Test: `device/AdminDeviceTest.kt`.

### S6. Phát hiện root, Developer Options và emulator

- **Mối đe dọa:** máy root/emulator dùng Frida, Xposed để sửa app, giả GPS, chạy nhiều tài khoản.
- **Cách làm:** app kiểm tra file `su`, `Build.TAGS` chứa `test-keys`, gói Magisk; dấu hiệu emulator trong `Build.FINGERPRINT`, `HARDWARE`, `PRODUCT`; `Settings.Global.DEVELOPMENT_SETTINGS_ENABLED` và `ADB_ENABLED`. Kết quả gửi kèm yêu cầu điểm danh; **server quyết định** (`IntegrityPolicy`: chặn `COMPROMISED_DEVICE`, ghi audit). Báo cáo cần ghi rõ: kiểm tra phía client chỉ là tín hiệu, người có Frida/Magisk vẫn sửa được; muốn chắc hơn thì dùng Play Integrity (đã chừa trường `integrityToken`).
- **Developer Options (bước 14):** app gửi `developerOptions`; server chỉ chặn khi bật `APP_REJECT_DEVELOPER_OPTIONS=true` (`403 DEVELOPER_OPTIONS`), mặc định không chặn vì nhiều sinh viên bật sẵn.
- **Code:** `attendance/IntegrityPolicy.kt`; app: `security/IntegrityRules.kt` (quy tắc thuần, kiểm được bằng unit test), `security/DeviceIntegrity.kt`, `<queries>` trong `AndroidManifest.xml` (thấy gói Magisk/SuperSU mà không xin `QUERY_ALL_PACKAGES`). Màn quét hiện cảnh báo trước khi gửi.
- **Test:** `attendance/IntegrityPolicyTest.kt`, `attendance/AttendanceSecurityTest.kt`; app: `security/IntegrityRulesTest.kt`.
- **Trạng thái:** **Xong**.

### S7. Rate limiting và khóa tạm khi sai mật khẩu nhiều lần

- **Mối đe dọa:** brute-force mật khẩu, dò PIN, làm nghẽn server.
- **Cách làm:** hai tầng: theo IP của socket (bỏ qua `X-Forwarded-For`) và theo người dùng (sau xác thực). Đăng nhập 10 lần/phút/IP và 10 lần/phút/tên đăng nhập; điểm danh 20 lần/phút/người. Sai mật khẩu 5 lần (`max-failed-logins`) thì khóa tài khoản 15 phút (audit `ACCOUNT_LOCKED`); đổi mật khẩu sai cũng tính vào bộ đếm. Vượt ngưỡng trả `429` + `Retry-After`. Thêm: giới hạn kích thước thân, thời gian đọc thân, số request đồng thời mỗi IP, bộ đếm 401 theo IP.
- **Code:** `common/RateLimitFilter.kt`, `common/UserRateLimitFilter.kt`, `auth/LoginRateLimiter.kt`, `common/ConcurrencyLimits.kt`, `auth/AuthService.kt`.
- **Test:** `auth/LoginLockLifecycleTest.kt`, `auth/LoginLockConcurrencyTest.kt`, `auth/LoginUsernameRateLimitTest.kt`, `common/RateLimitSpoofingTest.kt`, `common/RateLimitPathEvasionTest.kt`, `common/UnauthorizedRateLimitTest.kt`.
- **Trạng thái:** **Xong**.
- **Bước 15:** trợ lý AI 10 lần/phút + 100 lần/ngày mỗi tài khoản và trần đồng thời; import 3 lần/phút/admin. Test: `ai/AiRateLimitTest.kt`, `user/UserImportRateLimitTest.kt`.

### S8. Kiểm tra đầu vào và truy vấn tham số hóa (chống SQL Injection)

- **Mối đe dọa:** SQL injection, ký tự điều khiển / đảo chiều chữ, payload quá lớn.
- **Cách làm:** chỉ dùng Spring Data JPA, JPQL và native query có tham số `:name`; cấm nối chuỗi SQL. DTO có `@Valid`, `@Size`, `@Pattern`; `TextPatterns` chặn ký tự điều khiển, ký tự vô hình, ký tự đảo chiều. Tìm kiếm `LIKE` escape `% _ \`. Không trả entity ra ngoài, chỉ DTO. Database chạy bằng role ứng dụng ít quyền (V3).
- **Code:** `common/TextPatterns.kt`, các `dto/`, `user/UserRepository.kt`, `db/migration/V3__app_role_grants.sql`.
- **Test:** `common/SqlInjectionEndToEndTest.kt`, `common/TextPatternsTest.kt`, `user/UserSearchEscapeTest.kt`, `db/AppRolePrivilegesTest.kt`.
- **Trạng thái:** **Xong**.

### S9. Mã hóa dữ liệu nhạy cảm bằng AES-256-GCM

- **Mối đe dọa:** lộ bản sao database / backup thì lộ email, số điện thoại, tọa độ, lý do nghỉ.
- **Cách làm:** JPA `AttributeConverter` mã hóa khi ghi, giải mã khi đọc. AES-256-GCM, IV 12 byte ngẫu nhiên mỗi lần, tag 128 bit (sửa 1 bit thì giải mã báo lỗi). Khóa lấy từ biến môi trường, không nằm trong repo. Tệp minh chứng đơn nghỉ cũng mã hóa. Không log tọa độ thô.
- **Code:** `crypto/CryptoService.kt`, `crypto/Converters.kt`; dùng ở `user/User.kt`, `attendance/AttendanceEntities.kt`, `leave/LeaveEntities.kt`.
- **Bước 15:** ngày sinh (`date_of_birth_enc`) và địa chỉ (`address_enc`) của người dùng cũng mã hóa qua converter (V8); test đọc cột thô: `user/UserProfileStep15Test.kt`.
- **Test:** `crypto/CryptoServiceBytesTest.kt`.
- **Trạng thái:** **Xong** (chưa dùng AAD, xem mục 4).

### S10. Audit log các hành động nhạy cảm

- **Mối đe dọa:** giảng viên / admin sửa điểm danh hoặc duyệt đơn mà không để lại dấu vết; sửa log sau đó.
- **Cách làm:** `AuditService.log` cho sửa điểm danh, duyệt / từ chối đơn, đổi quyền, duyệt / thu hồi thiết bị, đăng nhập sai, khóa tài khoản, mọi lần điểm danh bị từ chối (`CHECKIN_REJECTED`). Log dạng chuỗi băm `hash(n) = SHA-256(hash(n-1) | nội dung dòng n)`; `GET /api/admin/audit-logs/verify` phát hiện dòng bị sửa / xóa.
- **Code:** `audit/AuditService.kt`, `audit/AuditController.kt`.
- **Bước 15:** thêm `CLASS_UPDATED`, `CLASS_ARCHIVED`, `CLASS_PENALTY_CHANGED`, `USER_UPDATED`, `USERS_IMPORTED` (chỉ ghi tên trường / số lượng, không ghi giá trị cá nhân hay mật khẩu tạm; không ghi khi không có gì đổi).
- **Test:** `audit/AuditIpTest.kt`, `leave/LeaveAccessAuditTest.kt`, `leave/LeaveAuditPrivacyTest.kt`, `classroom/ClassManagementTest.kt`, `user/UserImportTest.kt`.
- **Trạng thái:** **Xong**.

### S11. Làm rối mã bằng ProGuard/R8 và chặn chụp màn hình (FLAG_SECURE)

- **Mối đe dọa:** dịch ngược APK để tìm logic kiểm tra / khóa; chụp màn hình QR gửi cho người vắng; lộ hồ sơ qua ảnh chụp hoặc màn hình đa nhiệm.
- **Cách làm:** bật `isMinifyEnabled` + `isShrinkResources` cho bản release, keep rule tối thiểu. `WindowManager.LayoutParams.FLAG_SECURE` ở màn QR giảng viên, màn quét, hồ sơ cá nhân.
- **Code:** `app/build.gradle.kts` (`isMinifyEnabled`, `isShrinkResources`), `app/proguard-rules.pro` (`-repackageclasses`, bỏ `Log.v/d/i`, giấu tên tệp nguồn), `security/SecureScreen.kt`; FLAG_SECURE gắn ở `TeacherQrCodeFragment` (cả hộp thoại QR toàn màn hình), `StudentScanFragment`, `ProfileFragment`, `ManageStudentsFragment`, `ManageTeachersFragment`. Cờ bật suốt thời gian giao diện của màn còn tồn tại và chỉ gỡ khi rời sang màn khác (không gỡ ở `onPause`, vì ảnh màn hình đa nhiệm được chụp sau `onPause`).
- **Bước 15:** FLAG_SECURE thêm ở màn import sinh viên và hộp thoại mật khẩu tạm (`ui/common/TemporaryPasswordDialog.kt`: không cho bôi chọn, chỉ chép qua nút, đánh dấu clipboard nhạy cảm, xóa clipboard khi đóng / sau 60 giây). Thông báo trên thanh trạng thái để `VISIBILITY_PRIVATE` (màn khóa chỉ hiện nội dung chung).
- **Kiểm chứng:** `./gradlew :app:assembleRelease` chạy R8 thành công; `app/build/outputs/mapping/release/mapping.txt` cho thấy tên đã đổi (ví dụ `data.remote.ApiClient -> v7`, `security.DeviceKeyManager -> s30`).
- **Trạng thái:** **Xong**.

### Bổ sung bước 15: proxy trợ lý AI

- **Mối đe dọa:** khóa API Gemini nằm trong APK bị trích ra dùng chùa; prompt injection qua dữ liệu; lạm dụng làm proxy miễn phí.
- **Cách làm:** app gọi `POST /api/ai/chat`; khóa chỉ ở `backend/.env` (`APP_GEMINI_API_KEY`), gửi bằng header `x-goog-api-key`; model và địa chỉ lấy từ cấu hình (không từ client, không SSRF). System instruction cố định ở server theo vai trò; `context` đặt trong khối phân cách có nonce ngẫu nhiên. Giới hạn độ dài, hạn mức theo người dùng, trần đồng thời, timeout 20 s; không log nội dung hay khóa.
- **Code:** `ai/AiService.kt`, `ai/AiController.kt`; app: `data/ai/ApiAiService.kt`, `data/ai/AiLimits.kt` (giữ thân yêu cầu dưới 64 KB).
- **Test:** `ai/AiChatTest.kt`, `ai/AiDisabledTest.kt`, `ai/AiLimitsTest.kt`, `ai/AiRateLimitTest.kt`; app: `data/ai/ApiAiServiceTest.kt`, `util/AiLimitsTest.kt`.
- **Trạng thái:** **Xong** (giới hạn ở mục 4).

### Bổ sung phía app: lưu token và làm mới token

- Access token chỉ nằm trong bộ nhớ. Refresh token và hồ sơ người dùng mã hóa AES-256-GCM bằng khóa trong Android Keystore (`security/SecureTokenStore.kt`), loại khỏi sao lưu (`res/xml/backup_rules.xml`, `data_extraction_rules.xml`).
- `data/remote/ApiClient.kt`: không gửi `Authorization` tới login/refresh/logout; gặp 401 (kể cả `TOKEN_REVOKED`) thì làm mới một lần rồi thử lại; refresh và logout tuần tự qua một `Mutex`; 429 đọc `Retry-After`; thân JSON luôn có `Content-Length`.
- Đăng xuất xóa token trên máy ngay, thu hồi trên server chạy nền bằng refresh token cũ; refresh đang chạy lúc đăng xuất thì không ghi token mới và thu hồi luôn nó. "Thế hệ phiên" tăng mỗi lần đăng nhập/đăng xuất: request bắt đầu ở phiên cũ không bao giờ được gửi lại bằng token của tài khoản mới (máy dùng chung). Đổi mật khẩu chạy trong cùng `Mutex` với refresh. Đăng nhập lại khi chưa đăng xuất thì thu hồi refresh token cũ.
- Test: `data/remote/ApiClientTest.kt` (5 request cùng gặp 401 chỉ sinh **một** lần refresh; refresh hết hạn thì xóa token; đăng xuất giữa lúc refresh; đăng nhập tài khoản khác ngay sau đăng xuất; request của phiên cũ không dùng token phiên mới).

## 3. Cấu hình để chạy app với backend

1. Sinh chứng chỉ: `cd backend && ./scripts/gen-certs.sh <IP máy chạy server>` (dùng `10.0.2.2` nếu chạy trên emulator). Script in ra hai pin SPKI.
2. Thêm vào `local.properties` ở thư mục gốc (không commit):
   ```
   kstudy.apiBaseUrl=https://<IP>:8443/api/
   kstudy.apiPins=sha256/<pin server>,sha256/<pin CA>
   ```
   `kstudy.caCert` mặc định là `backend/certs/ca.crt`.
3. Build: `./gradlew :app:assembleDebug`. Thiếu CA hoặc pin thì app vẫn build nhưng mọi màn gọi API báo "chưa cấu hình" và không kết nối.
4. Emulator có dấu hiệu máy ảo nên server mặc định từ chối điểm danh (`COMPROMISED_DEVICE`). Demo trên emulator thì đặt `app.security.reject-compromised-device=false` cho backend, hoặc dùng máy thật.

## 4. Giới hạn đã biết (ghi vào báo cáo)

- Kiểm tra root / emulator / mock location phía app chỉ là tín hiệu; app bị sửa có thể báo sai. Server vẫn là nơi quyết định.
- Mã QR trong cửa sổ ~15–30 giây có thể bị chia sẻ cho người đứng gần; chặn bằng GPS + device binding, không chặn tuyệt đối.
- AES-GCM chưa dùng AAD gắn ciphertext với dòng / cột (test `@Disabled`): kẻ có quyền ghi DB có thể hoán đổi hai giá trị đã mã hóa.
- Hệ thống chỉ chạy demo trên máy cá nhân; chưa xử lý cạn kết nối ở pha đọc header (cần firewall nếu ra Internet).
- Bước 15: app đã gỡ hoàn toàn Firebase (Firestore, Firebase AI, App Check); mọi màn đi qua backend.
- Trợ lý AI: `context` do app gửi nên người dùng có thể dùng proxy hỏi chuyện khác (kể cả giả lượt trả lời trong `history`) trong hạn mức 10/phút, 100/ngày; dữ liệu trong `context` chỉ là dữ liệu người đó vốn được xem, nhưng từ bước 16 họ tên/mã sinh viên trong `context` được thay bằng bí danh `SV01`… trên máy (xem dòng dưới).
- Mật khẩu tạm hết hạn sau 72 giờ (bước 16, `APP_TEMP_PASSWORD_TTL`); trong thời hạn đó ai có mật khẩu tạm và đăng nhập trước vẫn đặt được mật khẩu. App chỉ ghi file Excel tài khoản khi bấm Chia sẻ (`cacheDir/credentials/`) và xóa khi đóng / khởi động / đăng xuất.
- Bí danh sinh viên trong trợ lý AI (bước 16) chỉ thay được ở mức cố gắng với câu người dùng tự gõ (biệt danh, gõ sai vẫn lọt); tên giảng viên và tên lớp vẫn gửi sang Gemini.
- V9 đưa mã sinh viên về chữ hoa; dữ liệu cũ trùng khi bỏ hoa/thường bị đặt NULL (giá trị cũ lưu ở bảng `student_code_conflicts` để admin nhập lại).
- App bị sửa (Frida, bản build lại) có thể sinh khóa mới cho mỗi tài khoản để lách quy tắc "một khóa một tài khoản"; cần Key Attestation / Play Integrity để chặn.
- Danh sách phát hiện review và trạng thái từng mục: `.claude/TIEN-DO.md`.
