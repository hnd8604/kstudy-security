# Yêu cầu giao cho agent backend-dev – Bước 4: sửa lỗi lần 2 (sau review lại của security-auditor)

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md`. Hiện trạng: `cd backend && ./gradlew cleanTest test` → 127 test, 123 đạt, 0 trượt, 4 skipped (L2 + 3 test `@Disabled("PHÁT HIỆN: ...")`). Toàn bộ `backend/` chưa commit. Mọi đường dẫn code dưới đây tính từ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`.

## Phải sửa

**R1 (High) – Điểm danh bị từ chối cần 2 connection cùng lúc → cạn pool, treo toàn API, mất audit.** `attendance/CheckInService.kt:38` (`@Transactional checkIn`) gọi `audit.logIndependently` (REQUIRES_NEW, `audit/AuditService.kt:42-51`) ở dòng ~83 trong khi transaction ngoài vẫn giữ connection. Đã kiểm chứng: chạy `AttendanceSecurityTest` với `SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=1` → 8/13 trượt "Connection is not available (total=1, active=1)". Sửa: không lồng transaction – lớp/hàm bọc KHÔNG `@Transactional` gọi phần nghiệp vụ `@Transactional`, bắt `ApiException` rồi mới ghi audit CHECKIN_REJECTED sau khi transaction ngoài đã trả connection (hoặc `TransactionTemplate`). Rà toàn bộ code tìm các chỗ khác gọi `logIndependently` / REQUIRES_NEW bên trong transaction đang mở và sửa tương tự. Test: lớp test với `@TestPropertySource(properties = ["spring.datasource.hikari.maximum-pool-size=1", "spring.datasource.hikari.connection-timeout=3000"])` (hoặc context riêng) chạy các lượt check-in bị từ chối (tuần tự và vài lượt đồng thời) → không 500, audit CHECKIN_REJECTED vẫn ghi; xác nhận test đỏ trước khi sửa.

**R2 (Medium) – Né rate limit bằng đường dẫn mã hóa %.** `common/RateLimitFilter.kt:52-57,74` phân loại theo `request.requestURI` (thô); Spring khớp trên đường dẫn đã giải mã (`/api/%61uth/login` ≡ `/api/auth/login`). Sửa: phân loại theo đường dẫn đã giải mã + chuẩn hóa (`UrlPathHelper.defaultInstance.getLookupPathForRequest(request)` hoặc `servletPath`), VÀ trả 400 cho mọi `/api/**` có ký tự `%` trong phần path (API không cần) – chọn cách nhất quán, đơn giản. Test: `/api/%61uth/login`, `/api/attendance/check-%69n`, đường dẫn tải tệp có `%61` đều bị tính đúng giới hạn (429) hoặc bị 400; thêm `//`, `/./`, `;jsessionid=` nếu liên quan.

**R3 (Medium, làm phần rẻ) – OOM khi nhiều lượt tải tệp đồng thời.** Chưa làm mã hóa dạng stream lần này. Làm: `Semaphore` (cấu hình `app.storage.max-concurrent-downloads`, mặc định 4) quanh `storage.load` trong `leave/LeaveRequestService.download`, hết chỗ thì trả 429 `RATE_LIMITED` (hoặc 503) ngay, không xếp hàng; nginx `limit_conn` theo IP ở location tải tệp và location upload; `Dockerfile` thêm `-XX:+ExitOnOutOfMemoryError`; compose thêm `restart: unless-stopped` + healthcheck cho api (và restart cho nginx, db). Giảm số bản sao trong `AttachmentStorage.load` nếu làm được mà không đổi định dạng tệp trên đĩa. Test: nhiều lượt tải đồng thời vượt semaphore → một phần bị 429, không lỗi 500, semaphore được nhả cả khi lỗi (tệp mất/giải mã lỗi).

**R4 (Medium) – Khóa tài khoản bị lách bằng đăng nhập sai đồng thời.** `auth/AuthService.kt:50-66` đọc-sửa-ghi `failedAttempts` không khóa. Sửa: tăng nguyên tử (`UPDATE users SET failed_attempts = failed_attempts + 1 ... RETURNING` qua query có tham số / `@Modifying`) hoặc `PESSIMISTIC_WRITE` khi đọc user để kiểm mật khẩu; đặt khóa tài khoản khi đạt ngưỡng trong cùng thao tác nguyên tử. Lưu ý không tạo lại vấn đề R1 (audit LOGIN_FAILED không được xin connection thứ hai khi transaction đang giữ một). Test: 10 lượt sai đồng thời (barrier) → tài khoản bị khóa, `failed_attempts` ≥ ngưỡng; xác nhận đỏ trước khi sửa. Lưu ý giới hạn username 10/phút của LoginRateLimiter có thể chặn trước – cấu hình test cho phù hợp.

**R5 (Medium) – Danh sách đơn của lớp trả lý do nghỉ/tên tệp mà không audit.** `leave/LeaveRequestService.kt:160-167` (`listForClass`). Sửa: ghi audit `LEAVE_LISTED` (classId, page, danh sách id đơn trả về; KHÔNG lý do/tên tệp) mỗi lần TEACHER/ADMIN gọi danh sách lớp. Không đổi DTO (tránh vỡ hợp đồng API với app). Không tạo vấn đề R1. Test: gọi danh sách → có dòng LEAVE_LISTED đúng metadata, không chứa lý do/tên tệp; 404 thì không ghi.

**3 phát hiện Low của bước 2 (bỏ `@Disabled("PHÁT HIỆN: ...")` tương ứng và làm xanh):**
- IPv6: khóa đếm của rate limit dùng tiền tố /64 cho IPv6; IPv4-mapped quy về IPv4. Chỉ phân tích sau khi `common/IpAddresses.isLiteral` đã xác nhận (không tra DNS). Test: `common/RateLimitIpv6Test`.
- Trần số khóa: `FixedWindowRateLimiter` có trần số khóa trong một cửa sổ (Caffeine `maximumSize`+`expireAfterWrite` nếu đã có trong dependency, nếu không thì tự làm: vượt trần thì từ chối khóa mới với 429, dọn không quét O(n) trên mỗi request). Test: `common/FixedWindowRateLimiterTest` "trong cung mot cua so so khoa khong vuot tran".
- NUL trong username: `@field:Pattern` chặn ký tự điều khiển cho `LoginRequest.username` (và rà các DTO chuỗi khác nhận từ client, ít nhất các DTO auth/leave); map SQLState 22021 sang 400 trong `GlobalExceptionHandler`. Hành vi mong muốn theo test hiện có: `auth/LoginRateLimitWindowTest` "ten dang nhap chua ky tu NUL van nhan 401 va van co dong audit LOGIN_FAILED" – nếu bạn chọn 400 thay vì 401 thì sửa test cho khớp NHƯNG vẫn phải có dấu vết audit LOGIN_FAILED (hoặc giải thích rõ vì sao 400 không cần audit) và ghi trong báo cáo.

**Low/Info, làm nếu rẻ:**
- R6: container nginx `read_only: true` + `tmpfs` cho `/var/cache/nginx`, `/var/run`, `/tmp`; `cap_drop: [ALL]` + chỉ thêm cap cần thiết (`NET_BIND_SERVICE`, `CHOWN`, `SETUID`, `SETGID` nếu image cần), `no-new-privileges`. Location tải tệp `proxy_max_temp_file_size 0;`, location upload `client_body_buffer_size` ≥ giới hạn body (bản rõ không ghi ra đĩa).
- R7: `lockStudent` dùng `pg_try_advisory_xact_lock`, bận thì trả 409 (mã lỗi mới, ví dụ `LEAVE_SUBMIT_IN_PROGRESS`) thay vì xếp hàng giữ connection. Cập nhật test song song M1 cho khớp (vẫn không vượt hạn mức).
- R8: `attendance/SessionService.open()` khóa dòng phiên cũ (`findForUpdateById` / dùng lại `closeIfStillOpen`) trước khi đóng phiên hết hạn.
- R9: nginx thêm `listen [::]:443 ssl;` (và :80) nếu không phá cấu hình; network thêm `ip_range: 172.28.0.128/25` để IP tĩnh .10 nằm ngoài dải cấp động.
- R11: thêm `@PreAuthorize` cho `classroom/ClassControllers.kt:23-27`, `user/UserControllers.kt:26-32`, `auth/AuthController.kt:36-38` theo đúng vai trò (không làm đổi hành vi hiện có).
- R13: server :80 có `limit_req`; `scripts/gen-secrets.sh` không in mật khẩu seed ra stdout (ghi vào .env và nói đã ghi); gradle-wrapper thêm `distributionSha256Sum` nếu lấy được checksum chính thức (không bịa).
- R14: `common/GlobalExceptionHandler.kt:52` chỉ log tên constraint/SQLState, không log message chi tiết có giá trị khóa.
- Test `db/AppRolePrivilegesTest.kt:77` (CREATE TABLE bị cấm) đang chứng minh mặc định PG15+ chứ không chứng minh V3: sửa để có ý nghĩa (ví dụ kiểm `has_schema_privilege` sau khi cố cấp lại, hoặc kiểm thêm các quyền V3 thu hồi) hoặc ghi chú rõ trong test.

## Không làm lần này (ghi lại trong báo cáo)
- Mã hóa dạng stream / định dạng tệp v2 (phần lớn của R3), R10 (tách container migrate, owner không superuser, HMAC hash chain), R12 (hạn mức theo byte bản rõ), L2, L6.

## Ràng buộc
- Không đụng app/. Không commit. Không sửa V1–V4: cần đổi schema thì thêm V5...
- Cập nhật `docs/api-contract.md` cho hành vi API mới (400 với path có `%`, 429 khi quá số lượt tải đồng thời, mã lỗi R7, 400 cho ký tự điều khiển...).
- Comment và thông báo lỗi bằng tiếng Việt.
- Với R1, R2, R4: xác nhận test mới ĐỎ trước khi sửa, XANH sau khi sửa.
- Cuối cùng chạy `cd backend && ./gradlew cleanTest test` và báo kết quả THẬT (tổng / đạt / trượt / skipped). Không để test đỏ; không `@Disabled` thêm test nào để che lỗi. Chạy thêm `SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=1 SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=3000 ./gradlew test --tests '*AttendanceSecurityTest*'` và báo kết quả.
- Nếu sửa nginx/compose: chạy `docker compose config` và `nginx -t` (qua container); nếu được thì `docker compose up -d --build` thử trong thư mục tạm ngoài repo rồi `down -v`, như lần trước. Không tạo `.env` thật trong repo.

## Báo cáo
Với MỖI mã (R1–R9, R11, R13, R14, 3 phát hiện Low, AppRolePrivilegesTest): đã sửa thế nào (file:dòng), test nào chứng minh (và đã xác nhận đỏ trước khi sửa chưa). Liệt kê cái chưa làm và lý do. File đã tạo/sửa. Kết quả test.
